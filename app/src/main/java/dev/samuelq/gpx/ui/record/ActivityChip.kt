package dev.samuelq.gpx.ui.record

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.samuelq.gpx.R
import dev.samuelq.gpx.data.record.ActivityPresets
import dev.samuelq.gpx.ui.track.CategoryDialog

/**
 * What the recording is, as a small chip on the map. One tap opens the presets, then the
 * categories already in the library, then a free-text entry, so a walk that turns into a hike
 * is a two-tap change at any moment. Picking applies at once; the recording carries on.
 */
@Composable
internal fun ActivityChip(
    activity: String,
    libraryCategories: List<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val label = activity.ifBlank { stringResource(R.string.activity_none) }
    val description = stringResource(R.string.activity_chip_description, label)

    Box(modifier) {
        Surface(
            shape = RoundedCornerShape(percent = 50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 3.dp,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = description) { open = true }
                    .semantics {
                        contentDescription = description
                        role = Role.Button
                    }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(ActivityPresets.emojiFor(activity), style = MaterialTheme.typography.titleLarge)
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ActivityPresets.ALL.forEach { preset ->
                DropdownMenuItem(
                    text = { Text(preset.name) },
                    leadingIcon = { Text(preset.emoji, style = MaterialTheme.typography.titleMedium) },
                    onClick = {
                        open = false
                        onSelect(preset.name)
                    },
                )
            }
            // Ones typed before, so a name used twice is one tap, not retyped.
            val others = libraryCategories.filter { ActivityPresets.find(it) == null }.take(MAX_LIBRARY_ENTRIES)
            if (others.isNotEmpty()) {
                HorizontalDivider()
                others.forEach { name ->
                    DropdownMenuItem(
                        text = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = {
                            Text(ActivityPresets.emojiFor(name), style = MaterialTheme.typography.titleMedium)
                        },
                        onClick = {
                            open = false
                            onSelect(name)
                        },
                    )
                }
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.activity_custom)) },
                onClick = {
                    open = false
                    typing = true
                },
            )
        }
    }

    if (typing) {
        CategoryDialog(
            initialCategory = activity,
            categories = libraryCategories,
            onDismiss = { typing = false },
            onConfirm = {
                typing = false
                onSelect(it)
            },
        )
    }
}

private const val MAX_LIBRARY_ENTRIES = 6
