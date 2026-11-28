package dev.tsuitara.geo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.tsuitara.data.ReminderStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        GeofenceScheduler(context).refresh(ReminderStore(context).load(), force = true)
    }
}
