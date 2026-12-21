package dev.moneylog.core

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToLong

/** Where the current month is heading. */
data class Forecast(
    val month: YearMonth,
    val spent: Minor,
    /** Expected total by the end of the month. */
    val expected: Minor,
    val low: Minor,
    val high: Minor,
    /** Spending of the previous month up to the same day. */
    val previousSameDay: Minor,
    val previousTotal: Minor,
    val daysLeft: Int,
)

/** A payment that keeps coming back at a steady interval. */
data class Recurring(
    val label: String,
    val categoryId: String,
    val amount: Minor,
    /** 7 or 30 days, roughly. */
    val everyDays: Int,
    val times: Int,
    val last: LocalDate,
) {
    val perMonth: Minor get() = amount * 30 / everyDays
    val next: LocalDate get() = last.plusDays(everyDays.toLong())
}

/** Many small purchases with the same description. */
data class Habit(
    val label: String,
    val categoryId: String,
    val times: Int,
    val total: Minor,
    val days: Int,
    val necessity: Double?,
) {
    val perMonth: Minor get() = if (days > 0) total * 30 / days else total
}

data class Trend(
    val categoryId: String,
    /** The last 30 days. */
    val now: Minor,
    /** Average 30 days over the three periods before. */
    val usual: Minor,
    val months: List<Minor>,
) {
    val delta: Minor get() = now - usual
}

data class Anomaly(val tx: Tx, val typical: Minor)

data class Health(
    /** 0..100. */
    val score: Int,
    val parts: List<Part>,
) {
    data class Part(val name: String, val score: Int, val detail: String)
}

object Insights {
    /** Days of history used to learn what a normal day costs. */
    private const val HISTORY = 90

    /**
     * What was spent, plus the everyday pace for the days left, plus the regular payments still
     * to come. Regular payments and rare big purchases do not count towards the pace.
     */
    fun forecast(ledger: Ledger, today: LocalDate, scope: Scope = Scope()): Forecast {
        val month = YearMonth.from(today)
        val span = Span(month.atDay(1), month.atEndOfMonth())
        val spent = Stats.totals(ledger, Span(span.from, today), scope).expense
        val daysLeft = span.days - today.dayOfMonth

        val repeating = recurring(ledger, today, scope)
        val repeatingKeys = repeating.mapTo(HashSet()) { it.categoryId to it.label.lowercase() }
        fun everyday(t: Tx) = (t.categoryId to label(t.comment)) !in repeatingKeys

        val first = Stats.dataSpan(ledger, today).from
        val histFrom = maxOf(today.minusDays(HISTORY.toLong()), first)
        val histDays = ChronoUnit.DAYS.between(histFrom, today).toInt().coerceAtLeast(0)
        val daily = HashMap<LocalDate, Long>()
        for (t in ledger.txs) {
            if (t.type == TxType.EXPENSE && t.date >= histFrom && t.date <= today && Stats.inScope(ledger, t, scope) && everyday(t)) {
                daily.merge(t.date, t.amountMain, Long::plus)
            }
        }
        val values = List(histDays) { daily[histFrom.plusDays(it.toLong())] ?: 0L }.sorted()
        // Rare big purchases should not be assumed to repeat: leave out the top twentieth.
        val trimmed = values.take(values.size - values.size / 20)
        val cap = trimmed.lastOrNull() ?: Long.MAX_VALUE
        val usualDay = if (trimmed.isEmpty()) 0.0 else trimmed.average()
        // This month's own pace, with unusually expensive days cut down to a normal maximum.
        var paceSum = 0.0
        for (day in 1..today.dayOfMonth) paceSum += minOf(daily[month.atDay(day)] ?: 0L, cap)
        val paceDay = paceSum / today.dayOfMonth
        val young = trimmed.size < 14
        // The further into the month, the more this month's own pace matters.
        val weight = if (young) 1.0 else today.dayOfMonth.toDouble() / span.days
        val perDay = if (young) spent.toDouble() / today.dayOfMonth else weight * paceDay + (1 - weight) * usualDay

        var bills = 0L
        val planned = HashSet<Pair<String?, Long>>()
        for (plan in ledger.plans) {
            if (plan.kind != PlanKind.PAYMENT || plan.type != TxType.EXPENSE) continue
            val account = ledger.accountById[plan.accountId] ?: continue
            if (scope.accountId != null && account.uid != scope.accountId) continue
            val amount = ledger.convert(plan.amount, account.currency, ledger.mainCurrency) ?: continue
            val due = Due.pending(plan, span.to).count { it > today }
            if (due > 0) {
                bills += amount * due
                planned.add(plan.categoryId to amount)
            }
        }
        for (r in repeating) {
            // Already planned by the user, or weekly ones that the next dates cover.
            if ((r.categoryId to r.amount) in planned) continue
            var next = r.next
            // A payment that is a few days late is still expected.
            if (next <= today && ChronoUnit.DAYS.between(next, today) <= 5) next = today.plusDays(1)
            while (next > today && next <= span.to) {
                bills += r.amount
                next = next.plusDays(r.everyDays.toLong())
            }
        }
        val rest = (perDay * daysLeft).roundToLong() + if (daysLeft > 0) bills else 0

        val spread = if (trimmed.size > 1) {
            val avg = trimmed.average()
            Math.sqrt(trimmed.sumOf { (it - avg) * (it - avg) } / (trimmed.size - 1))
        } else {
            usualDay
        }
        val margin = (spread * Math.sqrt(daysLeft.toDouble())).roundToLong()

        val prev = month.minusMonths(1)
        val sameDay = prev.atDay(minOf(today.dayOfMonth, prev.lengthOfMonth()))
        return Forecast(
            month = month,
            spent = spent,
            expected = spent + rest,
            low = spent + maxOf(0, rest - margin),
            high = spent + rest + margin,
            previousSameDay = Stats.totals(ledger, Span(prev.atDay(1), sameDay), scope).expense,
            previousTotal = Stats.totals(ledger, Span(prev.atDay(1), prev.atEndOfMonth()), scope).expense,
            daysLeft = daysLeft,
        )
    }

