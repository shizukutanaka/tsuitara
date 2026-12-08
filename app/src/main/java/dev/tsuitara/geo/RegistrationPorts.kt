package dev.tsuitara.geo

import dev.tsuitara.data.PlaceReminder

interface ProximityRegistrationPort {
    fun add(place: PlaceReminder)
    fun remove(placeId: String)
}

interface RegisteredSignaturePort {
    fun read(): Map<String, String>
    fun write(signatures: Map<String, String>, synchronous: Boolean)
}
