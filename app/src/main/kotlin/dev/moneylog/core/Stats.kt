package dev.moneylog.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

/** Which operations take part in statistics. */
data class Scope(
    /** null = all accounts. */
    val accountId: String? = null,
    /** Keeps categories marked as "not counted" in the numbers. */
    val includeExcluded: Boolean = false,
)

data class Totals(
    val income: Minor,
    val expense: Minor,
    val incomeCount: Int,
    val expenseCount: Int,
) {
    val net: Minor get() = income - expense

    /** Share of income that was kept, -∞..100, or null without income. */
    val savingsRate: Int? get() = if (income > 0) Math.round(net * 100.0 / income).toInt() else null
}

data class CategoryShare(
    val categoryId: String,
    val amount: Minor,
    val count: Int,
    /** 0..1 of the total. */
    val share: Double,
    val previous: Minor,
    /** Money-weighted necessity, null when nothing is rated. */
    val necessity: Double?,
)

enum class Bucket { DAY, WEEK, MONTH }

data class Slot(
    val start: LocalDate,
    val end: LocalDate,
    val income: Minor = 0,
    val expense: Minor = 0,
    val necessary: Minor = 0,
    val useful: Minor = 0,
    val optional: Minor = 0,
    val unrated: Minor = 0,
    /** Money-weighted necessity of the rated part. */
    val index: Double? = null,
)

data class NecessityReport(
    val necessary: Minor,
    val useful: Minor,
    val optional: Minor,
    val unrated: Minor,
    /** Money-weighted average score of everything that has one. */
    val index: Double?,
    /** The money that could have been avoided, weighted by how avoidable each operation was. */
    val avoidable: Minor,
    /** Share of spending (by money) that has a score of its own or from the category. */
    val coverage: Double,
    /** Share of spending (by money) rated one by one. */
    val explicit: Double,
) {
    val total: Minor get() = necessary + useful + optional + unrated
}

object Stats {
    fun inScope(ledger: Ledger, tx: Tx, scope: Scope): Boolean {
        if (tx.isAdjustment) return false
        if (scope.accountId != null && tx.accountId != scope.accountId) return false
        if (!scope.includeExcluded && ledger.categoryById[tx.categoryId]?.excluded == true) return false
        return true
    }

    /** Operations that count, newest first. */
    fun txs(ledger: Ledger, span: Span, scope: Scope = Scope(), type: TxType? = null): List<Tx> =
        ledger.txs.filter { it.date in span && (type == null || it.type == type) && inScope(ledger, it, scope) }

    fun totals(ledger: Ledger, span: Span, scope: Scope = Scope()): Totals {
        var income = 0L
        var expense = 0L
        var ic = 0
        var ec = 0
        for (t in ledger.txs) {
            if (t.date !in span || !inScope(ledger, t, scope)) continue
            if (t.type == TxType.INCOME) {
                income += t.amountMain
                ic++
            } else {
                expense += t.amountMain
                ec++
            }
        }
        return Totals(income, expense, ic, ec)
    }

    /** The first and last day with an operation. */
    fun dataSpan(ledger: Ledger, today: LocalDate): Span {
        val dates = ledger.txs.asSequence().map { it.date } + ledger.transfers.asSequence().map { it.date }
        val first = dates.minOrNull() ?: today
        val last = (ledger.txs.firstOrNull()?.date ?: today).coerceAtLeast(today)
        return Span(first.coerceAtMost(today), last)
    }

    fun byCategory(
        ledger: Ledger,
        span: Span,
        type: TxType,
        scope: Scope = Scope(),
        previous: Span? = null,
    ): List<CategoryShare> {
        class Acc {
            var amount = 0L
            var count = 0
            var scored = 0L
            var weighted = 0.0
            var before = 0L
        }
        val map = HashMap<String, Acc>()
        var total = 0L
        for (t in ledger.txs) {
            if (t.type != type || !inScope(ledger, t, scope)) continue
            val id = t.categoryId ?: continue
            if (t.date in span) {
                val a = map.getOrPut(id) { Acc() }
                a.amount += t.amountMain
                a.count++
                total += t.amountMain
                ledger.effectiveNecessity(t)?.let {
                    a.scored += t.amountMain
                    a.weighted += it.toDouble() * t.amountMain
                }
            } else if (previous != null && t.date in previous) {
                map.getOrPut(id) { Acc() }.before += t.amountMain
            }
        }
        return map.entries.asSequence()
            .filter { it.value.amount > 0 }
            .map { (id, a) ->
                CategoryShare(
                    categoryId = id,
                    amount = a.amount,
                    count = a.count,
                    share = if (total > 0) a.amount.toDouble() / total else 0.0,
                    previous = a.before,
                    necessity = if (a.scored > 0) a.weighted / a.scored else null,
                )
            }
            .sortedByDescending { it.amount }
            .toList()
    }

