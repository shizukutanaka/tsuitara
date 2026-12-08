package dev.tsuitara.data

import android.content.Context
import java.io.File
import java.util.UUID

class ReminderStore(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "tsuitara-reminders.json")

    @Synchronized
    fun load(): List<PlaceReminder> {
        if (!file.exists()) return emptyList()
        return try {
            ReminderCodec.importStoredJson(file.readText(Charsets.UTF_8)).places
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun replaceAll(places: List<PlaceReminder>) {
        val normalized = places.map { it.normalized() }.filter { it.isValid() }
        file.writeText(ReminderCodec.exportJson(normalized, System.currentTimeMillis()), Charsets.UTF_8)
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
            if (it.id == id) it.copy(paused = paused, updatedAtEpochMs = now) else it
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
