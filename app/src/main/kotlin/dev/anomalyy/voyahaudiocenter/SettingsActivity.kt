package dev.anomalyy.voyahaudiocenter

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import dev.anomalyy.voyahaudiocenter.ui.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings screen powered by `voyah-ui-lib` (`v0.2.1`) components:
 * `VoyahOemHeader`, `VoyahOemCard`, `VoyahOemSettingsRow`, `VoyahOledToggleRow`, `VoyahOemPickerDialog`.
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

    /** Saves a setting silently without tearing down scroll position or Switch animations. */
    private fun saveInPlace(write: suspend () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { write() }
            MediaWidgetProvider.requestUpdate(this@SettingsActivity)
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
            statusRow(
                title = getString(R.string.access_row),
                subtitle = getString(if (on) R.string.access_granted else R.string.access_missing),
                dotColor = if (on) Color.rgb(52, 199, 89) else Color.rgb(255, 69, 58),
                chevron = true
            ) { startActivity(MediaState.listenerSettingsIntent(this@SettingsActivity)) }
        })
        if (!on) list.addView(ui.footnote(getString(R.string.permission_explain)))
    }

    private fun addDefaults(config: WidgetConfig, themes: List<Theme>) {
        list.addView(ui.section(getString(R.string.global_defaults)))
        list.addView(ui.card {
            row(getString(R.string.setting_style), endText = config.theme.name, chevron = true) {
                ui.choose(
                    R.string.setting_style,
                    themes.map { it.name },
                    themes.indexOfFirst { it.id == config.theme.id },
                    R.string.cancel
                ) {
                    scope.launch {
                        withContext(Dispatchers.IO) { repo.writeGlobalStyle(themes[it].id) }
                        MediaWidgetProvider.requestUpdate(this@SettingsActivity)
                        render()
                    }
                }
            }
            row(
                getString(R.string.setting_actions_mode),
                endText = getString(config.appActionsMode.labelRes),
                chevron = true
            ) {
                ui.choose(
                    R.string.setting_actions_mode,
                    AppActionsMode.entries.map { getString(it.labelRes) },
                    config.appActionsMode.ordinal,
                    R.string.cancel
                ) {
                    scope.launch {
                        withContext(Dispatchers.IO) { repo.writeGlobalActionsMode(AppActionsMode.entries[it]) }
                        MediaWidgetProvider.requestUpdate(this@SettingsActivity)
                        render()
                    }
                }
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
            row(getString(R.string.size_gallery), getString(R.string.size_gallery_help), chevron = true) {
                startActivity(Intent(this@SettingsActivity, SizeGalleryActivity::class.java))
            }
        })
        list.addView(ui.footnote(getString(R.string.global_defaults_subtitle)))
    }

    private fun toggle(card: Ui.CardBuilder, title: Int, help: Int, current: Boolean, write: suspend (Boolean) -> Unit) {
        card.toggleRow(getString(title), getString(help), checked = current) { newVal ->
            saveInPlace { write(newVal) }
        }
    }

    private fun addCustomStyles(custom: List<Theme>) {
        list.addView(ui.section(getString(R.string.custom_styles)))
        list.addView(ui.card {
            for (t in custom) {
                row(t.name, chevron = true) {
                    startActivity(
                        Intent(this@SettingsActivity, ThemeEditorActivity::class.java)
                            .putExtra(ThemeEditorActivity.EXTRA_THEME_ID, t.id)
                    )
                }
            }
            row(getString(R.string.new_style), getString(R.string.new_style_help), chevron = true) {
                startActivity(Intent(this@SettingsActivity, ThemeEditorActivity::class.java))
            }
        })
    }

    private fun addApps(config: WidgetConfig, apps: List<AppRow>) {
        list.addView(ui.section(getString(R.string.apps_title)))
        list.addView(ui.card {
            if (apps.isEmpty()) {
                row(getString(R.string.apps_empty))
            } else {
                for (app in apps) {
                    val visible = SessionFilter.isVisible(app.pkg, config.appVisibility)
                    toggleRow(
                        title = app.label,
                        subtitle = app.lastTitle ?: getString(R.string.app_nothing_remembered),
                        iconDrawable = app.icon,
                        checked = visible
                    ) { newVal -> saveInPlace { repo.writeAppVisible(app.pkg, newVal) } }
                }
            }
        })
        list.addView(ui.footnote(getString(R.string.apps_subtitle)))
    }

    private fun addWidgets(overridden: Map<Int, Boolean>) {
        list.addView(ui.section(getString(R.string.placed_widgets)))
        if (overridden.isEmpty()) {
            list.addView(ui.card { row(getString(R.string.no_widgets_placed)) })
            return
        }
        list.addView(ui.card {
            for ((id, custom) in overridden) {
                row(
                    title = getString(R.string.widget_label_fmt, id),
                    subtitle = getString(if (custom) R.string.widget_customised else R.string.widget_follows_defaults),
                    chevron = true
                ) {
                    startActivity(
                        Intent(this@SettingsActivity, ConfigureActivity::class.java)
                            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    )
                }
            }
        })
    }
}
