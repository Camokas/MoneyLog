package dev.moneylog.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

enum class PeriodKind {
    DAY, WEEK, MONTH, QUARTER, YEAR, ALL, CUSTOM;

    val label: String
        get() = when (this) {
            DAY -> tr("день", "day")
            WEEK -> tr("неделя", "week")
            MONTH -> tr("месяц", "month")
            QUARTER -> tr("квартал", "quarter")
            YEAR -> tr("год", "year")
            ALL -> tr("всё", "all")
            CUSTOM -> tr("период", "range")
        }
}

/** An inclusive range of days. */
data class Span(val from: LocalDate, val to: LocalDate) {
    operator fun contains(d: LocalDate) = d >= from && d <= to
    val days: Int get() = ChronoUnit.DAYS.between(from, to).toInt() + 1

    /** Days of the span that have already happened. */
    fun elapsed(today: LocalDate): Int = when {
        today < from -> 0
        today >= to -> days
        else -> ChronoUnit.DAYS.between(from, today).toInt() + 1
    }

    companion object {
        val EVERYTHING = Span(LocalDate.of(1970, 1, 1), LocalDate.of(2999, 12, 31))
    }
}

/** The period the user is looking at: a kind plus one day inside it. */
data class Period(
    val kind: PeriodKind,
    val anchor: LocalDate,
    val custom: Span? = null,
) {
    fun span(firstDay: DayOfWeek = DayOfWeek.MONDAY): Span = when (kind) {
        PeriodKind.DAY -> Span(anchor, anchor)
        PeriodKind.WEEK -> {
            val start = anchor.with(TemporalAdjusters.previousOrSame(firstDay))
            Span(start, start.plusDays(6))
        }
        PeriodKind.MONTH -> YearMonth.from(anchor).let { Span(it.atDay(1), it.atEndOfMonth()) }
        PeriodKind.QUARTER -> {
            val start = LocalDate.of(anchor.year, (anchor.monthValue - 1) / 3 * 3 + 1, 1)
            Span(start, start.plusMonths(3).minusDays(1))
        }
        PeriodKind.YEAR -> Span(LocalDate.of(anchor.year, 1, 1), LocalDate.of(anchor.year, 12, 31))
        PeriodKind.ALL -> Span.EVERYTHING
        PeriodKind.CUSTOM -> custom ?: Span(anchor.minusDays(29), anchor)
    }

    val canShift: Boolean get() = kind != PeriodKind.ALL

    fun shift(step: Int, firstDay: DayOfWeek = DayOfWeek.MONDAY): Period = when (kind) {
        PeriodKind.DAY -> copy(anchor = anchor.plusDays(step.toLong()))
        PeriodKind.WEEK -> copy(anchor = anchor.plusWeeks(step.toLong()))
        PeriodKind.MONTH -> copy(anchor = anchor.plusMonths(step.toLong()))
        PeriodKind.QUARTER -> copy(anchor = anchor.plusMonths(3L * step))
        PeriodKind.YEAR -> copy(anchor = anchor.plusYears(step.toLong()))
        PeriodKind.ALL -> this
        PeriodKind.CUSTOM -> {
            val s = span(firstDay)
            val length = s.days.toLong() * step
            val moved = Span(s.from.plusDays(length), s.to.plusDays(length))
            copy(anchor = moved.to, custom = moved)
        }
    }

    /** The period of the same kind right before this one. */
    fun previous(firstDay: DayOfWeek = DayOfWeek.MONDAY): Span? =
        if (kind == PeriodKind.ALL) null else shift(-1, firstDay).span(firstDay)

    /**
     * What of the previous period is fair to compare with: on the 5th of a month, the first five
     * days of the month before. A period that is over is compared whole.
     */
    fun comparable(today: LocalDate, firstDay: DayOfWeek = DayOfWeek.MONDAY): Span? {
        val before = previous(firstDay) ?: return null
        val now = span(firstDay)
        val passed = now.elapsed(today)
        if (passed <= 0 || passed >= now.days) return before
        return Span(before.from, minOf(before.to, before.from.plusDays(passed - 1L)))
    }

    fun title(today: LocalDate, firstDay: DayOfWeek = DayOfWeek.MONDAY): String {
        val s = span(firstDay)
        return when (kind) {
            PeriodKind.DAY -> Dates.relative(anchor, today)?.let { "$it, ${Dates.short(anchor, today)}" } ?: Dates.long(anchor)
            PeriodKind.WEEK, PeriodKind.CUSTOM -> "${Dates.short(s.from, today)} – ${Dates.short(s.to, today)}"
            PeriodKind.MONTH -> Dates.month(YearMonth.from(anchor))
            PeriodKind.QUARTER -> "${(anchor.monthValue - 1) / 3 + 1} ${tr("квартал", "quarter")} ${anchor.year}"
            PeriodKind.YEAR -> "${anchor.year}"
            PeriodKind.ALL -> tr("Всё время", "All time")
        }
    }
}
