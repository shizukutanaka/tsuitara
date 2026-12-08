package dev.tsuitara.geo

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

class TransitionNotificationState(context: Context) {
    private val limiter = TransitionNotificationLimiter(
        PreferenceTransitionNotificationMarkStore(context),
        { SystemClock.elapsedRealtime() },
        {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.BOOT_COUNT,
                -1
            )
        }
    )

    fun allows(placeId: String, entering: Boolean): Boolean = limiter.allows(placeId, entering)

    fun markNotified(placeId: String, entering: Boolean) = limiter.markNotified(placeId, entering)
}

private class PreferenceTransitionNotificationMarkStore(context: Context) : TransitionNotificationMarkStore {
    private val prefs = context.getSharedPreferences("transition-notification-state", Context.MODE_PRIVATE)

    init {
        val validMarks = read()
        if (validMarks.size != prefs.all.size) write(validMarks)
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
