package dev.moneylog.net

import dev.moneylog.core.tr
import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class CloudFile(val name: String, val path: String, val rev: String, val size: Long, val hash: String)

/** The cloud holds something else than the writer expected: look again before writing. */
class CloudConflict : Exception("conflict")

/** The access was withdrawn; the user has to connect again. */
class CloudAuthError(message: String) : Exception(message)

/** The few things a sync needs from a cloud folder. Paths start with "/". */
interface CloudStore {
    fun find(path: String): CloudFile?

    /** Files directly inside [folder]; empty when it does not exist. */
    fun list(folder: String): List<CloudFile>

    fun download(path: String): Pair<CloudFile, ByteArray>

    /**
     * Writes a file. [expectedRev] names the version being replaced, null means the file must
     * not exist yet (or hold exactly this content). Throws [CloudConflict] otherwise.
     */
    fun upload(path: String, content: ByteArray, expectedRev: String?): CloudFile

    /** Removes a file or a folder with everything in it; nothing happens if it is not there. */
    fun delete(path: String)
}

interface TokenStore {
    val appKey: String
    val refreshToken: String?
    var accessToken: String?
    /** Epoch milliseconds. */
    var accessExpires: Long
}

class Tokens(val refresh: String, val access: String, val expiresIn: Long)

private fun form(vararg pairs: Pair<String, String>): ByteArray =
    pairs.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }.toByteArray(Charsets.UTF_8)

private val FORM = mapOf("Content-Type" to "application/x-www-form-urlencoded")
private const val TOKEN_URL = "https://api.dropboxapi.com/oauth2/token"

private fun jsonOf(response: HttpResponse): JSONObject = try {
    JSONObject(response.text())
} catch (e: JSONException) {
    JSONObject()
}

/**
 * Signing in the way "Remotely Save" does it: OAuth with PKCE and no redirect. Dropbox shows a
 * code, the user brings it back. The app never sees the password and holds no secret.
 */
object DropboxAuth {
    private val URL_SAFE = Base64.getUrlEncoder().withoutPadding()

    fun newVerifier(): String = URL_SAFE.encodeToString(ByteArray(48).also { SecureRandom().nextBytes(it) })

    fun challenge(verifier: String): String =
        URL_SAFE.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun validKey(appKey: String): Boolean = appKey.matches(Regex("[a-z0-9]{10,32}"))

    fun authorizeUrl(appKey: String, verifier: String): String =
        "https://www.dropbox.com/oauth2/authorize?client_id=${URLEncoder.encode(appKey, "UTF-8")}" +
            "&response_type=code&token_access_type=offline" +
            "&code_challenge=${challenge(verifier)}&code_challenge_method=S256"

    fun exchange(transport: Transport, appKey: String, code: String, verifier: String): Tokens {
        val response = transport.send(
            HttpRequest(
                "POST", TOKEN_URL, FORM,
                form("grant_type" to "authorization_code", "code" to code, "code_verifier" to verifier, "client_id" to appKey),
            ),
        )
        val json = jsonOf(response)
        if (response.code != 200) {
            throw NetError(
                tr("Dropbox не принял код. Получите новый и вставьте его целиком.", "Dropbox refused the code. Get a new one and paste all of it.") +
                    " (${json.optString("error_description").ifBlank { response.code.toString() }})",
                response.code,
            )
        }
        val refresh = json.optString("refresh_token")
        val access = json.optString("access_token")
        if (refresh.isBlank() || access.isBlank()) throw NetError(tr("Dropbox не выдал доступ", "Dropbox gave no access"))
        return Tokens(refresh, access, json.optLong("expires_in", 0))
    }
}

