package dev.tsuitara.geo

import dev.tsuitara.data.GeofencePlan
import dev.tsuitara.data.GeofencePlanner
import dev.tsuitara.data.LocationReference
import dev.tsuitara.data.PlaceReminder

data class RegistrationReport(
    val plan: GeofencePlan,
    val failedIds: List<String>,
    val missingPermission: Boolean
)

class GeofenceRefreshController(
    private val proximityRegistrations: ProximityRegistrationPort,
    private val signatureStore: RegisteredSignaturePort,
    private val limit: Int = GeofencePlanner.DEFAULT_LIMIT
) {
    fun refresh(
        places: List<PlaceReminder>,
        force: Boolean = false,
        reference: LocationReference? = null
    ): RegistrationReport {
        val plan = GeofencePlanner.build(places, limit = limit, reference = reference)
        val stored = signatureStore.read()
        val previous = if (force) emptyMap() else stored
        val desired = plan.monitorable.associate { it.id to placeSignature(it) }
        if (force && (stored.isNotEmpty() || signatureStore.readRotationSignature() != null)) {
            signatureStore.write(emptyMap(), synchronous = true)
            signatureStore.writeRotationSignature(null, synchronous = true)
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
        syncRotationFence(plan, force, failed) { missingPermission = true }
        return RegistrationReport(plan, failed, missingPermission)
    }

    private fun syncRotationFence(
        plan: GeofencePlan,
        force: Boolean,
        failed: MutableList<String>,
        markMissingPermission: () -> Unit
    ) {
        val fence = plan.rotationFence
        val storedSignature = signatureStore.readRotationSignature()
        if (fence == null) {
            if (force || storedSignature != null) {
                proximityRegistrations.removeRotationFence()
                signatureStore.writeRotationSignature(null, synchronous = force)
            }
            return
        }

        val signature = fence.signature()
        if (!force && storedSignature == signature) return
        proximityRegistrations.removeRotationFence()
        try {
            proximityRegistrations.addRotationFence(fence)
            signatureStore.writeRotationSignature(signature, synchronous = force)
        } catch (_: SecurityException) {
            markMissingPermission()
            failed.add(ROTATION_FAILURE_ID)
            signatureStore.writeRotationSignature(null, synchronous = force)
        } catch (_: Exception) {
            failed.add(ROTATION_FAILURE_ID)
            signatureStore.writeRotationSignature(null, synchronous = force)
        }
    }

    private fun placeSignature(place: PlaceReminder): String = listOf(
        place.latitude.toBits(),
        place.longitude.toBits(),
        place.radiusMeters.toBits(),
        place.trigger.wireName
    ).joinToString(":")

    companion object {
        const val ROTATION_FAILURE_ID = "tsuitara.rotation"
    }
}
