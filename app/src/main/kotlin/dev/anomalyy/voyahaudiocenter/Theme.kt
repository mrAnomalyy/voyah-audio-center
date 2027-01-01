package dev.anomalyy.voyahaudiocenter

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject

/** Die Farben eines Stils (ARGB). */
data class ThemeColors(
    val background: Int,
    /** Fläche hinter dem Cover, sichtbar solange kein Bild da ist. */
    val cover: Int,
    val text: Int,
    val subtext: Int,
    val buttons: Int,
    val play: Int
)

/**
 * Ein Widget-Stil als Datensatz. Die eingebauten Vorlagen ([Themes.builtIn])
 * und die vom User erstellten Stile haben dieselbe Form; nur die Kennung
 * unterscheidet sie.
 */
data class Theme(
    val id: String,
    val name: String,
    val light: ThemeColors,
    val dark: ThemeColors = light,
    /** Eckenradius in dp, oder [SYSTEM_RADIUS] für den Radius des Launchers. */
    val radiusDp: Int,
    val coverRadiusDp: Int,
    /** Unscharfes Cover hinter dem Inhalt, in allen Widget-Grössen. */
    val blurBackdrop: Boolean = false,
    /** Material You: Farben kommen aus dem Hintergrundbild, [light]/[dark] sind nur Rückfall. */
    val dynamic: Boolean = false
) {
    val isCustom: Boolean get() = id.startsWith(CUSTOM_PREFIX)

    fun colors(ctx: Context): ThemeColors {
        if (dynamic) return ThemeColors(
            background = ctx.getColor(R.color.material_surface),
            cover = ctx.getColor(R.color.material_cover_bg),
            text = ctx.getColor(R.color.material_text_primary),
            subtext = ctx.getColor(R.color.material_text_secondary),
            buttons = ctx.getColor(R.color.material_button_tint),
            play = ctx.getColor(R.color.material_button_tint)
        )
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) dark else light
    }

    /**
     * Applies theme colors and API-30-safe rounded corners to a RemoteViews widget.
     * Avoids `setBackgroundColor` on R.id.container / R.id.cover so rounded shapes stay intact on Android 11.
     */
    fun applyTo(ctx: Context, rv: RemoteViews, art: Bitmap?) {
        val c = colors(ctx)
        val density = ctx.resources.displayMetrics.density.coerceAtLeast(1f)
        val bgRadiusPx = (if (radiusDp == SYSTEM_RADIUS) 20 else radiusDp.coerceAtLeast(0)) * density

        // Use container_bg ImageView mask so rounded corners render cleanly on Android 11 (API 30).
        try {
            rv.setInt(R.id.container, "setBackgroundColor", Color.TRANSPARENT)
            rv.setImageViewResource(R.id.container_bg, R.drawable.widget_background_mask)
            rv.setInt(R.id.container_bg, "setColorFilter", c.background)
            rv.setInt(R.id.container_bg, "setImageAlpha", Color.alpha(c.background))
        } catch (_: Exception) {
            rv.setInt(R.id.container, "setBackgroundColor", c.background)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (id in intArrayOf(R.id.container, R.id.container_bg, R.id.backdrop)) {
                if (radiusDp == SYSTEM_RADIUS) {
                    rv.setViewOutlinePreferredRadiusDimen(id, android.R.dimen.system_app_widget_background_radius)
                } else {
                    rv.setViewOutlinePreferredRadius(id, radiusDp.coerceAtLeast(0).toFloat(), TypedValue.COMPLEX_UNIT_DIP)
                }
            }
            rv.setViewOutlinePreferredRadius(R.id.cover, coverRadiusDp.coerceAtLeast(0).toFloat(), TypedValue.COMPLEX_UNIT_DIP)
        }

        rv.setTextColor(R.id.title, c.text)
        rv.setTextColor(R.id.artist, c.subtext)
        rv.setInt(R.id.btn_play_pause, "setColorFilter", Color.WHITE)
        rv.setInt(R.id.btn_prev, "setColorFilter", c.buttons)
        rv.setInt(R.id.btn_next, "setColorFilter", c.buttons)
        rv.setInt(R.id.btn_seek_back, "setColorFilter", c.buttons)
        rv.setInt(R.id.btn_seek_forward, "setColorFilter", c.buttons)

        if (blurBackdrop && art != null) {
            val blurred = BlurHelper.blurForGlass(art)
            val rounded = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && bgRadiusPx > 0f) {
                roundBitmap(blurred, bgRadiusPx * 0.6f)
            } else blurred
            rv.setImageViewBitmap(R.id.backdrop, rounded)
            rv.setViewVisibility(R.id.backdrop, View.VISIBLE)
        } else {
            rv.setViewVisibility(R.id.backdrop, View.GONE)
        }
    }

    /** Nur für eigene Stile: sie haben einen einzigen Farbsatz für hell und dunkel. */
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name)
        .put("bg", light.background).put("cover", light.cover)
        .put("text", light.text).put("sub", light.subtext)
        .put("btn", light.buttons).put("play", light.play)
        .put("radius", radiusDp).put("coverRadius", coverRadiusDp).put("blur", blurBackdrop)

    companion object {
        const val SYSTEM_RADIUS = -1
        const val CUSTOM_PREFIX = "custom-"

        /** Pre-rounds a bitmap for crisp API-30 widget corners regardless of launcher clipToOutline support. */
        fun roundBitmap(src: Bitmap, radiusPx: Float): Bitmap {
            val w = src.width.coerceAtLeast(1)
            val h = src.height.coerceAtLeast(1)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            val r = radiusPx.coerceAtLeast(0f).coerceAtMost(minOf(w, h) / 2f)
            canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, paint)
            return out
        }

        fun fromJson(o: JSONObject): Theme? = try {
            Theme(
                id = o.getString("id"), name = o.getString("name"),
                light = ThemeColors(
                    background = o.getInt("bg"), cover = o.getInt("cover"),
                    text = o.getInt("text"), subtext = o.getInt("sub"),
                    buttons = o.getInt("btn"), play = o.getInt("play")
                ),
                radiusDp = o.optInt("radius", 24), coverRadiusDp = o.optInt("coverRadius", 14),
                blurBackdrop = o.optBoolean("blur", false)
            )
        } catch (_: Exception) { null }
    }
}