    /** Average spending per day over the last three months of data. */
    fun dailyBurn(ledger: Ledger, today: LocalDate, scope: Scope = Scope()): Minor {
        val first = Stats.dataSpan(ledger, today).from
        val from = maxOf(today.minusDays(HISTORY - 1L), first)
        val days = ChronoUnit.DAYS.between(from, today).toInt() + 1
        return Stats.totals(ledger, Span(from, today), scope).expense / days
    }

    /** How many days the money on the counted accounts would last, or null without spending. */
    fun runwayDays(ledger: Ledger, today: LocalDate): Int? {
        val burn = dailyBurn(ledger, today)
        if (burn <= 0) return null
        return (ledger.totalBalance().coerceAtLeast(0) / burn).coerceAtMost(36_500).toInt()
    }

    private val SPACES = Regex("\\s+")

    /** The first line of a comment, lower-cased: the "what" of a purchase. */
    fun label(comment: String): String =
        comment.lineSequence().firstOrNull().orEmpty().trim().lowercase().replace(SPACES, " ").trimEnd('.', ',', ' ')

    private fun displayLabel(comment: String): String =
        comment.lineSequence().firstOrNull().orEmpty().trim().replace(SPACES, " ").trimEnd('.', ',', ' ')

    /**
     * Payments with the same category and description (or the same amount) that came back at
     * roughly weekly or monthly intervals, and are still alive.
     */
    fun recurring(ledger: Ledger, today: LocalDate, scope: Scope = Scope()): List<Recurring> {
        val from = today.minusDays(400)
        val groups = HashMap<String, MutableList<Tx>>()
        for (t in ledger.txs) {
            if (t.type != TxType.EXPENSE || t.date < from || t.date > today || !Stats.inScope(ledger, t, scope)) continue
            val what = label(t.comment).ifEmpty { "=${t.amountMain}" }
            groups.getOrPut("${t.categoryId}|$what") { ArrayList() }.add(t)
        }
        val out = ArrayList<Recurring>()
        for (list in groups.values) {
            if (list.size < 3) continue
            val sorted = list.sortedBy { it.date }
            val gaps = sorted.zipWithNext { a, b -> ChronoUnit.DAYS.between(a.date, b.date) }.filter { it > 0 }
            if (gaps.size < 2) continue
            val gap = Stats.median(gaps)
            val every = when (gap) {
                in 6..8 -> 7
                in 26..35 -> 30
                else -> continue
            }
            val slack = if (every == 7) 2 else 6
            if (gaps.count { abs(it - gap) <= slack } * 3 < gaps.size * 2) continue
            val amounts = sorted.takeLast(6).map { it.amountMain }
            val amount = Stats.median(amounts)
            if (amounts.count { abs(it - amount) * 4 <= amount } * 3 < amounts.size * 2) continue
            val last = sorted.last()
            if (ChronoUnit.DAYS.between(last.date, today) > every * 2) continue
            val name = displayLabel(last.comment).ifEmpty { ledger.categoryName(last.categoryId) }
            out.add(Recurring(name, last.categoryId!!, amount, every, sorted.size, last.date))
        }
        return out.sortedByDescending { it.perMonth }
    }

