package dev.tsuitara.geo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import dev.tsuitara.data.GeofencePlanner
import dev.tsuitara.data.ReminderStore

class ProximityReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != GeofenceScheduler.ACTION_PROXIMITY) return
        val placeId = intent.getStringExtra(GeofenceScheduler.EXTRA_PLACE_ID) ?: return
        val entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, true)
        val store = ReminderStore(context)
        val place = store.load().firstOrNull { it.id == placeId } ?: return
        if (place.paused || !GeofencePlanner.shouldNotify(place.trigger, entering)) return
        val nowMs = System.currentTimeMillis()
        val transitionState = TransitionNotificationState(context)
        if (!TransitionThrottle.allows(transitionState.lastNotifiedAtMs(place.id, entering), nowMs)) return
        NotificationHelper(context).sendTransition(place, entering)
        transitionState.markNotified(place.id, entering, nowMs)
    }
}
