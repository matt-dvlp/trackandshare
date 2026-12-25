package dev.samuelq.gpx.ui.track

import android.annotation.SuppressLint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.samuelq.gpx.R
import dev.samuelq.gpx.ui.theme.RouteColorNames
import dev.samuelq.gpx.ui.theme.routePalette

val ColorDotSize = 20.dp

/** Colours beside the route palette for a category: pink, brown and grey. The same in both themes. */
private val ExtraColors = listOf(
    R.string.color_pink to Color(0xFFE0559A),
    R.string.color_brown to Color(0xFF9A6B45),
    R.string.color_grey to Color(0xFF757575),
)

/** [ExtraColors] as radio buttons under the palette's; [selected] is the ARGB now chosen. */
@Composable
internal fun ExtraColorSwatches(selected: Int?, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier = modifier.padding(horizontal = 8.dp)) {
        ExtraColors.forEach { (name, color) ->
            val isSelected = selected == color.toArgb()
            val label = stringResource(name)
            Box(
                Modifier
                    .size(48.dp)
                    .selectable(selected = isSelected, role = Role.RadioButton) {
                        if (!isSelected) onPick(color.toArgb())
                    }
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(color),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) Icon(painterResource(R.drawable.ic_check), null, tint = Color.White)
                }
            }
        }
    }
}

/** The route palette as radio buttons, for a menu. [onPick] only for a different colour; null [colorIndex] selects none. */
@Composable
internal fun ColorSwatches(colorIndex: Int?, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    val palette = routePalette()

    // Six 48dp targets need about 330dp; narrower windows get two rows. The configuration, as
    // containerSize can lag a rotation.
    @SuppressLint("ConfigurationScreenWidthHeight")
    val windowWidth = LocalConfiguration.current.screenWidthDp.dp
    FlowRow(
        modifier = modifier.padding(horizontal = 8.dp),
        maxItemsInEachRow = if (windowWidth >= 330.dp) palette.size else palette.size / 2,
    ) {
        // Slots are in wheel order.
        palette.indices.forEach { index ->
            val color = palette[index]
            val isSelected = colorIndex != null && index == colorIndex.mod(palette.size)
            val label = stringResource(RouteColorNames[index])
            Box(
                Modifier
                    .size(48.dp)
                    .selectable(selected = isSelected, role = Role.RadioButton) {
                        if (!isSelected) onPick(index)
                    }
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(color),
                    contentAlignment = Alignment.Center,
                ) {
                    // Pale swatches need a dark tick.
                    val tick = if (color.luminance() > 0.4f) Color.Black else Color.White
                    if (isSelected) Icon(painterResource(R.drawable.ic_check), null, tint = tick)
                }
            }
        }
    }
}
