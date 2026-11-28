package dev.tsuitara.geo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.tsuitara.MainActivity
import dev.tsuitara.R
import dev.tsuitara.data.PlaceReminder

class NotificationHelper(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        createChannel()
    }

    fun sendTest(place: PlaceReminder) {
        show(place, context.getString(R.string.test_notification_title, place.name), TEST_OFFSET)
    }

    fun sendTransition(place: PlaceReminder, entering: Boolean) {
        val title = context.getString(
            if (entering) R.string.arrived_title else R.string.left_title,
            place.name
        )
        show(place, title, if (entering) ENTER_OFFSET else EXIT_OFFSET)
    }

    private fun show(place: PlaceReminder, title: String, offset: Int) {
        createChannel()
        val memoText = place.memos.joinToString("\n") { it.text }
            .ifBlank { context.getString(R.string.memo_fallback) }
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(memoText)
            .setStyle(Notification.BigTextStyle().bigText(memoText))
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        manager.notify(place.id.hashCode() + offset, notification)
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.channel_name),
            NotificationManager.IMPORTANCE_HIGH
        )
        channel.description = context.getString(R.string.channel_description)
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "place-reminders"
        private const val TEST_OFFSET = 100000
        private const val ENTER_OFFSET = 200000
        private const val EXIT_OFFSET = 300000
    }
}
