package starguide.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable

/**
 * Регистрация экранов вкладок и вложенных экранов. Каждый экран подключается здесь одной строкой,
 * чтобы граф навигации собирался в одном месте.
 */
object ScreenRegistry {
    fun register(b: NavGraphBuilder, nav: Nav, onPlace: () -> Unit) {
        b.composable<PlanRoute> { Pending("Plan") }
        b.composable<AtlasRoute> { Pending("Atlas") }
        b.composable<SkyRoute> { Pending("Sky") }
        b.composable<CaptureRoute> { Pending("Capture") }
        b.composable<JournalRoute> { Pending("Journal") }
    }
}

@Composable
private fun Pending(name: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { Text(name) }
}
