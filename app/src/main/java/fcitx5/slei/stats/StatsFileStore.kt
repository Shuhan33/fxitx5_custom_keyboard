/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.stats

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Crash-safe storage for one text file. Every write keeps the previous good version in [backup], and
 * a file that cannot be read is moved to [corrupt] instead of being overwritten.
 *
 * No Android types, so it runs in plain JVM unit tests. Not thread-safe: callers hold their own lock.
 */
class StatsFileStore(private val file: File) {
    private val temp = file.resolveSibling("${file.name}.tmp")
    val backup: File = file.resolveSibling("${file.name}.bak")
    val corrupt: File = file.resolveSibling("${file.name}.corrupt")

    /**
     * Decode the file, falling back to the backup when it is missing (interrupted write) or damaged.
     * Returns null when neither is usable.
     */
    fun <T : Any> load(decode: (String) -> T): T? {
        if (file.isFile) {
            runCatching { decode(file.readText()) }.onSuccess { return it }
            // Out of the way of the next write, which would otherwise rotate it over the backup.
            replace(file, corrupt)
        }
        if (!backup.isFile) return null
        return runCatching { decode(backup.readText()) }.getOrNull()
    }

    @Throws(IOException::class)
    fun write(content: String) {
        file.parentFile?.mkdirs()
        FileOutputStream(temp).use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        if (file.isFile) replace(file, backup)
        if (!replace(temp, file)) throw IOException("Cannot replace ${file.name}")
    }

    /** Drop older copies, so data the user deleted does not survive in them. */
    fun deleteOldCopies() {
        backup.delete()
        corrupt.delete()
    }

    fun totalBytes(): Long = listOf(file, backup, corrupt).sumOf { if (it.isFile) it.length() else 0L }

    private fun replace(from: File, to: File): Boolean {
        if (from.renameTo(to)) return true
        // Some platforms refuse to rename over an existing file.
        return to.delete() && from.renameTo(to)
    }
}
