package dev.tsuitara.geo

import dev.tsuitara.data.GeofencePlan
import dev.tsuitara.data.GeofencePlanner
import dev.tsuitara.data.PlaceReminder

data class RegistrationReport(
    val plan: GeofencePlan,
    val failedIds: List<String>,
    val missingPermission: Boolean
)

class GeofenceRefreshController(
    private val proximityRegistrations: ProximityRegistrationPort,
    private val signatureStore: RegisteredSignaturePort
) {
    fun refresh(places: List<PlaceReminder>, force: Boolean = false): RegistrationReport {
        val plan = GeofencePlanner.build(places)
        val stored = signatureStore.read()
        val previous = if (force) emptyMap() else stored
        val desired = plan.monitorable.associate { it.id to placeSignature(it) }
        if (force && stored.isNotEmpty()) {
            signatureStore.write(emptyMap(), synchronous = true)
        }
        stored.keys.filter { force || desired[it] != stored[it] }.forEach { proximityRegistrations.remove(it) }

        val failed = mutableListOf<String>()
        var missingPermission = false
        val registered = mutableMapOf<String, String>()
        if (!force) {
            desired.forEach { (id, signature) ->
                if (previous[id] == signature) registered[id] = signature
            }
        }
        plan.monitorable.forEach { place ->
            val signature = desired.getValue(place.id)
            if (!force && previous[place.id] == signature) return@forEach
            try {
                proximityRegistrations.add(place)
                registered[place.id] = signature
            } catch (_: SecurityException) {
                missingPermission = true
                failed.add(place.id)
            } catch (_: Exception) {
                failed.add(place.id)
            }
        }
        signatureStore.write(registered, synchronous = force)
        return RegistrationReport(plan, failed, missingPermission)
    }

    private fun placeSignature(place: PlaceReminder): String = listOf(
        place.latitude.toBits(),
        place.longitude.toBits(),
        place.radiusMeters.toBits(),
        place.trigger.wireName
    ).joinToString(":")
}
