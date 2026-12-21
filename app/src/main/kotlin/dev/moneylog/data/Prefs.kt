package dev.moneylog.data

import android.content.Context
import android.util.Base64
import dev.moneylog.core.Language
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class Accent { GREEN, AMBER, CYAN, VIOLET }
enum class ThemeMode { DARK, LIGHT }
enum class TextScale(val factor: Float) { SMALL(0.9f), NORMAL(1f), LARGE(1.12f) }
enum class HomeMode { LIST, CHART }
enum class CategoryOrder { MANUAL, FREQUENT }

/** How the app looks and behaves on this phone. */
data class Settings(
    val language: Language = Language.RU,
    val theme: ThemeMode = ThemeMode.DARK,
    val accent: Accent = Accent.GREEN,
    val textScale: TextScale = TextScale.NORMAL,
    val animations: Boolean = true,
    val haptics: Boolean = true,
    val homeMode: HomeMode = HomeMode.LIST,
    val compactList: Boolean = false,
    val showAdjustments: Boolean = true,
    val categoryOrder: CategoryOrder = CategoryOrder.MANUAL,
    val chartPercent: Boolean = true,
    val homeTips: Boolean = true,
    val askNecessity: Boolean = true,
    /** Lock again after this many seconds away. */
    val lockAfter: Int = 30,
    val biometric: Boolean = true,
    val hideInRecents: Boolean = false,
    val hiddenTips: Set<String> = emptySet(),
    /** The day (epoch day) a backup was last saved to a file, 0 = never. */
    val lastBackup: Long = 0,
    /** The account card the home screen was left on: "" = all accounts, null = never chosen. */
    val homeAccount: String? = null,
    /** The main currency was asked for (or left as it was) on the first start. */
    val currencyAsked: Boolean = false,
)

class Prefs(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<Settings> = _settings

    private inline fun <reified T : Enum<T>> enum(key: String, fallback: T): T =
        store.getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: fallback

    private fun read(): Settings {
        val d = Settings()
        return Settings(
            language = enum("language", d.language),
            theme = enum("theme", d.theme),
            accent = enum("accent", d.accent),
            textScale = enum("textScale", d.textScale),
            animations = store.getBoolean("animations", d.animations),
            haptics = store.getBoolean("haptics", d.haptics),
            homeMode = enum("homeMode", d.homeMode),
            compactList = store.getBoolean("compactList", d.compactList),
            showAdjustments = store.getBoolean("showAdjustments", d.showAdjustments),
            categoryOrder = enum("categoryOrder", d.categoryOrder),
            chartPercent = store.getBoolean("chartPercent", d.chartPercent),
            homeTips = store.getBoolean("homeTips", d.homeTips),
            askNecessity = store.getBoolean("askNecessity", d.askNecessity),
            lockAfter = store.getInt("lockAfter", d.lockAfter),
            biometric = store.getBoolean("biometric", d.biometric),
            hideInRecents = store.getBoolean("hideInRecents", d.hideInRecents),
            hiddenTips = store.getStringSet("hiddenTips", null)?.toSet() ?: emptySet(),
            lastBackup = store.getLong("lastBackup", d.lastBackup),
            homeAccount = store.getString("homeAccount", null),
            currencyAsked = store.getBoolean("currencyAsked", d.currencyAsked),
        )
    }

    fun update(change: (Settings) -> Settings) {
        val s = change(_settings.value)
        store.edit()
            .putString("language", s.language.name)
            .putString("theme", s.theme.name)
            .putString("accent", s.accent.name)
            .putString("textScale", s.textScale.name)
            .putBoolean("animations", s.animations)
            .putBoolean("haptics", s.haptics)
            .putString("homeMode", s.homeMode.name)
            .putBoolean("compactList", s.compactList)
            .putBoolean("showAdjustments", s.showAdjustments)
            .putString("categoryOrder", s.categoryOrder.name)
            .putBoolean("chartPercent", s.chartPercent)
            .putBoolean("homeTips", s.homeTips)
            .putBoolean("askNecessity", s.askNecessity)
            .putInt("lockAfter", s.lockAfter)
            .putBoolean("biometric", s.biometric)
            .putBoolean("hideInRecents", s.hideInRecents)
            .putStringSet("hiddenTips", s.hiddenTips)
            .putLong("lastBackup", s.lastBackup)
            .putString("homeAccount", s.homeAccount)
            .putBoolean("currencyAsked", s.currencyAsked)
            .apply()
        _settings.value = s
    }

    /** The part of the settings that travels inside a MoneyLog backup. Never the PIN. */
    fun export(): Map<String, String> = settings.value.let { s ->
        mapOf(
            "language" to s.language.name, "theme" to s.theme.name, "accent" to s.accent.name,
            "textScale" to s.textScale.name, "homeMode" to s.homeMode.name,
            "compactList" to s.compactList.toString(), "showAdjustments" to s.showAdjustments.toString(),
            "categoryOrder" to s.categoryOrder.name,
        )
    }

    fun import(map: Map<String, String>) = update { s ->
        fun <T : Enum<T>> pick(key: String, values: List<T>, now: T) = values.firstOrNull { it.name == map[key] } ?: now
        s.copy(
            language = pick("language", Language.entries, s.language),
            theme = pick("theme", ThemeMode.entries, s.theme),
            accent = pick("accent", Accent.entries, s.accent),
            textScale = pick("textScale", TextScale.entries, s.textScale),
            homeMode = pick("homeMode", HomeMode.entries, s.homeMode),
            compactList = map["compactList"]?.toBooleanStrictOrNull() ?: s.compactList,
            showAdjustments = map["showAdjustments"]?.toBooleanStrictOrNull() ?: s.showAdjustments,
            categoryOrder = pick("categoryOrder", CategoryOrder.entries, s.categoryOrder),
        )
    }

    // ---- PIN -------------------------------------------------------------------------

    val hasPin: Boolean get() = store.contains("pinHash")

    fun setPin(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        store.edit()
            .putString("pinSalt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("pinHash", Base64.encodeToString(derive(pin, salt), Base64.NO_WRAP))
            .putInt("pinLength", pin.length)
            .putInt("pinFails", 0)
            .commit()
    }

    fun clearPin() {
        store.edit().remove("pinSalt").remove("pinHash").remove("pinLength").remove("pinFails")
            .remove("pinBlockedUntil").commit()
    }

    val pinLength: Int get() = store.getInt("pinLength", 4)

    /** Milliseconds to wait before another attempt; grows after repeated mistakes. */
    fun pinDelay(now: Long): Long = (store.getLong("pinBlockedUntil", 0) - now).coerceIn(0, MAX_DELAY)

    fun checkPin(pin: String, now: Long): Boolean {
        if (pinDelay(now) > 0) return false
        val salt = Base64.decode(store.getString("pinSalt", null) ?: return false, Base64.NO_WRAP)
        val expected = Base64.decode(store.getString("pinHash", null) ?: return false, Base64.NO_WRAP)
        val ok = MessageDigest.isEqual(derive(pin, salt), expected)
        val fails = if (ok) 0 else store.getInt("pinFails", 0) + 1
        val wait = if (fails < 5) 0L else minOf(MAX_DELAY, 30_000L shl minOf(fails - 5, 5))
        store.edit().putInt("pinFails", fails).putLong("pinBlockedUntil", if (wait == 0L) 0 else now + wait).commit()
        return ok
    }

    private fun derive(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, 60_000, 256))
            .encoded

    private companion object {
        const val MAX_DELAY = 15 * 60_000L
    }
}
