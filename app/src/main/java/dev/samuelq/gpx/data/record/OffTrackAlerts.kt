package dev.samuelq.gpx.data.record

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.VibrationEffect
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import dev.samuelq.gpx.MainActivity
import dev.samuelq.gpx.R
import dev.samuelq.gpx.core.model.UnitSystem
import dev.samuelq.gpx.ui.format.Formatters

/**
 * What the user feels and sees when a recording leaves the track it follows: a long buzz and a
 * notification saying how far, refreshed by [update] as the service is told; a short buzz and the
 * notification gone when it's back. Silent otherwise: the channel makes no sound of its own.
 */
internal class OffTrackAlerts(private val context: Context) {

    private var shown = false

    /** Posts, with the buzz that tells the user to look. */
    fun wentOff(trackName: String, meters: Double, units: UnitSystem) {
        buzz(LONG_BUZZ)
        notify(trackName, meters, units)
    }

    /** The distance again, quietly: the notification is already there, so it doesn't buzz or pop up. */
    fun update(trackName: String, meters: Double, units: UnitSystem) {
        if (shown) notify(trackName, meters, units)
    }

    fun back() {
        if (shown) buzz(SHORT_BUZZ)
        cancel()
    }

    fun cancel() {
        shown = false
        context.getSystemService<NotificationManager>()?.cancel(NOTIFICATION_ID)
    }

    private fun notify(trackName: String, meters: Double, units: UnitSystem) {
        val manager = context.getSystemService<NotificationManager>() ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.off_track_channel),
                // High, to show over what's on screen; the buzz is ours, so the channel adds none.
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        val distance = Formatters(units).distance(roundedTo10(meters))
        val text = context.getString(R.string.off_track_text, distance, trackName)
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_warning)
                .setContentTitle(context.getString(R.string.off_track_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                // Once, for the detour: the refreshed distance mustn't pop up and buzz each time.
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .build(),
        )
        shown = true
    }

    private fun buzz(pattern: LongArray) {
        val vibrator = context.getSystemService<VibratorManager>()?.defaultVibrator ?: return
        if (!vibrator.hasVibrator()) return
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, NO_REPEAT))
    }

    companion object {
        private const val CHANNEL_ID = "off_track"
        private const val NOTIFICATION_ID = 5
        private const val NO_REPEAT = -1

        /** Off, on, off, on…: three firm pulses, felt in a pocket. */
        private val LONG_BUZZ = longArrayOf(0, 400, 150, 400, 150, 400)
        private val SHORT_BUZZ = longArrayOf(0, 150)

        /** What the user is told: a distance that moves by tens, not by every fix. */
        fun roundedTo10(meters: Double): Double = Math.round(meters / 10.0) * 10.0
    }
}
