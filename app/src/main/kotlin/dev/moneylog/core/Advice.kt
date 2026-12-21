package dev.moneylog.core

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

enum class Level { ERR, WARN, INFO, OK }

/** Where the button under a tip leads. */
sealed interface TipAction {
    data class OpenCategory(val categoryId: String) : TipAction
    data class SetLimit(val categoryId: String, val limit: Minor) : TipAction
    data class Search(val text: String, val categoryId: String?) : TipAction
    data object RateOperations : TipAction
    data object Planned : TipAction
}

data class Tip(
    /** Stable across launches, so a hidden tip stays hidden for the period it talks about. */
    val id: String,
    val level: Level,
    val title: String,
    val body: String,
    /** Realistic money per month the advice could keep, 0 when it is not about saving. */
    val saving: Minor = 0,
    val action: TipAction? = null,
)

/** Rule-based advice computed on the device from the user's own history. */
object Advice {
    fun tips(ledger: Ledger, today: LocalDate): List<Tip> {
        if (ledger.txs.isEmpty()) return emptyList()
        val out = ArrayList<Tip>()
        val cur = ledger.mainCurrency
        fun money(v: Minor) = Money.format(v, cur, cents = false)
        val month = YearMonth.from(today)
        val monthSpan = Span(month.atDay(1), month.atEndOfMonth())
        val last90 = Span(today.minusDays(89), today)
        val first = Stats.dataSpan(ledger, today).from
        val history = ChronoUnit.DAYS.between(first, today).toInt() + 1

        limits(ledger, today, monthSpan, month, ::money, out)

        val forecast = Insights.forecast(ledger, today)
        if (ledger.monthBudget > 0) {
            if (forecast.spent > ledger.monthBudget) {
                out.add(
                    Tip(
                        "budget-over-$month", Level.ERR,
                        tr("Бюджет месяца превышен", "Monthly budget exceeded"),
                        tr(
                            "Потрачено ${money(forecast.spent)} из ${money(ledger.monthBudget)}. До конца месяца лучше оставить только необходимое.",
                            "Spent ${money(forecast.spent)} of ${money(ledger.monthBudget)}. Keep to necessities until the month ends.",
                        ),
                    ),
                )
            } else if (forecast.expected > ledger.monthBudget && forecast.daysLeft > 0) {
                val daily = (ledger.monthBudget - forecast.spent) / forecast.daysLeft
                out.add(
                    Tip(
                        "budget-pace-$month", Level.WARN,
                        tr("Темп выше бюджета", "Spending faster than the budget"),
                        tr(
                            "При таком темпе выйдет около ${money(forecast.expected)}. Чтобы уложиться, тратьте до ${money(daily)} в день.",
                            "At this pace you will spend about ${money(forecast.expected)}. Stay under ${money(daily)} a day.",
                        ),
                    ),
                )
            }
        }

        val thirty = Stats.totals(ledger, Span(today.minusDays(29), today))
        val ninety = Stats.totals(ledger, last90)
        if (ninety.income > 0 && ninety.expense > ninety.income) {
            val gap = (ninety.expense - ninety.income) * 30 / minOf(history, 90).coerceAtLeast(1)
            out.add(
                Tip(
                    "deficit-$month", Level.ERR,
                    tr("Расходы больше доходов", "Spending exceeds income"),
                    tr(
                        "За 3 месяца потрачено ${money(ninety.expense)}, получено ${money(ninety.income)}. Не хватает примерно ${money(gap)} в месяц.",
                        "In 3 months you spent ${money(ninety.expense)} and received ${money(ninety.income)}: about ${money(gap)} short each month.",
                    ),
                ),
            )
        } else {
            val rate = ninety.savingsRate
            if (rate != null && rate in 0..9 && history >= 45) {
                val goal = ninety.income / 10 * 30 / minOf(history, 90)
                out.add(
                    Tip(
                        "save-first-$month", Level.WARN,
                        tr("Почти ничего не остаётся", "Little is left over"),
                        tr(
                            "Остаётся $rate% дохода. Попробуйте в день получения денег переводить 10% (около ${money(goal)} в месяц) на накопительный счёт.",
                            "$rate% of income is left. Try moving 10% (about ${money(goal)} a month) to savings on payday.",
                        ),
                        saving = goal,
                    ),
                )
            } else if (rate != null && rate >= 20) {
                out.add(
                    Tip(
                        "saving-good-$month", Level.OK,
                        tr("Хороший запас", "You keep a good share"),
                        tr("За 3 месяца осталось $rate% дохода — так держать.", "$rate% of income was kept over 3 months."),
                    ),
                )
            }
        }

        optionalSpending(ledger, today, history, ::money, out)
        growth(ledger, today, ::money, out)

        // Repeated small purchases that were not necessary.
        Insights.habits(ledger, today)
            .filter { (it.necessity ?: 5.0) < Necessity.NECESSARY_FROM }
            .take(3)
            .forEach { h ->
                val low = (h.necessity ?: 5.0) < Necessity.USEFUL_FROM
                val saving = if (low) h.perMonth / 2 else h.perMonth / 5
                if (saving <= 0) return@forEach
                out.add(
                    Tip(
                        "habit-${h.categoryId}-${Insights.label(h.label)}-$month", if (low) Level.WARN else Level.INFO,
                        tr("Частая трата: ${h.label}", "Frequent purchase: ${h.label}"),
                        tr(
                            "${plural(h.times, "раз", "раза", "раз", "time")} за ${daysCount(h.days)}, всего ${money(h.total)} (≈${money(h.perMonth)} в месяц). " +
                                if (low) "Если брать вдвое реже, останется около ${money(saving)} в месяц."
                                else "Проверьте, нет ли абонемента, упаковки побольше или варианта дешевле: даже −20% — это ${money(saving)} в месяц.",
                            "${h.times} times in ${h.days} days, ${money(h.total)} in total (≈${money(h.perMonth)} a month). " +
                                if (low) "Half as often keeps about ${money(saving)} a month."
                                else "A pass, a bigger pack or a cheaper option at −20% keeps ${money(saving)} a month.",
                        ),
                        saving = saving,
                        action = TipAction.Search(h.label, h.categoryId),
                    ),
                )
            }

        weekdays(ledger, today, history, ::money, out)

        val recurring = Insights.recurring(ledger, today)
        if (recurring.isNotEmpty()) {
            val sum = recurring.sumOf { it.perMonth }
            out.add(
                Tip(
                    "recurring-$month", Level.INFO,
                    tr("Повторяющиеся платежи", "Recurring payments"),
                    tr(
                        "Найдено ${plural(recurring.size, "платёж", "платежа", "платежей", "payment")} примерно на ${money(sum)} в месяц. Раз в пару месяцев стоит проверить, все ли ещё нужны.",
                        "${recurring.size} payments worth about ${money(sum)} a month. Check now and then that you still need all of them.",
                    ),
                    action = TipAction.Planned,
                ),
            )
        }

        val burn = Insights.dailyBurn(ledger, today)
        if (burn > 0 && history >= 30) {
            val all = ledger.activeAccounts.sumOf { ledger.convert(it.balance, it.currency, cur) ?: 0 }
            val days = (all.coerceAtLeast(0) / burn).coerceAtMost(36_500).toInt()
            if (days < 30) {
                out.add(
                    Tip(
                        "cushion-$month", Level.WARN,
                        tr("Маленькая подушка", "Small safety cushion"),
                        tr(
                            "Всех денег хватит примерно на ${daysCount(days)}. Хорошая цель — запас на 3 месяца: ${money(burn * 90)}.",
                            "Your money covers about ${daysCount(days)}. A good goal is 3 months: ${money(burn * 90)}.",
                        ),
                    ),
                )
            }
        }

        val prev = thirtyBefore(ledger, today)
        if (prev > 0 && history >= 60 && thirty.expense < prev * 9 / 10) {
            out.add(
                Tip(
                    "less-$month", Level.OK,
                    tr("Траты снизились", "Spending went down"),
                    tr(
                        "За 30 дней на ${money(prev - thirty.expense)} меньше, чем за предыдущие 30.",
                        "${money(prev - thirty.expense)} less than in the 30 days before.",
                    ),
                ),
            )
        }

        unrated(ledger, today, ::money, out)

        return out.sortedWith(compareBy<Tip> { it.level.ordinal }.thenByDescending { it.saving })
    }

