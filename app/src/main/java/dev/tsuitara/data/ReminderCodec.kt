package dev.tsuitara.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID

data class ImportOutcome(
    val places: List<PlaceReminder>,
    val errors: List<String>
)

object ReminderCodec {
    const val FORMAT_VERSION = 1
    const val MAX_BACKUP_BYTES = 1024 * 1024
    const val MAX_PLACES = 1000
    const val MAX_MEMOS_PER_PLACE = 100

    private data class ParsedPlace(
        val place: PlaceReminder,
        val errors: List<String>
    )

    fun readUtf8Bounded(input: InputStream, maxBytes: Int = MAX_BACKUP_BYTES): String {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        val output = ByteArrayOutputStream(minOf(maxBytes, 8192))
        val buffer = ByteArray(8192)
        while (true) {
            if (output.size() == maxBytes) {
                if (input.read() >= 0) throw IllegalArgumentException("backup exceeds maximum size")
                break
            }
            val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
            if (read < 0) break
            output.write(buffer, 0, read)
        }
        return decodeUtf8Strict(output.toByteArray())
    }

    fun decodeUtf8Strict(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (error: CharacterCodingException) {
            throw IllegalArgumentException("input is not valid UTF-8", error)
        }
    }

    fun exportJson(places: List<PlaceReminder>, exportedAtEpochMs: Long): String {
        val root = linkedMapOf<String, Any?>(
            "format" to "tsuitara-reminders",
            "version" to FORMAT_VERSION,
            "exportedAtEpochMs" to exportedAtEpochMs,
            "places" to places.map(::placeToJson)
        )
        return MiniJson.stringify(root)
    }

    fun importJson(input: String, nowEpochMs: Long = System.currentTimeMillis()): ImportOutcome =
        importJson(input, nowEpochMs, enforceBackupSizeLimit = true)

    fun importStoredJson(input: String, nowEpochMs: Long = System.currentTimeMillis()): ImportOutcome =
        importJson(input, nowEpochMs, enforceBackupSizeLimit = false)

    private fun importJson(input: String, nowEpochMs: Long, enforceBackupSizeLimit: Boolean): ImportOutcome {
        if (enforceBackupSizeLimit && input.length > MAX_BACKUP_BYTES) {
            return ImportOutcome(emptyList(), listOf("backup exceeds maximum size"))
        }
        val root = try {
            MiniJson.parse(input) as? Map<*, *> ?: return ImportOutcome(emptyList(), listOf("root is not an object"))
        } catch (error: IllegalArgumentException) {
            return ImportOutcome(emptyList(), listOf(error.message ?: "invalid JSON"))
        }
        if (root.string("format") != "tsuitara-reminders") {
            return ImportOutcome(emptyList(), listOf("not a Tsuitara backup"))
        }
        val version = root.long("version") ?: return ImportOutcome(emptyList(), listOf("missing version"))
        if (version != FORMAT_VERSION.toLong()) {
            return ImportOutcome(emptyList(), listOf("unsupported version $version"))
        }
        val rawPlaces = root.list("places") ?: return ImportOutcome(emptyList(), listOf("missing places"))
        val places = mutableListOf<PlaceReminder>()
        val errors = mutableListOf<String>()
        val seenIds = mutableSetOf<String>()
        if (rawPlaces.size > MAX_PLACES) {
            errors.add("too many places; only the first $MAX_PLACES were imported")
        }
        rawPlaces.take(MAX_PLACES).forEachIndexed { index, raw ->
            val item = raw as? Map<*, *>
            if (item == null) {
                errors.add("place[$index] is not an object")
                return@forEachIndexed
            }
            try {
                val parsedPlace = placeFromJson(item, index, nowEpochMs)
                if (parsedPlace.place.memos.size > MAX_MEMOS_PER_PLACE) {
                    errors.add("place[$index] has too many memos; only the first $MAX_MEMOS_PER_PLACE were imported")
                }
                errors.addAll(parsedPlace.errors)
                val normalizedPlace = parsedPlace.place.normalized()
                if (!normalizedPlace.isValid()) {
                    errors.add("place[$index] has invalid name or coordinates")
                } else if (seenIds.add(normalizedPlace.id)) {
                    places.add(normalizedPlace)
                } else {
                    // Stored data is keyed by place id (geofence registration,
                    // edits, deletes), so two places sharing one id would
                    // corrupt each other. Keep both, as mergePlaces does for
                    // collisions with existing places, but say so.
                    errors.add("place[$index] has a duplicate id; it was imported as a copy")
                    places.add(normalizedPlace.copy(id = uniqueCopyId(normalizedPlace.id, seenIds)))
                }
            } catch (error: IllegalArgumentException) {
                errors.add("place[$index]: ${error.message}")
            }
        }
        return ImportOutcome(places, errors)
    }