    /** Descriptions bought again and again during the last [days] days. */
    fun habits(ledger: Ledger, today: LocalDate, days: Int = 90, minTimes: Int = 6, scope: Scope = Scope()): List<Habit> {
        val first = Stats.dataSpan(ledger, today).from
        val from = maxOf(today.minusDays(days - 1L), first)
        val length = ChronoUnit.DAYS.between(from, today).toInt() + 1
        val groups = HashMap<String, MutableList<Tx>>()
        for (t in ledger.txs) {
            if (t.type != TxType.EXPENSE || t.date < from || t.date > today || !Stats.inScope(ledger, t, scope)) continue
            val what = label(t.comment)
            if (what.isEmpty()) continue
            groups.getOrPut("${t.categoryId}|$what") { ArrayList() }.add(t)
        }
        return groups.values.filter { it.size >= minTimes }.map { list ->
            val total = list.sumOf { it.amountMain }
            val scored = list.mapNotNull { t -> ledger.effectiveNecessity(t)?.let { it to t.amountMain } }
            val weight = scored.sumOf { it.second }
            Habit(
                label = displayLabel(list.first().comment),
                categoryId = list.first().categoryId!!,
                times = list.size,
                total = total,
                days = length,
                necessity = if (weight > 0) scored.sumOf { it.first.toDouble() * it.second } / weight else null,
            )
        }.sortedByDescending { it.total }
    }

    /** How each category's last 30 days compare with the 90 days before them. */
    fun trends(ledger: Ledger, today: LocalDate, scope: Scope = Scope()): List<Trend> {
        val recentFrom = today.minusDays(29)
        val baseFrom = recentFrom.minusDays(90)
        val first = Stats.dataSpan(ledger, today).from
        val baseDays = ChronoUnit.DAYS.between(maxOf(baseFrom, first), recentFrom).toInt()
        // Without at least a month to compare with, "usual" means nothing.
        if (baseDays < 30) return emptyList()
        val now = HashMap<String, Long>()
        val base = HashMap<String, Long>()
        for (t in ledger.txs) {
            if (t.type != TxType.EXPENSE || t.date < baseFrom || t.date > today || !Stats.inScope(ledger, t, scope)) continue
            val id = t.categoryId ?: continue
            (if (t.date >= recentFrom) now else base).merge(id, t.amountMain, Long::plus)
        }
        // The running month is unfinished and would always look like a drop.
        val month = YearMonth.from(today).minusMonths(1)
        return (now.keys + base.keys).map { id ->
            Trend(
                categoryId = id,
                now = now[id] ?: 0,
                usual = (base[id] ?: 0) * 30 / baseDays,
                months = Stats.monthly(ledger, month, 6, id, scope = scope).map { it.second },
            )
        }.sortedByDescending { abs(it.delta) }
    }

    /** Expenses of the last [days] days that are far above what is usual for their category. */
    fun anomalies(ledger: Ledger, today: LocalDate, days: Int = 45, scope: Scope = Scope()): List<Anomaly> {
        val from = today.minusDays(days - 1L)
        val history = HashMap<String, MutableList<Long>>()
        val yearAgo = today.minusDays(365)
        for (t in ledger.txs) {
            if (t.type == TxType.EXPENSE && t.date >= yearAgo && Stats.inScope(ledger, t, scope)) {
                history.getOrPut(t.categoryId!!) { ArrayList() }.add(t.amountMain)
            }
        }
        val limits = history.filterValues { it.size >= 6 }.mapValues { (_, list) ->
            val med = Stats.median(list)
            val mad = Stats.median(list.map { abs(it - med) })
            med to maxOf(med * 3, med + 5 * mad)
        }
        // Small amounts are not worth pointing at, however unusual.
        val floor = dailyBurn(ledger, today, scope) / 2
        return ledger.txs.asSequence()
            .filter { it.type == TxType.EXPENSE && it.date >= from && it.date <= today && Stats.inScope(ledger, it, scope) }
            .mapNotNull { t ->
                val (med, limit) = limits[t.categoryId] ?: return@mapNotNull null
                if (t.amountMain > limit && t.amountMain > floor) Anomaly(t, med) else null
            }
            .sortedByDescending { it.tx.amountMain }
            .toList()
    }

