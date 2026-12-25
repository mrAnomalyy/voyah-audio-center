package dev.anomalyy.voyahaudiocenter.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.anomalyy.voyahaudiocenter.R

/**
 * VOYAH H53 OLED & OEM UI building blocks aligned with `voyah-ui-lib/DESIGN_GUIDELINES.md`:
 *  - True black OLED canvas (#FF000000), card surface (#FF14171D), dialog surface (#FF23272A)
 *  - VOYAH Electric Blue accent (#FF0088FF)
 *  - Zero-Stroke Rule (no `<stroke>` borders anywhere)
 *  - Zero-Checkbox Rule (`Switch` only, 56x32dp)
 *  - System `sans-serif` Regular typography (no bold / sans-serif-medium)
 *  - Vector icons only (no raw Unicode chevrons/checkmarks)
 */
class Ui(private val ctx: Context, forceDark: Boolean = true) {
    val dark = true

    val bg = 0xFF000000.toInt()
    val card = 0xFF14171D.toInt()
    val dialogBg = 0xFF23272A.toInt()
    val text = 0xFFFFFFFF.toInt()
    val subtle = 0xFF9AA3B2.toInt()
    val divider = 0x1FFFFFFF
    val ripple = 0x26FFFFFF

    val accent: Int = 0xFF0088FF.toInt()
    private val offTrack = 0xFF3A3F47.toInt()

    private val checkedStates = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())

    /** Zero-stroke VOYAH Switch (56×32dp track, 26×26dp white oval thumb via LayerDrawable inset). */
    fun switch(on: Boolean) = Switch(ctx).apply {
        isChecked = on
        isClickable = false
        isFocusable = false
        trackDrawable = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setSize(dp(56), dp(32))
            color = ColorStateList(checkedStates, intArrayOf(accent, offTrack))
        }
        val oval = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(dp(26), dp(26))
            setColor(Color.WHITE)
        }
        thumbDrawable = LayerDrawable(arrayOf(oval)).apply {
            setLayerInset(0, dp(3), dp(3), dp(3), dp(3))
        }
        thumbTintList = null
        trackTintList = null
    }

    fun radio(on: Boolean) = RadioButton(ctx).apply {
        isChecked = on
        isClickable = false
        isFocusable = false
        buttonTintList = ColorStateList(checkedStates, intArrayOf(accent, subtle))
    }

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
        activity.setContentView(frame)
        return list
    }

    fun value(t: String) = TextView(ctx).apply {
        text = t
        textSize = 18f
        typeface = Typeface.DEFAULT
        setTextColor(subtle)
        maxLines = 1
    }

    fun buttons(vararg pills: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(32), dp(14), dp(32), 0)
        pills.forEach { addView(it) }
    }

    fun dp(v: Number) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics
    ).toInt()

    fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    /** Header bar with optional vector Back button and 30sp Regular title. */
    fun title(t: String, onBack: (() -> Unit)? = null): View {
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(20), dp(32), dp(16))
        }
        if (onBack != null) {
            bar.addView(ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_arrow_back)
                setColorFilter(text)
                background = RippleDrawable(ColorStateList.valueOf(ripple), null, rounded(Color.WHITE, 24))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(11), dp(11), dp(11), dp(11))
                setOnClickListener { onBack() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(12) })
        }
        bar.addView(TextView(ctx).apply {
            text = t
            textSize = 30f
            typeface = Typeface.DEFAULT
            setTextColor(this@Ui.text)
        })
        return bar
    }

    fun section(t: String) = TextView(ctx).apply {
        text = t
        textSize = 16f
        typeface = Typeface.DEFAULT
        setTextColor(subtle)
        setPadding(dp(40), dp(24), dp(40), dp(10))
    }

    fun footnote(t: String) = TextView(ctx).apply {
        text = t
        textSize = 15f
        typeface = Typeface.DEFAULT
        setTextColor(0xFF808A99.toInt())
        setPadding(dp(40), dp(10), dp(40), dp(4))
    }

    fun card(build: CardBuilder.() -> Unit): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 20)
            clipToOutline = true
        }
        CardBuilder(this, box).build()
        return box.also {
            it.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                leftMargin = dp(32)
                rightMargin = dp(32)
            }
        }
    }

    class CardBuilder(private val ui: Ui, private val box: LinearLayout) {
        private var count = 0

        fun row(
            title: String,
            subtitle: String? = null,
            icon: Int? = null,
            iconDrawable: Drawable? = null,
            end: View? = null,
            chevron: Boolean = false,
            titleColor: Int? = null,
            onClick: (() -> Unit)? = null,
        ): LinearLayout {
            if (count++ > 0) box.addView(
                View(box.context).apply { setBackgroundColor(ui.divider) },
                LinearLayout.LayoutParams(MATCH_PARENT, 1).apply {
                    leftMargin = ui.dp(if (icon != null) 72 else if (iconDrawable != null) 80 else 24)
                    rightMargin = ui.dp(24)
                }
            )
            val line = LinearLayout(box.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ui.dp(72)
                setPadding(ui.dp(24), ui.dp(14), ui.dp(24), ui.dp(14))
                if (onClick != null) {
                    background = RippleDrawable(ColorStateList.valueOf(ui.ripple), null, null)
                    setOnClickListener { onClick() }
                }
            }
            if (icon != null) line.addView(
                ImageView(box.context).apply {
                    setImageResource(icon)
                    setColorFilter(ui.text)
                },
                LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)).apply { rightMargin = ui.dp(20) }
            )

            if (iconDrawable != null) line.addView(
                ImageView(box.context).apply { setImageDrawable(iconDrawable) },
                LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)).apply { rightMargin = ui.dp(16) }
            )

            val texts = LinearLayout(box.context).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(box.context).apply {
                text = title
                textSize = 22f
                typeface = Typeface.DEFAULT
                setTextColor(titleColor ?: ui.text)
            })
            if (subtitle != null) texts.addView(TextView(box.context).apply {
                text = subtitle
                textSize = 16f
                typeface = Typeface.DEFAULT
                setTextColor(ui.subtle)
                setPadding(0, ui.dp(3), 0, 0)
            })
            line.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

            if (end != null) line.addView(
                end,
                LinearLayout.LayoutParams(
                    end.layoutParams?.width ?: WRAP_CONTENT,
                    end.layoutParams?.height ?: WRAP_CONTENT,
                ).apply { leftMargin = ui.dp(16) }
            )
            if (chevron) line.addView(
                ImageView(box.context).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    setColorFilter(ui.subtle)
                },
                LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)).apply { leftMargin = ui.dp(12) }
            )
            box.addView(line)
            return line
        }

        fun content(v: View) {
            if (count++ > 0) box.addView(
                View(box.context).apply { setBackgroundColor(ui.divider) },
                LinearLayout.LayoutParams(MATCH_PARENT, 1).apply {
                    leftMargin = ui.dp(24)
                    rightMargin = ui.dp(24)
                }
            )
            box.addView(v)
        }
    }

    /** Zero-stroke VOYAH pill button. */
    fun pill(label: String, primary: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 20f
        typeface = Typeface.DEFAULT
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        val fill = if (primary) accent else 0xFF23272A.toInt()
        background = RippleDrawable(ColorStateList.valueOf(ripple), rounded(fill, 45), rounded(Color.WHITE, 45))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(64)).apply { topMargin = dp(12) }
    }

    fun dot(color: Int) = View(ctx).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
    }
}
