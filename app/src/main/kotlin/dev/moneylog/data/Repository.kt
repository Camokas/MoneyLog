package dev.moneylog.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import dev.moneylog.core.Due
import dev.moneylog.core.Ledger
import dev.moneylog.core.Span
import dev.moneylog.core.TxType
import dev.moneylog.core.tr
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Currency
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

sealed interface RepoState {
    data object Loading : RepoState
    data class Ready(val ledger: Ledger, val version: Long) : RepoState
    data class Failed(val message: String) : RepoState
}

enum class ImportMode { REPLACE, MERGE }

/** A file that was unpacked and checked, waiting for the user's decision. */
class ImportPreview(
    val format: BackupFormat,
    val database: File,
    val dir: File,
    val ledger: Ledger,
    val span: Span?,
    val photoCount: Int,
    /** Photos the operations refer to that neither the file nor this phone has. */
    val missingPhotos: Int,
    /** Operations in the file that are not in the current ledger. */
    val onlyInFile: Int,
    /** Operations of the current ledger the file does not have. */
    val onlyHere: Int,
    val settings: Map<String, String>,
)

data class Snapshot(val file: File, val time: LocalDateTime, val automatic: Boolean)

/** What a merge with the cloud did: records taken over, and whether the phone knows more. */
class CloudMerge(val received: Int, val localNews: Boolean)

