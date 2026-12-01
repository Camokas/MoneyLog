package dev.moneylog.data

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A zip written with the strongest compression; every entry is stamped [time]. */
class ZipWriter(out: OutputStream, time: LocalDateTime) {
    private val zip = ZipOutputStream(out).apply { setLevel(Deflater.BEST_COMPRESSION) }
    private val stamp = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    fun add(name: String, data: ByteArray) = add(name, data.inputStream())

    fun add(name: String, data: InputStream) {
        zip.putNextEntry(ZipEntry(name).apply { setTime(stamp) })
        data.copyTo(zip)
        zip.closeEntry()
    }

    /** Writes the table of contents and closes the stream underneath. */
    fun finish() = zip.close()
}

object Unzip {
    /** Far above any real ledger; stops a hostile file from filling the phone. */
    private const val MAX_TOTAL = 2_000_000_000L
    private const val MAX_ENTRIES = 100_000
    private val SAFE_PHOTO = Regex("[A-Za-z0-9._-]{1,150}")

    /** Whether [name] can be a photo's file name: no folders, nothing hidden. */
    fun safeName(name: String): Boolean = SAFE_PHOTO.matches(name) && !name.startsWith(".")

    /** Only these places may be written; anything else in the archive is ignored. */
    private fun target(dir: File, name: String, allowed: Set<String>): File? {
        if (name in allowed) return File(dir, name)
        if (!name.startsWith("photos/")) return null
        val file = name.removePrefix("photos/")
        if (!safeName(file)) return null
        return File(File(dir, "photos"), file)
    }

    /**
     * Unpacks into [dir], checking each entry's CRC on the way. A file cut off between two
     * entries ends quietly, so callers must require the entry that is written last.
     */
    fun extract(input: InputStream, dir: File, allowed: Set<String>): Set<String> {
        val written = LinkedHashSet<String>()
        var total = 0L
        var count = 0
        val zip = ZipInputStream(input)
        val buffer = ByteArray(65_536)
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++count > MAX_ENTRIES) throw DataError("too many files")
            if (entry.isDirectory) continue
            val file = target(dir, entry.name, allowed) ?: continue
            file.parentFile?.mkdirs()
            file.outputStream().use { out ->
                while (true) {
                    val n = zip.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_TOTAL) throw DataError("file too large")
                    out.write(buffer, 0, n)
                }
            }
            written.add(entry.name)
        }
        return written
    }
}
