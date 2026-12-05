package starguide.app

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import starguide.app.ui.AppRoot
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.theme.StarGuideTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        syncCoreLanguage(this)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val container = (application as StarGuideApp).container
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalAppContainer provides container) {
                StarGuideTheme(red = settings.redMode) { AppRoot() }
            }
        }
    }

    /**
     * Поворот, размер окна, тема, шрифт, язык и т. п. Activity не пересоздаётся (android:configChanges): иначе
     * пересоздание посреди серии теряло бы превью камеры. Compose перестраивается сам (LocalConfiguration,
     * stringResource, LocalDensity), здесь — только язык строк `core`.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncCoreLanguage(this)
    }
}
