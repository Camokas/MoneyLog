package dev.moneylog

import dev.moneylog.net.Dropbox
import dev.moneylog.net.HttpRequest
import dev.moneylog.net.HttpResponse
import dev.moneylog.net.NetError
import dev.moneylog.net.Transport
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64

/** GitHub and a Dropbox app folder, in memory, answering the way their HTTP APIs do. */
class FakeNet : Transport {
    class Stored(val rev: String, val content: ByteArray)

    val files = LinkedHashMap<String, Stored>()
    val requests = ArrayList<String>()
    var offline = false

    /** Answers given instead of the real ones, one per request. */
    val trouble = ArrayDeque<Pair<(HttpRequest) -> Boolean, HttpResponse>>()

    /** Runs once, just before the next upload of this path is judged. */
    var beforeUpload: Pair<String, () -> Unit>? = null

    var releaseJson: String? = null
    val downloads = HashMap<String, ByteArray>()

    /** The code challenge of the sign-in page that was "opened". */
    var challenge: String? = null
    var refreshWorks = true
    private var issued = 0
    private var access = ""
    private var revision = 0

    val uploads: Int get() = requests.count { it.endsWith("files/upload") }

    fun expireToken() {
        access = "gone"
    }

    fun put(path: String, content: ByteArray) {
        files[path] = Stored("%09x".format(++revision), content)
    }

    private fun json(code: Int, body: JSONObject, headers: Map<String, String> = emptyMap()) =
        HttpResponse(code, headers, body.toString().toByteArray())

    private fun error(code: Int, summary: String) = json(code, JSONObject().put("error_summary", summary))

    private fun meta(path: String, file: Stored) = JSONObject()
        .put(".tag", "file")
        .put("name", path.substringAfterLast('/'))
        .put("path_lower", path.lowercase())
        .put("rev", file.rev)
        .put("size", file.content.size)
        .put("content_hash", Dropbox.contentHash(file.content))

    private fun newToken(): String {
        access = "access-${++issued}"
        return access
    }

    override fun send(request: HttpRequest): HttpResponse {
        if (offline) throw NetError("no connection")
        requests.add(request.url)
        val first = trouble.firstOrNull()
        if (first != null && first.first(request)) {
            trouble.removeFirst()
            return first.second
        }
        return when {
            request.url.startsWith("https://api.github.com/") ->
                releaseJson?.let { HttpResponse(200, emptyMap(), it.toByteArray()) } ?: error(404, "Not Found")
            request.url == "https://api.dropboxapi.com/oauth2/token" -> token(request)
            else -> dropbox(request)
        }
    }

    private fun token(request: HttpRequest): HttpResponse {
        val form = String(request.body!!).split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        check("client_secret" !in form) { "the app must not hold a secret" }
        return when (form["grant_type"]) {
            "authorization_code" -> {
                val digest = MessageDigest.getInstance("SHA-256").digest(form.getValue("code_verifier").toByteArray())
                if (form["code"] != "good" || Base64.getUrlEncoder().withoutPadding().encodeToString(digest) != challenge) {
                    error(400, "invalid_grant")
                } else {
                    json(200, JSONObject().put("access_token", newToken()).put("refresh_token", "refresh").put("expires_in", 14400))
                }
            }
            else -> if (refreshWorks && form["refresh_token"] == "refresh") {
                json(200, JSONObject().put("access_token", newToken()).put("expires_in", 14400))
            } else {
                error(400, "invalid_grant")
            }
        }
    }

    private fun dropbox(request: HttpRequest): HttpResponse {
        if (request.headers["Authorization"] != "Bearer $access") return error(401, "expired_access_token/")
        val endpoint = request.url.substringAfter("/2/")
        val header = request.headers["Dropbox-API-Arg"]
        val argument = when {
            header != null -> JSONObject(header)
            request.body?.isNotEmpty() == true -> JSONObject(String(request.body!!))
            else -> JSONObject()
        }
        val path = argument.optString("path")
        return when (endpoint) {
            "files/get_metadata" -> files[path]?.let { json(200, meta(path, it)) } ?: error(409, "path/not_found/")
            "files/list_folder" -> listing(path, 0)
            "files/list_folder/continue" -> argument.getString("cursor").split('|').let { listing(it[0], it[1].toInt()) }
            "files/download" -> {
                check(request.headers["Content-Type"] == "") { "download takes no content type" }
                files[path]?.let { HttpResponse(200, mapOf("dropbox-api-result" to meta(path, it).toString()), it.content) }
                    ?: error(409, "path/not_found/")
            }
            "files/upload" -> {
                check(request.headers["Content-Type"] == "application/octet-stream")
                beforeUpload?.takeIf { it.first == path }?.let {
                    beforeUpload = null
                    it.second()
                }
                val there = files[path]
                val mode = argument.get("mode")
                val content = request.body!!
                val allowed = if (mode == "add") {
                    there == null || !argument.getBoolean("strict_conflict") && there.content.contentEquals(content)
                } else {
                    there == null || there.rev == (mode as JSONObject).getString("update")
                }
                if (!allowed) return error(409, "path/conflict/file/")
                put(path, content)
                json(200, meta(path, files.getValue(path)))
            }
            "files/delete_v2" -> {
                val gone = files.keys.filter { it == path || it.startsWith("$path/") }
                if (gone.isEmpty()) {
                    error(409, "path_lookup/not_found/")
                } else {
                    gone.forEach { files.remove(it) }
                    json(200, JSONObject())
                }
            }
            "auth/token/revoke" -> json(200, JSONObject())
            else -> error(400, "unknown endpoint $endpoint")
        }
    }

    /** Two entries a page, so that continuing is exercised. */
    private fun listing(folder: String, from: Int): HttpResponse {
        val inside = files.filterKeys { it.substringBeforeLast('/') == folder }.entries.toList()
        if (inside.isEmpty()) return error(409, "path/not_found/")
        val page = JSONArray()
        inside.drop(from).take(2).forEach { page.put(meta(it.key, it.value)) }
        return json(
            200,
            JSONObject().put("entries", page).put("has_more", from + 2 < inside.size).put("cursor", "$folder|${from + 2}"),
        )
    }

    override fun download(url: String, headers: Map<String, String>, target: File, limit: Long, progress: (Long) -> Unit) {
        if (offline) throw NetError("no connection")
        requests.add(url)
        val content = downloads[url] ?: throw NetError("not found", 404)
        if (content.size > limit) throw NetError("too large")
        target.writeBytes(content)
        progress(content.size.toLong())
    }
}
