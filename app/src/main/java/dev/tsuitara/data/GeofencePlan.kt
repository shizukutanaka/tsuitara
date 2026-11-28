package dev.tsuitara.data

data class GeofencePlan(
    val monitorable: List<PlaceReminder>,
    val overflow: List<PlaceReminder>,
    val limit: Int
)

object GeofencePlanner {
    const val DEFAULT_LIMIT = 100

    fun build(places: List<PlaceReminder>, limit: Int = DEFAULT_LIMIT): GeofencePlan {
        val active = places.filter { !it.paused }.sortedByDescending { it.updatedAtEpochMs }
        return if (active.size <= limit) {
            GeofencePlan(active, emptyList(), limit)
        } else {
            GeofencePlan(active.take(limit), active.drop(limit), limit)
        }
    }

    fun shouldNotify(trigger: TriggerKind, entering: Boolean): Boolean =
        if (entering) trigger.firesOnEnter() else trigger.firesOnExit()
}
