package dev.moneylog.core

import java.time.LocalDate

data class DueItem(val plan: Plan, val date: LocalDate)

/** Works out which reminders and regular payments are waiting. Nothing runs in the background. */
object Due {
    /** The id of the operation that pays one due date: every device gives it the same one. */
    fun entryId(planUid: String, date: LocalDate): String = "auto-$planUid-$date"

    /** The n-th occurrence (0-based) of a plan; month ends do not drift (31 Jan → 28 Feb → 31 Mar). */
    fun occurrence(plan: Plan, n: Int): LocalDate? = when (plan.repeat) {
        Repeat.ONCE -> if (n == 0) plan.start else null
        Repeat.DAY -> plan.start.plusDays(n.toLong())
        Repeat.WEEK -> plan.start.plusWeeks(n.toLong())
        Repeat.WEEK2 -> plan.start.plusWeeks(2L * n)
        Repeat.WEEK4 -> plan.start.plusWeeks(4L * n)
        Repeat.MONTH -> plan.start.plusMonths(n.toLong())
        Repeat.MONTH2 -> plan.start.plusMonths(2L * n)
        Repeat.QUARTER -> plan.start.plusMonths(3L * n)
        Repeat.HALF_YEAR -> plan.start.plusMonths(6L * n)
        Repeat.YEAR -> plan.start.plusYears(n.toLong())
        Repeat.CUSTOM -> null
    }

    /** Occurrences after the handled date and not later than [until], oldest first. */
    fun pending(plan: Plan, until: LocalDate, limit: Int = 60): List<LocalDate> {
        if (!plan.enabled || plan.removed) return emptyList()
        val end = plan.end?.let { minOf(it, until) } ?: until
        val after = plan.handled
        if (end < plan.start || (after != null && after >= end)) return emptyList()
        // Jump close to the first candidate instead of walking from a start years ago.
        var n = 0
        if (after != null && after > plan.start) {
            val days = java.time.temporal.ChronoUnit.DAYS.between(plan.start, after)
            val step = when (plan.repeat) {
                Repeat.ONCE -> Long.MAX_VALUE
                Repeat.DAY -> 1L
                Repeat.WEEK -> 7L
                Repeat.WEEK2 -> 14L
                Repeat.WEEK4 -> 28L
                // The longest the step can be, so the jump never overshoots.
                Repeat.MONTH -> 31L
                Repeat.MONTH2 -> 62L
                Repeat.QUARTER -> 92L
                Repeat.HALF_YEAR -> 184L
                Repeat.YEAR -> 366L
                Repeat.CUSTOM -> Long.MAX_VALUE
            }
            n = (days / step).toInt()
        }
        val out = ArrayDeque<LocalDate>()
        while (true) {
            val d = occurrence(plan, n++) ?: break
            if (d > end) break
            if (after != null && d <= after) continue
            out.addLast(d)
            // Keep the most recent ones when a plan was ignored for a long time.
            if (out.size > limit) out.removeFirst()
        }
        return out.toList()
    }

    /** The next date from [today] on, for lists. */
    fun upcoming(plan: Plan, today: LocalDate): LocalDate? {
        if (!plan.enabled || plan.removed) return null
        var n = 0
        while (n < 40_000) {
            val d = occurrence(plan, n++) ?: return null
            if (plan.end != null && d > plan.end) return null
            if (d >= today && (plan.handled == null || d > plan.handled)) return d
        }
        return null
    }

    /**
     * What to show on the home screen: every unpaid payment, but only the latest missed reminder
     * (ten "enter today's expenses" in a row help nobody).
     */
    fun waiting(ledger: Ledger, today: LocalDate): List<DueItem> =
        ledger.plans.flatMap { plan ->
            if (plan.kind == PlanKind.PAYMENT && plan.automatic) return@flatMap emptyList()
            val dates = pending(plan, today)
            val wanted = if (plan.kind == PlanKind.REMINDER) dates.takeLast(1) else dates
            wanted.map { DueItem(plan, it) }
        }.sortedBy { it.date }

    /** Payments the user asked to be entered by themselves; applied when the app is opened. */
    fun automatic(ledger: Ledger, today: LocalDate): List<DueItem> =
        ledger.plans
            .filter {
                it.kind == PlanKind.PAYMENT && it.automatic && it.amount > 0 &&
                    it.accountId != null && it.categoryId != null && it.type != null
            }
            .flatMap { plan -> pending(plan, today).map { DueItem(plan, it) } }
            .sortedBy { it.date }
}
