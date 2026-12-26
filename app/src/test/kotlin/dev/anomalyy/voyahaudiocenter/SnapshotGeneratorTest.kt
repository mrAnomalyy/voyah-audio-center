package dev.anomalyy.voyahaudiocenter

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.session.PlaybackState
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Renders offscreen Robolectric snapshots of `MainActivity` (all 4 responsive breakpoints),
 * `SettingsActivity`, and `MediaWidgetProvider` (all 5 buckets & VOYAH themes) at 160dpi
 * without requiring a connected car or Android emulator.
 *
 * Output directory: `app/build/snapshots/`
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w1920dp-h720dp-land-mdpi")
class SnapshotGeneratorTest {

    private fun outDir(): File {
        val dir = File("build/snapshots")
        dir.mkdirs()
        return dir
    }

    private fun sampleCover(): Bitmap {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 0f, 256f, 256f,
            intArrayOf(0xFF0055CC.toInt(), 0xFF0088FF.toInt(), 0xFF141E30.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, 256f, 256f, p)
        p.shader = null
        p.color = 0x44FFFFFF
        c.drawCircle(128f, 128f, 68f, p)
        return bmp
    }

    private fun sampleSnapshot(): ProxySnapshot {
        val cover = sampleCover()
        val now = SystemClock.elapsedRealtime()
        val bt = StreamSnapshot(
            pkg = "com.android.bluetooth",
            appName = "Bluetooth Audio",
            appIcon = null,
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up, We're Dreaming",
            cover = cover,
            playbackState = PlaybackState.STATE_PLAYING,
            positionMs = 102_000L,
            durationMs = 243_000L,
            playbackSpeed = 1.0f,
            lastUpdateTimeMs = now,
            actions = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO,
            customActions = listOf(
                CustomActionSnapshot("like", "Нравится", R.drawable.ic_heart, null, "ru.yandex.music"),
                CustomActionSnapshot("shuffle", "Перемешать", R.drawable.ic_shuffle, null, "ru.yandex.music"),
                CustomActionSnapshot("repeat", "Повтор", R.drawable.ic_repeat, null, "ru.yandex.music"),
            ),
            isLive = true,
            isPlaying = true,
        )
        val ym = bt.copy(
            pkg = "ru.yandex.music",
            appName = "Яндекс Музыка",
            title = "Группа крови",
            artist = "Кино",
            isPlaying = false,
        )
        val am = bt.copy(
            pkg = "com.apple.android.music",
            appName = "Apple Music",
            title = "Starboy",
            artist = "The Weeknd",
            isPlaying = false,
        )
        return ProxySnapshot(
            hasListenerAccess = true,
            streams = listOf(bt, ym, am),
            active = bt,
            selectedPkg = bt.pkg,
            updatedAtMs = now,
        )
    }

    private fun renderViewToPng(view: View, w: Int, h: Int, file: File) {
        val wSpec = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        view.measure(wSpec, hSpec)
        view.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        view.draw(canvas)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("Snapshot should be non-empty: ${file.absolutePath}", file.length() > 500)
    }

    private fun <T : Activity> renderActivity(
        clazz: Class<T>,
        w: Int,
        h: Int,
        file: File,
        afterSetup: ((T) -> Unit)? = null
    ) {
        val controller = Robolectric.buildActivity(clazz).setup()
        try {
            afterSetup?.invoke(controller.get())
            Thread.sleep(150)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val decor = controller.get().window.decorView
            val wSpec = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            repeat(3) {
                decor.measure(wSpec, hSpec)
                decor.layout(0, 0, w, h)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            decor.draw(canvas)
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue("Snapshot should be non-empty: ${file.absolutePath}", file.length() > 500)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun renderMainActivityBreakpoints() {
        val dir = outDir()
        val snap = sampleSnapshot()

        renderActivity(MainActivity::class.java, 1920, 720, File(dir, "main_wide_1920x720.png")) {
            MediaSessionTracker.setSnapshotForTesting(snap)
        }
        renderActivity(MainActivity::class.java, 760, 660, File(dir, "main_split_760x660.png")) {
            MediaSessionTracker.setSnapshotForTesting(snap)
        }
        renderActivity(MainActivity::class.java, 420, 340, File(dir, "main_card_420x340.png")) {
            MediaSessionTracker.setSnapshotForTesting(snap)
        }
        renderActivity(MainActivity::class.java, 420, 110, File(dir, "main_compact_420x110.png")) {
            MediaSessionTracker.setSnapshotForTesting(snap)
        }
    }

    @Test
    fun renderSettingsActivity() {
        val dir = outDir()
        renderActivity(SettingsActivity::class.java, 1920, 720, File(dir, "settings_1920x720.png"))
    }

    @Test
    fun renderAllWidgetBucketsAndThemes() {
        val dir = outDir()
        val ctx = RuntimeEnvironment.getApplication()
        val provider = MediaWidgetProvider()
        val oemTheme = Themes.find("VOYAH_OEM", emptyList())
        val glassTheme = Themes.find("VOYAH_GLASS", emptyList())
        val oledTheme = Themes.find("VOYAH_OLED", emptyList())

        val sizes = listOf(
            Triple("widget_microbar_172x76.png", 172, 76),
            Triple("widget_bar_380x88.png", 380, 88),
            Triple("widget_midcard_380x180.png", 380, 180),
            Triple("widget_wide_210x260.png", 210, 260),
            Triple("widget_mega_520x240.png", 520, 240),
        )
        for ((name, w, h) in sizes) {
            val host = FrameLayout(ctx)
            val cfg = WidgetConfig.DEFAULT.copy(theme = oemTheme)
            val rv = provider.render(ctx, cfg, w.toFloat(), h.toFloat(), AppWidgetManager.INVALID_APPWIDGET_ID, demo = true)
            val view = rv.apply(ctx, host)
            renderViewToPng(view, w, h, File(dir, name))
        }

        for ((name, theme) in listOf("widget_bar_glass.png" to glassTheme, "widget_bar_oled.png" to oledTheme)) {
            val host = FrameLayout(ctx)
            val cfg = WidgetConfig.DEFAULT.copy(theme = theme)
            val rv = provider.render(ctx, cfg, 380f, 88f, AppWidgetManager.INVALID_APPWIDGET_ID, demo = true)
            val view = rv.apply(ctx, host)
            renderViewToPng(view, 380, 88, File(dir, name))
        }
    }
}
