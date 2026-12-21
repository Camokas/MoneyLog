package dev.moneylog.net

import dev.moneylog.core.tr
import dev.moneylog.data.DataError
import dev.moneylog.data.Repository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class SyncMode {
    /** Both sides keep their news; the later edit of a record wins. */
    MERGE,

    /** The phone becomes what the cloud holds. */
    TAKE_CLOUD,

    /** The cloud becomes what the phone holds. */
    TAKE_PHONE,
}

sealed interface SyncResult {
    data class Done(
        /** Records that came from the cloud. */
        val received: Int,
        val sent: Boolean,
        val photosSent: Int,
        val photosReceived: Int,
        /** Photos the ledger refers to that neither side has. */
        val photosMissing: Int,
    ) : SyncResult

    data object NeedsChoice : SyncResult

    /** No password yet, or the cloud copy is sealed with another one. */
    data object NeedsPassword : SyncResult
}

/**
 * Keeps the phone and one cloud folder alike. The folder holds `ledger.mlog` (the database in
 * MoneyLog's backup format) and the photos, which are written once and never changed, in
 * `enc-<key id>/`. Everything is sealed with [CloudKey] before it leaves the phone and opened
 * after it arrives. Unencrypted files of version 1.0.0 (a plain ledger and `photos/`) are taken
 * over, written again sealed and then removed.
 *
 * Safety rules: photos go up before the ledger that names them; the ledger is only ever
 * replaced if it still is the version that was read; a merge never deletes anything that was
 * not marked deleted; the phone keeps a snapshot before it takes anything over; nothing is
 * written over a copy sealed with another password; and unencrypted files are removed only
 * after the sealed ones are up.
 */
