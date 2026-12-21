package dev.moneylog

import android.content.Context
import dev.moneylog.core.tr
import dev.moneylog.data.Repository
import dev.moneylog.net.ApkCheck
import dev.moneylog.net.CloudAuthError
import dev.moneylog.net.Dropbox
import dev.moneylog.net.DropboxAuth
import dev.moneylog.net.HttpRequest
import dev.moneylog.net.NetError
import dev.moneylog.net.Release
import dev.moneylog.net.SyncEngine
import dev.moneylog.net.SyncMode
import dev.moneylog.net.SyncResult
import dev.moneylog.net.SyncStore
import dev.moneylog.net.Transport
import dev.moneylog.net.Updates
import dev.moneylog.net.UrlTransport
import dev.moneylog.net.Versions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState

    /** Downloaded and checked: the system installer takes it from here. */
    data class Ready(val release: Release, val file: File) : UpdateState

    /** [release] is set when the download can be tried again. */
    data class Failed(val message: String, val release: Release?) : UpdateState
}

/**
 * Everything that uses the network: the update check and the Dropbox sync. All of it is started
 * by the app being on screen; nothing is scheduled.
 */
class Online(
    private val context: Context,
    private val repo: Repository,
    private val transport: Transport = UrlTransport,
    defaultKey: String = BuildConfig.DROPBOX_KEY,
    private val installed: String = BuildConfig.VERSION_NAME,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    // ---- sync ----------------------------------------------------------------------------

    val sync = SyncStore(context, defaultKey)
    private val cacheDir = File(context.filesDir, "sync")
    private val engine = SyncEngine(repo, sync, cacheDir, clock, io)
    private val running = AtomicInteger()
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing

    init {
        repo.onUserReplace = { sync.requireChoice() }
    }

    val autoSyncAllowed: Boolean
        get() = sync.status.value.let { it.connected && it.auto && !it.blocked }

    /** Starts a sign-in and returns the page where Dropbox shows the code. */
    fun signInUrl(appKey: String): String {
        val key = appKey.trim().lowercase()
        if (!DropboxAuth.validKey(key)) throw NetError(tr("это не похоже на App key", "this does not look like an app key"))
        val verifier = DropboxAuth.newVerifier()
        sync.startSignIn(key, verifier)
        return DropboxAuth.authorizeUrl(key, verifier)
    }

    suspend fun finishSignIn(code: String) = withContext(io) {
        val verifier = sync.verifier ?: throw NetError(tr("сначала получите код", "get a code first"))
        if (code.isBlank()) throw NetError(tr("вставьте код", "paste the code"))
        val tokens = DropboxAuth.exchange(transport, sync.appKey, code.trim(), verifier)
        cacheDir.deleteRecursively()
        sync.connect(tokens, clock())
    }

    suspend fun disconnect() = withContext(io) {
        val token = sync.accessToken
        sync.disconnect()
        cacheDir.deleteRecursively()
        // Withdrawing the token on Dropbox's side is a courtesy: offline it simply expires.
        if (token != null) {
            try {
                transport.send(
                    HttpRequest("POST", "https://api.dropboxapi.com/2/auth/token/revoke", mapOf("Authorization" to "Bearer $token", "Content-Type" to "")),
                )
            } catch (e: NetError) {
                // Nothing to do: the phone has already forgotten the access.
            }
        }
    }

    /** Sets the encryption password; a copy already in the cloud must have the same one. */
    suspend fun setPassword(password: String) {
        if (!sync.status.value.connected) throw NetError(tr("Dropbox не подключён", "Dropbox is not connected"))
        engine.setPassword(Dropbox(sync, transport, clock), password)
    }

    suspend fun synchronise(mode: SyncMode? = null): SyncResult {
        _syncing.value = running.incrementAndGet() > 0
        try {
            if (!sync.status.value.connected) throw NetError(tr("Dropbox не подключён", "Dropbox is not connected"))
            return engine.run(Dropbox(sync, transport, clock), mode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CloudAuthError) {
            sync.lostAccess()
            sync.failed(e.message.orEmpty())
            throw e
        } catch (e: Exception) {
            sync.failed(e.message ?: e.javaClass.simpleName)
            throw e
        } finally {
            _syncing.value = running.decrementAndGet() > 0
        }
    }

    // ---- updates -------------------------------------------------------------------------

    private val store = context.getSharedPreferences("update", Context.MODE_PRIVATE)
    private val updates = Updates(transport)
    private val updateDir = File(context.cacheDir, "update")

    private val _autoCheck = MutableStateFlow(store.getBoolean("auto", true))
    val autoCheck: StateFlow<Boolean> = _autoCheck

    private val _skipped = MutableStateFlow(store.getString("skipped", null))
    /** A version the user does not want to be told about. */
    val skipped: StateFlow<String?> = _skipped

    private val _update = MutableStateFlow(remembered())
    val update: StateFlow<UpdateState> = _update

    private fun remembered(): UpdateState {
        val release = store.getString("release", null)?.let { Release.fromJson(it) }
        return if (release != null && Versions.newer(release.version, installed)) UpdateState.Available(release) else UpdateState.Idle
    }

    fun setAutoCheck(on: Boolean) {
        store.edit().putBoolean("auto", on).apply()
        _autoCheck.value = on
    }

    fun skip(version: String) {
        store.edit().putString("skipped", version).apply()
        _skipped.value = version
    }

    /** Unless [manual], looks at most once a day and stays quiet about trouble. */
    suspend fun checkForUpdate(manual: Boolean) {
        if (!checking.compareAndSet(false, true)) return
        try {
            look(manual)
        } finally {
            checking.set(false)
        }
    }

    private val checking = AtomicBoolean()

    private suspend fun look(manual: Boolean) {
        val before = _update.value
        if (before is UpdateState.Checking || before is UpdateState.Downloading) return
        if (!manual) {
            val since = clock() - store.getLong("checked", 0)
            if (!_autoCheck.value || since in 0 until CHECK_EVERY) return
        }
        if (manual) _update.value = UpdateState.Checking
        try {
            val release = withContext(io) { updates.latest() }
            store.edit().putLong("checked", clock()).apply()
            if (release != null && Versions.newer(release.version, installed)) {
                store.edit().putString("release", release.toJson()).apply()
                val downloaded = (before as? UpdateState.Ready)?.takeIf { it.release == release && it.file.isFile }
                _update.value = downloaded ?: UpdateState.Available(release)
            } else {
                store.edit().remove("release").apply()
                _update.value = if (manual) UpdateState.UpToDate else UpdateState.Idle
            }
        } catch (e: NetError) {
            if (manual) _update.value = UpdateState.Failed(e.message.orEmpty(), null)
        }
    }

    suspend fun downloadUpdate() {
        val release = when (val now = _update.value) {
            is UpdateState.Available -> now.release
            is UpdateState.Failed -> now.release ?: return
            else -> return
        }
        _update.value = UpdateState.Downloading(release, 0f)
        try {
            val file = withContext(io) {
                val file = updates.fetch(release, updateDir) { _update.value = UpdateState.Downloading(release, it) }
                ApkCheck.problem(context, file)?.let {
                    file.delete()
                    throw NetError(it)
                }
                file
            }
            repo.safetyCopy()
            _update.value = UpdateState.Ready(release, file)
        } catch (e: CancellationException) {
            _update.value = UpdateState.Available(release)
            throw e
        } catch (e: Exception) {
            _update.value = UpdateState.Failed(e.message ?: e.javaClass.simpleName, release)
        }
    }

    private companion object {
        const val CHECK_EVERY = 24 * 60 * 60 * 1000L
    }
}
