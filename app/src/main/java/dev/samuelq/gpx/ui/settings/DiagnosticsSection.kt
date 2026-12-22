package dev.samuelq.gpx.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.samuelq.gpx.R
import dev.samuelq.gpx.data.record.CpuProbe

/** Where the last recording's processor time went; read from a file the recorder keeps, on the phone only. */
@Composable
internal fun DiagnosticsSection() {
    val context = LocalContext.current
    var report by remember { mutableStateOf<String?>(null) }

    SectionHeading(stringResource(R.string.settings_section_diagnostics))
    PageRow(
        title = stringResource(R.string.settings_cpu_report),
        explanation = stringResource(R.string.settings_cpu_report_explanation),
        onClick = {
            val file = CpuProbe.reportFile(context)
            val previous = CpuProbe.previousFile(file).takeIf { it.exists() }?.readText()
            report = listOfNotNull(
                file.takeIf { it.exists() }?.readText(),
                previous?.let { "----- the recording before -----\n$it" },
            ).joinToString("\n")
        },
    )

    report?.let { text ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text(stringResource(R.string.settings_cpu_report)) },
            text = {
                SelectionContainer {
                    Text(
                        text = text.ifBlank { stringResource(R.string.settings_cpu_report_none) },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("CPU report", text))
                        report = null
                    },
                    enabled = text.isNotBlank(),
                ) { Text(stringResource(R.string.settings_cpu_report_copy)) }
            },
            dismissButton = {
                TextButton(onClick = { report = null }) { Text(stringResource(R.string.settings_cpu_report_close)) }
            },
        )
    }
}
