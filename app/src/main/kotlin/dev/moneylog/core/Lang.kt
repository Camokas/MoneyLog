package dev.moneylog.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

enum class Language { RU, EN }

/** The interface language. Changing it rebuilds the whole screen tree. */
object Lang {
    @Volatile
    var current: Language = Language.RU
}

/** Both translations sit next to each other where they are used. */
fun tr(ru: String, en: String): String = if (Lang.current == Language.RU) ru else en

/** Russian plural: 1 операция, 2 операции, 5 операций. */
fun plural(n: Int, one: String, few: String, many: String, en: String, enMany: String = en + "s"): String {
    if (Lang.current == Language.EN) return "$n ${if (n == 1) en else enMany}"
    val a = Math.abs(n) % 100
    val b = a % 10
    val word = when {
        a in 11..14 -> many
        b == 1 -> one
        b in 2..4 -> few
        else -> many
    }
    return "$n $word"
}

fun opsCount(n: Int) = plural(n, "операция", "операции", "операций", "operation")
fun daysCount(n: Int) = plural(n, "день", "дня", "дней", "day")

private val MONTHS_RU = listOf(
    "Январь", "Февраль", "Март", "Апрель", "Май", "Июнь",
    "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь",
)
private val MONTHS_OF_RU = listOf(
    "января", "февраля", "марта", "апреля", "мая", "июня",
    "июля", "августа", "сентября", "октября", "ноября", "декабря",
)
private val MONTHS_EN = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)
private val MONTHS_SHORT_RU = listOf("янв", "фев", "мар", "апр", "май", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
private val WEEK_RU = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")
private val WEEK_EN = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val WEEK_FULL_RU = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")

object Dates {
    private val ru get() = Lang.current == Language.RU

    fun weekday(day: DayOfWeek): String = (if (ru) WEEK_RU else WEEK_EN)[day.value - 1]

    fun weekdayFull(day: DayOfWeek): String =
        if (ru) WEEK_FULL_RU[day.value - 1] else day.name.lowercase().replaceFirstChar { it.uppercase() }

    fun monthShort(month: Int): String = if (ru) MONTHS_SHORT_RU[month - 1] else MONTHS_EN[month - 1].take(3)

    fun month(m: YearMonth): String = "${(if (ru) MONTHS_RU else MONTHS_EN)[m.monthValue - 1]} ${m.year}"

    /** "12 ноября" / "12 November". */
    fun dayMonth(d: LocalDate): String =
        if (ru) "${d.dayOfMonth} ${MONTHS_OF_RU[d.monthValue - 1]}" else "${d.dayOfMonth} ${MONTHS_EN[d.monthValue - 1]}"

    fun long(d: LocalDate): String = "${weekday(d.dayOfWeek)}, ${dayMonth(d)}" +
        if (d.year != LocalDate.now().year) " ${d.year}" else ""

    /** "05.11" or "05.11.25" when the year differs from [today]'s. */
    fun short(d: LocalDate, today: LocalDate): String {
        val base = "%02d.%02d".format(d.dayOfMonth, d.monthValue)
        return if (d.year == today.year) base else "$base.%02d".format(d.year % 100)
    }

    fun full(d: LocalDate): String = "%02d.%02d.%d".format(d.dayOfMonth, d.monthValue, d.year)

    fun relative(d: LocalDate, today: LocalDate): String? = when (d) {
        today -> tr("сегодня", "today")
        today.minusDays(1) -> tr("вчера", "yesterday")
        today.minusDays(2) -> tr("позавчера", "2 days ago")
        today.plusDays(1) -> tr("завтра", "tomorrow")
        else -> null
    }
}
