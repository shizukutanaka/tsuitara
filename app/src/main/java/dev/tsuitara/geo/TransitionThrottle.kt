package dev.tsuitara.geo

object TransitionThrottle {
    const val SUPPRESSION_WINDOW_MS = 300_000L

    fun allows(lastNotifiedAtMs: Long?, nowMs: Long): Boolean {
        if (lastNotifiedAtMs == null) return true
        return nowMs - lastNotifiedAtMs >= SUPPRESSION_WINDOW_MS
    }

    fun key(placeId: String, entering: Boolean): String =
        (if (entering) "enter" else "exit") + ":" + placeId
}
