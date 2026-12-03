package starguide.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import starguide.app.atlas.AtlasScreen
import starguide.app.atlas.ObjectScreen
import starguide.app.journal.EntryScreen
import starguide.app.journal.JournalScreen
import starguide.app.journal.NewEntryScreen

/**
 * Регистрация экранов вкладок и вложенных экранов. Каждый экран подключается здесь одной строкой,
 * чтобы граф навигации собирался в одном месте.
 */
object ScreenRegistry {
    fun register(b: NavGraphBuilder, nav: Nav, onPlace: () -> Unit) {
        b.composable<PlanRoute> { starguide.app.plan.PlanScreen(nav, onPlace) }
        b.composable<NightRoute> { e -> starguide.app.plan.NightScreen(nav, e.toRoute<NightRoute>().date, onPlace) }
        b.composable<AtlasRoute> { AtlasScreen(nav, onPlace) }
        b.composable<ObjectRoute> { ObjectScreen(nav, it.toRoute<ObjectRoute>().id, onPlace) }
        b.composable<SkyRoute> { e -> starguide.app.sky.SkyScreen(nav, e.toRoute<SkyRoute>().targetId, onPlace) }
        b.composable<CaptureRoute> { e -> starguide.app.camera.CaptureScreen(nav, e.toRoute<CaptureRoute>().targetId) }
        b.composable<JournalRoute> { JournalScreen(nav) }
        b.composable<EntryRoute> { EntryScreen(nav, it.toRoute<EntryRoute>().id) }
        b.composable<NewEntryRoute> { it.toRoute<NewEntryRoute>().let { r -> NewEntryScreen(nav, r.targetId, r.editId) } }
        b.composable<StackRoute> { e -> starguide.app.process.StackScreen(nav, e.toRoute<StackRoute>().sessionDir) }
        b.composable<SolveRoute> { e -> e.toRoute<SolveRoute>().let { r -> starguide.app.process.SolveScreen(nav, r.uri, r.entryId) } }
    }
}

@Composable
private fun CaptureIntro(nav: Nav) {
    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
        starguide.app.ui.components.EmptyState(
            title = androidx.compose.ui.res.stringResource(starguide.app.R.string.capture_check_title),
            text = androidx.compose.ui.res.stringResource(starguide.app.R.string.capture_check_text),
            action = androidx.compose.ui.res.stringResource(starguide.app.R.string.mycam_title),
            onAction = { nav.to(MyCameraRoute) },
        )
    }
}

@Composable
private fun Pending(name: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { Text(name) }
}
