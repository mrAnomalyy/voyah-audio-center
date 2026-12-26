package dev.anomalyy.voyahaudiocenter.ui

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.anomalyy.voyahlibui.R as LibR
import dev.anomalyy.voyahlibui.oem.VoyahOemCard
import dev.anomalyy.voyahlibui.oem.VoyahOemHeader
import dev.anomalyy.voyahlibui.oem.VoyahOemPickerDialog
import dev.anomalyy.voyahlibui.oem.VoyahOemSegmentBar
import dev.anomalyy.voyahlibui.oem.VoyahOemSettingsRow
import dev.anomalyy.voyahlibui.oem.VoyahOemSwitchRow
import dev.anomalyy.voyahlibui.oem.VoyahOemTokens

/**
 * Kotlin DSL adapter over `dev.anomalyy.voyahlibui` (`v0.2.2`) matching native `com.voyah.car` ("Машина"):
 *  - `flatGroup { ... }` for true-black `#000000` settings screens with `1dp` hairline dividers
 *  - `card { ... }` (`VoyahOemCard`) for sub-pages/editors
 *  - `VoyahOemSwitchRow` (`22sp`/`18sp`, `72dp` switch, `SWITCH_START`/`SWITCH_END`, icons & dividers)
 *  - `VoyahOemSettingsRow` (`22sp`/`18sp`, value text, chevron, dividers)
 *  - `VoyahOemSegmentBar` (`STYLE_PILL`)
 *  - `VoyahOemPickerDialog`
 */
class Ui(private val ctx: Context, @Suppress("UNUSED_PARAMETER") forceDark: Boolean = true) {
    val dark = true

    val bg = VoyahOemTokens.COLOR_SCREEN_BG
    val card = VoyahOemCard.DEFAULT_CARD_COLOR
    val dialogBg = VoyahOemTokens.COLOR_DIALOG_BG
    val text = VoyahOemTokens.COLOR_TEXT_PRIMARY
    val subtle = 0xFF9AA3B2.toInt()
    val accent = VoyahOemTokens.COLOR_TILE_ACTIVE

    lateinit var rootHost: FrameLayout
        private set