class SyncEngine(
    private val repo: Repository,
    private val state: SyncStore,
    /** Holds a copy of the cloud ledger seen last, to avoid downloading it again. */
    private val cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private val cache get() = File(cacheDir, "ledger.mlog")

    /** [mode] null = decide: merge, or ask when joining two ledgers for the first time. */
    suspend fun run(store: CloudStore, mode: SyncMode? = null): SyncResult = mutex.withLock {
        withContext(io) {
            var conflicts = 0
            var result: SyncResult? = null
            while (result == null) {
                try {
                    result = once(store, mode)
                } catch (e: CloudConflict) {
                    // Another device wrote in between: read its version and try again.
                    if (++conflicts >= ATTEMPTS) throw e
                }
            }
            result
        }
    }

    /**
     * Takes the password. If the cloud already holds a sealed copy it must be that copy's,
     * otherwise [WrongPassword]; else it becomes the password of the copy to be written.
     */
    suspend fun setPassword(store: CloudStore, password: String) = mutex.withLock {
        withContext(io) {
            if (!CloudKey.acceptable(password)) {
                throw NetError(
                    tr(
                        "пароль — не короче ${CloudKey.MIN_PASSWORD} символов",
                        "the password needs at least ${CloudKey.MIN_PASSWORD} characters",
                    ),
                )
            }
            val raw = store.find(LEDGER)?.let { store.download(LEDGER).second }
            val header = raw?.let { CloudKey.header(it) }
            val key = if (raw != null && header != null) {
                CloudKey.derive(password, header).takeIf { it.open(CloudKey.LEDGER_LABEL, raw) != null }
                    ?: throw WrongPassword()
            } else {
                CloudKey.create(password)
            }
            state.setKey(key)
        }
    }

    private fun isZip(content: ByteArray) =
        content.size > 2 && content[0] == 'P'.code.toByte() && content[1] == 'K'.code.toByte()

    private suspend fun once(store: CloudStore, requested: SyncMode?): SyncResult {
        // Without a key nothing at all is sent.
        val key = state.key ?: return SyncResult.NeedsPassword
        val account = state.refreshToken
        var generation = repo.generation
        val remote = store.find(LEDGER)

        if (remote == null) {
            val sweep = state.sweepPlain
            val rescued = if (sweep) rescuePlainPhotos(store) else 0
            val sent = sendPhotos(store, key)
            val ledger = key.seal(CloudKey.LEDGER_LABEL, repo.exportLedger(generation))
            val written = store.upload(LEDGER, ledger, null)
            remember(written, ledger, account, generation)
            if (sweep) sweep(store, generation)
            return SyncResult.Done(0, true, sent.first, rescued, sent.second)
        }

        val cached = cache.takeIf { remote.rev == state.rev && it.isFile }?.readBytes()
            ?.takeIf { Dropbox.contentHash(it) == remote.hash }
        val (info, raw) = if (cached != null) remote to cached else store.download(LEDGER)

        val header = CloudKey.header(raw)
        if (header != null && !key.fits(header)) {
            state.forgetKey()
            return SyncResult.NeedsPassword
        }
        /** Written by version 1.0.0: to be replaced by a sealed one. */
        val plain = header == null && isZip(raw)
        val sweep = plain || state.sweepPlain

        val mode = requested ?: when {
            // Data was replaced or wiped on this phone: only the user knows what should win.
            state.status.value.choiceNeeded -> return SyncResult.NeedsChoice
            state.rev != null -> SyncMode.MERGE
            repo.isPristine() -> SyncMode.TAKE_CLOUD
            else -> {
                state.requireChoice()
                return SyncResult.NeedsChoice
            }
        }

        fun content(): ByteArray = if (plain) {
            raw
        } else {
            key.open(CloudKey.LEDGER_LABEL, raw) ?: throw DataError(tr("файл в Dropbox повреждён", "the file in Dropbox is damaged"))
        }

        var received = 0
        var send = true
        when (mode) {
            SyncMode.MERGE -> {
                val merged = repo.mergeFromCloud(content(), generation)
                received = merged.received
                send = merged.localNews || plain
            }
            SyncMode.TAKE_CLOUD -> {
                received = repo.replaceFromCloud(content(), generation)
                // Replacing the data raised the generation; what follows belongs to the new one.
                generation = repo.generation
                send = plain
            }
            SyncMode.TAKE_PHONE -> Unit
        }

        // Before anything unencrypted is removed, the phone holds every photo only it has.
        val rescued = if (sweep) rescuePlainPhotos(store) else 0
        val sent = sendPhotos(store, key)
        var current = info
        var written = raw
        if (send) {
            written = key.seal(CloudKey.LEDGER_LABEL, repo.exportLedger(generation))
            current = store.upload(LEDGER, written, info.rev)
        }
        // The ledger is in place: photos that fail from here on are simply fetched next time.
        remember(current, written, account, generation)
        if (sweep) sweep(store, generation)
        val photos = receivePhotos(store, key)
        return SyncResult.Done(received, send, sent.first, rescued + photos.first, photos.second)
    }

    /** Removes the unencrypted photos, now that sealed copies are up. */
    private fun sweep(store: CloudStore, generation: Long) {
        // Data replaced meanwhile: those photos may be needed yet. The next sync comes back here.
        if (repo.generation != generation) return
        store.delete(PLAIN_PHOTOS)
        state.swept()
    }

    private fun remember(file: CloudFile, content: ByteArray, account: String?, generation: Long) {
        // Disconnected or data replaced meanwhile: this result must not count.
        if (state.refreshToken != account || repo.generation != generation) return
        cacheDir.mkdirs()
        val temp = File(cacheDir, "ledger.tmp")
        temp.writeBytes(content)
        cache.delete()
        temp.renameTo(cache)
        state.succeeded(file.rev, clock())
        // Replaced in the very moment of writing that down.
        if (repo.generation != generation) state.requireChoice()
    }

    /** Uploads what the cloud lacks. Returns how many went up and how many are nowhere. */
    private suspend fun sendPhotos(store: CloudStore, key: CloudKey): Pair<Int, Int> {
        val wanted = repo.referencedPhotos()
        if (wanted.isEmpty()) return 0 to 0
        val there = store.list(key.photoFolder).map { it.name.lowercase() }.toSet()
        var sent = 0
        var nowhere = 0
        for (name in wanted) {
            if (key.photoName(name) in there) continue
            val file = repo.photoFile(name)
            if (!file.isFile) {
                nowhere++
                continue
            }
            try {
                store.upload("${key.photoFolder}/${key.photoName(name)}", key.seal(CloudKey.photoLabel(name), file.readBytes()), null)
                sent++
            } catch (e: CloudConflict) {
                // Another device put this photo there meanwhile.
            }
        }
        return sent to nowhere
    }

    private suspend fun missingPhotos(): List<String> = repo.referencedPhotos().filter { !repo.photoFile(it).isFile }

    /** Downloads what the phone lacks. Returns how many came and how many are nowhere. */
    private suspend fun receivePhotos(store: CloudStore, key: CloudKey): Pair<Int, Int> {
        val wanted = missingPhotos()
        if (wanted.isEmpty()) return 0 to 0
        val there = store.list(key.photoFolder).map { it.name.lowercase() }.toSet()
        var received = 0
        var nowhere = 0
        for (name in wanted) {
            if (key.photoName(name) !in there) {
                nowhere++
                continue
            }
            val bytes = store.download("${key.photoFolder}/${key.photoName(name)}").second
            val photo = key.open(CloudKey.photoLabel(name), bytes)
                ?: throw DataError(tr("фото в Dropbox повреждено: $name", "a photo in Dropbox is damaged: $name"))
            repo.storePhoto(name, photo)
            received++
        }
        return received to nowhere
    }

    /** Downloads the photos the phone lacks that still lie unencrypted. Returns how many. */
    private suspend fun rescuePlainPhotos(store: CloudStore): Int {
        val wanted = missingPhotos()
        if (wanted.isEmpty()) return 0
        val there = store.list(PLAIN_PHOTOS).map { it.name.lowercase() }.toSet()
        var received = 0
        for (name in wanted) {
            if (name.lowercase() !in there) continue
            repo.storePhoto(name, store.download("$PLAIN_PHOTOS/$name").second)
            received++
        }
        return received
    }

    companion object {
        const val LEDGER = "/ledger.mlog"
        private const val PLAIN_PHOTOS = "/photos"
        private const val ATTEMPTS = 4
    }
}
