package starguide.app

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import starguide.app.ui.AppRoot
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.theme.StarGuideTheme

class MainActivity : ComponentActivity() {
    /** Красный режим: системные панели (белые часы и значки) скрыты, показываются на время жестом от края. */
    private var redMode = false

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
            LaunchedEffect(settings.redMode) {
                redMode = settings.redMode
                applySystemBars()
            }
            CompositionLocalProvider(LocalAppContainer provides container) {
                StarGuideTheme(red = settings.redMode) { AppRoot() }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // после системного экрана (выбор фото, разрешение) панели могли вернуться
        if (hasFocus) applySystemBars()
    }

    private fun applySystemBars() {
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        // светлые значки на тёмном фоне в обоих режимах: тёмных панелей приложение не рисует
        ctl.isAppearanceLightStatusBars = false
        ctl.isAppearanceLightNavigationBars = false
        if (redMode) {
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            ctl.show(WindowInsetsCompat.Type.systemBars())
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