object Themes {

    const val DEFAULT_ID = "VOYAH_OEM"

    private fun rgb(hex: Long) = hex.toInt()

    /**
     * Native VOYAH H53 OEM widget presets aligned with voyah-ui-lib DESIGN_GUIDELINES.md.
     */
    val builtIn: List<Theme> = listOf(
        Theme(
            id = "VOYAH_OEM", name = "VOYAH OEM",
            light = ThemeColors(rgb(0xFF191D22), rgb(0xFF23272A), Color.WHITE, rgb(0xFFD6DCE8), Color.WHITE, rgb(0xFF0088FF)),
            dark = ThemeColors(rgb(0xFF191D22), rgb(0xFF23272A), Color.WHITE, rgb(0xFFD6DCE8), Color.WHITE, rgb(0xFF0088FF)),
            radiusDp = 20, coverRadiusDp = 14
        ),
        Theme(
            id = "VOYAH_GLASS", name = "VOYAH Glass",
            light = ThemeColors(rgb(0xB8090B0E), rgb(0x402C323E), Color.WHITE, rgb(0xFFD6DCE8), Color.WHITE, rgb(0xFF0088FF)),
            dark = ThemeColors(rgb(0xB8090B0E), rgb(0x402C323E), Color.WHITE, rgb(0xFFD6DCE8), Color.WHITE, rgb(0xFF0088FF)),
            radiusDp = 20, coverRadiusDp = 14, blurBackdrop = true
        ),
        Theme(
            id = "VOYAH_OLED", name = "VOYAH OLED",
            light = ThemeColors(Color.BLACK, rgb(0xFF14171D), Color.WHITE, rgb(0xFFA8B2C2), Color.WHITE, rgb(0xFF0088FF)),
            dark = ThemeColors(Color.BLACK, rgb(0xFF14171D), Color.WHITE, rgb(0xFFA8B2C2), Color.WHITE, rgb(0xFF0088FF)),
            radiusDp = 20, coverRadiusDp = 14
        ),
    )

    /**
     * Kennungen der Vorlagen vor der VOYAH-Umbenennung. Sie stecken noch in den
     * gespeicherten Einstellungen (global.style / w.<id>.style), damit ein
     * bestehender Stil nach dem Update nicht still auf den Standard zurückfällt.
     */
    val LEGACY_ALIASES: Map<String, String> = mapOf(
        "MATERIAL_YOU" to "VOYAH_OEM",
        "GLASS" to "VOYAH_GLASS",
        "AMOLED" to "VOYAH_OLED",
        "OXYGEN" to "VOYAH_OEM",
    )

    /** Unbekannte Kennung (z. B. gelöschter eigener Stil) fällt auf die Standardvorlage zurück. */
    fun find(id: String?, custom: List<Theme>): Theme {
        val resolved = id?.let { LEGACY_ALIASES[it] ?: it }
        return builtIn.firstOrNull { it.id == resolved }
            ?: custom.firstOrNull { it.id == resolved }
            ?: builtIn.first()
    }

    fun parseCustom(json: String?): List<Theme> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { Theme.fromJson(arr.getJSONObject(it)) }
                .filter { it.isCustom }
        } catch (_: Exception) { emptyList() }
    }

    fun encodeCustom(themes: List<Theme>): String =
        JSONArray().apply { themes.forEach { put(it.toJson()) } }.toString()

    /**
     * Neuer eigener Stil als Kopie einer Vorlage. Übernommen werden die Farben,
     * die [ctx] gerade zeigt (hell oder dunkel), als einziger Farbsatz.
     */
    fun newCustom(ctx: Context, base: Theme, name: String, id: String): Theme {
        val c = base.colors(ctx)
        return Theme(
            id = id, name = name, light = c,
            radiusDp = base.radiusDp, coverRadiusDp = base.coverRadiusDp,
            blurBackdrop = base.blurBackdrop
        )
    }
}