    /**
     * A 0..100 score of the last 90 days: keeping part of the income, staying inside limits,
     * a small optional share and a steady pace.
     */
    fun health(ledger: Ledger, today: LocalDate): Health? {
        val span = Span(today.minusDays(89), today)
        val totals = Stats.totals(ledger, span)
        if (totals.expenseCount < 10) return null
        val parts = ArrayList<Health.Part>()

        totals.savingsRate?.let { rate ->
            // 0 % kept → 40 points, 20 % or more → 100, spending 25 % over income → 0.
            val score = if (rate >= 0) 40 + rate * 3 else 40 + rate * 40 / 25
            parts.add(Health.Part(tr("запас", "savings"), score.coerceIn(0, 100), tr("отложено $rate% дохода", "$rate% of income kept")))
        }

        val burn = dailyBurn(ledger, today)
        if (burn > 0) {
            val days = (ledger.totalBalance().coerceAtLeast(0) / burn).toInt()
            // Three months of spending set aside is full marks. Reserve accounts count here.
            val all = ledger.activeAccounts.sumOf { ledger.convert(it.balance, it.currency, ledger.mainCurrency) ?: 0 }
            val cushion = (all.coerceAtLeast(0) / burn).coerceAtMost(36_500).toInt()
            parts.add(
                Health.Part(
                    tr("подушка", "cushion"),
                    (cushion * 100 / 90).coerceIn(0, 100),
                    tr("всех денег хватит на ", "all money covers ") + daysCount(cushion) +
                        if (cushion != days) tr(" (без резервов $days)", " ($days without reserves)") else "",
                ),
            )
        }

        val report = Stats.necessity(ledger, span)
        if (report.coverage >= 0.4) {
            val rated = report.total - report.unrated
            val avoidShare = if (rated > 0) report.avoidable * 100 / rated else 0
            parts.add(
                Health.Part(
                    tr("необходимость", "necessity"),
                    (100 - avoidShare.toInt() * 2).coerceIn(0, 100),
                    tr("$avoidShare% трат можно было избежать", "$avoidShare% of spending was avoidable"),
                ),
            )
        }

        val months = (1..3).map { YearMonth.from(today).minusMonths(it.toLong()) }
        val limited = ledger.categoriesOf(TxType.EXPENSE).filter { it.limit > 0 }
        if (limited.isNotEmpty()) {
            var kept = 0
            var checked = 0
            for (c in limited) for (m in months) {
                val sum = Stats.monthly(ledger, m, 1, c.uid).first().second
                if (sum == 0L) continue
                checked++
                if (sum <= c.limit) kept++
            }
            if (checked > 0) {
                parts.add(
                    Health.Part(tr("лимиты", "limits"), kept * 100 / checked, tr("соблюдено $kept из $checked", "$kept of $checked kept")),
                )
            }
        }

        val weeks = (0 until 12).map { w ->
            val end = today.minusDays(w * 7L)
            Stats.totals(ledger, Span(end.minusDays(6), end)).expense
        }
        val avg = weeks.average()
        if (avg > 0) {
            val deviation = weeks.sumOf { abs(it - avg) } / weeks.size / avg
            parts.add(
                Health.Part(
                    tr("ровность", "stability"),
                    (100 - (deviation * 100).toInt()).coerceIn(0, 100),
                    tr("недели отличаются на ${(deviation * 100).toInt()}%", "weeks differ by ${(deviation * 100).toInt()}%"),
                ),
            )
        }
        if (parts.isEmpty()) return null
        return Health(parts.sumOf { it.score } / parts.size, parts)
    }
}
