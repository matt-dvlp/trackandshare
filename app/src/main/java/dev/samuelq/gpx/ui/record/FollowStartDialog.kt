package dev.samuelq.gpx.ui.record

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.samuelq.gpx.R
import dev.samuelq.gpx.ui.DialogTitle

/**
 * Asked right after a track is picked to follow with nothing recording: start now, or wait.
 * The track stays followed either way; leaving the dialog is the same as Wait.
 */
@Composable
internal fun FollowStartDialog(name: String, onStart: () -> Unit, onWait: () -> Unit) {
    AlertDialog(
        onDismissRequest = onWait,
        title = { DialogTitle(stringResource(R.string.follow_dialog_title)) },
        text = { Text(stringResource(R.string.follow_dialog_body, name)) },
        confirmButton = { Button(onClick = onStart) { Text(stringResource(R.string.follow_dialog_start)) } },
        dismissButton = { TextButton(onClick = onWait) { Text(stringResource(R.string.follow_dialog_wait)) } },
    )
}
