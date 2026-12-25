package dev.samuelq.gpx.ui.record

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.samuelq.gpx.R
import dev.samuelq.gpx.core.analysis.TrackProfile
import dev.samuelq.gpx.data.record.FollowStatus
import dev.samuelq.gpx.data.record.RecordingState
import dev.samuelq.gpx.data.record.RecordingStatus
import dev.samuelq.gpx.data.share.PartialStatus
import dev.samuelq.gpx.data.share.clockTime
import dev.samuelq.gpx.ui.DialogTitle
import dev.samuelq.gpx.ui.EdgePadding
import dev.samuelq.gpx.ui.format.Formatters
import dev.samuelq.gpx.ui.format.LocalFormatters
import dev.samuelq.gpx.ui.format.spokenDuration
import dev.samuelq.gpx.ui.track.ColorDotSize
import dev.samuelq.gpx.ui.track.ProfileSheet
import dev.samuelq.gpx.ui.track.Stat
import dev.samuelq.gpx.ui.track.StatRow
import dev.samuelq.gpx.ui.track.distanceAndElapsed

/** The track the recording is kept to, and how it's going; [onStop] stops following. */
@Immutable
class FollowLine(val name: String, val status: FollowStatus, val onStop: () -> Unit)

/** The live recording in the sheet: status, numbers and controls in the peek, charts below. */
@Composable
fun RecordingSheet(
    state: RecordingState.Active,
    /** How the partial workout's sending goes; null when it isn't sent from here. */
    partial: PartialStatus?,
    /** What the line is drawn in until the recording is saved. */
    color: Color,
    /** Null until the recording has moved; the sheet shows empty charts meanwhile. */
    profile: TrackProfile?,
    maxHeight: Dp,
    selectedIndex: Int?,
    onSelectedIndexChange: (Int?) -> Unit,
    useTimeAxis: Boolean,
    onAxisChange: (Boolean) -> Unit,
    onPeekHeightChange: (Dp) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    /** As the waypoint dialog opens, fixing where the waypoint goes. */
    onMarkWaypoint: () -> Unit,
    /** [name] may be blank. */
    onAddWaypoint: (name: String) -> Unit,
    /** Null when no track is followed. */
    follow: FollowLine? = null,
) {
    ProfileSheet(
        profile = profile,
        // One recording per sheet: a zoom survives the profile growing.
        viewKey = Unit,
        maxHeight = maxHeight,
        // The map's line can run ahead of a stale profile.
        selectedIndex = selectedIndex?.takeIf { it < (profile?.points?.size ?: 0) },
        onSelectedIndexChange = onSelectedIndexChange,
        useTimeAxis = useTimeAxis,
        onAxisChange = onAxisChange,
        onPeekHeightChange = onPeekHeightChange,
        pointCount = state.pointCount,
    ) {
        RecordingHeader(state, partial, color, onPause, onResume, onStop, onMarkWaypoint, onAddWaypoint, follow)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingHeader(
    state: RecordingState.Active,
    partial: PartialStatus?,
    color: Color,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onMarkWaypoint: () -> Unit,
    onAddWaypoint: (name: String) -> Unit,
    follow: FollowLine?,
) {
    val formatters = LocalFormatters.current
    var addingWaypoint by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = EdgePadding, end = EdgePadding, top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Tells a cold start (settles soon) from being indoors (never will).
        val poorSignal = state.accuracyMeters?.takeIf { it > state.accuracyLimitMeters }

        val waiting = state.status == RecordingStatus.WAITING
        val status = when (state.status) {
            RecordingStatus.PAUSED -> stringResource(R.string.record_notification_paused)
            RecordingStatus.AUTO_PAUSED -> stringResource(R.string.record_auto_paused)
            RecordingStatus.LOCATION_OFF -> stringResource(R.string.record_location_is_off)
            RecordingStatus.RECORDING -> stringResource(R.string.record_notification_active)
            RecordingStatus.WAITING ->
                poorSignal
                    ?.let { stringResource(R.string.record_weak_signal, formatters.meters(it)) }
                    ?: stringResource(R.string.record_waiting_for_fix)
        }
        // Announced on change, so without the accuracy, which changes with every fix.
        val spokenStatus = if (poorSignal != null && waiting) {
            stringResource(R.string.record_weak_signal_spoken)
        } else {
            status
        }
        val waypointCount = state.waypoints.size.takeIf { it > 0 }
            ?.let { pluralStringResource(R.plurals.record_waypoints_logged, it, it) }

        // Like a track's title: what's happening, then the numbers, then controls.
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Where a track's sheet has it, so stopping doesn't move it.
            Box(Modifier.size(ColorDotSize).clip(CircleShape).background(color))
            Spacer(Modifier.width(12.dp))
            Text(
                text = listOfNotNull(status, waypointCount).joinToString(Formatters.SEPARATOR),
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = listOfNotNull(spokenStatus, waypointCount).joinToString(", ")
                },
                style = MaterialTheme.typography.titleMedium,
                color = if ((poorSignal != null && waiting) || state.status == RecordingStatus.LOCATION_OFF) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }

        partial?.let { PartialLine(it) }
        follow?.let { FollowedLine(it) }

        val speedLabel = stringResource(R.string.chart_speed)
        StatRow(
            distanceAndElapsed(state.distanceMeters, state.totalSeconds) + Stat(
                speedLabel,
                // Blank, not zero, until the first fix.
                state.currentSpeedMps?.let(formatters::speed) ?: Formatters.EMPTY,
            ),
        )

        // Weighted outlined < tonal < filled. Wraps, not clips, at large font scales.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Apart from pause and stop: it marks the recording rather than controlling it.
            // Disabled, not hidden, before the first fix so the layout doesn't shift.
            OutlinedButton(
                onClick = {
                    onMarkWaypoint()
                    addingWaypoint = true
                },
                enabled = state.lastPoint != null,
            ) {
                Text(stringResource(R.string.record_add_waypoint))
            }

            Spacer(Modifier.weight(1f))

            // Icon only, so flipping between the two can't change its width.
            FilledTonalIconButton(onClick = if (state.paused) onResume else onPause) {
                Icon(
                    painterResource(if (state.paused) R.drawable.ic_play_arrow else R.drawable.ic_pause),
                    contentDescription = stringResource(
                        if (state.paused) R.string.record_resume else R.string.record_pause,
                    ),
                )
            }

            HoldButton(text = stringResource(R.string.record_stop), onHold = onStop)
        }
    }

    if (addingWaypoint) {
        WaypointDialog(
            number = state.waypoints.size + 1,
            onDismiss = { addingWaypoint = false },
            onConfirm = {
                addingWaypoint = false
                onAddWaypoint(it)
            },
        )
    }
}