    private fun thirtyBefore(ledger: Ledger, today: LocalDate): Minor =
        Stats.totals(ledger, Span(today.minusDays(59), today.minusDays(30))).expense

    private fun limits(
        ledger: Ledger,
        today: LocalDate,
        monthSpan: Span,
        month: YearMonth,
        money: (Minor) -> String,
        out: MutableList<Tip>,
    ) {
        val shares = Stats.byCategory(ledger, monthSpan, TxType.EXPENSE).associateBy { it.categoryId }
        for (c in ledger.categoriesOf(TxType.EXPENSE)) {
            if (c.limit <= 0) continue
            val spent = shares[c.uid]?.amount ?: 0
            val share = spent * 100 / c.limit
            val expectedShare = today.dayOfMonth * 100L / month.lengthOfMonth()
            if (spent > c.limit) {
                out.add(
                    Tip(
                        "limit-over-${c.uid}-$month", Level.ERR,
                        tr("Лимит «${c.name}» превышен", "Limit “${c.name}” exceeded"),
                        tr(
                            "Потрачено ${money(spent)} из ${money(c.limit)} (+${money(spent - c.limit)}).",
                            "Spent ${money(spent)} of ${money(c.limit)} (+${money(spent - c.limit)}).",
                        ),
                        saving = spent - c.limit,
                        action = TipAction.OpenCategory(c.uid),
                    ),
                )
            } else if (share >= 70 && share > expectedShare + 15) {
                val left = c.limit - spent
                out.add(
                    Tip(
                        "limit-near-${c.uid}-$month", Level.WARN,
                        tr("«${c.name}»: израсходовано $share% лимита", "“${c.name}”: $share% of the limit used"),
                        tr(
                            "Осталось ${money(left)} на ${daysCount(month.lengthOfMonth() - today.dayOfMonth + 1)}.",
                            "${money(left)} left for ${daysCount(month.lengthOfMonth() - today.dayOfMonth + 1)}.",
                        ),
                        action = TipAction.OpenCategory(c.uid),
                    ),
                )
            }
        }
    }

