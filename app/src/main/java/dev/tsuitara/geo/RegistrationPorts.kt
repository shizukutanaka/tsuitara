package dev.tsuitara.geo

import dev.tsuitara.data.PlaceReminder
import dev.tsuitara.data.RotationFence

interface ProximityRegistrationPort {
    fun add(place: PlaceReminder)
    fun remove(placeId: String)
    fun addRotationFence(fence: RotationFence)
    fun removeRotationFence()
}

interface RegisteredSignaturePort {
    fun read(): Map<String, String>
    fun write(signatures: Map<String, String>, synchronous: Boolean)
    fun readRotationSignature(): String? = null
    fun writeRotationSignature(signature: String?, synchronous: Boolean) = Unit
}