    private fun uniqueCopyId(baseId: String, seenIds: MutableSet<String>): String {
        var copyIndex = 1
        var copyId = "$baseId-copy-$copyIndex"
        while (!seenIds.add(copyId)) {
            copyIndex++
            copyId = "$baseId-copy-$copyIndex"
        }
        return copyId
    }

    fun mergePlaces(existing: List<PlaceReminder>, imported: List<PlaceReminder>): List<PlaceReminder> {
        val merged = LinkedHashMap<String, PlaceReminder>()
        existing.forEach { merged[it.id] = it }
        imported.forEach { importedPlace ->
            val existingPlace = merged[importedPlace.id]
            val candidate = if (existingPlace != null) {
                importedPlace.copy(
                    id = UUID.randomUUID().toString(),
                    lastObservedInside = observedStateForCopy(existingPlace, importedPlace)
                )
            } else importedPlace
            merged[candidate.id] = candidate
        }
        return merged.values.toList()
    }

    private fun observedStateForCopy(existing: PlaceReminder, imported: PlaceReminder): Boolean? {
        if (imported.lastObservedInside != null) return imported.lastObservedInside
        val sameShape = existing.latitude == imported.latitude &&
            existing.longitude == imported.longitude &&
            existing.radiusMeters == imported.radiusMeters
        return if (sameShape) existing.lastObservedInside else null
    }

    private fun placeToJson(place: PlaceReminder): Map<String, Any?> {
        val json = linkedMapOf<String, Any?>(
            "id" to place.id,
            "name" to place.name,
            "latitude" to place.latitude,
            "longitude" to place.longitude,
            "radiusMeters" to place.radiusMeters.toDouble(),
            "trigger" to place.trigger.wireName,
            "paused" to place.paused,
            "createdAtEpochMs" to place.createdAtEpochMs,
            "updatedAtEpochMs" to place.updatedAtEpochMs,
            "memos" to place.memos.map { memo ->
                linkedMapOf<String, Any?>(
                    "id" to memo.id,
                    "text" to memo.text,
                    "createdAtEpochMs" to memo.createdAtEpochMs
                )
            }
        )
        place.lastObservedInside?.let { json["lastObservedInside"] = it }
        return json
    }

    private fun placeFromJson(map: Map<*, *>, index: Int, now: Long): ParsedPlace {
        val trigger = TriggerKind.fromWire(map.string("trigger"))
            ?: throw IllegalArgumentException("unknown trigger")
        val rawMemos = if (map.containsKey("memos")) {
            map.list("memos") ?: throw IllegalArgumentException("invalid memos; expected an array")
        } else {
            emptyList<Any?>()
        }
        val entryErrors = mutableListOf<String>()
        val seenMemoIds = mutableSetOf<String>()
        val memos = rawMemos.asSequence().mapIndexedNotNull { memoIndex, raw ->
            val memo = raw as? Map<*, *>
            if (memo == null) {
                entryErrors.add("place[$index].memo[$memoIndex] is not an object; it was not imported")
                return@mapIndexedNotNull null
            }
            val text = memo.string("text")
            if (text == null) {
                entryErrors.add("place[$index].memo[$memoIndex] has missing or invalid text; it was not imported")
                return@mapIndexedNotNull null
            }
            if (text.isBlank()) {
                null
            } else {
                val createdAtEpochMs = if (memo.containsKey("createdAtEpochMs")) {
                    memo.long("createdAtEpochMs") ?: run {
                        entryErrors.add(
                            "place[$index].memo[$memoIndex] has invalid createdAtEpochMs; " +
                                "expected integer epoch milliseconds, so the memo was not imported"
                        )
                        return@mapIndexedNotNull null
                    }
                } else {
                    now
                }
                if (memo.containsKey("id") && memo["id"] !is String) {
                    entryErrors.add(
                        "place[$index].memo[$memoIndex] has invalid id; expected a string, " +
                            "so a replacement id was generated"
                    )
                }
                val requestedId = memo.string("id")?.takeIf { it.isNotBlank() }
                    ?: "imported-memo-$index-$memoIndex"
                val memoId = if (seenMemoIds.add(requestedId)) {
                    requestedId
                } else {
                    entryErrors.add("place[$index].memo[$memoIndex] has a duplicate id; it was imported as a copy")
                    uniqueCopyId(requestedId, seenMemoIds)
                }
                MemoItem(
                    id = memoId,
                    text = text,
                    createdAtEpochMs = createdAtEpochMs
                )
            }
        }.take(MAX_MEMOS_PER_PLACE + 1).toList()
        val latitude = map.double("latitude") ?: throw IllegalArgumentException("missing latitude")
        val longitude = map.double("longitude") ?: throw IllegalArgumentException("missing longitude")
        if (!coordinateInRange(map["latitude"], MIN_LATITUDE, MAX_LATITUDE)) {
            throw IllegalArgumentException("latitude out of range")
        }
        if (!coordinateInRange(map["longitude"], MIN_LONGITUDE, MAX_LONGITUDE)) {
            throw IllegalArgumentException("longitude out of range")
        }
        val lastObservedInside = if (map.containsKey("lastObservedInside")) {
            map.boolean("lastObservedInside") ?: throw IllegalArgumentException("invalid lastObservedInside")
        } else {
            null
        }
        val radiusMeters = if (map.containsKey("radiusMeters")) {
            map.double("radiusMeters") ?: throw IllegalArgumentException("invalid radiusMeters; expected a number")
        } else {
            PlaceReminder.DEFAULT_RADIUS_METERS.toDouble()
        }
        if (map.containsKey("id") && map["id"] !is String) {
            entryErrors.add("place[$index] has invalid id; expected a string, so a replacement id was generated")
        }
        return ParsedPlace(
            place = PlaceReminder(
                id = map.string("id")?.takeIf { it.isNotBlank() } ?: "imported-place-$index",
                name = map.string("name").orEmpty(),
                latitude = latitude,
                longitude = longitude,
                radiusMeters = radiusMeters.toFloat(),
                trigger = trigger,
                paused = map.boolean("paused") ?: throw IllegalArgumentException("missing or invalid paused"),
                memos = memos,
                createdAtEpochMs = map.epochMsOrNow("createdAtEpochMs", now),
                updatedAtEpochMs = map.epochMsOrNow("updatedAtEpochMs", now),
                lastObservedInside = lastObservedInside
            ),
            errors = entryErrors
        )
    }

