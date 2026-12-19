package dev.tsuitara.data

import android.content.Context
import java.io.File
import java.util.UUID

class ReminderStore(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "tsuitara-reminders.json")

    /**
     * Problems reported by the most recent [load] (for example a duplicated
     * place id that had to be imported as a copy, or saved data that could
     * not be read at all). The user-initiated import path already surfaces
     * its own errors, but stored data is parsed on every load, including
     * from background receivers, so the outcome is kept here for the UI to
     * show instead of being silently dropped.
     */
    @Volatile
    var lastLoadErrors: List<String> = emptyList()
        private set

    @Synchronized
    fun load(): List<PlaceReminder> {
        if (!file.exists()) {
            lastLoadErrors = emptyList()
            return emptyList()
        }
        return try {
            val outcome = ReminderCodec.importStoredJson(ReminderCodec.decodeUtf8Strict(file.readBytes()))
            lastLoadErrors = outcome.errors
            outcome.places
        } catch (error: Exception) {
            lastLoadErrors = listOf(
                "saved data could not be read: ${error.message ?: error.javaClass.simpleName}"
            )
            emptyList()
        }
    }

    @Synchronized
    fun replaceAll(places: List<PlaceReminder>) {
        val normalized = places.map { it.normalized() }.filter { it.isValid() }
        AtomicFileWrite.writeText(file, ReminderCodec.exportJson(normalized, System.currentTimeMillis()))
    }

    @Synchronized
    fun upsert(place: PlaceReminder): PlaceReminder {
        val now = System.currentTimeMillis()
        val fixed = place.normalized().copy(updatedAtEpochMs = now)
        val current = load().toMutableList()
        val index = current.indexOfFirst { it.id == fixed.id }
        if (index >= 0) current[index] = fixed else current.add(fixed.copy(createdAtEpochMs = now))
        replaceAll(current)
        return fixed
    }

    @Synchronized
    fun delete(id: String) {
        replaceAll(load().filterNot { it.id == id })
    }

    @Synchronized
    fun setPaused(id: String, paused: Boolean) {
        val now = System.currentTimeMillis()
        replaceAll(load().map {
            if (it.id == id) it.withPaused(paused, now) else it
        })
    }

    @Synchronized
    fun updateObservedInside(id: String, inside: Boolean) {
        replaceAll(load().map {
            if (it.id == id) it.copy(lastObservedInside = inside) else it
        })
    }

    @Synchronized
    fun exportJson(): String = ReminderCodec.exportJson(load(), System.currentTimeMillis())

    @Synchronized
    fun importJson(json: String): ImportOutcome {
        val outcome = ReminderCodec.importJson(json)
        if (outcome.places.isNotEmpty()) {
            replaceAll(ReminderCodec.mergePlaces(load(), outcome.places))
        }
        return outcome
    }

    fun newMemo(text: String): MemoItem = MemoItem(
        id = UUID.randomUUID().toString(),
        text = text.trim(),
        createdAtEpochMs = System.currentTimeMillis()
    )

    fun newPlace(
        name: String,
        latitude: Double,
        longitude: Double,
        radiusMeters: Float,
        trigger: TriggerKind,
        memos: List<MemoItem> = emptyList()
    ): PlaceReminder {
        val now = System.currentTimeMillis()
        return PlaceReminder(
            id = UUID.randomUUID().toString(),
            name = name,
            latitude = latitude,
            longitude = longitude,
            radiusMeters = radiusMeters,
            trigger = trigger,
            paused = false,
            memos = memos,
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        ).normalized()
    }
}