class Repository(
    private val context: Context,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private var db: SQLiteDatabase? = null
    private var version = 0L

    private val _state = MutableStateFlow<RepoState>(RepoState.Loading)
    val state: StateFlow<RepoState> = _state

    /** Set when a damaged or lost database was replaced by a snapshot, to tell the user. */
    @Volatile
    var recoveredFrom: LocalDateTime? = null
        private set

    /** Grows when the whole ledger is replaced: a sync started before must not carry on. */
    @Volatile
    var generation = 0L
        private set

    /** Called, with the data still locked, when the user replaces the whole ledger. */
    @Volatile
    var onUserReplace: () -> Unit = {}

    private val _edits = MutableStateFlow(0L)

    /** Grows with every change made on this phone (not by a sync). */
    val edits: StateFlow<Long> = _edits

    val databaseFile: File get() = context.getDatabasePath(DB_NAME)
    val photoDir: File get() = File(context.filesDir, "photos").apply { mkdirs() }
    private val snapshotDir: File get() = File(context.filesDir, "snapshots").apply { mkdirs() }
    private val workDir: File get() = File(context.cacheDir, "work").apply { mkdirs() }

    fun photoFile(name: String) = File(photoDir, File(name).name)

    fun today(): LocalDate = LocalDate.now(clock)

    private suspend fun <T> locked(block: () -> T): T = withContext(io) { mutex.withLock { block() } }

    // ---- opening -----------------------------------------------------------------------

    suspend fun load() = locked {
        try {
            workDir.deleteRecursively()
            open()
            publish()
        } catch (e: Exception) {
            _state.value = RepoState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun open() {
        db?.takeIf { it.isOpen }?.let { return }
        val file = databaseFile
        file.parentFile?.mkdirs()
        // A replace that was interrupted half-way leaves the old database aside.
        val aside = File(file.path + ASIDE)
        if (!file.exists() && aside.exists()) move(aside, file)
        aside.delete()

        val present = file.exists() && file.length() > 0
        // A missing database with snapshots around is a loss, not a first start.
        if (if (present) !healthy(file) else snapshots().isNotEmpty()) recover(file)

        val fresh = !file.exists() || file.length() == 0L
        val opened = openDatabase(file)
        try {
            opened.transaction {
                Schema.createMissing(opened)
                if (opened.count("SELECT count(*) FROM account") == 0L && (fresh || opened.count("SELECT count(*) FROM category") == 0L)) {
                    Seed.fill(opened, clock.instant(), localCurrency())
                }
            }
        } catch (e: Exception) {
            opened.close()
            throw e
        }
        db = opened
    }

    /** Puts the newest snapshot that can be read in place of [file]; the damaged file is kept. */
    private fun recover(file: File) {
        val staged = File(file.path + ".recover")
        for (snapshot in snapshots()) {
            val usable = try {
                restoreFile(snapshot.file, staged)
                healthy(staged) && openDatabase(staged).use { it.tableNames().containsAll(Schema.REQUIRED) }
            } catch (e: Exception) {
                false
            }
            if (!usable) continue
            if (file.exists()) setAside(file)
            move(staged, file)
            recoveredFrom = snapshot.time
            return
        }
        staged.delete()
        throw DataError(tr("база повреждена, и целой копии нет", "the database is damaged and there is no usable copy"))
    }

    private fun setAside(file: File) {
        val damaged = File(file.parentFile, "damaged-${clock.millis()}.db")
        move(file, damaged)
        // Its journal must go with it, or it would be played into the next database.
        val journal = File(file.path + "-journal")
        if (journal.exists()) move(journal, File(damaged.path + "-journal"))
    }

    private fun localCurrency(): String = try {
        Currency.getInstance(Locale.getDefault())?.currencyCode?.takeIf { it != "XXX" } ?: "KZT"
    } catch (e: IllegalArgumentException) {
        "KZT"
    }

    /** Only real corruption counts: other failures must not cost the user today's entries. */
    private fun healthy(file: File): Boolean = try {
        openDatabase(file).use { it.single("PRAGMA quick_check") == "ok" }
    } catch (e: SQLiteDatabaseCorruptException) {
        false
    }

    private fun publish() {
        val ledger = LedgerReader.read(db ?: error("closed"))
        _state.value = RepoState.Ready(ledger, ++version)
    }

    suspend fun close() = locked {
        db?.close()
        db = null
    }

    /** For a database that cannot be opened: keeps it on the side and begins an empty one. */
    suspend fun startOver() = locked {
        db?.close()
        db = null
        val file = databaseFile
        val staged = File(file.path + ".new")
        createEmpty(staged)
        if (file.exists()) setAside(file)
        File(file.path + ASIDE).delete()
        move(staged, file)
        open()
        publish()
    }

    private fun createEmpty(target: File) {
        target.parentFile?.mkdirs()
        target.delete()
        openDatabase(target).use { fresh ->
            fresh.transaction {
                Schema.createMissing(fresh)
                Seed.fill(fresh, clock.instant(), localCurrency())
            }
        }
    }

    // ---- editing -----------------------------------------------------------------------

    /** Runs one change as a single transaction and publishes the new ledger. */
    suspend fun <T> edit(block: Editor.() -> T): T = locked {
        open()
        change(block)
    }


    /** Call with the lock held and the database open. */
    private fun <T> change(block: Editor.() -> T): T {
        val database = db!!
        dailySnapshot()
        val result = database.transaction { Editor(database, clock.instant()).block() }
        publish()
        _edits.value++
        return result
    }

    /** Enters the automatic regular payments that became due. Returns how many were added. */
    suspend fun applyAutomaticPayments(): Int = locked {
        if (state.value !is RepoState.Ready) return@locked 0
        open()
        // Read under the lock: two calls at once must not both see a payment as due.
        val ledger = LedgerReader.read(db!!)
        val due = Due.automatic(ledger, today())
        if (due.isEmpty()) return@locked 0
        change {
            var added = 0
            for (item in due) {
                val plan = item.plan
                val account = ledger.accountById[plan.accountId]?.takeIf { !it.removed } ?: continue
                val main = ledger.convert(plan.amount, account.currency, ledger.mainCurrency) ?: continue
                val uid = Due.entryId(plan.uid, item.date)
                // Another device may have entered it (and the user may have deleted it there).
                if (!hasTx(uid)) {
                    saveTx(
                        TxInput(
                            uid = uid, type = plan.type ?: TxType.EXPENSE, accountId = account.uid,
                            categoryId = plan.categoryId, amount = plan.amount, currency = account.currency,
                            amountOnAccount = plan.amount, amountMain = main, date = item.date, comment = plan.title,
                        ),
                    )
                    added++
                }
                markPlanHandled(plan.uid, item.date)
            }
            added
        }
    }

    // ---- files -------------------------------------------------------------------------

    private fun move(from: File, to: File) {
        if (!from.renameTo(to)) throw DataError(tr("не удалось переместить файл ", "cannot move the file ") + from.name)
    }

    /** Writes [target] so that it is either complete and on disk, or not touched at all. */
    private fun writeDurably(target: File, content: (OutputStream) -> Unit) {
        val temp = File(target.path + ".tmp")
        try {
            FileOutputStream(temp).use { out ->
                content(out)
                out.flush()
                out.fd.sync()
            }
            target.delete()
            move(temp, target)
        } finally {
            temp.delete()
        }
    }

    private fun copyDurably(source: File, target: File) =
        writeDurably(target) { out -> source.inputStream().use { it.copyTo(out) } }

    /** A consistent copy of the current database. Call with the lock held. */
    private fun copyDatabase(target: File) {
        // In rollback-journal mode the file is complete whenever no transaction is open,
        // and the lock guarantees that.
        databaseFile.copyTo(target, overwrite = true)
    }

    private fun photoNames(database: SQLiteDatabase): List<String> {
        val names = LinkedHashSet<String>()
        database.each("SELECT localPath FROM sync_file WHERE isRemoved = 0") { c ->
            c.textOrNull(0)?.let { names.add(File(it).name) }
        }
        return names.toList()
    }

    private fun tempDir(): File = File(workDir, UUID.randomUUID().toString()).apply { mkdirs() }

    /**
     * Writes a backup, reads it back to make sure it is sound and, when [readBack] can open
     * what was written, compares that byte for byte. Returns how many photos the ledger
     * refers to but the phone no longer has.
     */
    suspend fun exportNative(
        settings: Map<String, String>,
        readBack: (() -> InputStream)? = null,
        output: () -> OutputStream,
    ): Int = locked {
        open()
        val dir = tempDir()
        try {
            val copy = File(dir, "copy.db")
            copyDatabase(copy)
            openDatabase(copy).use { it.execSQL("VACUUM") }
            val names = photoNames(db!!)
            val photos = names.map { photoFile(it) }.filter { it.isFile }
            val file = File(dir, "out.mlog")
            file.outputStream().use {
                NativeBackup.write(it, copy, photos, LocalDateTime.now(clock), clock.instant(), settings)
            }
            inspect(file.inputStream().use { NativeBackup.read(it, File(dir, "check")) }.database)
            output().use { out -> file.inputStream().use { it.copyTo(out) } }
            if (readBack != null && readBack().use { sha256(it) } != sha256(file)) {
                throw DataError(
                    tr("сохранённый файл не совпадает с исходным — выберите другое место", "the saved file differs — choose another place"),
                )
            }
            names.size - photos.size
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- import ------------------------------------------------------------------------

    /** Unpacks and checks a backup without touching the current data. */
    suspend fun prepareImport(source: InputStream): ImportPreview = withContext(io) {
        val dir = tempDir()
        try {
            val stream = BufferedInputStream(source)
            stream.mark(32)
            val head = ByteArray(16)
            var n = 0
            while (n < head.size) {
                val r = stream.read(head, n, head.size - n)
                if (r < 0) break
                n += r
            }
            stream.reset()
            var settings = emptyMap<String, String>()
            val format: BackupFormat
            val database: File
            when {
                LegacyBackup.looksLike(head) -> {
                    format = BackupFormat.LEGACY
                    database = LegacyBackup.read(stream, dir)
                }
                head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> {
                    format = BackupFormat.NATIVE
                    val content = NativeBackup.read(stream, dir)
                    database = content.database
                    settings = content.settings
                }
                String(head, 0, minOf(n, 15), Charsets.US_ASCII) == "SQLite format 3" -> {
                    format = BackupFormat.DATABASE
                    database = File(dir, "plain.db")
                    database.outputStream().use { stream.copyTo(it) }
                }
                else -> throw DataError(tr("неизвестный формат файла", "unknown file format"))
            }
            val ledger = inspect(database)
            val mine = (state.value as? RepoState.Ready)?.ledger
            val theirIds = HashSet<String>().apply {
                ledger.txs.forEach { add(it.uid) }
                ledger.transfers.forEach { add(it.uid) }
            }
            val myIds = HashSet<String>().apply {
                mine?.txs?.forEach { add(it.uid) }
                mine?.transfers?.forEach { add(it.uid) }
            }
            val dates = ledger.txs.map { it.date } + ledger.transfers.map { it.date }
            val packed = File(dir, "photos")
            ImportPreview(
                format = format,
                database = database,
                dir = dir,
                ledger = ledger,
                span = if (dates.isEmpty()) null else Span(dates.min(), dates.max()),
                photoCount = packed.listFiles()?.size ?: 0,
                missingPhotos = ledger.txs.flatMap { it.photoIds }.mapNotNull { ledger.photos[it] }.distinct()
                    .count { !File(packed, File(it).name).isFile && !photoFile(it).isFile },
                onlyInFile = theirIds.count { it !in myIds },
                onlyHere = myIds.count { it !in theirIds },
                settings = settings,
            )
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw if (e is DataError) e else DataError(tr("файл не читается: ", "cannot read the file: ") + (e.message ?: e.javaClass.simpleName))
        }
    }

    /** Checks that [file] is a whole ledger, drops what is not used and reads it. */
    private fun inspect(file: File): Ledger = openDatabase(file).use { other ->
        if (other.single("PRAGMA quick_check") != "ok") {
            throw DataError(tr("база внутри файла повреждена", "the database inside is damaged"))
        }
        val tables = other.tableNames()
        val missing = Schema.REQUIRED.filter { it !in tables }
        if (missing.isNotEmpty()) {
            throw DataError(tr("это не база учёта денег, нет таблиц: ", "not a finance database, missing: ") + missing.joinToString())
        }
        if (other.version > Schema.VERSION) {
            throw DataError(tr("файл создан более новой версией приложения", "made by a newer version of the app") + " (${other.version})")
        }
        val dropped = other.transaction {
            Schema.createMissing(other)
            Schema.dropUnused(other)
        }
        if (dropped) other.execSQL("VACUUM")
        LedgerReader.read(other)
    }

    fun discard(preview: ImportPreview) {
        preview.dir.deleteRecursively()
    }

    /** Applies a prepared import. Returns the number of records taken. */
    suspend fun applyImport(preview: ImportPreview, mode: ImportMode): Int = locked {
        open()
        takeSnapshot(SAFETY)
        File(preview.dir, "photos").listFiles()?.forEach { photo ->
            val target = photoFile(photo.name)
            // A file of a different size is a copy that was cut short earlier.
            if (!target.exists() || target.length() != photo.length()) copyDurably(photo, target)
        }
        val taken = when (mode) {
            ImportMode.REPLACE -> {
                onUserReplace()
                keepOwnData(preview)
                swap(preview.database)
                preview.ledger.txs.size + preview.ledger.transfers.size
            }
            ImportMode.MERGE -> Merger.merge(db!!, preview.database.path, clock.instant())
        }
        preview.dir.deleteRecursively()
        settleImportedPlans()
        publish()
        _edits.value++
        taken
    }

    /**
     * Whatever a file's regular payments owed before today, the app that wrote it has dealt with.
     * Without this, automatic payments could be entered a second time.
     */
    private fun settleImportedPlans() {
        val database = db ?: return
        val unknown = LedgerReader.read(database).plans.filter { it.handled == null && it.start < today() }
        if (unknown.isEmpty()) return
        database.transaction {
            val editor = Editor(database, clock.instant())
            unknown.forEach { editor.markPlanHandled(it.uid, today().minusDays(1)) }
        }
    }

    /**
     * Files of the old app know nothing about ratings, usual necessity and the rest of
     * MoneyLog's data: carry it over, so that importing such a file again loses nothing.
     */
    private fun keepOwnData(preview: ImportPreview) {
        if (preview.format == BackupFormat.NATIVE) return
        openDatabase(preview.database).use { other ->
            Schema.createMissing(other)
            other.execSQL("ATTACH DATABASE ? AS cur", arrayOf(databaseFile.path))
            try {
                other.transaction {
                    for (table in Schema.OWN_NAMES) {
                        other.execSQL("INSERT OR IGNORE INTO main.$table SELECT * FROM cur.$table")
                    }
                }
            } finally {
                other.execSQL("DETACH DATABASE cur")
            }
        }
    }

    /** Puts [replacement] in place of the current database, or leaves everything as it was. */
    private fun swap(replacement: File) {
        val file = databaseFile
        val staged = File(file.path + ".new")
        copyDurably(replacement, staged)
        openDatabase(staged).use { Schema.createMissing(it) }
        db?.close()
        db = null
        val aside = File(file.path + ASIDE)
        aside.delete()
        if (!file.renameTo(aside)) {
            open()
            throw DataError(tr("не удалось заменить базу", "cannot replace the database"))
        }
        try {
            File(file.path + "-journal").delete()
            move(staged, file)
            open()
            generation++
        } catch (e: Exception) {
            db?.close()
            db = null
            file.delete()
            aside.renameTo(file)
            open()
            throw e
        }
        aside.delete()
    }

    /** Starts over with an empty ledger. A safety snapshot is taken first. */
    suspend fun wipe() = locked {
        open()
        takeSnapshot(SAFETY)
        val dir = tempDir()
        try {
            val empty = File(dir, "empty.db")
            createEmpty(empty)
            onUserReplace()
            swap(empty)
        } finally {
            dir.deleteRecursively()
        }
        publish()
        _edits.value++
    }

    // ---- snapshots ---------------------------------------------------------------------

    private fun stampOf(time: LocalDateTime) =
        "%04d%02d%02d-%02d%02d%02d".format(Locale.ROOT, time.year, time.monthValue, time.dayOfMonth, time.hour, time.minute, time.second)

    /** Local copies of the database, newest first. Photos stay in place and are not copied. */
    fun snapshots(): List<Snapshot> = snapshotDir.listFiles().orEmpty().mapNotNull { file ->
        val match = SNAPSHOT_NAME.matchEntire(file.name) ?: return@mapNotNull null
        val (kind, y, mo, d, h, mi, s) = match.destructured
        Snapshot(file, LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt()), kind == AUTO)
    }.sortedByDescending { it.time }

    /** Before the first change of a day, keep the state the day started with. */
    private fun dailySnapshot() {
        val today = today()
        if (snapshots().any { it.automatic && it.time.toLocalDate() == today }) return
        takeSnapshot(AUTO)
    }

    private fun takeSnapshot(kind: String) {
        val file = databaseFile
        if (!file.exists() || file.length() == 0L) return
        val target = File(snapshotDir, "$kind-${stampOf(LocalDateTime.now(clock))}.db.gz")
        writeDurably(target) { out ->
            val packed = GZIPOutputStream(out)
            file.inputStream().use { it.copyTo(packed) }
            packed.finish()
        }
        val all = snapshots()
        all.filter { it.automatic }.drop(KEEP_AUTO).forEach { it.file.delete() }
        // Frequent syncs must not push out the copies made before imports.
        val (synced, safety) = all.filterNot { it.automatic }.partition { it.file.name.startsWith(SYNC) }
        safety.drop(KEEP_SAFETY).forEach { it.file.delete() }
        synced.drop(KEEP_SYNC).forEach { it.file.delete() }
    }

    private fun restoreFile(snapshot: File, target: File) {
        GZIPInputStream(snapshot.inputStream()).use { input -> target.outputStream().use { input.copyTo(it) } }
    }

    suspend fun restore(snapshot: Snapshot) = locked {
        open()
        val dir = tempDir()
        try {
            val copy = File(dir, "restore.db")
            restoreFile(snapshot.file, copy)
            inspect(copy)
            takeSnapshot(SAFETY)
            onUserReplace()
            swap(copy)
        } finally {
            dir.deleteRecursively()
        }
        publish()
        _edits.value++
    }

    /** Keeps a safety copy now, for instance before the app is updated. */
    suspend fun safetyCopy() = locked {
        open()
        takeSnapshot(SAFETY)
    }

    // ---- sync ----------------------------------------------------------------------------

    private fun check(expected: Long) {
        if (generation != expected) {
            throw DataError(tr("данные заменены во время синхронизации", "the data was replaced during the sync"))
        }
    }

    /** True while nothing has been recorded: taking over another ledger loses nothing. */
    suspend fun isPristine(): Boolean = locked {
        open()
        val database = db!!
        database.count("SELECT count(*) FROM `transaction`") + database.count("SELECT count(*) FROM transfer") +
            database.count("SELECT count(*) FROM ml_payment") + database.count("SELECT count(*) FROM reminding") == 0L
    }

    /** The ledger alone, as a MoneyLog backup without photos and settings. */
    suspend fun exportLedger(expected: Long): ByteArray = locked {
        check(expected)
        open()
        val dir = tempDir()
        try {
            val copy = File(dir, "copy.db")
            copyDatabase(copy)
            openDatabase(copy).use { it.execSQL("VACUUM") }
            val out = ByteArrayOutputStream()
            NativeBackup.write(out, copy, emptyList(), LocalDateTime.now(clock), clock.instant())
            val bytes = out.toByteArray()
            inspect(NativeBackup.read(bytes.inputStream(), File(dir, "check")).database)
            bytes
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Unpacks and checks a ledger from the cloud into [dir]. */
    private fun unpack(ledger: ByteArray, dir: File): File {
        val database = NativeBackup.read(ledger.inputStream(), dir).database
        inspect(database)
        return database
    }

    suspend fun mergeFromCloud(ledger: ByteArray, expected: Long): CloudMerge = locked {
        check(expected)
        open()
        val dir = tempDir()
        try {
            val other = unpack(ledger, dir)
            var received = 0
            if (Merger.differences(db!!, other.path).incoming > 0) {
                takeSnapshot(SYNC)
                received = Merger.merge(db!!, other.path, clock.instant())
                publish()
            }
            CloudMerge(received, Merger.differences(db!!, other.path).outgoing > 0)
        } finally {
            dir.deleteRecursively()
        }
    }

    suspend fun replaceFromCloud(ledger: ByteArray, expected: Long): Int = locked {
        check(expected)
        open()
        val dir = tempDir()
        try {
            val other = unpack(ledger, dir)
            takeSnapshot(SAFETY)
            swap(other)
        } finally {
            dir.deleteRecursively()
        }
        publish()
        val ready = state.value as RepoState.Ready
        ready.ledger.txs.size + ready.ledger.transfers.size
    }

    /** File names of the photos the ledger refers to. */
    suspend fun referencedPhotos(): List<String> = locked {
        open()
        photoNames(db!!).filter { Unzip.safeName(it) }
    }

    suspend fun storePhoto(name: String, content: ByteArray) = locked {
        if (!Unzip.safeName(name)) throw DataError("unsafe file name")
        writeDurably(photoFile(name)) { it.write(content) }
    }

    companion object {
        const val DB_NAME = "moneylog.db"
        private const val ASIDE = ".old"
        private const val AUTO = "auto"
        private const val SAFETY = "safe"
        private const val SYNC = "sync"
        private const val KEEP_AUTO = 14
        private const val KEEP_SAFETY = 5
        private const val KEEP_SYNC = 5
        private val SNAPSHOT_NAME = Regex("(auto|safe|sync)-(\\d{4})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})(\\d{2})\\.db\\.gz")
    }
}
