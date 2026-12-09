package dev.tsuitara.geo

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import dev.tsuitara.data.PlaceReminder

class GeofenceScheduler(context: Context) {
    private val controller = GeofenceRefreshController(
        AndroidProximityRegistrationPort(context),
        PreferenceRegisteredSignaturePort(context)
    )

    fun refresh(places: List<PlaceReminder>, force: Boolean = false): RegistrationReport =
        controller.refresh(places, force)

    companion object {
        const val ACTION_PROXIMITY = "dev.tsuitara.action.PROXIMITY"
        const val ACTION_EXIT_RECHECK = "dev.tsuitara.action.EXIT_RECHECK"
        const val EXTRA_PLACE_ID = "dev.tsuitara.extra.PLACE_ID"
    }
}

private class AndroidProximityRegistrationPort(private val context: Context) : ProximityRegistrationPort {
    private val locationManager = context.getSystemService(LocationManager::class.java)

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun add(place: PlaceReminder) {
        locationManager.addProximityAlert(
            place.latitude,
            place.longitude,
            place.radiusMeters,
            -1L,
            pendingIntent(place.id)
        )
    }

    @Suppress("DEPRECATION")
    override fun remove(placeId: String) {
        val intent = pendingIntent(placeId)
        try {
            locationManager.removeProximityAlert(intent)
        } catch (_: Exception) {
        }
        intent.cancel()
    }

    private fun pendingIntent(placeId: String): PendingIntent {
        val intent = Intent(context, ProximityReceiver::class.java).apply {
            action = GeofenceScheduler.ACTION_PROXIMITY
            data = Uri.parse("tsuitara://place/$placeId")
            putExtra(GeofenceScheduler.EXTRA_PLACE_ID, placeId)
        }
        return PendingIntent.getBroadcast(
            context,
            placeId.hashCode(),
            intent,
            ProximityPendingIntentFlags.forBroadcast()
        )
    }
}

private class PreferenceRegisteredSignaturePort(context: Context) : RegisteredSignaturePort {
    private val prefs = context.getSharedPreferences("geofence-state", Context.MODE_PRIVATE)

    override fun read(): Map<String, String> =
        RegisteredSignatureCodec.decode(prefs.getStringSet(KEY_ACTIVE_SIGNATURES, emptySet()).orEmpty())

    override fun write(signatures: Map<String, String>, synchronous: Boolean) {
        val editor = prefs.edit()
            .putStringSet(
                KEY_ACTIVE_SIGNATURES,
                signatures.map { (id, signature) -> RegisteredSignatureCodec.encode(id, signature) }.toSet()
            )
        if (synchronous) editor.commit() else editor.apply()
    }

    companion object {
        private const val KEY_ACTIVE_SIGNATURES = "active_signatures"
    }
}
