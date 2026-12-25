package dev.samuelq.gpx.ui.track

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import dev.samuelq.gpx.R

/**
 * [onHide] only where hiding closes something, and [onShow] in its place for a hidden track drawn
 * only while open. [trackTitle] names the button in a list of them.
 */
@Composable
fun TrackMenu(
    onRename: () -> Unit,
    onCategorize: () -> Unit,
    onShare: () -> Unit,
    onHide: (() -> Unit)?,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    trackTitle: String? = null,
    /** On the map only, where the charts to trim against are. */
    onTrim: (() -> Unit)? = null,
    onShow: (() -> Unit)? = null,
    /** On the map only, for a track the app recorded, while nothing is being recorded. */
    onContinue: (() -> Unit)? = null,
    /** Keeps a recording to this track; the one or the other, by whether it is the followed track. */
    onFollow: (() -> Unit)? = null,
    onStopFollowing: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }

    @Composable
    fun Item(@StringRes text: Int, action: () -> Unit, error: Boolean = false) = DropdownMenuItem(
        text = {
            Text(
                text = stringResource(text),
                color = if (error) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
        },
        onClick = {
            open = false
            action()
        },
    )

    Box(modifier) {
        IconButton(onClick = { open = true }) {
            Icon(
                painterResource(R.drawable.ic_more_vert),
                trackTitle?.let { stringResource(R.string.action_manage_named, it) }
                    ?: stringResource(R.string.track_manage),
            )
        }
        // Composed only when open; per-row menu setup adds up in a list.
        if (open) {
            DropdownMenu(expanded = true, onDismissRequest = { open = false }) {
                // The map's own first, apart from what the list's menu has too.
                onShow?.let { Item(R.string.track_keep_shown, it) } ?: onHide?.let { Item(R.string.track_hide, it) }
                onContinue?.let { Item(R.string.track_continue, it) }
                onFollow?.let { Item(R.string.track_follow, it) }
                onStopFollowing?.let { Item(R.string.track_stop_following, it) }
                onTrim?.let { Item(R.string.track_trim, it) }
                if (onShow != null || onHide != null || onTrim != null || onContinue != null ||
                    onFollow != null || onStopFollowing != null
                ) {
                    HorizontalDivider()
                }
                Item(R.string.action_rename, onRename)
                Item(R.string.action_categorize, onCategorize)
                Item(R.string.library_share, onShare)
                HorizontalDivider()
                Item(R.string.action_delete, onDelete, error = true)
            }
        }
    }
}
