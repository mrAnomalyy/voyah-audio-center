package dev.anomalyy.voyahaudiocenter

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Responsive universal media player styled after native VOYAH H53 OEM UI
 * (`voyah-ui-lib/DESIGN_GUIDELINES.md` and `com.voyah.multimedia/.ui.MainActivity`).
 *
 * Strictly follows:
 *  - Zero-Stroke Rule (no borders on surfaces, chips, tabs, or pill buttons)
 *  - Zero-Checkbox Rule
 *  - System `sans-serif` Regular typography
 *  - VOYAH Electric Blue (#FF0088FF) accent + deep charcoal canvas (#FF080A0C)
 *
 * Responsive breakpoints:
 *  - COMPACT (height < 190dp or width < 260dp): strip widget mode
 *  - CARD    (width < 520dp): compact tile / small embedded window
 *  - SPLIT   (width 520..850dp): split-screen PassionNG pane
 *  - WIDE    (width > 850dp): native Voyah 1920x720 player (tabs top, controls left, vinyl cover right)
 */
class MainActivity : Activity() {

    private enum class LayoutMode { COMPACT, CARD, SPLIT, WIDE }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val uiHandler = Handler(Looper.getMainLooper())

    private lateinit var rootFrame: FrameLayout
    private lateinit var backdropView: ImageView
    private lateinit var scrimView: View
    private lateinit var contentHost: FrameLayout

    private var currentMode: LayoutMode? = null
    private var latestSnapshot: ProxySnapshot = ProxySnapshot()
    private var lastBlurredKey: String? = null
    private var isUserSeeking = false

    private var activeSeekBar: SeekBar? = null
    private var activePosText: TextView? = null
    private var activeDurText: TextView? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateSeekProgress()
            uiHandler.postDelayed(this, SEEK_TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        @Suppress("DEPRECATION")
        window.statusBarColor = BG_CANVAS
        @Suppress("DEPRECATION")
        window.navigationBarColor = BG_CANVAS

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(BG_CANVAS)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        backdropView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.35f
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        scrimView = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xF0080A0C.toInt(), 0xD914181E.toInt(), 0xE6090B0E.toInt())
            )
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        contentHost = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        rootFrame.addView(backdropView)
        rootFrame.addView(scrimView)
        rootFrame.addView(contentHost)
        setContentView(rootFrame)

        rootFrame.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                val newMode = resolveMode(r - l, b - t)
                if (newMode != currentMode) {
                    currentMode = newMode
                    render(latestSnapshot)
                }
            }
        }

        scope.launch {
            MediaSessionTracker.stateFlow.collectLatest { snap ->
                latestSnapshot = snap
                render(snap)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        uiHandler.post(tickRunnable)
    }

    override fun onResume() {
        super.onResume()
        MediaSessionTracker.refresh(this)
    }

    override fun onStop() {
        uiHandler.removeCallbacks(tickRunnable)
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rootFrame.post {
            val newMode = resolveMode(rootFrame.width, rootFrame.height)
            if (newMode != currentMode) {
                currentMode = newMode
                render(latestSnapshot)
            }
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(tickRunnable)
        scope.cancel()
        super.onDestroy()
    }

    private fun resolveMode(widthPx: Int, heightPx: Int): LayoutMode {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val wDp = if (widthPx > 0) widthPx / density else resources.configuration.screenWidthDp.toFloat()
        val hDp = if (heightPx > 0) heightPx / density else resources.configuration.screenHeightDp.toFloat()
        return when {
            hDp < 190f || wDp < 260f -> LayoutMode.COMPACT
            wDp < 520f -> LayoutMode.CARD
            wDp <= 850f -> LayoutMode.SPLIT
            else -> LayoutMode.WIDE
        }
    }

    private fun render(snap: ProxySnapshot) {
        val mode = currentMode ?: resolveMode(rootFrame.width, rootFrame.height).also { currentMode = it }
        activeSeekBar = null
        activePosText = null
        activeDurText = null
        contentHost.removeAllViews()

        updateBackdrop(snap.active?.cover, snap.active?.pkg, snap.active?.title)

        val view = when (mode) {
            LayoutMode.COMPACT -> buildCompactLayout(snap)
            LayoutMode.CARD -> buildCardLayout(snap)
            LayoutMode.SPLIT -> buildSplitLayout(snap)
            LayoutMode.WIDE -> buildWideLayout(snap)
        }
        contentHost.addView(view)
        updateSeekProgress()
    }

    private fun updateBackdrop(cover: Bitmap?, pkg: String?, title: String?) {
        val key = if (cover != null) "${pkg}_${title}_${cover.width}x${cover.height}_${cover.generationId}" else null
        if (key == lastBlurredKey) return
        lastBlurredKey = key
        if (cover == null) {
            backdropView.setImageDrawable(null)
            return
        }
        try {
            backdropView.setImageBitmap(BlurHelper.blurForGlass(cover))
        } catch (_: Throwable) {
            backdropView.setImageBitmap(cover)
        }
    }

    private fun buildCompactLayout(snap: ProxySnapshot): View {
        val active = snap.active
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        row.addView(makeRoundedCover(active?.cover, dp(48), dp(12)).apply {
            setOnClickListener { openActiveOrSettings(snap) }
        })

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
            setOnClickListener { openActiveOrSettings(snap) }
        }
        textCol.addView(makeText(displayTitle(snap), 16f, Color.WHITE, maxLines = 1))
        textCol.addView(makeText(displaySubtitle(snap), 13f, TEXT_SECONDARY, maxLines = 1))
        row.addView(textCol)

        if (snap.streams.size > 1) {
            row.addView(makeBareIconBtn(R.drawable.ic_swap_horiz, dp(44), TEXT_SECONDARY) {
                cycleNextStream(snap)
            })
        }
        row.addView(makeBareIconBtn(R.drawable.ic_prev, dp(40), Color.WHITE) {
            MediaSessionTracker.previous(this)
        })
        row.addView(makePlayPauseCircle(active?.isPlaying == true, dp(46)))
        row.addView(makeBareIconBtn(R.drawable.ic_next, dp(40), Color.WHITE) {
            MediaSessionTracker.next(this)
        })
        return row
    }

    private fun buildCardLayout(snap: ProxySnapshot): View {
        val active = snap.active
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        if (!snap.hasListenerAccess) col.addView(buildPermissionBanner())

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        top.addView(makeRoundedCover(active?.cover, dp(74), dp(14)).apply {
            setOnClickListener { active?.pkg?.let { MediaSessionTracker.openSourceApp(this@MainActivity, it) } }
        })
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
                marginEnd = dp(8)
            }
        }
        active?.let {
            info.addView(makeText(it.appName, 12f, if (it.isPlaying) VOYAH_BLUE else TEXT_SECONDARY, maxLines = 1))
        }
        info.addView(makeText(displayTitle(snap), 19f, Color.WHITE, maxLines = 1).apply {
            setPadding(0, dp(2), 0, 0)
        })
        info.addView(makeText(displaySubtitle(snap), 14f, TEXT_SECONDARY, maxLines = 1))
        top.addView(info)
        top.addView(makeSettingsIcon(dp(36)))
        col.addView(top)

        col.addView(buildVoyahSeekSection(active, showTimes = false, topMarginDp = 12))
        col.addView(buildTransportRow(active, iconSizeDp = 36, playSizeDp = 60, topMarginDp = 8))

        if (snap.streams.isNotEmpty()) {
            col.addView(buildUnderlineTabs(snap, textSizeSp = 14f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            })
        }
        return col
    }

    private fun buildSplitLayout(snap: ProxySnapshot): View {
        val active = snap.active
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(20), dp(28), dp(20))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        if (!snap.hasListenerAccess) col.addView(buildPermissionBanner())

        // Header: Voyah horizontal underline tabs + settings
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        header.addView(buildUnderlineTabs(snap, textSizeSp = 18f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(makeSettingsIcon(dp(40)))
        col.addView(header)

        // Body: vinyl/cover + controls
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(24)
            }
        }
        left.addView(makeText(displayTitle(snap), 26f, Color.WHITE, maxLines = 2))
        left.addView(makeText(displaySubtitle(snap), 16f, TEXT_SECONDARY, maxLines = 1).apply {
            setPadding(0, dp(6), 0, 0)
        })
        left.addView(buildVoyahSeekSection(active, showTimes = true, topMarginDp = 18))
        left.addView(buildTransportRow(active, iconSizeDp = 38, playSizeDp = 66, topMarginDp = 12))
        if (active != null && active.customActions.isNotEmpty()) {
            left.addView(buildCustomActionsRow(active).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            })
        }
        body.addView(left)

        body.addView(makeVinylCover(active?.cover, dp(180)).apply {
            setOnClickListener { active?.pkg?.let { MediaSessionTracker.openSourceApp(this@MainActivity, it) } }
        })
        col.addView(body)
        return col
    }

    /**
     * Native VOYAH H53 `com.voyah.multimedia` wide layout:
     *  - Top bar: horizontal text tabs with `#FF0088FF` underline + right source label & settings icon
     *  - Left column: track title, artist, thin `#FF0088FF` SeekBar with timestamps, bare Prev/Next + circular Play/Pause, secondary pill custom actions
     *  - Right column: large circular vinyl disc with album cover art
     */
    private fun buildWideLayout(snap: ProxySnapshot): View {
        val active = snap.active
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(56), dp(28), dp(56), dp(28))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        if (!snap.hasListenerAccess) root.addView(buildPermissionBanner())

        // Top horizontal tabs (native VOYAH BT-music / USB-music style)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        header.addView(buildUnderlineTabs(snap, textSizeSp = 24f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (active != null && !active.isAudioFallback) {
            val openBtn = makeText(active.appName, 18f, TEXT_SECONDARY, maxLines = 1).apply {
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener { MediaSessionTracker.openSourceApp(this@MainActivity, active.pkg) }
            }
            header.addView(openBtn)
        }
        header.addView(makeSettingsIcon(dp(48)))
        root.addView(header)
        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                bottomMargin = dp(20)
            }
            setBackgroundColor(0x1AFFFFFF)
        })

        // Main horizontal split: controls on left, vinyl art on right
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val leftCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply {
                marginEnd = dp(56)
            }
        }

        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titles.addView(makeText(displayTitle(snap), 40f, Color.WHITE, maxLines = 2))
        titles.addView(makeText(displaySubtitle(snap), 22f, TEXT_MUTED_LIGHT, maxLines = 1).apply {
            setPadding(0, dp(8), 0, 0)
        })
        if (!active?.album.isNullOrBlank()) {
            titles.addView(makeText(active?.album.orEmpty(), 16f, TEXT_MUTED, maxLines = 1).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }
        metaRow.addView(titles)
        leftCol.addView(metaRow)

        leftCol.addView(buildVoyahSeekSection(active, showTimes = true, topMarginDp = 36))
        leftCol.addView(buildTransportRow(active, iconSizeDp = 52, playSizeDp = 84, topMarginDp = 28))

        if (active != null && active.customActions.isNotEmpty()) {
            leftCol.addView(buildCustomActionsRow(active).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(24) }
            })
        }
        body.addView(leftCol)

        // Right side: native Voyah circular vinyl album disc
        val rightCol = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.85f)
        }
        rightCol.addView(makeVinylCover(active?.cover, dp(380)).apply {
            layoutParams = FrameLayout.LayoutParams(dp(380), dp(380), Gravity.CENTER)
            setOnClickListener { active?.pkg?.let { MediaSessionTracker.openSourceApp(this@MainActivity, it) } }
        })
        body.addView(rightCol)

        root.addView(body)
        return root
    }

    /** Native VOYAH horizontal text tabs with thin `#FF0088FF` active underline. */
    private fun buildUnderlineTabs(snap: ProxySnapshot, textSizeSp: Float): View {
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val streams = snap.streams
        if (streams.isEmpty()) {
            val emptyTab = makeText(getString(R.string.app_name), textSizeSp, VOYAH_BLUE, maxLines = 1)
            row.addView(wrapTabWithUnderline(emptyTab, isActive = true))
        } else {
            for (stream in streams) {
                val isSelected = stream.pkg == snap.active?.pkg
                val tv = makeText(
                    stream.appName,
                    textSizeSp,
                    if (isSelected) VOYAH_BLUE else TEXT_MUTED_LIGHT,
                    maxLines = 1
                )
                val tab = wrapTabWithUnderline(tv, isActive = isSelected, showPlayingDot = stream.isPlaying && !isSelected).apply {
                    setOnClickListener { MediaSessionTracker.selectSource(this@MainActivity, stream.pkg) }
                }
                row.addView(tab)
            }
        }
        scroll.addView(row)
        return scroll
    }

    private fun wrapTabWithUnderline(
        label: TextView,
        isActive: Boolean,
        showPlayingDot: Boolean = false
    ): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(36) }
        }
        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(4), dp(8), dp(4), dp(12))
        }
        if (showPlayingDot) {
            labelRow.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(8) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(VOYAH_BLUE)
                }
            })
        }
        labelRow.addView(
            label,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        col.addView(labelRow)
        col.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(3))
            setBackgroundColor(if (isActive) VOYAH_BLUE else Color.TRANSPARENT)
        })
        return col
    }

    private fun buildPermissionBanner(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(TILE_BG, dp(20))
            setPadding(dp(18), dp(12), dp(18), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        bar.addView(makeText("Нет доступа к уведомлениям — MediaSession недоступны", 14f, TEXT_BODY, maxLines = 2).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
        })
        bar.addView(makePrimaryPill("Выдать") {
            startActivity(MediaState.listenerSettingsIntent(this))
        })
        return bar
    }

    /** Thin VOYAH SeekBar with `#FF0088FF` filled track and circular blue thumb. */
    private fun buildVoyahSeekSection(active: StreamSnapshot?, showTimes: Boolean, topMarginDp: Int): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(topMarginDp) }
        }

        val duration = active?.durationMs ?: 0L
        val trackBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(2).toFloat()
            setColor(0x44FFFFFF)
        }
        val trackProgress = ClipDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(VOYAH_BLUE)
            },
            Gravity.START,
            ClipDrawable.HORIZONTAL
        )
        val layerDrawable = LayerDrawable(arrayOf(trackBg, trackProgress)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            setLayerHeight(0, dp(4))
            setLayerHeight(1, dp(4))
            setLayerGravity(0, Gravity.CENTER_VERTICAL)
            setLayerGravity(1, Gravity.CENTER_VERTICAL)
        }

        val thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(dp(20), dp(20))
            setColor(VOYAH_BLUE)
        }

        val seekBar = SeekBar(this).apply {
            max = if (duration > 0L) (duration / 1000L).toInt().coerceAtLeast(1) else 100
            progress = 0
            isEnabled = active?.canSeek == true
            progressDrawable = layerDrawable
            this.thumb = thumb
            splitTrack = false
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(sb: SeekBar?) { isUserSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = false
                    val posMs = (sb?.progress?.toLong() ?: 0L) * 1000L
                    MediaSessionTracker.seekTo(this@MainActivity, posMs)
                }
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) activePosText?.text = formatTime(progress.toLong() * 1000L)
                }
            })
        }
        activeSeekBar = seekBar
        col.addView(seekBar)

        if (showTimes && duration > 0L) {
            val times = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }
            val posTv = makeText("0:00", 14f, TEXT_SECONDARY, maxLines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val durTv = makeText(formatTime(duration), 14f, TEXT_SECONDARY, maxLines = 1).apply {
                gravity = Gravity.END
            }
            activePosText = posTv
            activeDurText = durTv
            times.addView(posTv)
            times.addView(durTv)
            col.addView(times)
        }
        return col
    }

    /** Native Voyah transport controls: bare crisp white Prev/Next + circular translucent Play/Pause. */
    private fun buildTransportRow(
        active: StreamSnapshot?,
        iconSizeDp: Int,
        playSizeDp: Int,
        topMarginDp: Int
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(topMarginDp) }
        }
        row.addView(makeBareIconBtn(R.drawable.ic_prev, dp(iconSizeDp), Color.WHITE) {
            MediaSessionTracker.previous(this)
        })
        row.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(48), 1) })
        row.addView(makePlayPauseCircle(active?.isPlaying == true, dp(playSizeDp)))
        row.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(48), 1) })
        row.addView(makeBareIconBtn(R.drawable.ic_next, dp(iconSizeDp), Color.WHITE) {
            MediaSessionTracker.next(this)
        })
        return row
    }

    /** VOYAH secondary pill buttons (gradient `#14B9BABF -> #248A8E99`, zero stroke). */
    private fun buildCustomActionsRow(active: StreamSnapshot): View {
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (ca in active.customActions) {
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = secondaryPillDrawable()
                setPadding(dp(16), dp(10), dp(16), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(10) }
                setOnClickListener {
                    MediaSessionTracker.sendCustomAction(this@MainActivity, ca.action, ca.sourcePkg)
                }
            }
            if (ca.iconRes != null || ca.iconDrawable != null) {
                pill.addView(ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                        if (ca.name.isNotBlank()) marginEnd = dp(8)
                    }
                    if (ca.iconRes != null) {
                        setImageResource(ca.iconRes)
                        setColorFilter(Color.WHITE)
                    } else {
                        setImageDrawable(ca.iconDrawable)
                    }
                })
            }
            if (ca.name.isNotBlank()) {
                pill.addView(makeText(ca.name, 14f, Color.WHITE, maxLines = 1))
            }
            row.addView(pill)
        }
        scroll.addView(row)
        return scroll
    }

    private fun updateSeekProgress() {
        if (isUserSeeking) return
        val active = latestSnapshot.active ?: return
        val sb = activeSeekBar ?: return
        val duration = active.durationMs
        if (duration <= 0L) {
            sb.progress = 0
            return
        }
        val elapsed = if (active.isPlaying) {
            (SystemClock.elapsedRealtime() - active.lastUpdateTimeMs).coerceAtLeast(0L) *
                active.playbackSpeed.coerceAtLeast(0f)
        } else 0f
        val posMs = (active.positionMs + elapsed.toLong()).coerceIn(0L, duration)
        sb.max = (duration / 1000L).toInt().coerceAtLeast(1)
        sb.progress = (posMs / 1000L).toInt()
        activePosText?.text = formatTime(posMs)
        activeDurText?.text = formatTime(duration)
    }

    /** Native Voyah circular vinyl disc frame with concentric groove sheen and centered album artwork. */
    private fun makeVinylCover(cover: Bitmap?, sizePx: Int): View {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x22FFFFFF)
            }
        }
        val discSize = (sizePx * 0.84f).toInt()
        val disc = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(discSize, discSize, Gravity.CENTER)
            background = object : android.graphics.drawable.Drawable() {
                private val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                private val ringPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = dp(1).toFloat().coerceAtLeast(1f)
                }
                override fun draw(canvas: android.graphics.Canvas) {
                    val cx = bounds.exactCenterX()
                    val cy = bounds.exactCenterY()
                    val r = minOf(bounds.width(), bounds.height()) / 2f
                    bgPaint.shader = android.graphics.LinearGradient(
                        0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(),
                        intArrayOf(0xFF0E0F12.toInt(), 0xFF2C2E34.toInt(), 0xFF0E0F12.toInt()),
                        floatArrayOf(0f, 0.5f, 1f),
                        android.graphics.Shader.TileMode.CLAMP
                    )
                    canvas.drawCircle(cx, cy, r, bgPaint)
                    // Subtle concentric vinyl groove rings
                    for (i in 1..6) {
                        val frac = 0.60f + i * 0.055f
                        ringPaint.color = if (i % 2 == 0) 0x1EFFFFFF else 0x10FFFFFF
                        canvas.drawCircle(cx, cy, r * frac, ringPaint)
                    }
                }
                override fun setAlpha(alpha: Int) {}
                override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
            }
        }
        val artSize = (sizePx * 0.50f).toInt()
        val art = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(artSize, artSize, Gravity.CENTER)
            scaleType = if (cover != null) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF1C1F24.toInt())
            }
            clipToOutline = true
            if (cover != null) {
                setImageBitmap(cover)
                clearColorFilter()
            } else {
                setImageResource(R.drawable.ic_music)
                setColorFilter(0x66FFFFFF)
                val pad = (artSize * 0.28f).toInt()
                setPadding(pad, pad, pad, pad)
            }
        }
        disc.addView(art)
        frame.addView(disc)
        return frame
    }

    private fun makeRoundedCover(cover: Bitmap?, sizePx: Int, radiusPx: Int): ImageView =
        ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            scaleType = if (cover != null) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.CENTER_INSIDE
            background = roundedRect(CARD_BG, radiusPx)
            clipToOutline = true
            if (cover != null) {
                setImageBitmap(cover)
                clearColorFilter()
            } else {
                setImageResource(R.drawable.ic_music)
                setColorFilter(TEXT_SECONDARY)
                val pad = sizePx / 4
                setPadding(pad, pad, pad, pad)
            }
        }

    private fun makeText(textStr: String, sp: Float, color: Int, maxLines: Int): TextView =
        TextView(this).apply {
            text = textStr
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = Typeface.DEFAULT // Strict OEM sans-serif Regular
            this.maxLines = maxLines
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun makeBareIconBtn(resId: Int, sizePx: Int, tint: Int, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            setImageResource(resId)
            setColorFilter(tint)
            background = null
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setOnClickListener { onClick() }
        }

    private fun makePlayPauseCircle(isPlaying: Boolean, sizePx: Int): ImageButton =
        ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isPlaying) VOYAH_BLUE else 0x558A8E99.toInt())
            }
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = (sizePx * 0.25f).toInt()
            setPadding(pad, pad, pad, pad)
            setOnClickListener { MediaSessionTracker.playPause(this@MainActivity) }
        }

    private fun makeSettingsIcon(sizePx: Int): ImageButton =
        makeBareIconBtn(R.drawable.ic_settings, sizePx, TEXT_SECONDARY) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }.apply {
            val pad = dp(11)
            setPadding(pad, pad, pad, pad)
        }

    private fun makePrimaryPill(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT
            background = roundedRect(VOYAH_BLUE, dp(45))
            setPadding(dp(20), dp(10), dp(20), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    private fun secondaryPillDrawable(): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0x14B9BABF.toInt(), 0x248A8E99.toInt())
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(45).toFloat()
        }

    private fun openActiveOrSettings(snap: ProxySnapshot) {
        if (!snap.hasListenerAccess) {
            startActivity(MediaState.listenerSettingsIntent(this))
            return
        }
        val pkg = snap.active?.pkg
        if (pkg != null && !snap.active.isAudioFallback) {
            MediaSessionTracker.openSourceApp(this, pkg)
        } else {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun cycleNextStream(snap: ProxySnapshot) {
        if (snap.streams.size < 2) return
        val idx = snap.streams.indexOfFirst { it.pkg == snap.active?.pkg }
        val next = snap.streams[(idx + 1) % snap.streams.size]
        MediaSessionTracker.selectSource(this, next.pkg)
    }

    private fun displayTitle(snap: ProxySnapshot): String = when {
        !snap.hasListenerAccess -> getString(R.string.need_permission_title)
        snap.active != null -> snap.active.title
        else -> getString(R.string.idle_title)
    }

    private fun displaySubtitle(snap: ProxySnapshot): String = when {
        !snap.hasListenerAccess -> getString(R.string.need_permission)
        snap.active != null -> snap.active.artist
        else -> getString(R.string.idle_artist)
    }

    private fun roundedRect(fillColor: Int, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(fillColor)
        }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val BG_CANVAS = 0xFF080A0C.toInt()
        private const val CARD_BG = 0xFF23272A.toInt()
        private const val TILE_BG = 0x802C323E.toInt()
        private const val VOYAH_BLUE = 0xFF0088FF.toInt()
        private const val TEXT_BODY = 0xFFD6DCE8.toInt()
        private const val TEXT_SECONDARY = 0xB3FFFFFF.toInt()
        private const val TEXT_MUTED_LIGHT = 0x99FFFFFF.toInt()
        private const val TEXT_MUTED = 0x66FFFFFF.toInt()
        private const val SEEK_TICK_MS = 500L
    }
}
