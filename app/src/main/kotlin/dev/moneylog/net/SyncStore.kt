package dev.moneylog.net

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the screens show about the sync. */
data class SyncStatus(
    val appKey: String = "",
    val connected: Boolean = false,
    /** Sync when the app is opened and after changes, while it is on screen. */
    val auto: Boolean = true,
    /** Epoch milliseconds of the last successful sync, 0 = never. */
    val lastSync: Long = 0,
    val lastError: String? = null,
    /** The user must say how phone and cloud are to be joined before anything is synced. */
    val choiceNeeded: Boolean = false,
    /** A sign-in was started and waits for its code. */
    val awaitingCode: Boolean = false,
    /** Nothing syncs until the encryption password is entered. */
    val passwordNeeded: Boolean = false,
) {
    /** The sync waits for the user. */
    val blocked: Boolean get() = choiceNeeded || passwordNeeded
}

/**
 * The connection to the cloud and what is known about it. Kept in its own preferences file,
 * which neither app backups nor the system's backup carry anywhere.
 */
class SyncStore(context: Context, private val defaultKey: String = "") : TokenStore {
    private val store = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val _status = MutableStateFlow(read())
    val status: StateFlow<SyncStatus> = _status

    private fun read() = SyncStatus(
        appKey = store.getString("appKey", null) ?: defaultKey,
        connected = store.contains("refresh"),
        auto = store.getBoolean("auto", true),
        lastSync = store.getLong("lastSync", 0),
        lastError = store.getString("lastError", null),
        choiceNeeded = store.getBoolean("choice", false),
        awaitingCode = store.contains("verifier"),
        passwordNeeded = store.contains("refresh") && !store.contains("key"),
    )

    @Synchronized
    private fun write(change: SharedPreferences.Editor.() -> Unit) {
        store.edit().apply(change).commit()
        _status.value = read()
    }

    override val appKey: String get() = status.value.appKey
    override val refreshToken: String? get() = store.getString("refresh", null)

    override var accessToken: String?
        get() = store.getString("access", null)
        set(value) = write { if (value == null) remove("access") else putString("access", value) }

    override var accessExpires: Long
        get() = store.getLong("accessExpires", 0)
        set(value) = write { putLong("accessExpires", value) }

    var auto: Boolean
        get() = status.value.auto
        set(value) = write { putBoolean("auto", value) }

    /** The version of the cloud ledger this phone saw last, null = never synced. */
    val rev: String? get() = store.getString("rev", null)

    val verifier: String? get() = store.getString("verifier", null)

    /** What the password became; everything sent to the cloud is sealed with it. */
    val key: CloudKey? get() = store.getString("key", null)?.let { CloudKey.decode(it) }

    /** Unencrypted files may still lie in the cloud, left by version 1.0.0. */
    val sweepPlain: Boolean get() = store.getBoolean("sweep", false)

    fun startSignIn(appKey: String, verifier: String) = write {
        putString("appKey", appKey)
        putString("verifier", verifier)
    }

    fun connect(tokens: Tokens, now: Long) = write {
        remove("verifier")
        remove("rev")
        remove("lastError")
        putLong("lastSync", 0)
        putBoolean("choice", false)
        putString("refresh", tokens.refresh)
        putString("access", tokens.access)
        putLong("accessExpires", now + tokens.expiresIn * 1000)
    }

    fun setKey(key: CloudKey) = write {
        putString("key", key.encode())
        putBoolean("sweep", true)
        remove("lastError")
    }

    /** The cloud copy turned out to be sealed with another password. */
    fun forgetKey() = write { remove("key") }

    fun swept() = write { remove("sweep") }

    /** The user disconnects: everything about the cloud is forgotten, the key included. */
    fun disconnect() = write { (ACCESS + listOf("key", "sweep")).forEach { remove(it) } }

    /** Dropbox withdrew the access. The key stays for when it is given again. */
    fun lostAccess() = write { ACCESS.forEach { remove(it) } }

    fun succeeded(rev: String, now: Long) = write {
        putString("rev", rev)
        putLong("lastSync", now)
        remove("lastError")
        putBoolean("choice", false)
    }

    fun failed(message: String) = write { putString("lastError", message) }

    /** After the data on the phone was replaced, merging it silently would undo that. */
    fun requireChoice() {
        if (refreshToken == null) return
        write {
            remove("rev")
            putBoolean("choice", true)
        }
    }

    private companion object {
        val ACCESS = listOf("verifier", "refresh", "access", "accessExpires", "rev", "lastError", "lastSync", "choice")
    }
}
