package starguide.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch
import starguide.app.R
import starguide.app.settings.AboutScreen
import starguide.app.settings.LocationDialog
import starguide.app.settings.SettingsScreen
import starguide.app.ui.theme.LocalNightColors
import kotlin.reflect.KClass

private data class Tab(val route: Any, val cls: KClass<*>, val label: Int, val icon: ImageVector, val tag: String)

private val TABS = listOf(
    Tab(PlanRoute, PlanRoute::class, R.string.tab_plan, AppIcons.Plan, "tab_plan"),
    Tab(AtlasRoute, AtlasRoute::class, R.string.tab_atlas, AppIcons.Atlas, "tab_atlas"),
    Tab(SkyRoute(), SkyRoute::class, R.string.tab_sky, AppIcons.Sky, "tab_sky"),
    Tab(CaptureRoute(), CaptureRoute::class, R.string.tab_capture, AppIcons.Capture, "tab_capture"),
    Tab(JournalRoute, JournalRoute::class, R.string.tab_journal, AppIcons.Journal, "tab_journal"),
)

private fun NavDestination?.isTab(cls: KClass<*>) = this?.hierarchy?.any { it.hasRoute(cls) } == true

/** Индекс вкладки, корнем которой является [d]; null — вложенный экран (карточка ночи, объекта, записи). */
internal fun tabIndexOf(d: NavDestination): Int? = TABS.indexOfFirst { d.hasRoute(it.cls) }.takeIf { it >= 0 }

/** Действия навигации, доступные экранам. */
class Nav(private val controller: NavHostController) {
    /** Вложенный экран поверх текущей вкладки. Для перехода на другую вкладку — [tab]. */
    fun to(route: Any) = controller.navigate(route) { launchSingleTop = true }

    /**
     * Переход на вкладку [route] с сохранением состояния вкладок. Переходы между вкладками («Навести», «Снять»,
     * «Журнал») — только так: экран чужой вкладки, положенный поверх текущей, оставался бы в её стеке, и вкладка
     * «План» потом показывала бы «Небо». Маршрут с аргументом (цель «Неба» или «Съёмки») открывает вкладку заново
     * с этим аргументом — восстановленное состояние вкладки его бы потеряло.
     */
    fun tab(route: Any) {
        val fresh = hasArgument(route)
        if (fresh) runCatching { controller.clearBackStack(route::class) }
        controller.navigate(route) {
            popUpTo(controller.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = !fresh
        }
    }

    /** Повторное нажатие на текущую вкладку: к её корню. */
    fun tabRoot(route: Any) {
        val cls = route::class
        if (controller.currentDestination?.hasRoute(cls) == true) return
        if (!controller.popBackStack(cls, inclusive = false)) tab(route)
    }

    fun back() {
        if (!controller.popBackStack()) tab(PlanRoute)
    }

    private fun hasArgument(route: Any): Boolean = when (route) {
        is SkyRoute -> route.targetId != null
        is CaptureRoute -> route.targetId != null
        else -> false
    }
}

/** Корень интерфейса: верхняя панель (на вкладках), нижняя панель, граф навигации. */
@Composable
fun AppRoot() {
    val container = LocalAppContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    // идёт съёмка: нижней панели нет, уйти с экрана можно только через подтверждение «Назад»
    val busy by container.uiBusy.collectAsStateWithLifecycle()
    val controller = rememberNavController()
    val nav = remember(controller) { Nav(controller) }
    val entry by controller.currentBackStackEntryAsState()
    val dest = entry?.destination
    // текущая вкладка — последний открытый корень вкладки: вложенные экраны принадлежат вкладке, поверх которой открыты
    var currentTab by rememberSaveable { mutableStateOf<Int?>(null) }
    DisposableEffect(controller) {
        val listener = NavController.OnDestinationChangedListener { _, d, _ -> tabIndexOf(d)?.let { currentTab = it } }
        controller.addOnDestinationChangedListener(listener)
        onDispose { controller.removeOnDestinationChangedListener(listener) }
    }
    val scope = rememberCoroutineScope()
    var placeDialog by rememberSaveable { mutableStateOf(false) }
    val c = LocalNightColors.current

    val onTab = TABS.any { dest.isTab(it.cls) }
    val fullScreen = dest.isTab(SkyRoute::class) || dest.isTab(CaptureRoute::class)

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = c.bg,
        contentColor = c.ink,
        topBar = {
            if (onTab && !fullScreen) {
                MainTopBar(
                    place = settings.place,
                    red = settings.redMode,
                    onPlace = { placeDialog = true },
                    onRed = { scope.launch { container.settings.update { it.copy(redMode = !it.redMode) } } },
                    onSettings = { nav.to(SettingsRoute) },
                )
            }
        },
        bottomBar = {
            if (onTab && !busy) {
                Column {
                    HorizontalDivider(color = c.line)
                    NavigationBar(containerColor = c.bg, contentColor = c.dim, tonalElevation = androidx.compose.ui.unit.Dp(0f)) {
                        TABS.forEachIndexed { i, t ->
                            val selected = i == currentTab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { if (selected) nav.tabRoot(t.route) else nav.tab(t.route) },
                                icon = { Icon(t.icon, null) },
                                label = { Text(stringResource(t.label)) },
                                modifier = Modifier.testTag(t.tag),
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = c.accent, selectedTextColor = c.accent, indicatorColor = c.panel,
                                    unselectedIconColor = c.dim, unselectedTextColor = c.dim,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).then(if (onTab) Modifier else Modifier.navigationBarsPadding())) {
            NavHost(controller, startDestination = PlanRoute) {
                appGraph(nav, onPlace = { placeDialog = true })
            }
        }
    }
    if (placeDialog) LocationDialog(onDismiss = { placeDialog = false })
}

/** Граф экранов. Экраны вкладок регистрируются в своих пакетах через [ScreenRegistry]. */
private fun androidx.navigation.NavGraphBuilder.appGraph(nav: Nav, onPlace: () -> Unit) {
    ScreenRegistry.register(this, nav, onPlace)
    composable<SettingsRoute> { SettingsScreen(nav, onPlace) }
    composable<AboutRoute> { AboutScreen(nav) }
    composable<MyCameraRoute> { starguide.app.camera.MyCameraScreen(nav) }
}
