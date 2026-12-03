package starguide.app.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import starguide.app.R
import starguide.app.ui.Nav
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.SectionTitle

@Composable
fun AboutScreen(nav: Nav) {
    val context = LocalContext.current
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    Column(Modifier.fillMaxSize()) {
        SubTopBar(stringResource(R.string.about_title), onBack = nav::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            Panel {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                Muted(stringResource(R.string.about_version, version))
                Text(stringResource(R.string.about_text), Modifier.padding(top = 8.dp))
            }
            SectionTitle(stringResource(R.string.about_privacy_title))
            Panel { Text(stringResource(R.string.about_privacy)) }
            SectionTitle(stringResource(R.string.about_licenses_title))
            Panel {
                for (id in listOf(R.string.about_lic_astronomy, R.string.about_lic_d3, R.string.about_lic_weather, R.string.about_lic_android, R.string.about_source)) {
                    Text(stringResource(id), Modifier.padding(vertical = 4.dp))
                }
            }
        }
    }
}
