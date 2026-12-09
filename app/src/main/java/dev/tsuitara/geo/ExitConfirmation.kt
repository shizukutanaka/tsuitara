package dev.tsuitara.geo

import dev.tsuitara.data.PlaceReminder

/**
 * Exit notifications are held for a confirmation window before they are sent.
 * A proximity exit fired by GPS jitter near the boundary is usually followed
 * by an enter within seconds; only an exit that is still in effect when the
 * window elapses (and was never cancelled by an enter) may notify. Enter
 * notifications are never delayed.
 */
object ExitConfirmation {
    const val CONFIRM_WINDOW_MS = 180_000L

    fun key(place: PlaceReminder): String =
        "exit:v1:" + place.shapeSignature() + ":" + place.id
}

enum class ExitBeginResult { STARTED, ALREADY_PENDING }

class ExitConfirmationTracker(
    private val store: TransitionNotificationMarkStore,
    private val elapsedRealtimeMs: () -> Long,
    private val bootCount: () -> Int
) {
    fun begin(place: PlaceReminder): ExitBeginResult {
        val nowMs = elapsedRealtimeMs()
        val active = activeMarks(nowMs)
        val key = ExitConfirmation.key(place)
        val existing = active[key]
        // A pending mark that is already past due is stale (its recheck never
        // ran, e.g. the alarm was lost); replace it instead of deferring forever.
        if (existing != null && nowMs - existing.elapsedRealtimeMs < ExitConfirmation.CONFIRM_WINDOW_MS) {
            return ExitBeginResult.ALREADY_PENDING
        }
        store.write(active + (key to TransitionNotificationMark(nowMs, bootCount())))
        return ExitBeginResult.STARTED
    }

    fun pendingMark(place: PlaceReminder): TransitionNotificationMark? =
        activeMarks(elapsedRealtimeMs())[ExitConfirmation.key(place)]

    fun dueAtMs(place: PlaceReminder): Long? =
        pendingMark(place)?.let { it.elapsedRealtimeMs + ExitConfirmation.CONFIRM_WINDOW_MS }

    fun isDue(place: PlaceReminder): Boolean {
        val mark = pendingMark(place) ?: return false
        return elapsedRealtimeMs() - mark.elapsedRealtimeMs >= ExitConfirmation.CONFIRM_WINDOW_MS
    }

    fun cancel(place: PlaceReminder) {
        val active = activeMarks(elapsedRealtimeMs())
        val key = ExitConfirmation.key(place)
        if (active.containsKey(key)) store.write(active - key)
    }

    private fun activeMarks(nowMs: Long): Map<String, TransitionNotificationMark> {
        val currentBootCount = bootCount()
        val stored = store.read()
        val active = stored.filterValues { mark ->
            mark.bootCount == currentBootCount && mark.elapsedRealtimeMs <= nowMs
        }
        if (active.size != stored.size) store.write(active)
        return active
    }
}
