package dev.samuelq.gpx.ui.share

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.samuelq.gpx.R
import dev.samuelq.gpx.data.share.ShareOption
import dev.samuelq.gpx.data.share.SharingPhase
import dev.samuelq.gpx.data.share.SharingSettings
import dev.samuelq.gpx.data.share.SharingState
import dev.samuelq.gpx.data.share.sharingSummary
import dev.samuelq.gpx.ui.DialogTitle

/** Short text for under the share button while sharing: "18 min", "workout", "on". */
@Composable
internal fun sharingRemainingLabel(state: SharingState, nowMillis: Long): String = when (val p = state.phase) {
    SharingPhase.Off -> ""
    SharingPhase.Indefinite -> stringResource(R.string.share_remaining_indefinite)
    is SharingPhase.WithWorkout -> stringResource(R.string.share_remaining_workout)
    is SharingPhase.Until -> {
        val minutes = ((p.untilMillis - nowMillis).coerceAtLeast(0) + 59_999) / 60_000
        if (minutes < 60) {
            stringResource(R.string.share_remaining_minutes, minutes.toInt())
        } else {
            stringResource(R.string.share_remaining_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
        }
    }
}

@Composable
private fun optionLabel(option: ShareOption, settings: SharingSettings): String = when (option) {
    ShareOption.WORKOUT ->
        if (settings.tailMinutes > 0) {
            stringResource(R.string.share_option_workout_tail, settings.tailMinutes)
        } else {
            stringResource(R.string.share_option_workout)
        }
    ShareOption.HOUR_1 -> stringResource(R.string.share_option_hour)
    ShareOption.HOUR_2 -> stringResource(R.string.share_option_hours, 2)
    ShareOption.INDEFINITE -> stringResource(R.string.share_option_indefinite)
    else -> stringResource(R.string.share_option_min, option.minutes ?: 0)
}

/** Not sharing: pick how long. Sharing: stop it, or add time. */
@Composable
internal fun SharingDialog(
    state: SharingState,
    settings: SharingSettings,
    recordingActive: Boolean,
    onStart: (ShareOption) -> Unit,
    onAddTime: (Int) -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state.active) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { DialogTitle(stringResource(R.string.share_dialog_sharing_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(LocalContext.current.sharingSummary(state))
                    if (state.phase != SharingPhase.Indefinite) {
                        Text(stringResource(R.string.share_add_time), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onAddTime(10) }) { Text(stringResource(R.string.share_add_10)) }
                            OutlinedButton(onClick = { onAddTime(30) }) { Text(stringResource(R.string.share_add_30)) }
                            OutlinedButton(onClick = { onAddTime(60) }) { Text(stringResource(R.string.share_add_60)) }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onStop(); onDismiss() }) { Text(stringResource(R.string.share_stop)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        )
        return
    }

    val options = ShareOption.entries.filter { it != ShareOption.WORKOUT || recordingActive }
    // The default, unless it needs a workout that isn't running.
    var picked by rememberSaveable {
        mutableStateOf(settings.defaultOption.takeIf { it in options } ?: options.first())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.share_dialog_title)) },
        text = {
            Column {
                options.forEach { option ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(selected = picked == option, role = Role.RadioButton) { picked = option }
                            .padding(end = 8.dp),
                    ) {
                        RadioButton(selected = picked == option, onClick = null, modifier = Modifier.padding(8.dp))
                        Text(optionLabel(option, settings), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onStart(picked); onDismiss() }) { Text(stringResource(R.string.share_dialog_start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
