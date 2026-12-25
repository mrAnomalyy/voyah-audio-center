package dev.anomalyy.voyahaudiocenter

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.widget.ScrollView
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
 * Responsive universal automotive media player for VOYAH H53 (Android 11 / SDK 30).
 * Dynamically adapts layout across 4 breakpoints based on actual container dimensions:
 *  - COMPACT (height < 190dp or width < 260dp): strip widget mode
 *  - CARD    (width < 520dp): compact tile / small embedded window
 *  - SPLIT   (width 520..850dp): split-screen PassionNG pane
 *  - WIDE    (width > 850dp): full 1920x720 automotive dashboard with streams sidebar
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

    // Active controls bound in current layout mode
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
        window.statusBarColor = BG_DARK
        window.navigationBarColor = BG_DARK

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(BG_DARK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        backdropView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.45f
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        scrimView = View(this).apply {
            setBackgroundColor(0xB80E1117.toInt())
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

        val cover = makeCoverView(active?.cover, dp(48), dp(10)).apply {
            setOnClickListener { openActiveOrSettings(snap) }
        }
        row.addView(cover)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
            setOnClickListener { openActiveOrSettings(snap) }
        }
        textCol.addView(makeTitleText(displayTitle(snap), 15f, maxLines = 1))
        textCol.addView(makeSubtitleText(displaySubtitle(snap), 12f, maxLines = 1))
        row.addView(textCol)

        if (snap.streams.size > 1) {
            row.addView(makeIconBtn(android.R.drawable.ic_menu_sort_by_size, dp(34), Color.LTGRAY) {
                cycleNextStream(snap)
            })
        }
        row.addView(makeTransportBtn(R.drawable.ic_prev, dp(40), Color.WHITE) {
            MediaSessionTracker.previous(this)
        })
        row.addView(makePlayPauseBtn(active?.isPlaying == true, dp(46)))
        row.addView(makeTransportBtn(R.drawable.ic_next, dp(40), Color.WHITE) {
            MediaSessionTracker.next(this)
        })
        return row
    }

    private fun buildCardLayout(snap: ProxySnapshot): View {
        val active = snap.active
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        if (!snap.hasListenerAccess) {
            col.addView(buildPermissionBanner())
        }

        // Top row: cover + text + settings
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        top.addView(makeCoverView(active?.cover, dp(72), dp(14)).apply {
            setOnClickListener { active?.pkg?.let { MediaSessionTracker.openSourceApp(this@MainActivity, it) } }
        })
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
                marginEnd = dp(8)
            }
        }
        active?.let { info.addView(makeSourceBadge(it.appName, it.isPlaying)) }
        info.addView(makeTitleText(displayTitle(snap), 18f, maxLines = 1).apply {
            setPadding(0, dp(4), 0, 0)
        })
        info.addView(makeSubtitleText(displaySubtitle(snap), 14f, maxLines = 1))
        top.addView(info)
        top.addView(makeSettingsButton(dp(36)))
        col.addView(top)

        // SeekBar
        col.addView(buildSeekSection(active, compact = true))

        // Transport
        col.addView(buildTransportRow(active, buttonSize = 48, playSize = 62, topMarginDp = 6))

        // Source switcher chips
        if (snap.streams.isNotEmpty()) {
            col.addView(buildSourceChipsRow(snap).apply {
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
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(18))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        if (!snap.hasListenerAccess) {
            col.addView(buildPermissionBanner())
        }

        // Top bar: source badge + open source + settings
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        header.addView(makeSourceBadge(active?.appName ?: getString(R.string.app_name), active?.isPlaying == true))
        header.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        if (active != null && !active.isAudioFallback) {
            header.addView(makePillButton("Открыть плеер") {
                MediaSessionTracker.openSourceApp(this, active.pkg)
            })
        }
        header.addView(makeSettingsButton(dp(40)).apply {
            (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(8)
        })
        col.addView(header)

        // Body row: cover + text/seek/controls
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        body.addView(makeCoverView(active?.cover, dp(164), dp(18)).apply {
            setOnClickListener { active?.pkg?.let { MediaSessionTracker.openSourceApp(this@MainActivity, it) } }
        })

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(22)
            }
        }
        right.addView(makeTitleText(displayTitle(snap), 22f, maxLines = 2))
        right.addView(makeSubtitleText(displaySubtitle(snap), 16f, maxLines = 1).apply {
            setPadding(0, dp(4), 0, 0)
        })
        right.addView(buildSeekSection(active, compact = false))
        right.addView(buildTransportRow(active, buttonSize = 54, playSize = 68, topMarginDp = 10))
        if (active != null && active.customActions.isNotEmpty()) {
            right.addView(buildCustomActionsRow(active).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }
        body.addView(right)
        col.addView(body)

        // Bottom sources bar
        if (snap.streams.isNotEmpty()) {
            col.addView(buildSourceChipsRow(snap).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            })
        }
        return col
    }

    private fun buildWideLayout(snap: ProxySnapshot): View {
        val active = snap.active
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(28), dp(22), dp(28), dp(22))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Left sidebar: all active & recent audio streams
        val sidebar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(0x66171C26, dp(20), strokeColor = 0x26FFFFFF, strokeWidth = dp(1))
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(dp(320), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = dp(24)
            }
        }
        val sideHeader = TextView(this).apply {
            text = "ИСТОЧНИКИ АУДИО (${snap.streams.size})"
            setTextColor(0xFF9EA8BC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            setPadding(dp(6), 0, dp(6), dp(12))
        }
        sidebar.addView(sideHeader)

        val streamScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isVerticalScrollBarEnabled = false
        }
        val streamList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (snap.streams.isEmpty()) {
            streamList.addView(TextView(this).apply {
                text = getString(R.string.idle_artist)
                setTextColor(0xFF8C96AA.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(8), dp(12), dp(8), dp(12))
            })
        } else {
            for (stream in snap.streams) {
                streamList.addView(buildStreamRow(stream, isSelected = stream.pkg == active?.pkg))
            }
        }
        streamScroll.addView(streamList)
        sidebar.addView(streamScroll)
        root.addView(sidebar)

        // Right main player area
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        if (!snap.hasListenerAccess) {
            main.addView(buildPermissionBanner())
        }

        // Header row
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(18) }
        }
        header.addView(makeSourceBadge(active?.appName ?: getString(R.string.app_name), active?.isPlaying == true))
        header.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        if (active != null && !active.isAudioFallback) {
            header.addView(makePillButton("Открыть ${active.appName}") {
                MediaSessionTracker.openSourceApp(this, active.pkg)
            })
        }
        header.addView(makeSettingsButton(dp(44)).apply {
            (layoutParams as? LinearLayout.LayoutParams)?.marginStart = dp(10)
        })
        main.addView(header)

        // Center content: cover + metadata/controls
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val coverSize = dp(260)
        center.addView(makeCoverView(active?.cover, coverSize, dp(24)).apply {
            setOnClickListener { active?.pkg?.let { MediaSessionTracker.openSourceApp(this@MainActivity, it) } }
        })

        val controlsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(36)
            }
        }
        controlsCol.addView(makeTitleText(displayTitle(snap), 32f, maxLines = 2))
        controlsCol.addView(makeSubtitleText(displaySubtitle(snap), 20f, maxLines = 1).apply {
            setPadding(0, dp(8), 0, 0)
        })
        if (!active?.album.isNullOrBlank()) {
            controlsCol.addView(TextView(this).apply {
                text = active?.album.orEmpty()
                setTextColor(0x99CBD5E1.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            })
        }

        controlsCol.addView(buildSeekSection(active, compact = false).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(22)
        })
        controlsCol.addView(buildTransportRow(active, buttonSize = 64, playSize = 84, topMarginDp = 18))

        if (active != null && active.customActions.isNotEmpty()) {
            controlsCol.addView(buildCustomActionsRow(active).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(18) }
            })
        }

        center.addView(controlsCol)
        main.addView(center)
        root.addView(main)
        return root
    }

    private fun buildPermissionBanner(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(0x66B91C1C, dp(14), strokeColor = 0x80FCA5A5.toInt(), strokeWidth = dp(1))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val txt = TextView(this).apply {
            text = "Нет доступа к уведомлениям — MediaSession недоступны"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }
        val btn = makePillButton("Выдать") {
            startActivity(MediaState.listenerSettingsIntent(this))
        }
        bar.addView(txt)
        bar.addView(btn)
        return bar
    }

    private fun buildStreamRow(stream: StreamSnapshot, isSelected: Boolean): View {
        val bg = if (isSelected) 0xFF2B3A5E.toInt() else 0x22FFFFFF
        val stroke = if (isSelected) ACCENT_BLUE else 0x00000000
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(bg, dp(14), strokeColor = stroke, strokeWidth = dp(1))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener {
                MediaSessionTracker.selectSource(this@MainActivity, stream.pkg)
            }
        }

        val icon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (stream.appIcon != null) setImageDrawable(stream.appIcon)
            else setImageResource(R.drawable.ic_music)
        }
        row.addView(icon)

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
        }
        info.addView(TextView(this).apply {
            text = stream.appName
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        info.addView(TextView(this).apply {
            text = stream.title
            setTextColor(0xFFB8C4D8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(info)

        val status = View(this).apply {
            val dotSize = dp(9)
            layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    when {
                        stream.isPlaying -> 0xFF4ADE80.toInt()
                        stream.isLive -> 0xFF60A5FA.toInt()
                        else -> 0xFF64748B.toInt()
                    }
                )
            }
        }
        row.addView(status)
        return row
    }

    private fun buildSourceChipsRow(snap: ProxySnapshot): View {
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (stream in snap.streams) {
            val selected = stream.pkg == snap.active?.pkg
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedRect(
                    if (selected) 0xFF2B3A5E.toInt() else 0x33FFFFFF,
                    dp(20),
                    strokeColor = if (selected) ACCENT_BLUE else 0x22FFFFFF,
                    strokeWidth = dp(1)
                )
                setPadding(dp(10), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    MediaSessionTracker.selectSource(this@MainActivity, stream.pkg)
                }
            }
            val ic = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(6) }
                if (stream.appIcon != null) setImageDrawable(stream.appIcon)
                else setImageResource(R.drawable.ic_music)
            }
            val label = TextView(this).apply {
                text = if (stream.isPlaying) "▶ ${stream.appName}" else stream.appName
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                maxLines = 1
            }
            chip.addView(ic)
            chip.addView(label)
            row.addView(chip)
        }
        scroll.addView(row)
        return scroll
    }

    private fun buildSeekSection(active: StreamSnapshot?, compact: Boolean): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = if (compact) dp(8) else dp(12) }
        }

        val duration = active?.durationMs ?: 0L
        val seekBar = SeekBar(this).apply {
            max = if (duration > 0L) (duration / 1000L).toInt().coerceAtLeast(1) else 100
            progress = 0
            isEnabled = active?.canSeek == true
            progressTintList = ColorStateList.valueOf(ACCENT_BLUE)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(0x44FFFFFF)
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
                    if (fromUser) {
                        activePosText?.text = formatTime(progress.toLong() * 1000L)
                    }
                }
            })
        }
        activeSeekBar = seekBar
        col.addView(seekBar)

        if (!compact && duration > 0L) {
            val times = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            }
            val posTv = TextView(this).apply {
                text = "0:00"
                setTextColor(0xFFB4BCCE.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val durTv = TextView(this).apply {
                text = formatTime(duration)
                setTextColor(0xFFB4BCCE.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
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

    private fun buildTransportRow(
        active: StreamSnapshot?,
        buttonSize: Int,
        playSize: Int,
        topMarginDp: Int
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(topMarginDp) }
        }
        val spacer1 = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        val spacer2 = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        val spacer3 = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        val spacer4 = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

        row.addView(spacer1)
        row.addView(makeTransportBtn(R.drawable.ic_prev, dp(buttonSize), Color.WHITE) {
            MediaSessionTracker.previous(this)
        })
        row.addView(spacer2)
        row.addView(makePlayPauseBtn(active?.isPlaying == true, dp(playSize)))
        row.addView(spacer3)
        row.addView(makeTransportBtn(R.drawable.ic_next, dp(buttonSize), Color.WHITE) {
            MediaSessionTracker.next(this)
        })
        row.addView(spacer4)
        return row
    }

    private fun buildCustomActionsRow(active: StreamSnapshot): View {
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (ca in active.customActions) {
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedRect(0x28FFFFFF, dp(18), strokeColor = 0x22FFFFFF, strokeWidth = dp(1))
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    MediaSessionTracker.sendCustomAction(this@MainActivity, ca.action, ca.sourcePkg)
                }
            }
            if (ca.iconRes != null || ca.iconDrawable != null) {
                val iv = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                        if (ca.name.isNotBlank()) marginEnd = dp(6)
                    }
                    if (ca.iconRes != null) {
                        setImageResource(ca.iconRes)
                        setColorFilter(Color.WHITE)
                    } else {
                        setImageDrawable(ca.iconDrawable)
                    }
                }
                chip.addView(iv)
            }
            if (ca.name.isNotBlank()) {
                chip.addView(TextView(this).apply {
                    text = ca.name
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                })
            }
            row.addView(chip)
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

    private fun makeCoverView(cover: Bitmap?, sizePx: Int, radiusPx: Int): ImageView =
        ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            scaleType = if (cover != null) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.CENTER_INSIDE
            background = roundedRect(0xFF1F2736.toInt(), radiusPx)
            clipToOutline = true
            if (cover != null) {
                setImageBitmap(cover)
                clearColorFilter()
            } else {
                setImageResource(R.drawable.ic_music)
                setColorFilter(0xFF7B879E.toInt())
                val pad = sizePx / 4
                setPadding(pad, pad, pad, pad)
            }
        }

    private fun makeTitleText(textStr: String, sp: Float, maxLines: Int): TextView =
        TextView(this).apply {
            text = textStr
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = Typeface.DEFAULT_BOLD
            this.maxLines = maxLines
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun makeSubtitleText(textStr: String, sp: Float, maxLines: Int): TextView =
        TextView(this).apply {
            text = textStr
            setTextColor(0xFFC4CEE0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            this.maxLines = maxLines
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun makeSourceBadge(label: String, isPlaying: Boolean): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(0x33FFFFFF, dp(16))
            setPadding(dp(10), dp(4), dp(12), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(View(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(6) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isPlaying) 0xFF4ADE80.toInt() else 0xFF94A3B8.toInt())
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
            })
        }

    private fun makeTransportBtn(resId: Int, sizePx: Int, tint: Int, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            setImageResource(resId)
            setColorFilter(tint)
            background = roundedRect(0x22FFFFFF, sizePx / 2)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = (sizePx * 0.24f).toInt()
            setPadding(pad, pad, pad, pad)
            setOnClickListener { onClick() }
        }

    private fun makePlayPauseBtn(isPlaying: Boolean, sizePx: Int): ImageButton =
        ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            setColorFilter(0xFF0E131D.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = (sizePx * 0.22f).toInt()
            setPadding(pad, pad, pad, pad)
            setOnClickListener { MediaSessionTracker.playPause(this@MainActivity) }
        }

    private fun makeIconBtn(resId: Int, sizePx: Int, tint: Int, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            setImageResource(resId)
            setColorFilter(tint)
            background = roundedRect(0x22FFFFFF, sizePx / 2)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = (sizePx * 0.22f).toInt()
            setPadding(pad, pad, pad, pad)
            setOnClickListener { onClick() }
        }

    private fun makeSettingsButton(sizePx: Int): ImageButton =
        makeIconBtn(android.R.drawable.ic_menu_preferences, sizePx, Color.WHITE) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

    private fun makePillButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedRect(0x33FFFFFF, dp(18), strokeColor = 0x33FFFFFF, strokeWidth = dp(1))
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    private fun openActiveOrSettings(snap: ProxySnapshot) {
        if (!snap.hasListenerAccess) {
            startActivity(MediaState.listenerSettingsIntent(this))
            return
        }
        val pkg = snap.active?.pkg
        if (pkg != null && snap.active.isAudioFallback.not()) {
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

    private fun roundedRect(
        fillColor: Int,
        radiusPx: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidth: Int = 0
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx.toFloat()
        setColor(fillColor)
        if (strokeWidth > 0) setStroke(strokeWidth, strokeColor)
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val BG_DARK = 0xFF0E1117.toInt()
        private const val ACCENT_BLUE = 0xFF5B8DEF.toInt()
        private const val SEEK_TICK_MS = 500L
    }
}
