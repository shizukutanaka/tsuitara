package dev.tsuitara.geo

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import dev.tsuitara.data.GeofencePlan
import dev.tsuitara.data.GeofencePlanner
import dev.tsuitara.data.PlaceReminder

data class RegistrationReport(
    val plan: GeofencePlan,
    val failedIds: List<String>,
    val missingPermission: Boolean
)

class GeofenceScheduler(private val context: Context) {
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private val prefs = context.getSharedPreferences("geofence-state", Context.MODE_PRIVATE)

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun refresh(places: List<PlaceReminder>, force: Boolean = false): RegistrationReport {
        val plan = GeofencePlanner.build(places)
        val stored = readRegisteredSignatures()
        val previous = if (force) emptyMap() else stored
        val desired = plan.monitorable.associate { it.id to placeSignature(it) }
        stored.keys.filter { force || desired[it] != stored[it] }.forEach { removeAlert(it) }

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
                locationManager.addProximityAlert(
                    place.latitude,
                    place.longitude,
                    place.radiusMeters,
                    -1L,
                    pendingIntent(place.id)
                )
                registered[place.id] = signature
            } catch (_: SecurityException) {
                missingPermission = true
                failed.add(place.id)
            } catch (_: Exception) {
                failed.add(place.id)
            }
        }
        writeRegisteredSignatures(registered)
        return RegistrationReport(plan, failed, missingPermission)
    }

    @Suppress("DEPRECATION")
    private fun removeAlert(id: String) {
        val intent = pendingIntent(id)
        try {
            locationManager.removeProximityAlert(intent)
        } catch (_: Exception) {
        }
        intent.cancel()
    }

    private fun pendingIntent(placeId: String): PendingIntent {
        val intent = Intent(context, ProximityReceiver::class.java).apply {
            action = ACTION_PROXIMITY
            data = Uri.parse("tsuitara://place/$placeId")
            putExtra(EXTRA_PLACE_ID, placeId)
        }
        return PendingIntent.getBroadcast(
            context,
            placeId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun placeSignature(place: PlaceReminder): String = listOf(
        place.latitude.toBits(),
        place.longitude.toBits(),
        place.radiusMeters.toBits(),
        place.trigger.wireName
    ).joinToString(":")

    private fun readRegisteredSignatures(): Map<String, String> =
        prefs.getStringSet(KEY_ACTIVE_SIGNATURES, emptySet()).orEmpty().mapNotNull { entry ->
            val separator = entry.indexOf('|')
            if (separator <= 0) null else entry.substring(0, separator) to entry.substring(separator + 1)
        }.toMap()

    private fun writeRegisteredSignatures(signatures: Map<String, String>) {
        prefs.edit()
            .putStringSet(KEY_ACTIVE_SIGNATURES, signatures.map { (id, signature) -> "$id|$signature" }.toSet())
            .apply()
    }

    companion object {
        const val ACTION_PROXIMITY = "dev.tsuitara.action.PROXIMITY"
        const val EXTRA_PLACE_ID = "dev.tsuitara.extra.PLACE_ID"
        private const val KEY_ACTIVE_SIGNATURES = "active_signatures"
    }
}