    private fun optionalSpending(
        ledger: Ledger,
        today: LocalDate,
        history: Int,
        money: (Minor) -> String,
        out: MutableList<Tip>,
    ) {
        val days = minOf(history, 90).coerceAtLeast(30)
        val span = Span(today.minusDays(89), today)
        val month = YearMonth.from(today)
        val avoidable = HashMap<String, Long>()
        val total = HashMap<String, Long>()
        for (t in ledger.txs) {
            if (t.type != TxType.EXPENSE || t.date !in span || !Stats.inScope(ledger, t, Scope())) continue
            val s = ledger.effectiveNecessity(t) ?: continue
            if (s >= Necessity.USEFUL_FROM) continue
            val id = t.categoryId ?: continue
            avoidable.merge(id, Necessity.avoidable(t.amountMain, s), Long::plus)
            total.merge(id, t.amountMain, Long::plus)
        }
        avoidable.entries.sortedByDescending { it.value }.take(3).forEach { (id, value) ->
            val monthly = value * 30 / days
            val saving = monthly / 2
            if (saving <= 0) return@forEach
            val c = ledger.categoryById[id] ?: return@forEach
            val usual = total.getValue(id) * 30 / days
            val limit = roundNice(usual - saving)
            out.add(
                Tip(
                    "optional-$id-$month", Level.WARN,
                    tr("Необязательное: «${c.name}»", "Optional: “${c.name}”"),
                    tr(
                        "Около ${money(usual)} в месяц уходит на то, без чего можно было обойтись. Сократив избегаемую часть вдвое, сэкономите ≈${money(saving)} в месяц (${money(saving * 12)} в год).",
                        "About ${money(usual)} a month goes to things you rated as skippable. Halving the avoidable part keeps ≈${money(saving)} a month (${money(saving * 12)} a year).",
                    ),
                    saving = saving,
                    action = if (c.limit == 0L && limit > 0) TipAction.SetLimit(id, limit) else TipAction.OpenCategory(id),
                ),
            )
        }
    }

