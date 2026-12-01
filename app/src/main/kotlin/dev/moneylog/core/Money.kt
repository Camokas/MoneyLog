package dev.moneylog.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

object Money {
    private val SYMBOLS = mapOf(
        "KZT" to "₸", "RUB" to "₽", "USD" to "$", "EUR" to "€", "GBP" to "£", "CNY" to "¥", "JPY" to "¥",
        "UAH" to "₴", "TRY" to "₺", "KRW" to "₩", "INR" to "₹", "ILS" to "₪", "THB" to "฿", "VND" to "₫",
        "GEL" to "₾", "AMD" to "֏", "AZN" to "₼", "PLN" to "zł", "BYN" to "Br", "KGS" to "с", "UZS" to "сум",
        "TJS" to "смн", "CHF" to "Fr", "AED" to "AED",
    )

    /** Offered in the currency picker; imported data may use any other code. */
    val CODES: List<String> = listOf(
        "KZT", "RUB", "USD", "EUR", "KGS", "UZS", "TJS", "BYN", "UAH", "GEL", "AMD", "AZN", "TRY", "CNY",
        "JPY", "KRW", "GBP", "CHF", "PLN", "CZK", "SEK", "NOK", "DKK", "AED", "INR", "THB", "VND", "ILS",
        "CAD", "AUD", "HKD", "SGD",
    )

    /** Symbols the app font can draw; other currencies show their code. */
    fun symbol(code: String): String = when (code) {
        "AMD", "ILS", "THB", "AZN", "GEL" -> code
        else -> SYMBOLS[code] ?: code
    }

    private fun group(value: Long, separator: Char): String {
        val digits = value.toString()
        val out = StringBuilder(digits.length + digits.length / 3)
        for (i in digits.indices) {
            if (i > 0 && (digits.length - i) % 3 == 0) out.append(separator)
            out.append(digits[i])
        }
        return out.toString()
    }

    /** "16 330" or "42 465,23"; cents appear only when there are any. */
    fun number(minor: Minor, cents: Boolean = true): String {
        val negative = minor < 0
        val value = abs(minor)
        val ru = Lang.current == Language.RU
        val whole = if (cents) value / 100 else (value + 50) / 100
        val text = StringBuilder()
        if (negative && (whole != 0L || (cents && value % 100 != 0L))) text.append('−')
        text.append(group(whole, if (ru) ' ' else ','))
        if (cents && value % 100 != 0L) {
            text.append(if (ru) ',' else '.')
            text.append((value % 100).toString().padStart(2, '0'))
        }
        return text.toString()
    }

    fun format(minor: Minor, currency: String, cents: Boolean = true): String {
        val n = number(minor, cents)
        val s = symbol(currency)
        return if (Lang.current == Language.RU) {
            "$n $s"
        } else {
            val sign = if (n.startsWith("−")) "−" else ""
            val body = n.removePrefix("−")
            if (s.length == 1) "$sign$s$body" else "$sign$body $s"
        }
    }

    fun signed(minor: Minor, currency: String, cents: Boolean = true): String =
        (if (minor > 0) "+" else "") + format(minor, currency, cents)

    /** Compact form for chart labels: 950, 12,4к, 1,2м. */
    fun short(minor: Minor): String {
        val v = abs(minor) / 100.0
        val sign = if (minor < 0) "−" else ""
        val ru = Lang.current == Language.RU
        fun one(x: Double): String {
            val s = if (x >= 100) Math.round(x).toString() else BigDecimal(x).setScale(1, RoundingMode.HALF_UP).toPlainString()
            return s.removeSuffix(".0").replace('.', if (ru) ',' else '.')
        }
        return sign + when {
            v >= 999_950 -> one(v / 1_000_000) + if (ru) "м" else "M"
            v >= 999.5 -> one(v / 1000) + if (ru) "к" else "k"
            else -> Math.round(v).toString()
        }
    }

    /** Parses "1 234,5" or "1234.50"; null when it is not a number or too large. */
    fun parse(text: String): Minor? {
        val clean = text.replace(" ", "").replace(" ", "").replace('−', '-').replace(',', '.')
        val value = clean.toBigDecimalOrNull() ?: return null
        if (value.abs() > BigDecimal(MAX / 100)) return null
        return value.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()
    }

    /** 10 trillion in whole units: far above real use, far below overflow. */
    const val MAX: Minor = 1_000_000_000_000_000L
}
