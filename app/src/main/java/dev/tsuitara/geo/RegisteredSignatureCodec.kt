package dev.tsuitara.geo

object RegisteredSignatureCodec {
    fun encode(id: String, signature: String): String = "$id|$signature"

    fun decode(entries: Set<String>): Map<String, String> =
        entries.mapNotNull { entry ->
            val separator = entry.lastIndexOf('|')
            if (separator <= 0) null else entry.substring(0, separator) to entry.substring(separator + 1)
        }.toMap()
}
