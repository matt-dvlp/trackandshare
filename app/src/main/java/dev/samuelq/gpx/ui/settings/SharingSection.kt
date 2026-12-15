package dev.samuelq.gpx.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.samuelq.gpx.R
import dev.samuelq.gpx.data.share.ShareOption
import dev.samuelq.gpx.data.share.SharingSettings
import dev.samuelq.gpx.ui.DialogTitle
import dev.samuelq.gpx.ui.EdgePadding

/** The live-location section: where to send, how often, and when sharing starts by itself. */
@Composable
internal fun SharingSection(viewModel: SettingsViewModel) {
    val settings by viewModel.sharing.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Field?>(null) }

    SectionHeading(stringResource(R.string.settings_section_sharing))
    SwitchRow(
        title = stringResource(R.string.settings_live),
        explanation = stringResource(R.string.settings_live_explanation),
        checked = settings.liveEnabled,
        onCheckedChange = viewModel::setLiveEnabled,
    )
    if (!settings.liveEnabled) return

    ValueRow(
        title = stringResource(R.string.settings_live_url),
        value = settings.liveUrl.ifBlank { stringResource(R.string.settings_live_url_hint) },
        onClick = { editing = Field.Url },
    )
    ValueRow(
        title = stringResource(R.string.settings_live_token),
        value = stringResource(
            if (settings.hasLiveToken) R.string.settings_live_token_set else R.string.settings_live_token_none,
        ),
        onClick = { editing = Field.Token },
    )
    Setting(stringResource(R.string.settings_live_interval)) {
        val choices = listOf(1 to R.string.settings_live_interval_1, 2 to R.string.settings_live_interval_2)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            choices.forEachIndexed { index, (minutes, label) ->
                SegmentedButton(
                    selected = settings.intervalMinutes == minutes,
                    onClick = { viewModel.setLiveInterval(minutes) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = choices.size),
                ) { Text(stringResource(label)) }
            }
        }
    }
    SwitchRow(
        title = stringResource(R.string.settings_live_auto),
        explanation = stringResource(R.string.settings_live_auto_explanation),
        checked = settings.shareWithEveryWorkout,
        onCheckedChange = viewModel::setShareWithEveryWorkout,
    )
    SwitchRow(
        title = stringResource(R.string.settings_upload_partial),
        explanation = stringResource(R.string.settings_upload_partial_explanation),
        checked = settings.partialWorkout,
        onCheckedChange = viewModel::setPartialWorkout,
        enabled = settings.uploadAvailable,
    )
    ChoiceRow(
        title = stringResource(R.string.settings_live_tail),
        value = tailLabel(settings.tailMinutes),
        choices = SharingSettings.TAIL_CHOICES.map { it to tailLabel(it) },
        onPick = viewModel::setShareTail,
    )
    ChoiceRow(
        title = stringResource(R.string.settings_live_default),
        value = optionText(settings.defaultOption),
        choices = ShareOption.entries.map { it to optionText(it) },
        onPick = viewModel::setShareDefault,
    )

    when (editing) {
        Field.Url -> TextDialog(
            title = stringResource(R.string.settings_live_url),
            initial = settings.liveUrl,
            hint = stringResource(R.string.settings_live_url_hint),
            keyboard = KeyboardType.Uri,
            validate = { it.isBlank() || SharingSettings.isHttpsUrl(it) },
            error = stringResource(R.string.settings_live_url_invalid),
            onSave = viewModel::setLiveUrl,
            onDismiss = { editing = null },
        )
        Field.Token -> TextDialog(
            title = stringResource(R.string.settings_live_token),
            explanation = stringResource(R.string.settings_live_token_explanation),
            initial = viewModel.liveToken(),
            secret = true,
            onSave = viewModel::setLiveToken,
            onDismiss = { editing = null },
        )
        null -> Unit
    }
}

private enum class Field { Url, Token }

@Composable
private fun tailLabel(minutes: Int): String = if (minutes == 0) {
    stringResource(R.string.settings_live_tail_none)
} else {
    stringResource(R.string.share_option_min, minutes)
}

@Composable
private fun optionText(option: ShareOption): String = when (option) {
    ShareOption.WORKOUT -> stringResource(R.string.share_option_workout)
    ShareOption.HOUR_1 -> stringResource(R.string.share_option_hour)
    ShareOption.HOUR_2 -> stringResource(R.string.share_option_hours, 2)
    ShareOption.INDEFINITE -> stringResource(R.string.share_option_indefinite)
    else -> stringResource(R.string.share_option_min, option.minutes ?: 0)
}

/** A title with its value under it; a tap edits. */
@Composable
internal fun ValueRow(title: String, value: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = EdgePadding, vertical = 8.dp),
    ) {
        SettingText(title, value, Modifier.weight(1f))
    }
}

/** A title with its value under it; a tap opens the choices. */
@Composable
private fun <T> ChoiceRow(title: String, value: String, choices: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ValueRow(title, value, onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (choice, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        open = false
                        onPick(choice)
                    },
                )
            }
        }
    }
}

@Composable
internal fun TextDialog(
    title: String,
    initial: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    explanation: String? = null,
    hint: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    validate: (String) -> Boolean = { true },
    error: String? = null,
) {
    var text by remember { mutableStateOf(initial) }
    val valid = validate(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(title) },
        text = {
            Column {
                if (explanation != null) Text(explanation, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    placeholder = if (hint != null) ({ Text(hint) }) else null,
                    isError = !valid,
                    supportingText = if (!valid && error != null) ({ Text(error) }) else null,
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard),
                    modifier = Modifier.fillMaxWidth().padding(top = if (explanation != null) 12.dp else 0.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onSave(text)
                    onDismiss()
                },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
