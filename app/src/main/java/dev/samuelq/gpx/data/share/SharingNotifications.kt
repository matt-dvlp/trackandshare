package dev.samuelq.gpx.data.share

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import dev.samuelq.gpx.MainActivity
import dev.samuelq.gpx.R
import java.util.Date

private const val CHANNEL_ID = "sharing"
private const val INTERRUPTED_CHANNEL_ID = "sharing_interrupted"
private const val NOTIFICATION_ID = 3
private const val INTERRUPTED_NOTIFICATION_ID = 4

/**
 * Sharing's notification would show. Without it location would go out unseen, so a start is
 * refused rather than made silently.
 */
internal fun Context.canShowSharing(): Boolean {
    val manager = getSystemService<NotificationManager>() ?: return false
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
}

/** A short clock time in the user's own format. */
internal fun Context.clockTime(millis: Long): String =
    DateFormat.getTimeFormat(this).format(Date(millis))

/** What the notification says, shared with the map's status line. */
internal fun Context.sharingSummary(state: SharingState): String {
    val phase = when (val p = state.phase) {
        SharingPhase.Off -> ""
        SharingPhase.Indefinite -> getString(R.string.share_status_until_stopped)
        is SharingPhase.WithWorkout -> getString(R.string.share_status_workout)
        is SharingPhase.Until -> getString(R.string.share_status_until, clockTime(p.untilMillis))
    }
    val fix = when {
        state.locationOff -> getString(R.string.share_status_location_off)
        state.sendFailed && state.lastSentMillis != null ->
            getString(R.string.share_status_send_failed_last, clockTime(state.lastSentMillis))
        state.sendFailed -> getString(R.string.share_status_send_failed)
        state.lastSentMillis != null -> getString(R.string.share_status_last_sent, clockTime(state.lastSentMillis))
        state.lastFixMillis != null -> getString(R.string.share_status_last_fix, clockTime(state.lastFixMillis))
        else -> getString(R.string.share_status_waiting)
    }
    return "$phase · $fix"
}

internal class SharingNotifications(private val service: Service) {

    /** False if the system refused: location permission gone, or started from the background. */
    fun startForeground(state: SharingState): Boolean {
        createChannel()
        try {
            service.startForeground(NOTIFICATION_ID, build(state), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: SecurityException) {
            Log.w(TAG, "Not allowed to share", e)
            return false
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.w(TAG, "Not allowed to share", e)
            return false
        }
        return true
    }

    fun update(state: SharingState) {
        service.getSystemService<NotificationManager>()?.notify(NOTIFICATION_ID, build(state))
    }

    fun remove() = service.stopForeground(Service.STOP_FOREGROUND_REMOVE)

    private fun build(state: SharingState): Notification {
        val open = PendingIntent.getActivity(
            service,
            0,
            Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            service,
            SharingService.ACTION_STOP.hashCode(),
            Intent(service, SharingService::class.java).setAction(SharingService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(service, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_share_location)
            .setContentTitle(service.getString(R.string.share_notification_title))
            .setContentText(service.sharingSummary(state))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, service.getString(R.string.share_stop), stop)
            .build()
    }

    private fun createChannel() {
        val manager = service.getSystemService<NotificationManager>() ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                service.getString(R.string.share_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = service.getString(R.string.share_channel_description)
                setShowBadge(false)
            },
        )
    }

    private companion object {
        const val TAG = "SharingNotifications"
    }
}

/** Sharing ended without being asked to: the process died, or location was refused. */
internal fun Context.notifyShareInterrupted() {
    val manager = getSystemService<NotificationManager>() ?: return
    manager.createNotificationChannel(
        // Not silent: the user thinks they're still being followed.
        NotificationChannel(
            INTERRUPTED_CHANNEL_ID,
            getString(R.string.share_interrupted_channel),
            NotificationManager.IMPORTANCE_DEFAULT,
        ),
    )
    val open = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )
    manager.notify(
        INTERRUPTED_NOTIFICATION_ID,
        NotificationCompat.Builder(this, INTERRUPTED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_share_location)
            .setContentTitle(getString(R.string.share_interrupted_title))
            .setContentText(getString(R.string.share_interrupted_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build(),
    )
}
