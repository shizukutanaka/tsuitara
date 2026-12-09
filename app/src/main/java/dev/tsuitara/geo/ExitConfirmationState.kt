package dev.tsuitara.geo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import dev.tsuitara.data.PlaceReminder

class ExitConfirmationState(context: Context) {
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() }
    private val bootCount: () -> Int = {
        Settings.Global.getInt(
            context.contentResolver,
            Settings.Global.BOOT_COUNT,
            -1
        )
    }
    private val tracker = ExitConfirmationTracker(
        PreferenceExitConfirmationMarkStore(context),
        elapsedRealtimeMs,
        bootCount
    )

    fun begin(place: PlaceReminder): ExitBeginResult = tracker.begin(place)

    fun hasPending(place: PlaceReminder): Boolean = tracker.pendingMark(place) != null

    fun dueAtMs(place: PlaceReminder): Long? = tracker.dueAtMs(place)

    fun isDue(place: PlaceReminder): Boolean = tracker.isDue(place)

    fun cancel(place: PlaceReminder) = tracker.cancel(place)
}

private class PreferenceExitConfirmationMarkStore(context: Context) : TransitionNotificationMarkStore {
    private val prefs = context.getSharedPreferences("exit-confirmation-state", Context.MODE_PRIVATE)

    override fun read(): Map<String, TransitionNotificationMark> =
        prefs.all.mapNotNull { (key, value) ->
            TransitionNotificationMarkCodec.decode(value as? String)?.let { key to it }
        }.toMap()

    override fun write(marks: Map<String, TransitionNotificationMark>) {
        val editor = prefs.edit().clear()
        marks.forEach { (key, mark) ->
            editor.putString(key, TransitionNotificationMarkCodec.encode(mark))
        }
        editor.apply()
    }
}

object ExitRecheckScheduler {
    fun schedule(context: Context, place: PlaceReminder, triggerAtElapsedRealtimeMs: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        try {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAtElapsedRealtimeMs,
                pendingIntent(context, place.id)
            )
        } catch (_: Exception) {
            // If the recheck cannot be scheduled the pending mark goes stale and
            // the next exit observation replaces it (see ExitConfirmationTracker).
        }
    }

    private fun pendingIntent(context: Context, placeId: String): PendingIntent {
        val intent = Intent(context, ProximityReceiver::class.java).apply {
            action = GeofenceScheduler.ACTION_EXIT_RECHECK
            data = Uri.parse("tsuitara://place/$placeId/exit-recheck")
            putExtra(GeofenceScheduler.EXTRA_PLACE_ID, placeId)
        }
        return PendingIntent.getBroadcast(
            context,
            placeId.hashCode(),
            intent,
            ProximityPendingIntentFlags.forBroadcast()
        )
    }
}
