package dev.moneylog.net

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import dev.moneylog.core.tr
import dev.moneylog.data.sha256
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/** A published version of the app. */
data class Release(
    val version: String,
    val notes: String,
    val page: String,
    val apkUrl: String,
    val size: Long,
    /** Lower-case hex, as GitHub computed it for the uploaded file. */
    val sha256: String,
) {
    fun toJson(): String = JSONObject()
        .put("version", version).put("notes", notes).put("page", page)
        .put("apkUrl", apkUrl).put("size", size).put("sha256", sha256)
        .toString()

    companion object {
        fun fromJson(text: String): Release? = try {
            JSONObject(text).let {
                Release(
                    it.getString("version"), it.getString("notes"), it.getString("page"),
                    it.getString("apkUrl"), it.getLong("size"), it.getString("sha256"),
                )
            }
        } catch (e: JSONException) {
            null
        }
    }
}

object Versions {
    private val SHAPE = Regex("[vV]?(\\d{1,6}(?:\\.\\d{1,6}){0,3})")

    /** "v1.2.0" → [1, 2, 0]; null for anything that is not a plain release number. */
    fun parse(text: String): List<Int>? =
        SHAPE.matchEntire(text.trim())?.groupValues?.get(1)?.split('.')?.map { it.toInt() }

    fun newer(candidate: String, than: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(than) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

/** Looks for new versions among the GitHub releases and fetches their APK. */
class Updates(private val transport: Transport, private val repository: String = REPOSITORY) {
    private val headers = mapOf(
        "Accept" to "application/vnd.github+json",
        "User-Agent" to "MoneyLog",
        "X-GitHub-Api-Version" to "2022-11-28",
    )

    /** The newest release, or null when there is none to offer. */
    fun latest(): Release? {
        val response = transport.send(
            HttpRequest("GET", "https://api.github.com/repos/$repository/releases/latest", headers),
        )
        if (response.code == 404) return null
        if (response.code == 403 || response.code == 429) {
            throw NetError(tr("GitHub просит подождать, попробуйте позже", "GitHub asks to wait, try later"), response.code)
        }
        if (response.code != 200) {
            throw NetError(tr("GitHub ответил ${response.code}", "GitHub answered ${response.code}"), response.code)
        }
        return parse(response.text())
    }

    fun parse(text: String): Release? = try {
        val json = JSONObject(text)
        val tag = json.getString("tag_name")
        val assets = json.getJSONArray("assets")
        var found: Release? = null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            if (!asset.getString("name").endsWith(".apk")) continue
            val url = asset.getString("browser_download_url")
            val digest = asset.optString("digest").removePrefix("sha256:").lowercase()
            // Without a checksum the file could not be verified, and so is not offered.
            if (!url.startsWith("https://github.com/$repository/releases/download/")) continue
            if (!digest.matches(Regex("[0-9a-f]{64}"))) continue
            val version = Versions.parse(tag)?.joinToString(".") ?: continue
            found = Release(
                version = version,
                notes = if (json.isNull("body")) "" else json.optString("body"),
                page = json.optString("html_url"),
                apkUrl = url,
                size = asset.getLong("size"),
                sha256 = digest,
            )
            break
        }
        found
    } catch (e: JSONException) {
        throw NetError(tr("непонятный ответ GitHub", "unexpected answer from GitHub"))
    }

    /** Downloads the APK into [dir]; the result matches the published checksum exactly. */
    fun fetch(release: Release, dir: File, progress: (Float) -> Unit): File {
        if (release.size <= 0 || release.size > MAX_APK) throw NetError(tr("странный размер файла", "odd file size"))
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "moneylog-${release.version}.apk")
        val part = File(dir, "download.part")
        try {
            transport.download(release.apkUrl, mapOf("User-Agent" to "MoneyLog"), part, release.size) {
                progress((it.toFloat() / release.size).coerceIn(0f, 1f))
            }
            if (part.length() != release.size || sha256(part) != release.sha256) {
                throw NetError(tr("файл скачался повреждённым", "the download is damaged"))
            }
            if (!part.renameTo(target)) throw NetError(tr("не удалось сохранить файл", "cannot save the file"))
        } finally {
            part.delete()
        }
        return target
    }

    companion object {
        const val REPOSITORY = "Camokas/MoneyLog"
        private const val MAX_APK = 200L * 1024 * 1024
    }
}

/** Looks inside a downloaded APK before it is handed to the system installer. */
object ApkCheck {
    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long = info.longVersionCode

    private fun signers(info: PackageInfo): Set<String>? =
        info.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()?.takeIf { it.isNotEmpty() }

    /** What is wrong with the file, or null when it is a proper update of this app. */
    fun problem(context: Context, apk: File): String? {
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val theirs = manager.getPackageArchiveInfo(apk.path, flags)
            ?: return tr("это не APK", "not an APK")
        val mine = manager.getPackageInfo(context.packageName, flags)
        if (theirs.packageName != context.packageName) return tr("это другое приложение", "it is another app")
        if (versionCode(theirs) <= versionCode(mine)) return tr("эта версия не новее установленной", "not newer than the installed one")
        // Some systems do not report signers of a file; the installer checks them in any case.
        val their = signers(theirs)
        val own = signers(mine)
        if (their != null && own != null && their != own) return tr("подпись не совпадает", "the signature differs")
        return null
    }
}
