package dev.samuelq.gpx.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.samuelq.gpx.R
import dev.samuelq.gpx.data.record.ActivityPresets
import dev.samuelq.gpx.data.settings.SettingsRepository
import dev.samuelq.gpx.data.track.CategoryStyles
import dev.samuelq.gpx.data.track.TrackRepository
import dev.samuelq.gpx.di.appContainer
import dev.samuelq.gpx.ui.BackButton
import dev.samuelq.gpx.ui.BarInsets
import dev.samuelq.gpx.ui.DialogTitle
import dev.samuelq.gpx.ui.EdgePadding
import dev.samuelq.gpx.ui.map.MapRenderTheme
import dev.samuelq.gpx.ui.readableWidth
import dev.samuelq.gpx.ui.theme.colorIn
import dev.samuelq.gpx.ui.theme.dynamicScheme
import dev.samuelq.gpx.ui.theme.routePalette
import dev.samuelq.gpx.ui.track.ColorDotSize
import dev.samuelq.gpx.ui.track.ColorSwatches
import dev.samuelq.gpx.ui.track.ExtraColorSwatches
import java.util.Locale
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CategoriesViewModel(
    private val settings: SettingsRepository,
    private val tracks: TrackRepository,
) : ViewModel() {

    val styles: StateFlow<CategoryStyles> = settings.settings
        .map { it.categoryStyles }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, settings.settings.value.categoryStyles)

    /** The categories some track is in. */
    val inUse: StateFlow<List<String>> = tracks.categories
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Null restores the default. */
    fun setColor(category: String?, argb: Int?) = settings.setCategoryColor(category, argb)

    /** Turning it on also puts the category's existing tracks on the map; off only changes what new ones do. */
    fun setOnByDefault(category: String?, on: Boolean) {
        settings.setCategoryOnByDefault(category, on)
        if (on) viewModelScope.launch { tracks.showCategory(category) }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                CategoriesViewModel(appContainer.settingsRepository, appContainer.trackRepository)
            }
        }
    }
}

/** One row of the page: [category] null is the uncategorised tracks. */
private class CategoryRow(val category: String?)

/** Each category's colour on the map, and whether its tracks always show there. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(
    onBack: () -> Unit,
    viewModel: CategoriesViewModel = viewModel(factory = CategoriesViewModel.Factory),
) {
    val styles by viewModel.styles.collectAsStateWithLifecycle()
    val inUse by viewModel.inUse.collectAsStateWithLifecycle()
    val palette = routePalette()
    // The category being coloured, by name; "" is the uncategorised. Saved, so a rotation keeps it.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    // The presets always, then what else tracks are in, one spelling each, then the rest.
    val rows = remember(inUse) {
        val seen = HashSet<String>()
        (ActivityPresets.ALL.map { it.name } + inUse)
            .filter { seen.add(CategoryStyles.keyOf(it)) }
            .map { CategoryRow(it) } + CategoryRow(null)
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                windowInsets = BarInsets,
                title = { Text(stringResource(R.string.settings_categories), Modifier.semantics { heading() }) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        val layoutDirection = LocalLayoutDirection.current
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
                .verticalScroll(rememberScrollState())
                .readableWidth()
                .padding(
                    start = padding.calculateStartPadding(layoutDirection),
                    end = padding.calculateEndPadding(layoutDirection),
                    bottom = padding.calculateBottomPadding(),
                )
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.categories_explanation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = EdgePadding),
            )
            rows.forEach { row ->
                val name = row.category ?: stringResource(R.string.library_uncategorised)
                val color = styles.colorIn(row.category, palette)
                val onByDefault = styles.startsOnMap(row.category)
                val colorLabel = stringResource(R.string.categories_color_for, name)
                val switchLabel = stringResource(R.string.categories_on_by_default_for, name)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(onClickLabel = colorLabel) { editing = row.category.orEmpty() }
                        .padding(horizontal = EdgePadding),
                ) {
                    Box(
                        Modifier
                            .size(ColorDotSize + 8.dp)
                            .clip(CircleShape)
                            .background(color)
                            .semantics { contentDescription = colorLabel },
                    )
                    Text(
                        text = (row.category?.let { ActivityPresets.emojiFor(it) + " " }.orEmpty()) + name,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = onByDefault,
                        onCheckedChange = { viewModel.setOnByDefault(row.category, it) },
                        modifier = Modifier.semantics { contentDescription = switchLabel },
                    )
                }
            }
        }
    }

    editing?.let { key ->
        val category = key.ifEmpty { null }
        val name = category ?: stringResource(R.string.library_uncategorised)
        val default = CategoryStyles.defaultColor(category, palette.map { it.toArgb() })
        CategoryColorDialog(
            name = name,
            current = styles.colorIn(category, palette).toArgb(),
            custom = styles.hasCustomColor(category),
            onDismiss = { editing = null },
            onConfirm = { argb ->
                editing = null
                viewModel.setColor(category, argb.takeIf { it != default })
            },
            onReset = {
                editing = null
                viewModel.setColor(category, null)
            },
        )
    }
}

/** Any colour, by a palette swatch or hex. Warnings advise, never block. */
@Composable
private fun CategoryColorDialog(
    name: String,
    current: Int,
    custom: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
    onReset: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val land = dynamicScheme(dark).surfaceContainerLowest
    val ground = remember(land, dark) {
        MapGround(
            land = land.toArgb(),
            water = MapRenderTheme.waterBlue(dark).toColorInt(),
            vegetation = MapRenderTheme.greenVegetation(dark).toColorInt(),
        )
    }
    val palette = routePalette()
    var hex by rememberSaveable { mutableStateOf(argbHex(current)) }
    val argb = parseHex(hex)
    val lowContrast = remember(argb, palette, ground) {
        argb != null && colorWarning(argb, -1, palette.map { it.toArgb() }, dark, ground) == ColorWarning.LowContrast
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(Color(ground.land)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(0.7f)
                            .heightIn(min = 5.dp)
                            .clip(CircleShape)
                            .background(argb?.let(::Color) ?: Color.Transparent),
                    )
                }
                ColorSwatches(
                    colorIndex = null,
                    onPick = { slot -> hex = argbHex(palette[slot].toArgb()) },
                )
                ExtraColorSwatches(selected = argb, onPick = { hex = argbHex(it) })
                OutlinedTextField(
                    value = hex,
                    onValueChange = { text -> hex = text.filter { it == '#' || it.isLetterOrDigit() }.take(7) },
                    label = { Text(stringResource(R.string.track_colors_hex)) },
                    singleLine = true,
                    isError = argb == null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                    ),
                    // Always present, if empty, so the dialog doesn't jump as a warning comes and goes.
                    supportingText = {
                        Text(
                            text = if (lowContrast) stringResource(R.string.track_colors_low_contrast) else "",
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { argb?.let(onConfirm) }, enabled = argb != null) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            Row {
                if (custom) {
                    TextButton(onClick = onReset) { Text(stringResource(R.string.track_colors_reset)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    )
}

private fun argbHex(argb: Int): String = String.format(Locale.ROOT, "#%06X", argb and 0xFFFFFF)

/** Opaque, from `#RRGGBB` or `RRGGBB`. */
internal fun parseHex(text: String): Int? {
    val digits = text.trim().removePrefix("#")
    if (digits.length != 6) return null
    return digits.toIntOrNull(16)?.let { it or 0xFF000000.toInt() }
}
