package dev.tsuitara.geo

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import dev.tsuitara.data.LocationReference
import dev.tsuitara.data.PlaceReminder
import dev.tsuitara.data.RotationFence

class GeofenceScheduler(context: Context) {
    private val controller = GeofenceRefreshController(
        AndroidProximityRegistrationPort(context),
        PreferenceRegisteredSignaturePort(context)
    )
    private val locationReferenceReader = AndroidLocationReferenceReader(context)

    fun refresh(places: List<PlaceReminder>, force: Boolean = false): RegistrationReport =
        controller.refresh(places, force, locationReferenceReader.read())

    companion object {
        const val ACTION_PROXIMITY = "dev.tsuitara.action.PROXIMITY"
        const val ACTION_ROTATION = "dev.tsuitara.action.ROTATION"
        const val ACTION_EXIT_RECHECK = "dev.tsuitara.action.EXIT_RECHECK"
        const val EXTRA_PLACE_ID = "dev.tsuitara.extra.PLACE_ID"
    }
}

private class AndroidLocationReferenceReader(private val context: Context) {
    private val locationManager = context.getSystemService(LocationManager::class.java)

    @SuppressLint("MissingPermission")
    fun read(): LocationReference? {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val location = try {
            locationManager.getProviders(true).mapNotNull { provider ->
                try {
                    locationManager.getLastKnownLocation(provider)
                } catch (_: SecurityException) {
                    null
                }
            }.maxByOrNull { it.time }
        } catch (_: Exception) {
            null
        } ?: return null
        return LocationReference(location.latitude, location.longitude)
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

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun addRotationFence(fence: RotationFence) {
        locationManager.addProximityAlert(
            fence.centerLatitude,
            fence.centerLongitude,
            fence.radiusMeters,
            -1L,
            rotationPendingIntent()
        )
    }

    @Suppress("DEPRECATION")
    override fun removeRotationFence() {
        val intent = rotationPendingIntent()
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

    private fun rotationPendingIntent(): PendingIntent {
        val intent = Intent(context, ProximityReceiver::class.java).apply {
            action = GeofenceScheduler.ACTION_ROTATION
            data = Uri.parse("tsuitara://rotation")
        }
        return PendingIntent.getBroadcast(
            context,
            ROTATION_REQUEST_CODE,
            intent,
            ProximityPendingIntentFlags.forBroadcast()
        )
    }

    companion object {
        private const val ROTATION_REQUEST_CODE = 0x54A1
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

    override fun readRotationSignature(): String? = prefs.getString(KEY_ROTATION_SIGNATURE, null)

    override fun writeRotationSignature(signature: String?, synchronous: Boolean) {
        val editor = prefs.edit()
        if (signature == null) editor.remove(KEY_ROTATION_SIGNATURE) else editor.putString(KEY_ROTATION_SIGNATURE, signature)
        if (synchronous) editor.commit() else editor.apply()
    }

    companion object {
        private const val KEY_ACTIVE_SIGNATURES = "active_signatures"
        private const val KEY_ROTATION_SIGNATURE = "rotation_signature"
    }
}
