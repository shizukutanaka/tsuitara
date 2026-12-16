package dev.tsuitara.data

data class LocationReference(
    val latitude: Double,
    val longitude: Double
)

data class RotationFence(
    val centerLatitude: Double,
    val centerLongitude: Double,
    val radiusMeters: Float
) {
    fun signature(): String = listOf(
        centerLatitude.toBits(),
        centerLongitude.toBits(),
        radiusMeters.toBits()
    ).joinToString(":")
}

data class GeofencePlan(
    val monitorable: List<PlaceReminder>,
    val overflow: List<PlaceReminder>,
    val limit: Int,
    val rotationFence: RotationFence? = null
)

object GeofencePlanner {
    const val DEFAULT_LIMIT = 100
    const val ROTATION_RADIUS_METERS = 2_000f

    fun build(
        places: List<PlaceReminder>,
        limit: Int = DEFAULT_LIMIT,
        reference: LocationReference? = null
    ): GeofencePlan {
        val active = places.filter { !it.paused }
        if (active.size <= limit) {
            return GeofencePlan(
                active.sortedByDescending { it.updatedAtEpochMs },
                emptyList(),
                limit
            )
        }

        val validReference = reference?.takeIf {
            it.latitude.isFinite() && it.longitude.isFinite() &&
                DistanceMath.validLatitude(it.latitude) && DistanceMath.validLongitude(it.longitude)
        }
        val sorted = if (validReference == null) {
            active.sortedByDescending { it.updatedAtEpochMs }
        } else {
            active.sortedWith(
                compareBy<PlaceReminder> {
                    DistanceMath.haversineMeters(
                        validReference.latitude,
                        validReference.longitude,
                        it.latitude,
                        it.longitude
                    )
                }.thenByDescending { it.updatedAtEpochMs }
            )
        }

        val rotationFence = if (validReference != null && limit > 1) {
            RotationFence(validReference.latitude, validReference.longitude, ROTATION_RADIUS_METERS)
        } else {
            null
        }
        val placeSlots = if (rotationFence == null) limit else limit - 1
        return GeofencePlan(
            sorted.take(placeSlots),
            sorted.drop(placeSlots),
            limit,
            rotationFence
        )
    }

    fun shouldNotify(trigger: TriggerKind, entering: Boolean): Boolean =
        if (entering) trigger.firesOnEnter() else trigger.firesOnExit()
}