    /** A bucket size that keeps the number of bars readable. */
    fun bucketFor(span: Span): Bucket = when {
        span.days <= 45 -> Bucket.DAY
        span.days <= 200 -> Bucket.WEEK
        else -> Bucket.MONTH
    }

    private fun bucketStart(d: LocalDate, bucket: Bucket, firstDay: DayOfWeek): LocalDate = when (bucket) {
        Bucket.DAY -> d
        Bucket.WEEK -> d.with(TemporalAdjusters.previousOrSame(firstDay))
        Bucket.MONTH -> d.withDayOfMonth(1)
    }

    private fun next(d: LocalDate, bucket: Bucket): LocalDate = when (bucket) {
        Bucket.DAY -> d.plusDays(1)
        Bucket.WEEK -> d.plusWeeks(1)
        Bucket.MONTH -> d.plusMonths(1)
    }

    /** One slot per day/week/month of [span], empty ones included. */
    fun series(
        ledger: Ledger,
        span: Span,
        bucket: Bucket,
        scope: Scope = Scope(),
        firstDay: DayOfWeek = DayOfWeek.MONDAY,
    ): List<Slot> {
        class Acc {
            val v = LongArray(6) // income, expense, necessary, useful, optional, unrated
            var weighted = 0.0
        }
        val map = HashMap<LocalDate, Acc>()
        for (t in ledger.txs) {
            if (t.date !in span || !inScope(ledger, t, scope)) continue
            val a = map.getOrPut(bucketStart(t.date, bucket, firstDay)) { Acc() }
            if (t.type == TxType.INCOME) {
                a.v[0] += t.amountMain
            } else {
                a.v[1] += t.amountMain
                val s = ledger.effectiveNecessity(t)
                val i = when (Necessity.tier(s)) {
                    Necessity.Tier.NECESSARY -> 2
                    Necessity.Tier.USEFUL -> 3
                    Necessity.Tier.OPTIONAL -> 4
                    Necessity.Tier.UNRATED -> 5
                }
                a.v[i] += t.amountMain
                if (s != null) a.weighted += s.toDouble() * t.amountMain
            }
        }
        val out = ArrayList<Slot>()
        var d = bucketStart(span.from, bucket, firstDay)
        while (d <= span.to && out.size < 1200) {
            val a = map[d]
            val end = next(d, bucket).minusDays(1)
            if (a == null) {
                out.add(Slot(d, end))
            } else {
                val rated = a.v[2] + a.v[3] + a.v[4]
                out.add(
                    Slot(
                        d, end, a.v[0], a.v[1], a.v[2], a.v[3], a.v[4], a.v[5],
                        if (rated > 0) a.weighted / rated else null,
                    ),
                )
            }
            d = next(d, bucket)
        }
        return out
    }

    /** Running total of spending day by day. */
    fun cumulative(ledger: Ledger, span: Span, scope: Scope = Scope()): LongArray {
        val days = span.days.coerceIn(1, 3700)
        val out = LongArray(days)
        for (t in ledger.txs) {
            if (t.type != TxType.EXPENSE || t.date !in span || !inScope(ledger, t, scope)) continue
            val i = ChronoUnit.DAYS.between(span.from, t.date).toInt()
            if (i in 0 until days) out[i] += t.amountMain
        }
        for (i in 1 until days) out[i] += out[i - 1]
        return out
    }

    /**
     * The balance at the end of every day of [span], rebuilt backwards from today's balances.
     * Foreign money is converted at today's rate.
     */
    fun balanceHistory(ledger: Ledger, span: Span, today: LocalDate, accountId: String? = null): LongArray {
        val counted = ledger.accounts.filter {
            if (accountId != null) it.uid == accountId else !it.removed && !it.ignoreInBalance
        }.associateBy { it.uid }
        val target = if (accountId != null) counted[accountId]?.currency ?: ledger.mainCurrency else ledger.mainCurrency
        fun value(amount: Minor, accountUid: String?): Long {
            val a = counted[accountUid] ?: return 0
            return ledger.convert(amount, a.currency, target) ?: 0
        }
        // Net change per day, as it affected the counted accounts.
        val change = HashMap<LocalDate, Long>()
        for (t in ledger.txs) {
            val v = value(t.amountOnAccount, t.accountId)
            if (v != 0L) change.merge(t.date, if (t.type == TxType.INCOME) v else -v, Long::plus)
        }
        for (t in ledger.transfers) {
            val v = value(t.received, t.toId) - value(t.fromAmount, t.fromId)
            if (v != 0L) change.merge(t.date, v, Long::plus)
        }
        var balance = counted.values.sumOf { ledger.convert(it.balance, it.currency, target) ?: 0 }
        // Roll back everything after the span.
        for ((d, v) in change) if (d > span.to) balance -= v
        val days = span.days.coerceIn(1, 3700)
        val out = LongArray(days)
        var d = span.to
        for (i in days - 1 downTo 0) {
            out[i] = balance
            balance -= change[d] ?: 0
            d = d.minusDays(1)
        }
        return out
    }

