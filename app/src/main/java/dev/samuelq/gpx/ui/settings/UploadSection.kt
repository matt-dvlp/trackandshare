package dev.samuelq.gpx.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.samuelq.gpx.R
import dev.samuelq.gpx.data.share.SharingSettings

/** Where finished workouts go: a switch, the web address and the token. */
@Composable
internal fun UploadSection(viewModel: SettingsViewModel) {
    val settings by viewModel.sharing.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<UploadField?>(null) }

    SectionHeading(stringResource(R.string.settings_section_upload))
    SwitchRow(
        title = stringResource(R.string.settings_upload),
        explanation = stringResource(R.string.settings_upload_explanation),
        checked = settings.uploadEnabled,
        onCheckedChange = viewModel::setUploadEnabled,
    )
    if (!settings.uploadEnabled) return

    ValueRow(
        title = stringResource(R.string.settings_upload_url),
        value = settings.uploadUrl.ifBlank { stringResource(R.string.settings_upload_url_hint) },
        onClick = { editing = UploadField.Url },
    )
    ValueRow(
        title = stringResource(R.string.settings_upload_token),
        value = stringResource(
            if (settings.hasUploadToken) R.string.settings_live_token_set else R.string.settings_live_token_none,
        ),
        onClick = { editing = UploadField.Token },
    )
    SwitchRow(
        title = stringResource(R.string.settings_upload_partial),
        explanation = stringResource(R.string.settings_upload_partial_explanation),
        checked = settings.partialWorkout,
        onCheckedChange = viewModel::setPartialWorkout,
        enabled = settings.uploadAvailable,
    )
    if (settings.partialWorkout) {
        SwitchRow(
            title = stringResource(R.string.settings_partial_own),
            explanation = stringResource(R.string.settings_partial_own_explanation),
            checked = settings.partialOwnUrl,
            onCheckedChange = viewModel::setPartialOwnUrl,
        )
        if (settings.partialOwnUrl) {
            ValueRow(
                title = stringResource(R.string.settings_partial_url),
                value = settings.partialUrl.ifBlank { stringResource(R.string.settings_partial_url_hint) },
                onClick = { editing = UploadField.PartialUrl },
            )
        }
    }

    when (editing) {
        UploadField.Url -> TextDialog(
            title = stringResource(R.string.settings_upload_url),
            initial = settings.uploadUrl,
            hint = stringResource(R.string.settings_upload_url_hint),
            keyboard = KeyboardType.Uri,
            validate = { it.isBlank() || SharingSettings.isHttpsUrl(it) },
            error = stringResource(R.string.settings_live_url_invalid),
            onSave = viewModel::setUploadUrl,
            onDismiss = { editing = null },
        )
        UploadField.PartialUrl -> TextDialog(
            title = stringResource(R.string.settings_partial_url),
            explanation = stringResource(R.string.settings_partial_url_explanation),
            initial = settings.partialUrl,
            hint = stringResource(R.string.settings_partial_url_hint),
            keyboard = KeyboardType.Uri,
            validate = { it.isBlank() || SharingSettings.isHttpsUrl(it) },
            error = stringResource(R.string.settings_live_url_invalid),
            onSave = viewModel::setPartialUrl,
            onDismiss = { editing = null },
        )
        UploadField.Token -> TextDialog(
            title = stringResource(R.string.settings_upload_token),
            explanation = stringResource(R.string.settings_upload_token_explanation),
            initial = viewModel.uploadToken(),
            secret = true,
            onSave = viewModel::setUploadToken,
            onDismiss = { editing = null },
        )
        null -> Unit
    }
}

private enum class UploadField { Url, Token, PartialUrl }
