package dev.moneylog.net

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
}

/**
 * Keeps the phone and one cloud folder alike. The folder holds `ledger.mlog` (the database in
 * MoneyLog's backup format) and `photos/`, which are written once and never changed.
 *
 * Safety rules: photos go up before the ledger that names them; the ledger is only ever
 * replaced if it still is the version that was read; a merge never deletes anything that was
 * not marked deleted; and the phone keeps a snapshot before it takes anything over.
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
            while (true) {
                try {
                    return@withContext once(store, mode)
                } catch (e: CloudConflict) {
                    // Another device wrote in between: read its version and try again.
                    if (++conflicts >= ATTEMPTS) throw e
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
    }

    private suspend fun once(store: CloudStore, requested: SyncMode?): SyncResult {
        val account = state.refreshToken
        val generation = repo.generation
        val remote = store.find(LEDGER)

        if (remote == null) {
            val sent = sendPhotos(store)
            val ledger = repo.exportLedger(generation)
            val written = store.upload(LEDGER, ledger, null)
            remember(written, ledger, account, generation)
            return SyncResult.Done(0, true, sent.first, 0, sent.second)
        }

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

        if (mode == SyncMode.TAKE_PHONE) {
            val sent = sendPhotos(store)
            val ledger = repo.exportLedger(generation)
            val written = store.upload(LEDGER, ledger, remote.rev)
            remember(written, ledger, account, generation)
            return SyncResult.Done(0, true, sent.first, 0, sent.second)
        }

        val cached = cache.takeIf { remote.rev == state.rev && it.isFile }?.readBytes()
            ?.takeIf { Dropbox.contentHash(it) == remote.hash }
        val (info, theirs) = if (cached != null) remote to cached else store.download(LEDGER)

        if (mode == SyncMode.TAKE_CLOUD) {
            val received = repo.replaceFromCloud(theirs, generation)
            // Replacing the data raised the generation; what follows belongs to the new one.
            val after = repo.generation
            // The ledger is in place: photos that fail now are simply fetched next time.
            remember(info, theirs, account, after)
            val photos = receivePhotos(store)
            return SyncResult.Done(received, false, 0, photos.first, photos.second)
        }

        val merged = repo.mergeFromCloud(theirs, generation)
        val sent = sendPhotos(store)
        var current = info
        var content = theirs
        if (merged.localNews) {
            content = repo.exportLedger(generation)
            current = store.upload(LEDGER, content, info.rev)
        }
        remember(current, content, account, generation)
        val photos = receivePhotos(store)
        return SyncResult.Done(merged.received, merged.localNews, sent.first, photos.first, photos.second)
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
    private suspend fun sendPhotos(store: CloudStore): Pair<Int, Int> {
        val wanted = repo.referencedPhotos()
        if (wanted.isEmpty()) return 0 to 0
        val there = store.list(PHOTOS).map { it.name.lowercase() }.toSet()
        var sent = 0
        var nowhere = 0
        for (name in wanted) {
            if (name.lowercase() in there) continue
            val file = repo.photoFile(name)
            if (!file.isFile) {
                nowhere++
                continue
            }
            try {
                store.upload("$PHOTOS/$name", file.readBytes(), null)
                sent++
            } catch (e: CloudConflict) {
                // Another device put a photo of this name there meanwhile; names are unique.
            }
        }
        return sent to nowhere
    }

    /** Downloads what the phone lacks. Returns how many came and how many are nowhere. */
    private suspend fun receivePhotos(store: CloudStore): Pair<Int, Int> {
        val wanted = repo.referencedPhotos().filter { !repo.photoFile(it).isFile }
        if (wanted.isEmpty()) return 0 to 0
        val there = store.list(PHOTOS).associateBy { it.name.lowercase() }
        var received = 0
        var nowhere = 0
        for (name in wanted) {
            if (name.lowercase() !in there) {
                nowhere++
                continue
            }
            repo.storePhoto(name, store.download("$PHOTOS/$name").second)
            received++
        }
        return received to nowhere
    }

    companion object {
        const val LEDGER = "/ledger.mlog"
        const val PHOTOS = "/photos"
        private const val ATTEMPTS = 4
    }
}