    /** Average spending per weekday, Monday first, over the days that passed. */
    fun weekdayAverages(ledger: Ledger, span: Span, today: LocalDate, scope: Scope = Scope()): LongArray {
        val data = dataSpan(ledger, today)
        val from = maxOf(span.from, data.from)
        val to = minOf(span.to, today)
        val sums = LongArray(7)
        if (to < from) return sums
        val counts = IntArray(7)
        var d = from
        while (d <= to) {
            counts[d.dayOfWeek.value - 1]++
            d = d.plusDays(1)
        }
        for (t in ledger.txs) {
            if (t.type != TxType.EXPENSE || t.date < from || t.date > to || !inScope(ledger, t, scope)) continue
            sums[t.date.dayOfWeek.value - 1] += t.amountMain
        }
        return LongArray(7) { if (counts[it] > 0) sums[it] / counts[it] else 0 }
    }

    fun dailyExpense(ledger: Ledger, span: Span, scope: Scope = Scope()): Map<LocalDate, Minor> {
        val map = HashMap<LocalDate, Minor>()
        for (t in ledger.txs) {
            if (t.type == TxType.EXPENSE && t.date in span && inScope(ledger, t, scope)) {
                map.merge(t.date, t.amountMain, Long::plus)
            }
        }
        return map
    }

    fun necessity(ledger: Ledger, span: Span, scope: Scope = Scope()): NecessityReport {
        val v = LongArray(4)
        var weighted = 0.0
        var avoidable = 0L
        var explicit = 0L
        for (t in ledger.txs) {
            if (t.type != TxType.EXPENSE || t.date !in span || !inScope(ledger, t, scope)) continue
            val s = ledger.effectiveNecessity(t)
            v[Necessity.tier(s).ordinal] += t.amountMain
            if (s != null) {
                weighted += s.toDouble() * t.amountMain
                avoidable += Necessity.avoidable(t.amountMain, s)
            }
            if (t.necessity != null) explicit += t.amountMain
        }
        val rated = v[0] + v[1] + v[2]
        val total = rated + v[3]
        return NecessityReport(
            necessary = v[0], useful = v[1], optional = v[2], unrated = v[3],
            index = if (rated > 0) weighted / rated else null,
            avoidable = avoidable,
            coverage = if (total > 0) rated.toDouble() / total else 0.0,
            explicit = if (total > 0) explicit.toDouble() / total else 0.0,
        )
    }

    fun byTag(ledger: Ledger, span: Span, type: TxType, scope: Scope = Scope()): List<Pair<String, Minor>> {
        val map = HashMap<String, Minor>()
        for (t in ledger.txs) {
            if (t.type == type && t.date in span && inScope(ledger, t, scope)) {
                for (tag in t.tagIds) map.merge(tag, t.amountMain, Long::plus)
            }
        }
        return map.entries.map { it.key to it.value }.sortedByDescending { it.second }
    }

    /** Spending of one category (or of everything) month by month, ending with [last]. */
    fun monthly(
        ledger: Ledger,
        last: YearMonth,
        months: Int,
        categoryId: String? = null,
        type: TxType = TxType.EXPENSE,
        scope: Scope = Scope(),
    ): List<Pair<YearMonth, Minor>> {
        val sums = LongArray(months)
        val first = last.minusMonths(months - 1L)
        for (t in ledger.txs) {
            if (t.type != type || !inScope(ledger, t, scope)) continue
            if (categoryId != null && t.categoryId != categoryId) continue
            val i = ChronoUnit.MONTHS.between(first, YearMonth.from(t.date)).toInt()
            if (i in 0 until months) sums[i] += t.amountMain
        }
        return List(months) { first.plusMonths(it.toLong()) to sums[it] }
    }

    fun median(values: List<Long>): Long {
        if (values.isEmpty()) return 0
        val s = values.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** Relative change in percent, or null when there is nothing to compare with. */
    fun change(now: Minor, before: Minor): Int? =
        if (before <= 0) null else Math.round((now - before) * 100.0 / abs(before)).toInt()
}
