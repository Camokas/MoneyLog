package dev.moneylog.data

import dev.moneylog.core.tr
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

enum class BackupFormat {
    /** A file written by "Budget: expense tracker". Read only. */
    LEGACY,

    /** MoneyLog's own file: everything, with checksums. */
    NATIVE,

    /** A bare SQLite database. */
    DATABASE,
}

fun sha256(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65_536)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        digest.update(buffer, 0, n)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun sha256(file: File): String = file.inputStream().use { sha256(it) }

private fun damaged() = DataError(tr("файл повреждён или обрезан", "the file is damaged or cut off"))

/**
 * `.mybkp`: eight bytes 0x08, then a zip holding `MyFinance.db`, `photos/…` and, last,
 * `backup_meta`. Its checksum is computed in a way only that app knows, so it is not checked
 * here; the zip's own CRCs and the database check guard the content.
 */
object LegacyBackup {
    const val DB_NAME = "MyFinance.db"
    const val META_NAME = "backup_meta"
    private const val PREFIX_SIZE = 8

    fun looksLike(head: ByteArray): Boolean =
        head.size >= 10 && (0 until PREFIX_SIZE).all { head[it] == 8.toByte() } &&
            head[8] == 'P'.code.toByte() && head[9] == 'K'.code.toByte()

    /** Unpacks into [dir]; returns the database file. */
    fun read(input: InputStream, dir: File): File {
        val stream = BufferedInputStream(input)
        repeat(PREFIX_SIZE) { if (stream.read() != 8) throw damaged() }
        val written = Unzip.extract(stream, dir, setOf(DB_NAME, META_NAME))
        if (DB_NAME !in written || META_NAME !in written) throw damaged()
        return File(dir, DB_NAME)
    }
}

/**
 * `.mlog`: a zip with `data.db`, `photos/…` and, last, `manifest.json`, which holds the
 * SHA-256 of every other entry.
 */
object NativeBackup {
    const val DB_NAME = "data.db"
    const val MANIFEST = "manifest.json"
    const val EXTENSION = "mlog"
    private const val VERSION = 1

    fun suggestedName(time: LocalDateTime): String =
        "moneylog_${DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm").format(time)}.$EXTENSION"

    fun write(
        out: OutputStream,
        database: File,
        photos: List<File>,
        time: LocalDateTime,
        now: Instant,
        settings: Map<String, String> = emptyMap(),
    ) {
        val zip = ZipWriter(out, time)
        val sums = JSONObject()
        fun add(name: String, file: File) {
            sums.put(name, sha256(file))
            file.inputStream().use { zip.add(name, it) }
        }
        add(DB_NAME, database)
        photos.forEach { add("photos/${it.name}", it) }
        val manifest = JSONObject()
            .put("format", "moneylog")
            .put("version", VERSION)
            .put("created", Stamp.millis(now))
            .put("files", sums)
            .put("settings", JSONObject(settings))
        zip.add(MANIFEST, manifest.toString(1).toByteArray(Charsets.UTF_8))
        zip.finish()
    }

    class Content(val database: File, val settings: Map<String, String>)

    /** Unpacks into [dir] and verifies every checksum. */
    fun read(input: InputStream, dir: File): Content {
        val written = Unzip.extract(BufferedInputStream(input), dir, setOf(DB_NAME, MANIFEST))
        if (MANIFEST !in written || DB_NAME !in written) throw damaged()
        val manifest = JSONObject(File(dir, MANIFEST).readText())
        if (manifest.optString("format") != "moneylog") {
            throw DataError(tr("это не бэкап MoneyLog", "not a MoneyLog backup"))
        }
        if (manifest.optInt("version") > VERSION) {
            throw DataError(tr("файл создан более новой версией приложения", "made by a newer version of the app"))
        }
        val files = manifest.getJSONObject("files")
        if (!files.has(DB_NAME)) throw damaged()
        for (name in files.keys()) {
            if (name !in written || sha256(File(dir, name)) != files.getString(name)) throw damaged()
        }
        val settings = HashMap<String, String>()
        manifest.optJSONObject("settings")?.let { json -> for (k in json.keys()) settings[k] = json.getString(k) }
        return Content(File(dir, DB_NAME), settings)
    }
}
