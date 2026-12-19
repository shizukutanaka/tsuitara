package dev.tsuitara.data

import java.math.BigDecimal
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object DistanceMath {
    private const val EARTH_RADIUS_METERS = 6371000.0
    private val MIN_LATITUDE = BigDecimal("-90")
    private val MAX_LATITUDE = BigDecimal("90")
    private val MIN_LONGITUDE = BigDecimal("-180")
    private val MAX_LONGITUDE = BigDecimal("180")

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun validLatitude(value: Double): Boolean = value in -90.0..90.0
    fun validLongitude(value: Double): Boolean = value in -180.0..180.0

    fun locationReferenceOrNull(latitude: Double?, longitude: Double?): LocationReference? {
        if (latitude == null || longitude == null) return null
        if (!validLatitude(latitude) || !validLongitude(longitude)) return null
        return LocationReference(latitude, longitude)
    }

    fun parseLatitudeInput(text: String): Double? = parseCoordinateInput(text, MIN_LATITUDE, MAX_LATITUDE)
    fun parseLongitudeInput(text: String): Double? = parseCoordinateInput(text, MIN_LONGITUDE, MAX_LONGITUDE)

    private fun parseCoordinateInput(text: String, minimum: BigDecimal, maximum: BigDecimal): Double? {
        val decimal = try {
            BigDecimal(text.trim())
        } catch (_: NumberFormatException) {
            return null
        }
        if (decimal.compareTo(minimum) < 0 || decimal.compareTo(maximum) > 0) return null
        return decimal.toDouble()
    }

    /**
     * Parses the radius field of the place editor. A blank field keeps the
     * historical default, and finite values are returned as-is (the save
     * path clamps them into the supported range). Anything else is null so
     * the editor can reject it like an invalid coordinate: parsing with
     * [String.toFloatOrNull] would accept "NaN", "Infinity" and digit
     * strings that overflow Float, and a non-finite radius makes the place
     * invalid, so saving would silently drop it — deleting the existing
     * place when the bad value came from an edit.
     */
    fun parseRadiusInput(text: String): Float? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return PlaceReminder.DEFAULT_RADIUS_METERS
        val decimal = try {
            BigDecimal(trimmed)
        } catch (_: NumberFormatException) {
            return null
        }
        val value = decimal.toFloat()
        return if (value.isFinite()) value else null
    }

    fun editableCoordinate(value: Double): String =
        if (value.isFinite()) BigDecimal.valueOf(value).stripTrailingZeros().toPlainString() else value.toString()

    fun editableRadius(value: Float): String =
        if (value.isFinite()) BigDecimal(value.toString()).stripTrailingZeros().toPlainString() else value.toString()
}
