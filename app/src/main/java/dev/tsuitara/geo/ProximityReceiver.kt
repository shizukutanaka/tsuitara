package dev.tsuitara.geo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.SystemClock
import dev.tsuitara.data.GeofencePlanner
import dev.tsuitara.data.PlaceReminder
import dev.tsuitara.data.ReminderStore

class ProximityReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == GeofenceScheduler.ACTION_ROTATION) {
            val entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false)
            if (!entering) {
                GeofenceScheduler(context).refresh(ReminderStore(context).load())
            }
            return
        }
        if (intent.action == GeofenceScheduler.ACTION_EXIT_RECHECK) {
            handleExitRecheck(context, intent)
            return
        }
        if (intent.action != GeofenceScheduler.ACTION_PROXIMITY) return
        val placeId = intent.getStringExtra(GeofenceScheduler.EXTRA_PLACE_ID) ?: return
        val entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, true)
        val store = ReminderStore(context)
        val place = store.load().firstOrNull { it.id == placeId } ?: return
        if (TransitionObservation.isRepeatedState(place.lastObservedInside, entering)) return
        store.updateObservedInside(place.id, entering)
        val exitState = ExitConfirmationState(context)
        if (entering) exitState.cancel(place)
        if (place.paused || !GeofencePlanner.shouldNotify(place.trigger, entering)) return
        if (!entering) {
            // Hold the exit notification for the confirmation window: a GPS
            // jitter exit is normally cancelled by an enter long before the
            // recheck runs. Only a still-standing exit notifies.
            if (exitState.begin(place) == ExitBeginResult.STARTED) {
                ExitRecheckScheduler.schedule(
                    context,
                    place,
                    SystemClock.elapsedRealtime() + ExitConfirmation.CONFIRM_WINDOW_MS
                )
            }
            return
        }
        notifyTransition(context, place, entering)
    }

    private fun handleExitRecheck(context: Context, intent: Intent) {
        val placeId = intent.getStringExtra(GeofenceScheduler.EXTRA_PLACE_ID) ?: return
        val store = ReminderStore(context)
        val place = store.load().firstOrNull { it.id == placeId } ?: return
        val exitState = ExitConfirmationState(context)
        if (!exitState.hasPending(place)) return
        if (!exitState.isDue(place)) {
            // Fired early: re-arm for the original due time.
            val dueAt = exitState.dueAtMs(place) ?: return
            ExitRecheckScheduler.schedule(context, place, dueAt)
            return
        }
        exitState.cancel(place)
        if (place.lastObservedInside != false) return
        if (place.paused || !GeofencePlanner.shouldNotify(place.trigger, false)) return
        notifyTransition(context, place, entering = false)
    }

    private fun notifyTransition(context: Context, place: PlaceReminder, entering: Boolean) {
        val transitionState = TransitionNotificationState(context)
        if (!transitionState.allows(place, entering)) return
        NotificationHelper(context).sendTransition(place, entering)
        transitionState.markNotified(place, entering)
    }
}
