package dev.tsuitara.geo

import dev.tsuitara.data.PlaceReminder

data class NotificationKey(val tag: String, val id: Int)

object NotificationKeys {
    private const val TEST_ID = 100000
    private const val ENTER_ID = 200000
    private const val EXIT_ID = 300000

    fun test(place: PlaceReminder): NotificationKey = NotificationKey(place.id, TEST_ID)

    fun transition(place: PlaceReminder, entering: Boolean): NotificationKey =
        NotificationKey(place.id, if (entering) ENTER_ID else EXIT_ID)
}