/** The app folder of a Dropbox account, over the plain HTTP API. */
class Dropbox(
    private val tokens: TokenStore,
    private val transport: Transport,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) : CloudStore {

    private fun withdrawn() = CloudAuthError(
        tr("Доступ к Dropbox отозван: подключите заново", "Dropbox access was withdrawn: connect again"),
    )

    private fun refresh() {
        val refresh = tokens.refreshToken ?: throw withdrawn()
        val response = retrying {
            transport.send(
                HttpRequest("POST", TOKEN_URL, FORM, form("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to tokens.appKey)),
            )
        }
        val json = jsonOf(response)
        if (response.code == 400 || response.code == 401) throw withdrawn()
        val access = json.optString("access_token")
        if (response.code != 200 || access.isBlank()) throw failure(response)
        tokens.accessToken = access
        tokens.accessExpires = clock() + json.optLong("expires_in", 0) * 1000
    }

    private fun access(): String {
        if (tokens.accessToken == null || clock() > tokens.accessExpires - 60_000) refresh()
        return tokens.accessToken ?: throw withdrawn()
    }

    /**
     * Repeats what may succeed a moment later: lost connections, "too many requests" and server
     * trouble. Repeating a write is safe because every write names the version it replaces.
     */
    private fun retrying(call: () -> HttpResponse): HttpResponse {
        var attempt = 0
        while (true) {
            val last = attempt >= RETRIES
            val response = try {
                call()
            } catch (e: NetError) {
                if (last) throw e
                null
            }
            if (response != null && (last || (response.code != 429 && response.code < 500))) return response
            val asked = response?.headers?.get("retry-after")?.toLongOrNull()
            pause(((asked ?: (1L shl attempt)) * 1000).coerceIn(500, 20_000))
            attempt++
        }
    }

    private fun authorised(request: (token: String) -> HttpRequest): HttpResponse {
        var response = retrying { transport.send(request(access())) }
        if (response.code == 401 && !response.text().contains("missing_scope")) {
            // The short-lived token ran out early: get a new one, once.
            tokens.accessToken = null
            response = retrying { transport.send(request(access())) }
            if (response.code == 401 && !response.text().contains("missing_scope")) throw withdrawn()
        }
        return response
    }

    private fun failure(response: HttpResponse): NetError {
        val summary = jsonOf(response).optString("error_summary").ifBlank { response.text().take(200) }
        val message = when {
            "missing_scope" in summary -> tr(
                "у приложения Dropbox не включены права на файлы (вкладка Permissions)",
                "the Dropbox app lacks the file permissions (Permissions tab)",
            )
            "insufficient_space" in summary -> tr("в Dropbox нет места", "Dropbox is full")
            response.code == 429 -> tr("Dropbox просит подождать, попробуйте позже", "Dropbox asks to wait, try later")
            else -> tr("Dropbox ответил ошибкой ${response.code}: ", "Dropbox error ${response.code}: ") + summary
        }
        return NetError(message, response.code)
    }

    private fun rpc(endpoint: String, argument: JSONObject): HttpResponse = authorised { token ->
        HttpRequest(
            "POST", "https://api.dropboxapi.com/2/$endpoint",
            mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"),
            argument.toString().toByteArray(Charsets.UTF_8),
        )
    }

    private fun content(endpoint: String, argument: JSONObject, type: String, body: ByteArray): HttpResponse = authorised { token ->
        HttpRequest(
            "POST", "https://content.dropboxapi.com/2/$endpoint",
            mapOf("Authorization" to "Bearer $token", "Dropbox-API-Arg" to headerSafe(argument), "Content-Type" to type),
            body,
        )
    }

    private fun file(json: JSONObject): CloudFile = try {
        CloudFile(
            name = json.getString("name"),
            path = json.optString("path_lower").ifBlank { "/" + json.getString("name") },
            rev = json.getString("rev"),
            size = json.getLong("size"),
            hash = json.optString("content_hash"),
        )
    } catch (e: JSONException) {
        throw NetError(tr("непонятный ответ Dropbox", "unexpected answer from Dropbox"))
    }

    private fun notFound(response: HttpResponse) =
        response.code == 409 && jsonOf(response).optString("error_summary").startsWith("path/not_found")

    override fun find(path: String): CloudFile? {
        val response = rpc("files/get_metadata", JSONObject().put("path", path))
        if (notFound(response)) return null
        if (response.code != 200) throw failure(response)
        val json = jsonOf(response)
        return if (json.optString(".tag") == "file") file(json) else null
    }

    override fun list(folder: String): List<CloudFile> {
        val out = ArrayList<CloudFile>()
        var response = rpc("files/list_folder", JSONObject().put("path", folder).put("limit", 2000))
        if (notFound(response)) return out
        while (true) {
            if (response.code != 200) throw failure(response)
            val json = jsonOf(response)
            val entries = json.optJSONArray("entries") ?: throw failure(response)
            for (i in 0 until entries.length()) {
                val entry = entries.getJSONObject(i)
                if (entry.optString(".tag") == "file") out.add(file(entry))
            }
            if (!json.optBoolean("has_more")) return out
            response = rpc("files/list_folder/continue", JSONObject().put("cursor", json.getString("cursor")))
        }
    }

    override fun download(path: String): Pair<CloudFile, ByteArray> {
        // The argument travels in a header; the body stays empty and untyped.
        val response = content("files/download", JSONObject().put("path", path), "", ByteArray(0))
        if (response.code != 200) throw failure(response)
        val header = response.headers["dropbox-api-result"] ?: throw NetError(tr("непонятный ответ Dropbox", "unexpected answer from Dropbox"))
        val info = file(try {
            JSONObject(header)
        } catch (e: JSONException) {
            JSONObject()
        })
        if (response.body.size.toLong() != info.size || (info.hash.isNotEmpty() && contentHash(response.body) != info.hash)) {
            throw NetError(tr("файл из Dropbox пришёл повреждённым", "the file from Dropbox arrived damaged"))
        }
        return info to response.body
    }

    override fun upload(path: String, content: ByteArray, expectedRev: String?): CloudFile {
        val mode: Any = if (expectedRev == null) "add" else JSONObject().put(".tag", "update").put("update", expectedRev)
        val argument = JSONObject()
            .put("path", path)
            .put("mode", mode)
            .put("autorename", false)
            .put("mute", true)
            .put("strict_conflict", expectedRev != null)
        val response = content("files/upload", argument, "application/octet-stream", content)
        if (response.code == 409 && jsonOf(response).optString("error_summary").startsWith("path/conflict")) throw CloudConflict()
        if (response.code != 200) throw failure(response)
        val info = file(jsonOf(response))
        if (info.size != content.size.toLong() || (info.hash.isNotEmpty() && info.hash != contentHash(content))) {
            throw NetError(tr("Dropbox получил файл повреждённым", "Dropbox received a damaged file"))
        }
        return info
    }

    override fun delete(path: String) {
        val response = rpc("files/delete_v2", JSONObject().put("path", path))
        if (response.code == 409 && jsonOf(response).optString("error_summary").startsWith("path_lookup/not_found")) return
        if (response.code != 200) throw failure(response)
    }

    companion object {
        private const val RETRIES = 3
        private const val BLOCK = 4 * 1024 * 1024

        /** Dropbox's own checksum: SHA-256 over the SHA-256 of every 4 MB block. */
        fun contentHash(data: ByteArray): String {
            val whole = MessageDigest.getInstance("SHA-256")
            var offset = 0
            while (offset < data.size) {
                val block = MessageDigest.getInstance("SHA-256")
                block.update(data, offset, minOf(BLOCK, data.size - offset))
                whole.update(block.digest())
                offset += BLOCK
            }
            return whole.digest().joinToString("") { "%02x".format(it) }
        }

        /** HTTP headers carry ASCII only: everything else is written as a JSON escape. */
        fun headerSafe(json: JSONObject): String {
            val out = StringBuilder()
            for (c in json.toString()) {
                if (c.code < 0x7f) out.append(c) else out.append("\\u%04x".format(c.code))
            }
            return out.toString()
        }
    }
}