    private fun decimalValue(value: Any?): BigDecimal? = when (value) {
        is BigDecimal -> value
        is BigInteger -> BigDecimal(value)
        is Long -> BigDecimal.valueOf(value)
        is Int -> BigDecimal.valueOf(value.toLong())
        is Double -> if (value.isFinite()) BigDecimal.valueOf(value) else null
        is Float -> if (value.isFinite()) BigDecimal.valueOf(value.toDouble()) else null
        else -> null
    }

    private fun coordinateInRange(value: Any?, minimum: BigDecimal, maximum: BigDecimal): Boolean {
        val decimal = decimalValue(value) ?: return false
        return decimal.compareTo(minimum) >= 0 && decimal.compareTo(maximum) <= 0
    }

    private fun exactLong(value: BigDecimal): Long? = try {
        value.longValueExact()
    } catch (_: ArithmeticException) {
        null
    }

    private fun exactLong(value: BigInteger): Long? = try {
        value.longValueExact()
    } catch (_: ArithmeticException) {
        null
    }

    private fun exactLong(value: Double): Long? =
        if (value.isFinite()) exactLong(BigDecimal.valueOf(value)) else null

    private fun Map<*, *>.string(key: String): String? = this[key] as? String
    private fun Map<*, *>.boolean(key: String): Boolean? = this[key] as? Boolean
    private fun Map<*, *>.list(key: String): List<*>? = this[key] as? List<*>
    private fun Map<*, *>.long(key: String): Long? = when (val value = this[key]) {
        is Long -> value
        is Int -> value.toLong()
        is Double -> exactLong(value)
        is Float -> exactLong(value.toDouble())
        is BigDecimal -> exactLong(value)
        is BigInteger -> exactLong(value)
        else -> null
    }

    private fun Map<*, *>.epochMsOrNow(key: String, now: Long): Long {
        if (!containsKey(key)) return now
        return long(key) ?: throw IllegalArgumentException("invalid $key; expected integer epoch milliseconds")
    }
    private fun Map<*, *>.double(key: String): Double? = when (val value = this[key]) {
        is Double -> value
        is Float -> value.toDouble()
        is Long -> value.toDouble()
        is Int -> value.toDouble()
        is BigDecimal -> value.toDouble()
        is BigInteger -> value.toDouble()
        else -> null
    }

    private val MIN_LATITUDE = BigDecimal("-90")
    private val MAX_LATITUDE = BigDecimal("90")
    private val MIN_LONGITUDE = BigDecimal("-180")
    private val MAX_LONGITUDE = BigDecimal("180")
}
