package com.dfox.onion.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Writes a file so a reader sees either the old content or the new content, never a partial file. Pure JVM, so it is unit-tested.
 *
 * The bytes go to a temporary file beside the target, are flushed to disk, and only then move over the target. If anything fails
 * before the move, the target is untouched. The written length is checked before the move, so a short write is never kept.
 * Throws [IOException] when the file could not be saved; the previous content is then still there.
 */
object AtomicFile {
    fun write(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile ?: File("."), "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (tmp.length() != bytes.size.toLong()) throw IOException("Short write to ${tmp.name}: ${tmp.length()} of ${bytes.size} bytes")
            moveOver(tmp, target)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun moveOver(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            // Some filesystems cannot do an atomic replace. A replacing move is still a single rename, not a copy.
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