    fun page(activity: Activity): LinearLayout {
        activity.actionBar?.hide()
        @Suppress("DEPRECATION")
        activity.window.statusBarColor = bg
        @Suppress("DEPRECATION")
        activity.window.navigationBarColor = bg
        activity.window.decorView.setBackgroundColor(bg)

        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply {
            addView(list)
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(0, bars.top, 0, bars.bottom + dp(32))
                insets
            }
        }
        val scrim = View(activity).apply { setBackgroundColor(bg) }
        val frame = FrameLayout(activity).apply {
            addView(scroll)
            addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, 0))
            setOnApplyWindowInsetsListener { _, insets ->
                scrim.layoutParams.height = insets.getInsets(WindowInsets.Type.statusBars()).top
                scrim.requestLayout()
                scroll.dispatchApplyWindowInsets(insets)
                insets
            }
        }
        rootHost = frame
        activity.setContentView(frame)
        return list
    }

    fun dp(v: Number) = VoyahOemTokens.dp2px(ctx, v.toFloat())

    fun title(t: String, onBack: (() -> Unit)? = null): View =
        VoyahOemHeader(ctx).apply {
            setTitle(t)
            setShowBackButton(onBack != null)
            if (onBack != null) setOnBackClickListener { onBack() }
            setPadding(dp(16), dp(12), dp(24), dp(8))
        }

    fun section(t: String, horizontalPadDp: Int = 24) = TextView(ctx).apply {
        text = t
        textSize = 20f
        typeface = VoyahOemTokens.regularTypeface()
        setTextColor(subtle)
        setPadding(dp(horizontalPadDp), dp(20), dp(horizontalPadDp), dp(10))
    }

    fun footnote(t: String, horizontalPadDp: Int = 24) = TextView(ctx).apply {
        text = t
        textSize = 18f
        typeface = VoyahOemTokens.regularTypeface()
        setTextColor(0xFF808A99.toInt())
        setPadding(dp(horizontalPadDp), dp(12), dp(horizontalPadDp), dp(4))
    }

    fun value(t: String) = TextView(ctx).apply {
        text = t
        textSize = 18f
        typeface = VoyahOemTokens.regularTypeface()
        setTextColor(subtle)
        maxLines = 1
    }

    fun buttons(vararg pills: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(32), dp(14), dp(32), 0)
        pills.forEach { addView(it) }
    }

    /** Flat true-black `#000000` group matching native `com.voyah.car` ("Машина") settings. */
    fun flatGroup(build: CardBuilder.() -> Unit): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        CardBuilder(this, box, flat = true).build()
        return box
    }

    /** Rounded `#14171D` card for sub-pages and editors. */
    fun card(build: CardBuilder.() -> Unit): View {
        val oemCard = VoyahOemCard(ctx).apply {
            setShowDividers(true)
            setDividerInsetDp(24f)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                leftMargin = dp(32)
                rightMargin = dp(32)
            }
        }
        CardBuilder(this, oemCard, flat = false).build()
        return oemCard
    }

    class CardBuilder(
        private val ui: Ui,
        private val box: LinearLayout,
        private val flat: Boolean
    ) {

        fun row(
            title: String,
            subtitle: String? = null,
            icon: Int? = null,
            iconDrawable: Drawable? = null,
            endText: String? = null,
            chevron: Boolean = false,
            showDivider: Boolean = flat,
            onClick: (() -> Unit)? = null,
        ): VoyahOemSettingsRow {
            val row = VoyahOemSettingsRow(box.context).apply {
                setTitle(title)
                if (!subtitle.isNullOrBlank()) setDescription(subtitle)
                if (icon != null) setIconRes(icon)
                if (iconDrawable != null) setIconDrawable(iconDrawable)
                if (!endText.isNullOrBlank()) setValueText(endText)
                setShowChevron(chevron)
                setShowDivider(showDivider)
                if (onClick != null) setOnClickListener { onClick() }
            }
            box.addView(row)
            return row
        }

        fun toggleRow(
            title: String,
            subtitle: String? = null,
            iconDrawable: Drawable? = null,
            checked: Boolean,
            switchGravity: Int = VoyahOemSwitchRow.SWITCH_START,
            showDivider: Boolean = flat,
            onToggle: (Boolean) -> Unit,
        ): VoyahOemSwitchRow {
            val row = VoyahOemSwitchRow(box.context).apply {
                setSwitchGravity(switchGravity)
                setTitle(title)
                if (!subtitle.isNullOrBlank()) setSubtitle(subtitle)
                if (iconDrawable != null) setIconDrawable(iconDrawable)
                setShowDivider(showDivider)
                setCheckedSilently(checked)
                setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
            }
            box.addView(row)
            return row
        }

        fun segmentRow(
            title: String,
            labels: List<String>,
            selectedIndex: Int,
            showDivider: Boolean = flat,
            onPick: (Int) -> Unit,
        ): View {
            val col = LinearLayout(box.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ui.dp(24), ui.dp(16), ui.dp(24), ui.dp(18))
            }
            col.addView(TextView(box.context).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                typeface = VoyahOemTokens.regularTypeface()
                setTextColor(ui.text)
                setPadding(0, 0, 0, ui.dp(12))
            })
            val bar = VoyahOemSegmentBar(box.context).apply {
                setStyle(VoyahOemSegmentBar.STYLE_PILL)
                setOptions(labels.map { VoyahOemSegmentBar.Option(it) })
                if (selectedIndex in labels.indices) setSelectedIndex(selectedIndex)
                setOnOptionSelectedListener { idx, _ -> onPick(idx) }
            }
            col.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (showDivider) {
                col.addView(View(box.context).apply {
                    setBackgroundColor(0x1FFFFFFF)
                }, LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(1)).apply {
                    topMargin = ui.dp(18)
                })
            }
            box.addView(col)
            return col
        }

        fun content(v: View) {
            box.addView(v)
        }
    }

    fun pill(label: String, primary: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        typeface = VoyahOemTokens.regularTypeface()
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setBackgroundResource(
            if (primary) LibR.drawable.voyah_oem_pill_btn_primary
            else LibR.drawable.voyah_oem_pill_btn_secondary
        )
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(64)).apply { topMargin = dp(12) }
    }

    fun dot(color: Int) = View(ctx).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
    }

    fun choose(
        titleRes: Int,
        labels: List<String>,
        current: Int,
        cancelRes: Int,
        onPick: (Int) -> Unit
    ) {
        val options = labels.mapIndexed { idx, label ->
            VoyahOemPickerDialog.Option(label, idx == current)
        }
        val dlg = VoyahOemPickerDialog(ctx)
            .setTitle(ctx.getString(titleRes))
            .setCardWidthDp(540)
            .setOptions(options) { idx, _ ->
                if (idx != current) onPick(idx)
            }
            .setLeftButton(ctx.getString(cancelRes)) { }
        dlg.show(rootHost)
    }
}
