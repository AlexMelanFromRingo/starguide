package starguide.app.ui

import androidx.compose.runtime.staticCompositionLocalOf
import starguide.app.AppContainer

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer не задан") }
