package dev.moneylog.net

import dev.moneylog.core.tr
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
)

/** [headers] have lower-case names. */
class HttpResponse(val code: Int, val headers: Map<String, String>, val body: ByteArray) {
    fun text(): String = String(body, Charsets.UTF_8)
}

/** The server could not be reached, or answered in a way that cannot be used. */
class NetError(message: String, val code: Int = 0) : Exception(message)

/**
 * The only two ways the app talks to the network. Nothing here runs unless a screen of the app
 * asks for it: the update check and the Dropbox sync.
 */
interface Transport {
    /** Any HTTP status is a response; throws [NetError] when there is none. */
    fun send(request: HttpRequest): HttpResponse

    /** Saves the body of a successful GET into [target]; [progress] gets the bytes so far. */
    fun download(url: String, headers: Map<String, String>, target: File, limit: Long, progress: (Long) -> Unit)
}

object UrlTransport : Transport {
    private const val CONNECT_TIMEOUT = 15_000
    private const val READ_TIMEOUT = 45_000

    /** Far above a ledger or a photo; a runaway answer must not fill the memory. */
    private const val MAX_BODY = 128L * 1024 * 1024

    private fun open(url: String, headers: Map<String, String>): HttpURLConnection {
        if (!url.startsWith("https://")) throw NetError("refusing a connection without TLS")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT
        connection.readTimeout = READ_TIMEOUT
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return connection
    }

    private fun copy(input: InputStream, output: OutputStream, limit: Long, progress: (Long) -> Unit = {}) {
        val buffer = ByteArray(65_536)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) throw NetError(tr("слишком большой ответ", "the answer is too large"))
            output.write(buffer, 0, n)
            progress(total)
        }
    }

    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw NetError(tr("нет соединения: ", "no connection: ") + (e.message ?: e.javaClass.simpleName))
    }

    override fun send(request: HttpRequest): HttpResponse = guarded {
        val connection = open(request.url, request.headers)
        try {
            connection.requestMethod = request.method
            request.body?.let { body ->
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            val bytes = ByteArrayOutputStream()
            (if (code >= 400) connection.errorStream else connection.inputStream)?.use { copy(it, bytes, MAX_BODY) }
            val headers = HashMap<String, String>()
            connection.headerFields.forEach { (name, values) ->
                if (name != null) headers[name.lowercase()] = values.joinToString(",")
            }
            HttpResponse(code, headers, bytes.toByteArray())
        } finally {
            connection.disconnect()
        }
    }

    override fun download(url: String, headers: Map<String, String>, target: File, limit: Long, progress: (Long) -> Unit) {
        guarded {
            val connection = open(url, headers)
            try {
                val code = connection.responseCode
                if (code != 200) throw NetError(tr("сервер ответил $code", "the server answered $code"), code)
                // A redirect to another site stays on TLS or is not followed at all.
                connection.inputStream.use { input -> target.outputStream().use { copy(input, it, limit, progress) } }
            } finally {
                connection.disconnect()
            }
        }
    }
}
