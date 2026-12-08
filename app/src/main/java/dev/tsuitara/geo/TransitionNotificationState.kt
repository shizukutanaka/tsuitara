package dev.tsuitara.geo

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dev.tsuitara.data.PlaceReminder

class TransitionNotificationState(context: Context) {
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() }
    private val bootCount: () -> Int = {
        Settings.Global.getInt(
            context.contentResolver,
            Settings.Global.BOOT_COUNT,
            -1
        )
    }
    private val limiter = TransitionNotificationLimiter(
        PreferenceTransitionNotificationMarkStore(context, elapsedRealtimeMs, bootCount),
        elapsedRealtimeMs,
        bootCount
    )

    fun allows(place: PlaceReminder, entering: Boolean): Boolean = limiter.allows(place, entering)

    fun markNotified(place: PlaceReminder, entering: Boolean) = limiter.markNotified(place, entering)
}

private class PreferenceTransitionNotificationMarkStore(
    context: Context,
    private val elapsedRealtimeMs: () -> Long,
    private val bootCount: () -> Int
) : TransitionNotificationMarkStore {
    private val prefs = context.getSharedPreferences("transition-notification-state", Context.MODE_PRIVATE)

    init {
        val validMarks = read()
        if (validMarks.size != prefs.all.size) {
            val nowWallClockMs = System.currentTimeMillis()
            val nowElapsedRealtimeMs = elapsedRealtimeMs()
            val currentBootCount = bootCount()
            val migratedMarks = validMarks + prefs.all.mapNotNull { (key, value) ->
                (value as? Long)?.let { lastNotifiedAtWallClockMs ->
                    TransitionThrottle.migrateLegacyWallClockMark(
                        lastNotifiedAtWallClockMs,
                        nowWallClockMs,
                        nowElapsedRealtimeMs,
                        currentBootCount
                    )?.let { key to it }
                }
            }.toMap()
            write(migratedMarks)
        }
    }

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
