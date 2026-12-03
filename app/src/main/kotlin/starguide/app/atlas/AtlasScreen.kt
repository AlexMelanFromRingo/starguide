package starguide.app.atlas

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import starguide.app.R
import starguide.app.data.CameraLenses
import starguide.app.ui.AppIcons
import starguide.app.ui.Fmt
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.ObjectRoute
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.Muted
import starguide.app.ui.currentLocale
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.LocalNightColors
import starguide.core.i18n.Lang

/** Вкладка «Атлас»: поиск, вкладки-чипы каталога, фильтры и список объектов с видимостью этой ночью. */
@Composable
fun AtlasScreen(nav: Nav, onPlace: () -> Unit) {
    val container = LocalAppContainer.current
    val vm: AtlasViewModel = viewModel {
        AtlasViewModel(
            catalog = container.catalog,
            settings = container.settings.settings,
            journal = container.journal.entries,
            clock = container.clock,
            lenses = { CameraLenses.lenses(container.cameraHardware.read()) },
        )
    }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val locale = currentLocale()
    LaunchedEffect(locale) { vm.onLanguage(Lang.fromTag(locale.language)) }
    LaunchedEffect(vm) {
        while (true) {
            delay(60_000)
            vm.refreshNow()
        }
    }
    val fmt = rememberFmt(ui.zone)
    val c = LocalNightColors.current
    var text by rememberSaveable { mutableStateOf(vm.query.value) }
    val focus = LocalFocusManager.current
    val directions = directionNames()
    val hasPlace = ui.place != null

    fun setQuery(q: String) {
        text = q
        vm.onQuery(q)
    }

    LazyColumn(
        Modifier.fillMaxSize().testTag("atlas_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "search") {
            OutlinedTextField(
                value = text,
                onValueChange = ::setQuery,
                modifier = Modifier.fillMaxWidth().testTag("atlas_search"),
                singleLine = true,
                placeholder = { Text(stringResource(R.string.atlas_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Filled.Search, null, tint = c.dim) },
                trailingIcon = if (text.isEmpty()) null else {
                    { IconButton(onClick = { setQuery("") }) { Icon(AppIcons.Close, stringResource(R.string.atlas_search_clear), tint = c.dim) } }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            )
        }
        item(key = "categories") {
            ChipRow(Modifier.padding(top = 8.dp)) {
                for (cat in AtlasCategory.entries) {
                    AtlasChip(
                        text = stringResource(categoryLabel(cat)),
                        selected = !ui.searching && ui.category == cat,
                        tag = "atlas_cat_${cat.name.lowercase()}",
                    ) {
                        if (text.isNotEmpty()) setQuery("")
                        vm.selectCategory(cat)
                    }
                }
            }
        }
        item(key = "filters") {
            ChipRow {
                AtlasChip(stringResource(R.string.atlas_filter_visible), ui.filters.visibleTonight && hasPlace, "atlas_filter_visible", enabled = hasPlace, onClick = vm::toggleVisibleTonight)
                AtlasChip(stringResource(R.string.atlas_filter_not_shot), ui.filters.notShot, "atlas_filter_not_shot", onClick = vm::toggleNotShot)
                AtlasChip(stringResource(R.string.atlas_filter_fits), ui.filters.fitsFrame, "atlas_filter_fits", onClick = vm::toggleFitsFrame)
            }
        }
        if (ui.filters.fitsFrame && ui.lens != null) {
            item(key = "lens") { Muted(stringResource(R.string.atlas_lens_line, ui.lens!!.label), Modifier.padding(start = 4.dp, bottom = 4.dp)) }
        }
        if (!hasPlace) {
            item(key = "place") {
                EmptyState(
                    title = stringResource(R.string.atlas_place_title),
                    text = stringResource(R.string.atlas_place_text),
                    action = stringResource(R.string.atlas_place_action),
                    onAction = onPlace,
                    modifier = Modifier.padding(vertical = 8.dp).testTag("atlas_place_hint"),
                )
            }
        }
        if (ui.loaded) {
            item(key = "status") {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    val count = pluralStringResource(R.plurals.atlas_count, ui.rows.size, ui.rows.size)
                    Muted(if (ui.searching) stringResource(R.string.atlas_search_scope) + " · " + count else count, Modifier.weight(1f))
                    if (hasPlace && ui.pendingVisibility > 0) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = c.accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Muted(stringResource(R.string.atlas_computing), maxLines = 1)
                    }
                }
            }
            if (ui.rows.isEmpty()) {
                item(key = "empty") {
                    Muted(
                        if (ui.searching && ui.total == 0) stringResource(R.string.atlas_not_found, text.trim()) else stringResource(R.string.atlas_empty_filters),
                        Modifier.padding(8.dp).testTag("atlas_empty"),
                    )
                }
            }
            items(ui.rows, key = { "row:" + it.item.id }) { row ->
                AtlasRowView(row, fmt, hasPlace, directions) { nav.to(ObjectRoute(row.item.id)) }
            }
        } else {
            item(key = "loading") { CircularProgressIndicator(Modifier.padding(24.dp).size(28.dp), color = c.accent) }
        }
    }
}

