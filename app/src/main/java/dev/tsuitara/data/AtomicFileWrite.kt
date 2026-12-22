package dev.tsuitara.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Writes bytes to a file so that a crash or kill in the middle of the write
 * cannot leave the target torn: the new content is written in full to a
 * sibling temporary file, flushed to storage, and only then renamed over
 * the target. Readers therefore always see either the complete old content
 * or the complete new content, never a prefix of the new one.
 */
object AtomicFileWrite {
    fun writeText(target: File, text: String) {
        writeBytes(target, text.toByteArray(Charsets.UTF_8))
    }

    fun writeBytes(target: File, bytes: ByteArray) {
        val directory = target.absoluteFile.parentFile
            ?: throw IOException("no parent directory for ${target.path}")
        val temp = File(directory, target.name + ".tmp")
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(target)) {
                throw IOException("could not replace ${target.path}")
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