    private fun growth(ledger: Ledger, today: LocalDate, money: (Minor) -> String, out: MutableList<Tip>) {
        val month = YearMonth.from(today)
        val threshold = Insights.dailyBurn(ledger, today) // about a day's worth of money
        Insights.trends(ledger, today)
            .filter { it.usual > 0 && it.delta > threshold && it.now > it.usual * 13 / 10 }
            .sortedByDescending { it.delta }
            .take(3)
            .forEach { t ->
                val c = ledger.categoryById[t.categoryId] ?: return@forEach
                // Growth in something necessary is worth knowing but not something to "cut".
                val necessary = (c.necessity ?: 0) >= Necessity.NECESSARY_FROM
                out.add(
                    Tip(
                        "growth-${t.categoryId}-$month", if (necessary) Level.INFO else Level.WARN,
                        tr("«${c.name}» растёт", "“${c.name}” is growing"),
                        tr(
                            "За 30 дней ${money(t.now)} против обычных ${money(t.usual)} (+${Stats.change(t.now, t.usual)}%).",
                            "${money(t.now)} in 30 days against the usual ${money(t.usual)} (+${Stats.change(t.now, t.usual)}%).",
                        ),
                        action = TipAction.OpenCategory(t.categoryId),
                    ),
                )
            }
    }

    private fun weekdays(
        ledger: Ledger,
        today: LocalDate,
        history: Int,
        money: (Minor) -> String,
        out: MutableList<Tip>,
    ) {
        if (history < 56) return
        val avg = Stats.weekdayAverages(ledger, Span(today.minusDays(89), today), today)
        val total = avg.sum()
        if (total <= 0) return
        val top = avg.indices.maxBy { avg[it] }
        val others = (total - avg[top]) / 6
        if (others > 0 && avg[top] > others * 18 / 10) {
            val day = java.time.DayOfWeek.of(top + 1)
            out.add(
                Tip(
                    "weekday-$top-${YearMonth.from(today)}", Level.INFO,
                    tr("Дорогой день: ${Dates.weekdayFull(day)}", "Expensive day: ${Dates.weekdayFull(day)}"),
                    tr(
                        "В этот день уходит в среднем ${money(avg[top])} против ${money(others)} в остальные. Крупные покупки в этот день стоит планировать заранее.",
                        "${money(avg[top])} on average against ${money(others)} on other days. Plan purchases for this day in advance.",
                    ),
                ),
            )
        }
    }

    private fun unrated(ledger: Ledger, today: LocalDate, money: (Minor) -> String, out: MutableList<Tip>) {
        val span = Span(today.minusDays(89), today)
        val report = Stats.necessity(ledger, span)
        if (report.total > 0 && report.coverage < 0.8) {
            val percent = Math.round(report.coverage * 100)
            out.add(
                Tip(
                    "rate-${YearMonth.from(today)}", Level.INFO,
                    tr("Оцените необходимость трат", "Rate how necessary spending was"),
                    tr(
                        "Оценено $percent% трат за 3 месяца. Задайте обычную необходимость категориям — это минута, а советы станут точнее.",
                        "$percent% of the last 3 months is rated. Give categories a usual necessity: it takes a minute and sharpens the advice.",
                    ),
                    action = TipAction.RateOperations,
                ),
            )
        }
    }

    /** Rounds a limit to two leading digits, in whole money units. */
    fun roundNice(value: Minor): Minor {
        if (value <= 0) return 0
        var unit = 100L
        while (value / unit >= 100) unit *= 10
        return (value + unit / 2) / unit * unit
    }
}
