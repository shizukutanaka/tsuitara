package dev.tsuitara.geo

object TransitionThrottle {
    const val SUPPRESSION_WINDOW_MS = 300_000L

    fun allows(lastNotifiedAtMs: Long?, nowMs: Long): Boolean {
        if (lastNotifiedAtMs == null) return true
        return nowMs - lastNotifiedAtMs >= SUPPRESSION_WINDOW_MS
    }

    fun key(placeId: String, entering: Boolean): String =
        (if (entering) "enter" else "exit") + ":" + placeId

    fun migrateLegacyWallClockMark(
        lastNotifiedAtWallClockMs: Long,
        nowWallClockMs: Long,
        nowElapsedRealtimeMs: Long,
        bootCount: Int
    ): TransitionNotificationMark? {
        val ageMs = nowWallClockMs - lastNotifiedAtWallClockMs
        if (ageMs < 0L || ageMs >= SUPPRESSION_WINDOW_MS || ageMs > nowElapsedRealtimeMs) return null
        return TransitionNotificationMark(nowElapsedRealtimeMs - ageMs, bootCount)
    }
}

object TransitionObservation {
    fun isRepeatedState(lastObservedInside: Boolean?, entering: Boolean): Boolean =
        lastObservedInside == entering
}

data class TransitionNotificationMark(
    val elapsedRealtimeMs: Long,
    val bootCount: Int
)

object TransitionNotificationMarkCodec {
    fun encode(mark: TransitionNotificationMark): String =
        mark.bootCount.toString() + ":" + mark.elapsedRealtimeMs.toString()

    fun decode(value: String?): TransitionNotificationMark? {
        if (value == null) return null
        val separator = value.indexOf(':')
        if (separator <= 0 || separator != value.lastIndexOf(':') || separator == value.lastIndex) return null
        val bootCount = value.substring(0, separator).toIntOrNull() ?: return null
        val elapsedRealtimeMs = value.substring(separator + 1).toLongOrNull() ?: return null
        if (elapsedRealtimeMs < 0L) return null
        return TransitionNotificationMark(elapsedRealtimeMs, bootCount)
    }
}

interface TransitionNotificationMarkStore {
    fun read(): Map<String, TransitionNotificationMark>
    fun write(marks: Map<String, TransitionNotificationMark>)
}

class TransitionNotificationLimiter(
    private val store: TransitionNotificationMarkStore,
    private val elapsedRealtimeMs: () -> Long,
    private val bootCount: () -> Int
) {
    fun allows(placeId: String, entering: Boolean): Boolean {
        val nowMs = elapsedRealtimeMs()
        val active = pruneExpired(nowMs)
        return TransitionThrottle.allows(active[TransitionThrottle.key(placeId, entering)]?.elapsedRealtimeMs, nowMs)
    }

    fun markNotified(placeId: String, entering: Boolean) {
        val nowMs = elapsedRealtimeMs()
        val active = pruneExpired(nowMs)
        store.write(
            active + (TransitionThrottle.key(placeId, entering) to TransitionNotificationMark(nowMs, bootCount()))
        )
    }

    private fun pruneExpired(nowMs: Long): Map<String, TransitionNotificationMark> {
        val currentBootCount = bootCount()
        val stored = store.read()
        val active = stored.filterValues { mark ->
            mark.bootCount == currentBootCount &&
                mark.elapsedRealtimeMs <= nowMs &&
                !TransitionThrottle.allows(mark.elapsedRealtimeMs, nowMs)
        }
        if (active.size != stored.size) store.write(active)
        return active
    }
}
