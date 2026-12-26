package dev.anomalyy.voyahaudiocenter

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.anomalyy.voyahlibui.R as LibR
import dev.anomalyy.voyahlibui.oem.VoyahOemNavRail
import dev.anomalyy.voyahlibui.oem.VoyahOemTokens
import dev.anomalyy.voyahaudiocenter.ui.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings screen powered by `voyah-ui-lib` (`v0.2.1`) with native left `VoyahOemNavRail`:
 *  - General (`Доступы` + `Общие настройки`)
 *  - Styles (`Свои стили` + `Предпросмотр размеров`)
 *  - Sources (`Источники` app whitelist/blacklist)
 *  - Widgets (`Размещённые виджеты`)
 */
class SettingsActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var ui: Ui
    private lateinit var navRail: VoyahOemNavRail
    private lateinit var contentList: LinearLayout
    private lateinit var repo: SettingsRepo

    private var selectedTabId = TAB_GENERAL
    private var cachedData: RenderData? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        @Suppress("DEPRECATION")
        window.statusBarColor = VoyahOemTokens.COLOR_SCREEN_BG
        @Suppress("DEPRECATION")
        window.navigationBarColor = VoyahOemTokens.COLOR_SCREEN_BG
        window.decorView.setBackgroundColor(VoyahOemTokens.COLOR_SCREEN_BG)

        repo = SettingsRepo(this)
        ui = Ui(this)

        val rootFrame = FrameLayout(this)
        // Expose rootFrame as ui.rootHost for VoyahOemPickerDialog
        try {
            val field = Ui::class.java.getDeclaredField("rootHost")
            field.isAccessible = true
            field.set(ui, rootFrame)
        } catch (_: Exception) {}

        val pageCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }
        pageCol.addView(ui.title(getString(R.string.app_name)) { finish() })

        val split = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }

        navRail = VoyahOemNavRail(this).apply {
            setStyle(VoyahOemNavRail.STYLE_SIDEBAR)
            setShowRightDivider(true)
            setItems(
                listOf(
                    VoyahOemNavRail.NavItem(TAB_GENERAL, LibR.drawable.voyah_ic_settings_gear, getString(R.string.tab_general)),
                    VoyahOemNavRail.NavItem(TAB_STYLES, R.drawable.ic_music, getString(R.string.tab_styles)),
                    VoyahOemNavRail.NavItem(TAB_SOURCES, R.drawable.ic_swap_horiz, getString(R.string.tab_sources)),
                    VoyahOemNavRail.NavItem(TAB_WIDGETS, R.drawable.ic_queue, getString(R.string.tab_widgets)),
                )
            )
            setSelectedId(selectedTabId)
            setOnItemSelectedListener { _, item ->
                selectedTabId = item.id
                renderActiveTab()
            }
            layoutParams = LinearLayout.LayoutParams(ui.dp(240), MATCH_PARENT).apply {
                leftMargin = ui.dp(16)
            }
        }
        split.addView(navRail)

        contentList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, ui.dp(24))
        }
        val scroll = ScrollView(this).apply {
            addView(contentList)
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
        }
        split.addView(scroll)
        pageCol.addView(split)
        rootFrame.addView(pageCol)
        setContentView(rootFrame)
    }

    override fun onResume() {
        super.onResume()
        loadAndRender()
        MediaWidgetProvider.requestUpdate(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun saveInPlace(write: suspend () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { write() }
            MediaWidgetProvider.requestUpdate(this@SettingsActivity)
        }
    }

    private fun loadAndRender() {
        scope.launch {
            cachedData = withContext(Dispatchers.IO) {
                val cfg = repo.readGlobalConfig()
                val ov = WidgetIds.all(this@SettingsActivity).associateWith { repo.readWidgetOverrides(it) != WidgetOverrides() }
                val cust = repo.readCustomThemes()
                val appRows = loadApps(cfg)
                RenderData(cfg, ov, cust, appRows)
            }
            renderActiveTab()
        }
    }

    private fun renderActiveTab() {
        val data = cachedData ?: return
        contentList.removeAllViews()
        when (selectedTabId) {
            TAB_GENERAL -> {
                addAccess()
                addDefaults(data.config, Themes.builtIn + data.custom)
            }
            TAB_STYLES -> {
                addCustomStyles(data.custom)
                addSizeGalleryCard()
            }
            TAB_SOURCES -> addApps(data.config, data.apps)
            TAB_WIDGETS -> addWidgets(data.overridden)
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
        contentList.addView(ui.section(getString(R.string.access_title)))
        contentList.addView(ui.card {
            statusRow(
                title = getString(R.string.access_row),
                subtitle = getString(if (on) R.string.access_granted else R.string.access_missing),
                dotColor = if (on) Color.rgb(52, 199, 89) else Color.rgb(255, 69, 58),
                chevron = true
            ) { startActivity(MediaState.listenerSettingsIntent(this@SettingsActivity)) }
        })
        if (!on) contentList.addView(ui.footnote(getString(R.string.permission_explain)))
    }

    private fun addDefaults(config: WidgetConfig, themes: List<Theme>) {
        contentList.addView(ui.section(getString(R.string.global_defaults)))
        contentList.addView(ui.card {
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
                        loadAndRender()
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
                        loadAndRender()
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
        })
        contentList.addView(ui.footnote(getString(R.string.global_defaults_subtitle)))
    }

    private fun toggle(card: Ui.CardBuilder, title: Int, help: Int, current: Boolean, write: suspend (Boolean) -> Unit) {
        card.toggleRow(getString(title), getString(help), checked = current) { newVal ->
            saveInPlace { write(newVal) }
        }
    }

    private fun addCustomStyles(custom: List<Theme>) {
        contentList.addView(ui.section(getString(R.string.custom_styles)))
        contentList.addView(ui.card {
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

    private fun addSizeGalleryCard() {
        contentList.addView(ui.section(getString(R.string.size_gallery)))
        contentList.addView(ui.card {
            row(getString(R.string.size_gallery), getString(R.string.size_gallery_help), chevron = true) {
                startActivity(Intent(this@SettingsActivity, SizeGalleryActivity::class.java))
            }
        })
    }

    private fun addApps(config: WidgetConfig, apps: List<AppRow>) {
        contentList.addView(ui.section(getString(R.string.apps_title)))
        contentList.addView(ui.card {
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
        contentList.addView(ui.footnote(getString(R.string.apps_subtitle)))
    }

    private fun addWidgets(overridden: Map<Int, Boolean>) {
        contentList.addView(ui.section(getString(R.string.placed_widgets)))
        if (overridden.isEmpty()) {
            contentList.addView(ui.card { row(getString(R.string.no_widgets_placed)) })
            return
        }
        contentList.addView(ui.card {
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

    companion object {
        private const val TAB_GENERAL = 0
        private const val TAB_STYLES = 1
        private const val TAB_SOURCES = 2
        private const val TAB_WIDGETS = 3
    }
}