private fun categoryLabel(c: AtlasCategory): Int = when (c) {
    AtlasCategory.MESSIER -> R.string.atlas_cat_messier
    AtlasCategory.NGC -> R.string.atlas_cat_ngc
    AtlasCategory.CONSTELLATIONS -> R.string.atlas_cat_constellations
    AtlasCategory.PLANETS -> R.string.atlas_cat_planets
    AtlasCategory.STARS -> R.string.atlas_cat_stars
}

@Composable
private fun ChipRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun AtlasChip(text: String, selected: Boolean, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = LocalNightColors.current
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(text, maxLines = 1) },
        leadingIcon = if (selected) {
            { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }
        } else {
            null
        },
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = c.panel, labelColor = c.ink, iconColor = c.ink,
            selectedContainerColor = c.accent, selectedLabelColor = c.onAccent, selectedLeadingIconColor = c.onAccent,
            disabledContainerColor = c.bg, disabledLabelColor = c.dim,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled, selected = selected, borderColor = c.line, selectedBorderColor = c.accent, disabledBorderColor = c.line,
        ),
    )
}

@Composable
private fun AtlasRowView(row: AtlasRow, fmt: Fmt, hasPlace: Boolean, directions: List<String>, onClick: () -> Unit) {
    val c = LocalNightColors.current
    val item = row.item
    Column(Modifier.testTag("atlas_row_${item.id}")) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.atlas_open_card), onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val details = listOfNotNull(item.designation, typeText(item), row.mag?.let { magText(it, fmt) })
                Muted(details.joinToString(" · "), maxLines = 1)
                if (hasPlace) {
                    val now = row.altDeg?.let { alt ->
                        if (alt >= 0) stringResource(R.string.atlas_now_alt, degText(alt), directionOf(row.azDeg ?: Double.NaN, directions))
                        else stringResource(R.string.atlas_below_horizon)
                    }
                    val v = row.vis
                    val best = when {
                        v == null -> null
                        v.windowStart != null && v.best != null -> stringResource(R.string.atlas_best_row, fmt.time(v.best), degText(v.bestAltDeg))
                        else -> stringResource(R.string.atlas_not_tonight)
                    }
                    val line = listOfNotNull(now, best).joinToString(" · ")
                    if (line.isNotEmpty()) {
                        Text(
                            line,
                            color = if (v?.windowStart != null) c.good else c.dim,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (row.shot) {
                Icon(Icons.Filled.Check, stringResource(R.string.atlas_shot), Modifier.padding(start = 8.dp).size(22.dp).testTag("atlas_shot_${item.id}"), tint = c.good)
            }
            Icon(AppIcons.Chevron, null, Modifier.padding(start = 6.dp).size(20.dp), tint = c.dim)
        }
        HorizontalDivider(color = c.line)
    }
}
