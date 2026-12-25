package dev.anomalyy.voyahaudiocenter

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.LinearLayout
import dev.anomalyy.voyahaudiocenter.ui.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Hauptseite im Stil der Systemeinstellungen: Zugriff, Standardwerte, Apps,
 * platzierte Widgets. Jede Änderung wirkt sofort, einen Speichern-Knopf gibt es nicht.
 */
class SettingsActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var ui: Ui
    private lateinit var list: LinearLayout
    private lateinit var repo: SettingsRepo

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = SettingsRepo(this)
        ui = Ui(this)
        list = ui.page(this)
    }

    override fun onResume() {
        super.onResume()
        render()
        MediaWidgetProvider.requestUpdate(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    /** Schreibt eine Einstellung, zeichnet die Widgets neu und baut die Seite frisch auf. */
    private fun save(write: suspend () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { write() }
            MediaWidgetProvider.requestUpdate(this@SettingsActivity)
            render()
        }
    }

    private fun render() {
        scope.launch {
            val (config, overridden, custom, apps) = withContext(Dispatchers.IO) {
                val cfg = repo.readGlobalConfig()
                val ov = WidgetIds.all(this@SettingsActivity).associateWith { repo.readWidgetOverrides(it) != WidgetOverrides() }
                val cust = repo.readCustomThemes()
                val appRows = loadApps(cfg)
                RenderData(cfg, ov, cust, appRows)
            }
            list.removeAllViews()
            list.addView(ui.title(getString(R.string.app_name)) { finish() })
            addAccess()
            addDefaults(config, Themes.builtIn + custom)
            addCustomStyles(custom)
            addApps(config, apps)
            addWidgets(overridden)
        }
    }

    private data class RenderData(
        val config: WidgetConfig,
        val overridden: Map<Int, Boolean>,
        val custom: List<Theme>,
        val apps: List<AppRow>
    )

    private data class AppRow(
        val pkg: String,
        val label: String,
        val lastTitle: String?,
        val icon: android.graphics.drawable.Drawable
    )

    private fun loadApps(config: WidgetConfig): List<AppRow> {
        val memory = MediaMemory.all(this).associateBy { it.pkg }
        val pm = packageManager
        return (MediaMemory.seenPackages(this) + memory.keys + config.appVisibility.keys)
            .filter { it != packageName }
            .mapNotNull { pkg -> try { pkg to pm.getApplicationInfo(pkg, 0) } catch (_: Exception) { null } }
            .map { (pkg, info) ->
                AppRow(
                    pkg = pkg,
                    label = pm.getApplicationLabel(info).toString(),
                    lastTitle = memory[pkg]?.title?.takeIf { it.isNotBlank() },
                    icon = pm.getApplicationIcon(info)
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun addAccess() {
        val on = MediaState.listenerEnabled(this)
        list.addView(ui.section(getString(R.string.access_title)))
        list.addView(ui.card {
            row(
                title = getString(R.string.access_row),
                subtitle = getString(if (on) R.string.access_granted else R.string.access_missing),
                end = ui.dot(if (on) Color.rgb(52, 199, 89) else Color.rgb(255, 69, 58)),
                chevron = true
            ) { startActivity(MediaState.listenerSettingsIntent(this@SettingsActivity)) }
        })
        if (!on) list.addView(ui.footnote(getString(R.string.permission_explain)))
    }

    /** Fragt das System nach der Ausnahme; geht das nicht, die Liste der Akku-Einstellungen. */
    private fun requestBatteryExemption() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        try {
            startActivity(direct)
        } catch (_: ActivityNotFoundException) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: ActivityNotFoundException) {}
        }
    }

    private fun addDefaults(config: WidgetConfig, themes: List<Theme>) {
        list.addView(ui.section(getString(R.string.global_defaults)))
        list.addView(ui.card {
            row(getString(R.string.setting_style), end = ui.value(config.theme.name), chevron = true) {
                choose(R.string.setting_style, themes.map { it.name }, themes.indexOfFirst { it.id == config.theme.id }) {
                    save { repo.writeGlobalStyle(themes[it].id) }
                }
            }
            row(
                getString(R.string.setting_actions_mode),
                end = ui.value(getString(config.appActionsMode.labelRes)), chevron = true
            ) {
                choose(
                    R.string.setting_actions_mode, AppActionsMode.entries.map { getString(it.labelRes) },
                    config.appActionsMode.ordinal
                ) { save { repo.writeGlobalActionsMode(AppActionsMode.entries[it]) } }
            }
            toggle(this, R.string.setting_allow_raw, R.string.setting_allow_raw_help, config.appActionsAllowRaw) {
                repo.writeGlobalActionsRaw(it)
            }
            toggle(this, R.string.setting_progress, R.string.setting_progress_help, config.showProgressBar) {
                repo.writeGlobalProgress(it)
            }
            toggle(this, R.string.setting_cover_tap, R.string.setting_cover_tap_help, config.openAppOnCoverTap) {
                repo.writeGlobalCoverTap(it)
            }
            toggle(this, R.string.setting_remember, R.string.setting_remember_help, config.rememberLast) {
                repo.writeGlobalRemember(it)
            }
        })
        list.addView(ui.footnote(getString(R.string.global_defaults_subtitle)))
    }

    /** Eigene Stile des Users und der Einstieg in den Editor. */
    private fun addCustomStyles(custom: List<Theme>) {
        list.addView(ui.section(getString(R.string.custom_styles)))
        list.addView(ui.card {
            for (theme in custom) {
                row(theme.name, chevron = true) { openEditor(theme.id) }
            }
            row(getString(R.string.new_style), getString(R.string.new_style_help), chevron = true) { openEditor(null) }
        })
        list.addView(ui.footnote(""))
        list.addView(ui.card {
            row(getString(R.string.size_gallery), getString(R.string.size_gallery_help), chevron = true) {
                startActivity(Intent(this@SettingsActivity, SizeGalleryActivity::class.java))
            }
        })
    }

    private fun openEditor(themeId: String?) {
        startActivity(
            Intent(this, ThemeEditorActivity::class.java).putExtra(ThemeEditorActivity.EXTRA_THEME_ID, themeId)
        )
    }

    /** Zeile mit Schalter; ein Tipp auf die ganze Zeile schaltet um. */
    private fun toggle(
        card: Ui.CardBuilder, title: Int, help: Int, on: Boolean, write: suspend (Boolean) -> Unit
    ) {
        card.row(getString(title), getString(help), end = ui.switch(on)) { save { write(!on) } }
    }

    /** Alle Apps, die je eine Media-Session hatten, mit Schalter "im Widget zeigen". */
    private fun addApps(config: WidgetConfig, apps: List<AppRow>) {
        list.addView(ui.section(getString(R.string.apps_title)))
        if (apps.isEmpty()) {
            list.addView(ui.footnote(getString(R.string.apps_empty)))
            return
        }
        list.addView(ui.card {
            for (app in apps) {
                val visible = SessionFilter.isVisible(app.pkg, config.appVisibility)
                row(
                    title = app.label,
                    subtitle = app.lastTitle,
                    iconDrawable = app.icon,
                    end = ui.switch(visible)
                ) { save { repo.writeAppVisible(app.pkg, !visible) } }
            }
        })
        list.addView(ui.footnote(getString(R.string.apps_subtitle)))
    }

    private fun addWidgets(overridden: Map<Int, Boolean>) {
        list.addView(ui.section(getString(R.string.placed_widgets)))
        if (overridden.isEmpty()) {
            list.addView(ui.footnote(getString(R.string.no_widgets_placed)))
            return
        }
        list.addView(ui.card {
            for ((id, custom) in overridden) {
                row(
                    title = getString(R.string.widget_label_fmt, id),
                    subtitle = getString(
                        if (custom) R.string.widget_customised else R.string.widget_follows_defaults
                    ),
                    icon = R.drawable.ic_music, chevron = true
                ) {
                    startActivity(
                        Intent(this@SettingsActivity, ConfigureActivity::class.java)
                            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    )
                }
            }
        })
    }

    /** Fehler melden: öffnet das vorausgefüllte GitHub-Formular im Browser. */
    private fun addHelp() {
        list.addView(ui.section(getString(R.string.help_title)))
        list.addView(ui.card {
            row(getString(R.string.report_problem), getString(R.string.report_problem_help), chevron = true) {
                scope.launch {
                    val url = withContext(Dispatchers.IO) { IssueReport.url(IssueReport.collect(this@SettingsActivity)) }
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: ActivityNotFoundException) {}
                }
            }
        })
        list.addView(ui.footnote(getString(R.string.report_problem_privacy)))
        list.addView(ui.section(getString(R.string.donate)))
        list.addView(ui.card {
            row(getString(R.string.donate_once), getString(R.string.donate_once_help), chevron = true) {
                openUrl(IssueReport.DONATE_ONCE_URL)
            }
            row(getString(R.string.donate_monthly), getString(R.string.donate_monthly_help), chevron = true) {
                openUrl(IssueReport.DONATE_URL)
            }
        })
        list.addView(ui.footnote(getString(R.string.donate_help)))
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {}
    }

    /** Native VOYAH zero-stroke modal picker dialog (#23272A, 26dp corners, #D9090B0E scrim, vector checkmark). */
    private fun choose(title: Int, labels: List<String>, current: Int, onPick: (Int) -> Unit) {
        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(ui.dialogBg, 26)
            setPadding(ui.dp(24), ui.dp(28), ui.dp(24), ui.dp(24))
        }
        container.addView(android.widget.TextView(this).apply {
            text = getString(title)
            textSize = 28f
            typeface = android.graphics.Typeface.DEFAULT
            setTextColor(ui.text)
            gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, ui.dp(16))
        })
        labels.forEachIndexed { index, label ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = ui.dp(72)
                setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12))
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(ui.ripple),
                    if (index == current) ui.rounded(0x802C323E.toInt(), 20) else null,
                    ui.rounded(Color.WHITE, 20)
                )
                setOnClickListener {
                    dialog.dismiss()
                    if (index != current) onPick(index)
                }
            }
            row.addView(android.widget.TextView(this).apply {
                text = label
                textSize = 22f
                typeface = android.graphics.Typeface.DEFAULT
                setTextColor(if (index == current) ui.accent else ui.text)
            }, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (index == current) {
                row.addView(android.widget.ImageView(this).apply {
                    setImageResource(R.drawable.ic_check)
                    setColorFilter(ui.accent)
                }, LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)))
            }
            container.addView(row, LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ui.dp(6) })
        }
        container.addView(ui.pill(getString(R.string.cancel), primary = false) { dialog.dismiss() })
        dialog.setContentView(container)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.85f)
            setLayout(ui.dp(540), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }
}
