package dev.samuelq.gpx.ui.record

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import dev.samuelq.gpx.R
import kotlinx.coroutines.launch

/**
 * A button that acts only once held for [holdMillis], filling as it goes; a tap shows a hint and
 * letting go early cancels. For what can't be taken back by accident, as when the phone is in a pocket.
 * An accessibility service's own click, which can't hold, acts at once.
 */
@Composable
internal fun HoldButton(
    text: String,
    onHold: () -> Unit,
    modifier: Modifier = Modifier,
    holdMillis: Int = HOLD_MILLIS,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    val hint = stringResource(R.string.record_stop_hint)
    val fill = MaterialTheme.colorScheme.onPrimary.copy(alpha = FILL_ALPHA)

    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick(label = text) {
                    onHold()
                    true
                }
            }
            .pointerInput(holdMillis) {
                detectTapGestures(
                    onPress = {
                        var done = false
                        val filling = scope.launch {
                            progress.animateTo(1f, tween(holdMillis, easing = LinearEasing))
                            done = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onHold()
                        }
                        tryAwaitRelease()
                        filling.cancel()
                        scope.launch { progress.snapTo(0f) }
                        // A short press, not a hold that has just done its work.
                        if (!done) Toast.makeText(context, hint, Toast.LENGTH_SHORT).show()
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .heightIn(min = ButtonDefaults.MinHeight)
                .widthIn(min = ButtonDefaults.MinWidth),
        ) {
            Box(
                modifier = Modifier
                    .drawBehind { drawRect(fill, size = Size(size.width * progress.value, size.height)) }
                    .padding(ButtonDefaults.ContentPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(text, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private const val HOLD_MILLIS = 2_000
private const val FILL_ALPHA = 0.35f
