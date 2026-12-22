package dev.tsuitara.data

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.UUID

class ReminderStore internal constructor(private val file: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "tsuitara-reminders.json"))

    private val unreadableBackupFile = File(file.absolutePath + ".unreadable")

    private data class StoredData(
        val places: List<PlaceReminder>,
        val errors: List<String>,
        val bytesToPreserve: ByteArray?,
        val sourceReadFailed: Boolean
    )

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

    private fun readError(error: Exception): String =
        "saved data could not be read: ${error.message ?: error.javaClass.simpleName}"

    private fun readStoredData(): StoredData {
        if (!file.exists()) {
            return StoredData(emptyList(), emptyList(), null, sourceReadFailed = false)
        }
        val bytes = try {
            file.readBytes()
        } catch (error: Exception) {
            return StoredData(emptyList(), listOf(readError(error)), null, sourceReadFailed = true)
        }
        return try {
            val outcome = ReminderCodec.importStoredJson(ReminderCodec.decodeUtf8Strict(bytes))
            StoredData(
                places = outcome.places,
                errors = outcome.errors,
                bytesToPreserve = if (outcome.errors.isEmpty()) null else bytes,
                sourceReadFailed = false
            )
        } catch (error: Exception) {
            StoredData(emptyList(), listOf(readError(error)), bytes, sourceReadFailed = false)
        }
    }

    private fun readAndRecord(): StoredData {
        val stored = readStoredData()
        lastLoadErrors = stored.errors
        return stored
    }

    private fun writeAll(places: List<PlaceReminder>, stored: StoredData) {
        if (stored.sourceReadFailed) {
            throw IOException("saved data exists but could not be read; refusing to overwrite it")
        }
        stored.bytesToPreserve?.let { AtomicFileWrite.writeBytes(unreadableBackupFile, it) }
        val normalized = places.map { it.normalized() }.filter { it.isValid() }
        AtomicFileWrite.writeText(file, ReminderCodec.exportJson(normalized, System.currentTimeMillis()))
    }

    @Synchronized
    fun load(): List<PlaceReminder> = readAndRecord().places

    @Synchronized
    fun replaceAll(places: List<PlaceReminder>) {
        writeAll(places, readAndRecord())
    }

    @Synchronized
    fun upsert(place: PlaceReminder): PlaceReminder {
        val now = System.currentTimeMillis()
        val fixed = place.normalized().copy(updatedAtEpochMs = now)
        val stored = readAndRecord()
        val current = stored.places.toMutableList()
        val index = current.indexOfFirst { it.id == fixed.id }
        if (index >= 0) current[index] = fixed else current.add(fixed.copy(createdAtEpochMs = now))
        writeAll(current, stored)
        return fixed
    }

    @Synchronized
    fun delete(id: String) {
        val stored = readAndRecord()
        writeAll(stored.places.filterNot { it.id == id }, stored)
    }

    @Synchronized
    fun setPaused(id: String, paused: Boolean) {
        val now = System.currentTimeMillis()
        val stored = readAndRecord()
        writeAll(stored.places.map {
            if (it.id == id) it.withPaused(paused, now) else it
        }, stored)
    }

    @Synchronized
    fun updateObservedInside(id: String, inside: Boolean) {
        val stored = readAndRecord()
        writeAll(stored.places.map {
            if (it.id == id) it.copy(lastObservedInside = inside) else it
        }, stored)
    }

    @Synchronized
    fun exportJson(): String = ReminderCodec.exportJson(load(), System.currentTimeMillis())

    @Synchronized
    fun importJson(json: String): ImportOutcome {
        val outcome = ReminderCodec.importJson(json)
        if (outcome.places.isNotEmpty()) {
            val stored = readAndRecord()
            writeAll(ReminderCodec.mergePlaces(stored.places, outcome.places), stored)
        }
        return outcome
    }

    fun newMemo(text: String): MemoItem = MemoItem(
        id = UUID.randomUUID().toString(),
        text = text,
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
