package dev.tsuitara.data

enum class TriggerKind(val wireName: String) {
    ARRIVE("arrive"),
    LEAVE("leave"),
    BOTH("both");

    fun firesOnEnter(): Boolean = this == ARRIVE || this == BOTH
    fun firesOnExit(): Boolean = this == LEAVE || this == BOTH

    companion object {
        fun fromWire(value: String?): TriggerKind? = entries.firstOrNull { it.wireName == value }
    }
}

data class MemoItem(
    val id: String,
    val text: String,
    val createdAtEpochMs: Long
) {
    companion object {
        const val MAX_MEMO_CHARS = 1024

        fun normalizedText(text: String): String {
            if (text.length <= MAX_MEMO_CHARS) return text
            val capped = text.substring(0, MAX_MEMO_CHARS)
            return if (capped.last() in '\uD800'..'\uDBFF') capped.dropLast(1) else capped
        }
    }
}

data class PlaceReminder(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Float,
    val trigger: TriggerKind,
    val paused: Boolean,
    val memos: List<MemoItem>,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val lastObservedInside: Boolean? = null
) {
    fun normalized(): PlaceReminder = copy(
        name = normalizedName(name),
        radiusMeters = if (radiusMeters.isFinite()) {
            radiusMeters.coerceIn(MIN_RADIUS_METERS, MAX_RADIUS_METERS)
        } else {
            radiusMeters
        },
        memos = memos
            .filter { it.text.isNotBlank() }
            .take(ReminderCodec.MAX_MEMOS_PER_PLACE)
            .map { it.copy(text = MemoItem.normalizedText(it.text)) }
    )

    fun shapeSignature(): String {
        val latitudeBits = (if (latitude == 0.0) 0.0 else latitude).toBits()
        val longitudeBits = (if (longitude == 0.0) 0.0 else longitude).toBits()
        val radiusBits = (if (radiusMeters == 0f) 0f else radiusMeters).toBits()
        return listOf(latitudeBits, longitudeBits, radiusBits).joinToString(":")
    }

    fun withPaused(paused: Boolean, updatedAtEpochMs: Long): PlaceReminder = copy(
        paused = paused,
        updatedAtEpochMs = updatedAtEpochMs,
        lastObservedInside = if (this.paused != paused) null else lastObservedInside
    )

    fun isValid(): Boolean =
        name.isNotBlank() &&
            name.length <= MAX_NAME_CHARS &&
            latitude in -90.0..90.0 &&
            longitude in -180.0..180.0 &&
            radiusMeters.isFinite()

    companion object {
        const val DEFAULT_RADIUS_METERS = 200f
        const val MIN_RADIUS_METERS = 50f
        const val MAX_RADIUS_METERS = 1000f
        const val MAX_NAME_CHARS = 1024

        private fun normalizedName(name: String): String {
            val trimmed = name.trim()
            if (trimmed.length <= MAX_NAME_CHARS) return trimmed
            val capped = trimmed.substring(0, MAX_NAME_CHARS)
            return if (capped.last() in '\uD800'..'\uDBFF') capped.dropLast(1) else capped
        }
    }
}
