package dev.anomalyy.voyahaudiocenter

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.anomalyy.voyahlibui.R as LibR
import dev.anomalyy.voyahlibui.oem.VoyahOemNavRail
import dev.anomalyy.voyahlibui.oem.VoyahOemSwitchRow
import dev.anomalyy.voyahlibui.oem.VoyahOemTokens
import dev.anomalyy.voyahaudiocenter.ui.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native VOYAH `com.voyah.car` ("Машина") style settings screen using `voyah-ui-lib` (`v0.2.2`):
 *  - Full-height left `VoyahOemNavRail` (`STYLE_SIDEBAR`, no top header bar)
 *  - Flat true-black `#000000` right content pane with `1dp` hairline dividers
 *  - `VoyahOemSwitchRow` (`SWITCH_START` in General, `SWITCH_END` with app icon in Sources)
 *  - Inline `VoyahOemSegmentBar` (`STYLE_PILL`) for multi-choice options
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
        try {
            val field = Ui::class.java.getDeclaredField("rootHost")
            field.isAccessible = true
            field.set(ui, rootFrame)
        } catch (_: Exception) {}

        val split = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        navRail = VoyahOemNavRail(this).apply {
            setStyle(VoyahOemNavRail.STYLE_SIDEBAR)
            setShowRightDivider(true)
            setPadding(0, ui.dp(24), 0, ui.dp(24))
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
            layoutParams = LinearLayout.LayoutParams(ui.dp(264), MATCH_PARENT)
        }
        split.addView(navRail)

        contentList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(12), ui.dp(16), ui.dp(36), ui.dp(32))
        }
        val scroll = ScrollView(this).apply {
            addView(contentList)
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
        }
        split.addView(scroll)
        rootFrame.addView(split)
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
                addSizeGallerySection()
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
        contentList.addView(ui.flatGroup {
            row(
                title = getString(R.string.access_row),
                subtitle = getString(if (on) R.string.access_granted else R.string.access_missing),
                endText = getString(if (on) R.string.choice_on else R.string.choice_off),
                chevron = true
            ) { startActivity(MediaState.listenerSettingsIntent(this@SettingsActivity)) }
        })
        if (!on) contentList.addView(ui.footnote(getString(R.string.permission_explain)))
    }

    private fun addDefaults(config: WidgetConfig, themes: List<Theme>) {
        contentList.addView(ui.flatGroup {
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
            segmentRow(
                title = getString(R.string.setting_actions_mode),
                labels = AppActionsMode.entries.map { getString(it.labelRes) },
                selectedIndex = config.appActionsMode.ordinal
            ) { idx ->
                saveInPlace { repo.writeGlobalActionsMode(AppActionsMode.entries[idx]) }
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
            toggle(this, R.string.setting_open_on_fail, R.string.setting_open_on_fail_help, config.openAppOnResumeFail) {
                repo.writeGlobalOpenOnResumeFail(it)
            }
        })
        contentList.addView(ui.footnote(getString(R.string.global_defaults_subtitle)))
    }

    private fun toggle(card: Ui.CardBuilder, title: Int, help: Int, current: Boolean, write: suspend (Boolean) -> Unit) {
        card.toggleRow(
            title = getString(title),
            subtitle = getString(help),
            checked = current,
            switchGravity = VoyahOemSwitchRow.SWITCH_START
        ) { newVal ->
            saveInPlace { write(newVal) }
        }
    }

    private fun addCustomStyles(custom: List<Theme>) {
        contentList.addView(ui.section(getString(R.string.custom_styles)))
        contentList.addView(ui.flatGroup {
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

    private fun addSizeGallerySection() {
        contentList.addView(ui.flatGroup {
            row(getString(R.string.size_gallery), getString(R.string.size_gallery_help), chevron = true) {
                startActivity(Intent(this@SettingsActivity, SizeGalleryActivity::class.java))
            }
        })
    }

    private fun addApps(config: WidgetConfig, apps: List<AppRow>) {
        contentList.addView(ui.section(getString(R.string.apps_title)))
        contentList.addView(ui.flatGroup {
            if (apps.isEmpty()) {
                row(getString(R.string.apps_empty))
            } else {
                for (app in apps) {
                    val visible = SessionFilter.isVisible(app.pkg, config.appVisibility)
                    toggleRow(
                        title = app.label,
                        subtitle = app.lastTitle ?: getString(R.string.app_nothing_remembered),
                        iconDrawable = app.icon,
                        checked = visible,
                        switchGravity = VoyahOemSwitchRow.SWITCH_END
                    ) { newVal -> saveInPlace { repo.writeAppVisible(app.pkg, newVal) } }
                }
            }
        })
        contentList.addView(ui.footnote(getString(R.string.apps_subtitle)))
    }

    private fun addWidgets(overridden: Map<Int, Boolean>) {
        contentList.addView(ui.section(getString(R.string.placed_widgets)))
        contentList.addView(ui.flatGroup {
            if (overridden.isEmpty()) {
                row(getString(R.string.no_widgets_placed))
            } else {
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
