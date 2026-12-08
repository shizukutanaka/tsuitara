package dev.tsuitara.geo

import android.content.Context

class TransitionNotificationState(context: Context) {
    private val prefs = context.getSharedPreferences("transition-notification-state", Context.MODE_PRIVATE)

    fun lastNotifiedAtMs(placeId: String, entering: Boolean): Long? {
        pruneExpired(System.currentTimeMillis())
        return prefs.getLong(TransitionThrottle.key(placeId, entering), -1L).takeIf { it >= 0L }
    }

    fun markNotified(placeId: String, entering: Boolean, nowMs: Long) {
        pruneExpired(nowMs)
        prefs.edit()
            .putLong(TransitionThrottle.key(placeId, entering), nowMs)
            .apply()
    }

    private fun pruneExpired(nowMs: Long) {
        val staleKeys = prefs.all.mapNotNull { (key, value) ->
            val timestamp = value as? Long
            if (timestamp == null || TransitionThrottle.allows(timestamp, nowMs)) key else null
        }
        if (staleKeys.isEmpty()) return
        val editor = prefs.edit()
        staleKeys.forEach { editor.remove(it) }
        editor.apply()
    }
}
