package dev.tsuitara.geo

import android.app.PendingIntent

object ProximityPendingIntentFlags {
    fun forBroadcast(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
}