/** Whether the partial workout is reaching the server, in the same words as live sharing's status. */
/** Which track is followed and whether the recording is on it; red, and spoken as it changes, when it isn't. */
@Composable
private fun FollowedLine(follow: FollowLine) {
    val formatters = LocalFormatters.current
    val off = follow.status as? FollowStatus.Off
    val text = when (val status = follow.status) {
        FollowStatus.Waiting -> stringResource(R.string.follow_line, follow.name)
        FollowStatus.OnTrack -> stringResource(R.string.follow_line_on_track, follow.name)
        is FollowStatus.Off ->
            stringResource(R.string.follow_line_off_track, follow.name, formatters.distance(status.meters.toDouble()))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = text,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = if (off != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = follow.onStop) { Text(stringResource(R.string.follow_stop_short)) }
    }
}

@Composable
private fun PartialLine(status: PartialStatus) {
    val context = LocalContext.current
    val last = status.lastSentMillis?.let(context::clockTime)
    val text = when {
        status.failed && last != null -> stringResource(R.string.record_partial_failed_last, last)
        status.failed -> stringResource(R.string.record_partial_failed)
        last != null -> stringResource(R.string.record_partial_sent, last)
        else -> stringResource(R.string.record_partial_waiting)
    }
    Text(
        text = text,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if (status.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A waypoint's note: new while recording, else [initial] to edit, with [onDelete] if it can go. */
@Composable
internal fun WaypointDialog(
    number: Int,
    onDismiss: () -> Unit,
    onConfirm: (name: String) -> Unit,
    initial: String = "",
    onDelete: (() -> Unit)? = null,
) {
    var name by remember { mutableStateOf(TextFieldValue(initial, selection = TextRange(0, initial.length))) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.record_waypoint_title, number)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.record_waypoint_label)) },
                modifier = Modifier.focusRequester(focusRequester),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.text) }) {
                Text(stringResource(R.string.action_done))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                onDelete?.let {
                    TextButton(onClick = it) {
                        Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    )
}
