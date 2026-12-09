package dev.moneylog

import dev.moneylog.core.Account
import dev.moneylog.core.Advice
import dev.moneylog.core.Calc
import dev.moneylog.core.Category
import dev.moneylog.core.Due
import dev.moneylog.core.Insights
import dev.moneylog.core.Lang
import dev.moneylog.core.Language
import dev.moneylog.core.Ledger
import dev.moneylog.core.Money
import dev.moneylog.core.Necessity
import dev.moneylog.core.Period
import dev.moneylog.core.PeriodKind
import dev.moneylog.core.Plan
import dev.moneylog.core.PlanKind
import dev.moneylog.core.Rate
import dev.moneylog.core.Repeat
import dev.moneylog.core.Reason
import dev.moneylog.core.Span
import dev.moneylog.core.Stats
import dev.moneylog.core.Suggest
import dev.moneylog.core.Suggestion
import dev.moneylog.core.TipAction
import dev.moneylog.core.Transfer
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class CoreTest {
    private val today = LocalDate.of(2026, 12, 15)

    @Before
    fun russian() {
        Lang.current = Language.RU
    }

    private fun account(uid: String, balance: Long, currency: String = "KZT", ignore: Boolean = false) =
        Account(uid, uid, "wallet", 0, currency, ignore, true, false, 0, "", balance)

    private fun category(uid: String, type: TxType = TxType.EXPENSE, limit: Long = 0, necessity: Int? = null, excluded: Boolean = false) =
        Category(uid, uid, type, "other", 0, 0, "", false, limit, 0, necessity, excluded)

    private var counter = 0

    private fun tx(
        date: LocalDate,
        amount: Long,
        category: String? = "food",
        type: TxType = TxType.EXPENSE,
        comment: String = "",
        necessity: Int? = null,
        account: String = "main",
    ) = Tx(
        "t${counter++}", type, amount, null, null, amount, "KZT", date, comment, "c%05d".format(counter),
        account, category, necessity = necessity,
    )

    private fun ledger(txs: List<Tx>, categories: List<Category> = listOf(category("food"), category("pay", TxType.INCOME)), vararg extra: Account) =
        Ledger(
            accounts = listOf(account("main", 100_000_00)) + extra,
            categories = categories,
            txs = txs.sortedWith(compareByDescending<Tx> { it.date }.thenByDescending { it.created }),
        )

    @Test
    fun moneyFormatting() {
        assertEquals("16 330 ₸", Money.format(1_633_000, "KZT"))
        assertEquals("42 465,23 ₸", Money.format(4_246_523, "KZT"))
        assertEquals("−1 740 ₸", Money.format(-174_000, "KZT"))
        assertEquals("0 ₸", Money.format(0, "KZT"))
        assertEquals("0,05 ₽", Money.format(5, "RUB"))
        assertEquals("+5 ₸", Money.signed(500, "KZT"))
        assertEquals("43к", Money.short(4_300_000))
        assertEquals("1,2м", Money.short(120_000_000))
        assertEquals("950", Money.short(95_000))
        Lang.current = Language.EN
        assertEquals("₸16,330", Money.format(1_633_000, "KZT"))
        assertEquals("−$1,740.50", Money.format(-174_050, "USD"))
    }

    @Test
    fun moneyParsing() {
        assertEquals(123_450L, Money.parse("1 234,5"))
        assertEquals(1L, Money.parse("0.005"))
        assertNull(Money.parse("abc"))
        assertNull(Money.parse(""))
        assertNull(Money.parse("99999999999999999999"))
    }

    @Test
    fun calculator() {
        assertEquals(34_000L, Calc.evaluate("340"))
        assertEquals(1_400L, Calc.evaluate("2+3×4"))
        assertEquals(1_000L, Calc.evaluate("100÷10"))
        assertEquals(333L, Calc.evaluate("10÷3"))
        assertEquals(1_250L, Calc.evaluate("12,5"))
        assertEquals(500L, Calc.evaluate("5+"))
        assertEquals(-500L, Calc.evaluate("5−10"))
        assertNull(Calc.evaluate("1÷0"))
        assertNull(Calc.evaluate(""))
        assertEquals("12,5", Calc.textOf(1_250))
        assertEquals("340", Calc.textOf(34_000))
        assertEquals("0,05", Calc.textOf(5))
    }

    @Test
    fun keypad() {
        var text = ""
        for (key in "0,5+×12,345") text = Calc.press(text, key)
        assertEquals("0,5×12,34", text)
        assertEquals("0,5×12,3", Calc.press(text, '<'))
        assertEquals("", Calc.press("", '+'))
        assertEquals("7", Calc.press("0", '7'))
        assertEquals("1+0,", Calc.press("1+", ','))
    }

    // ---- comment suggestions -------------------------------------------------------------

    private fun suggest(
        l: Ledger,
        typed: String,
        category: String? = null,
        type: TxType = TxType.EXPENSE,
        account: String? = null,
        limit: Int = 5,
    ) = Suggest.rank(Suggest.index(l, type), typed, category, account, today, limit)

    private fun texts(list: List<Suggestion>) = list.map { it.phrase.text }

    private fun cafeLedger(): Ledger {
        val cafe = category("cafe")
        val txs = buildList {
            repeat(5) { add(tx(today.minusDays(3L * it + 1), 700_00, "cafe", comment = "Капучино")) }
            add(tx(today.minusDays(40), 900_00, "cafe", comment = "Кофе латте"))
            add(tx(today.minusDays(60), 800_00, "cafe", comment = "кофе с собой"))
            add(tx(today.minusDays(2), 3_000_00, "food", comment = "Кофе в зёрнах"))
            add(tx(today.minusDays(5), 300_00, "food", comment = "хлеб"))
            add(tx(today.minusDays(9), 1_500_00, "pay", TxType.INCOME, comment = "зарплата"))
            add(tx(today.minusDays(1), 100_00, null, comment = "корректировка"))
            add(tx(today.minusDays(1), 100_00, "food", comment = "   "))
        }
        return ledger(txs, listOf(category("food"), cafe, category("pay", TxType.INCOME)))
    }

    @Test
    fun theMostSimilarCommentComesFirst() {
        val l = cafeLedger()
        assertEquals("Кофе латте", texts(suggest(l, "кофе лат")).first())
        assertEquals(setOf("Кофе латте", "кофе с собой", "Кофе в зёрнах"), texts(suggest(l, "кофе")).toSet())
        assertTrue(texts(suggest(l, "ко")).none { it == "Капучино" })
        // A word in the middle still finds it.
        assertTrue("Кофе в зёрнах" in texts(suggest(l, "зёрнах")))
        assertTrue("Кофе в зёрнах" in texts(suggest(l, "зернах")))
    }

    @Test
    fun aSlipOfTheFingerIsForgiven() {
        val l = cafeLedger()
        assertEquals("Капучино", texts(suggest(l, "капучинно")).first())
        assertEquals("Капучино", texts(suggest(l, "капуично")).first())
        assertEquals("Капучино", texts(suggest(l, "капучин")).first())
        assertTrue(suggest(l, "qqqq").isEmpty())
    }

    @Test
    fun theCommentAlreadyTypedIsNotOfferedBack() {
        val l = cafeLedger()
        assertTrue("Капучино" !in texts(suggest(l, "капучино")))
        assertTrue("Капучино" !in texts(suggest(l, "  КАПУЧИНО. ")))
    }

    @Test
    fun withNothingTypedTheChosenCategoryDecides() {
        val l = cafeLedger()
        val inCafe = suggest(l, "", category = "cafe")
        assertEquals(listOf("Капучино", "Кофе латте", "кофе с собой"), texts(inCafe))
        assertTrue(inCafe.all { it.reason == Reason.CATEGORY })
        assertEquals(listOf("Кофе в зёрнах", "хлеб"), texts(suggest(l, "", category = "food")))
        // Without a category, what is used most and lately.
        assertEquals("Капучино", texts(suggest(l, "")).first())
    }

    @Test
    fun theCategoryDecidesBetweenEquallySimilarComments() {
        val txs = listOf(
            tx(today.minusDays(10), 100_00, "food", comment = "кофе для дома"),
            tx(today.minusDays(10), 100_00, "cafe", comment = "кофе в кафе"),
        )
        val l = ledger(txs, listOf(category("food"), category("cafe")))
        assertEquals("кофе в кафе", texts(suggest(l, "кофе", category = "cafe")).first())
        assertEquals("кофе для дома", texts(suggest(l, "кофе", category = "food")).first())
    }

    @Test
    fun whatIsUsedOftenAndLatelyComesFirstAmongEqualMatches() {
        val txs = buildList {
            add(tx(today.minusDays(300), 100_00, "food", comment = "аптека старая"))
            repeat(6) { add(tx(today.minusDays(5L * it + 2), 100_00, "food", comment = "аптека у дома")) }
            add(tx(today.minusDays(3), 100_00, "food", comment = "аптека новая"))
        }
        val got = texts(suggest(ledger(txs), "аптека"))
        assertEquals("аптека у дома", got.first())
        assertEquals("аптека старая", got.last())
    }

    @Test
    fun incomeAndExpenseCommentsAreKeptApart() {
        val l = cafeLedger()
        assertEquals(listOf("зарплата"), texts(suggest(l, "", type = TxType.INCOME)))
        assertTrue("зарплата" !in texts(suggest(l, "зар")))
        assertTrue("корректировка" !in texts(suggest(l, "кор")))
    }

    @Test
    fun noMoreThanTheLimitAndAlwaysWhatWasWrittenLast() {
        val txs = buildList {
            repeat(8) { add(tx(today.minusDays(it + 1L), 10_00, "food", comment = "товар $it")) }
            add(tx(today, 55_00, "food", comment = "Товар 3"))
        }
        val l = ledger(txs)
        assertEquals(5, suggest(l, "тов").size)
        // "Товар 3" and "товар 3" are one phrase, shown as it was last written.
        val index = Suggest.index(l, TxType.EXPENSE)
        assertEquals(8, index.size)
        assertEquals("Товар 3", index.single { it.key == "товар 3" }.text)
        assertEquals(2, index.single { it.key == "товар 3" }.count)
    }

    @Test
    fun theLettersEAndYoAreTheSame() {
        val l = ledger(listOf(tx(today.minusDays(1), 10_00, "food", comment = "Ёжик в тумане")))
        assertEquals(listOf("Ёжик в тумане"), texts(suggest(l, "ежик")))
        assertEquals(listOf("Ёжик в тумане"), texts(suggest(l, "ёжи")))
    }

    @Test
    fun closeMeansOneLetterApart() {
        assertTrue(Suggest.close("кофе", "кофе"))
        assertTrue(Suggest.close("кофе", "кофи"))
        assertTrue(Suggest.close("кофе", "коф"))
        assertTrue(Suggest.close("кофе", "кофее"))
        assertTrue(Suggest.close("кофе", "кфое"))
        assertTrue(!Suggest.close("кофе", "чай"))
        assertTrue(!Suggest.close("кофе", "кафи"))
    }

    @Test
    fun periods() {
        val week = Period(PeriodKind.WEEK, LocalDate.of(2026, 12, 2))
        assertEquals(Span(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 6)), week.span(DayOfWeek.MONDAY))
        assertEquals(LocalDate.of(2026, 11, 29), week.span(DayOfWeek.SUNDAY).from)
        val month = Period(PeriodKind.MONTH, LocalDate.of(2026, 3, 31))
        assertEquals(Span(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28)), month.previous())
        val quarter = Period(PeriodKind.QUARTER, today)
        assertEquals(Span(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)), quarter.span())
        val custom = Period(PeriodKind.CUSTOM, today, Span(today.minusDays(9), today))
        assertEquals(Span(today.minusDays(19), today.minusDays(10)), custom.previous())
        assertEquals(10, custom.span().days)
    }

    @Test
    fun aRunningPeriodIsComparedWithTheSameDaysBefore() {
        fun day(month: Int, day: Int) = LocalDate.of(2026, month, day)
        val march = Period(PeriodKind.MONTH, day(3, 5))
        assertEquals(Span(day(2, 1), day(2, 5)), march.comparable(day(3, 5)))
        // The month before is shorter than what has passed.
        assertEquals(Span(day(2, 1), day(2, 28)), march.comparable(day(3, 30)))
        // A finished period is compared whole, and "all time" with nothing.
        assertEquals(Span(day(2, 1), day(2, 28)), march.comparable(day(4, 2)))
        assertEquals(null, Period(PeriodKind.ALL, day(3, 5)).comparable(day(3, 5)))
    }

    @Test
    fun totalsSkipAdjustmentsAndExcluded() {
        val l = ledger(
            listOf(
                tx(today, 100_00),
                tx(today, 999_00, category = null),
                tx(today, 50_00, category = "pass"),
                tx(today, 400_00, category = "pay", type = TxType.INCOME),
            ),
            listOf(category("food"), category("pay", TxType.INCOME), category("pass", excluded = true)),
        )
        val t = Stats.totals(l, Span(today, today))
        assertEquals(100_00, t.expense)
        assertEquals(400_00, t.income)
        assertEquals(75, t.savingsRate)
    }

    @Test
    fun necessityUsesOwnScoreThenCategory() {
        val l = ledger(
            listOf(
                tx(today, 100_00, category = "fun", necessity = 0),
                tx(today, 100_00, category = "fun"),
                tx(today, 200_00, category = "food"),
            ),
            listOf(category("food"), category("fun", necessity = 4)),
        )
        val r = Stats.necessity(l, Span(today, today))
        assertEquals(200_00, r.optional)
        assertEquals(200_00, r.unrated)
        assertEquals(2.0, r.index!!, 0.001)
        // 100 × 10/10 + 100 × 6/10
        assertEquals(160_00, r.avoidable)
        assertEquals(0.5, r.coverage, 0.001)
        assertEquals(0.25, r.explicit, 0.001)
        assertEquals(Necessity.Tier.NECESSARY, Necessity.tier(8))
        assertEquals(Necessity.Tier.USEFUL, Necessity.tier(5))
        assertEquals(Necessity.Tier.OPTIONAL, Necessity.tier(4))
    }

    @Test
    fun balanceHistoryRollsBackFromToday() {
        val d1 = today.minusDays(2)
        val l = Ledger(
            accounts = listOf(account("main", 700), account("save", 300, ignore = true)),
            categories = listOf(category("food")),
            txs = listOf(tx(today, 100)),
            transfers = listOf(Transfer("x", 200, "KZT", null, null, today.minusDays(1), "", "", "main", "save")),
        )
        // Only the counted account: 1000 before the transfer, 800 after it, 700 after today's purchase.
        assertArrayEquals(longArrayOf(1000, 800, 700), Stats.balanceHistory(l, Span(d1, today), today))
        assertArrayEquals(longArrayOf(100, 300, 300), Stats.balanceHistory(l, Span(d1, today), today, "save"))
    }

    @Test
    fun foreignAccountsCountThroughTheRate() {
        val l = Ledger(
            accounts = listOf(account("main", 100_00), account("rub", 10_00, "RUB")),
            rates = listOf(Rate("RUB", "KZT", 5.0)),
        )
        assertEquals(150_00, l.totalBalance())
        assertEquals(20_00L, l.convert(100_00, "KZT", "RUB"))
        assertNull(l.convert(1, "USD", "KZT"))
    }

    @Test
    fun recurringPaymentsAreFound() {
        val rent = (0..5).map { tx(today.minusMonths(it.toLong()).withDayOfMonth(3), 2_000_00, comment = "Интернет дома") }
        val noise = (0..40).map { tx(today.minusDays(it * 3L), (100 + it * 37) * 100L, comment = "разное") }
        val found = Insights.recurring(ledger(rent + noise), today)
        assertEquals(1, found.size)
        assertEquals("Интернет дома", found[0].label)
        assertEquals(30, found[0].everyDays)
    }

    @Test
    fun forecastStaysNearASteadyPace() {
        val steady = (0..120).map { tx(today.minusDays(it.toLong()), 1_000_00) }
        val f = Insights.forecast(ledger(steady), today)
        assertEquals(15_000_00, f.spent)
        assertEquals(31_000_00, f.expected)
        assertEquals(30_000_00, f.previousTotal)
        assertEquals(1_000_00, Insights.dailyBurn(ledger(steady), today))
        assertEquals(100, Insights.runwayDays(ledger(steady), today))
    }

    @Test
    fun forecastDoesNotRepeatBillsOrOneOffs() {
        val daily = (0..150).map { tx(today.minusDays(it.toLong()), 1_000_00, comment = "еда $it") }
        // Rent on the 3rd of every month, already paid this month, and one big purchase.
        val rent = (0..5).map { tx(today.minusMonths(it.toLong()).withDayOfMonth(3), 60_000_00, category = "home", comment = "аренда") }
        val once = tx(today.minusDays(4), 90_000_00, comment = "ноутбук")
        val categories = listOf(category("food"), category("home"))
        val f = Insights.forecast(ledger(daily + rent + once, categories), today)
        assertEquals(165_000_00, f.spent)
        assertEquals("only the everyday pace remains", 181_000_00, f.expected)
        // A bill that is still ahead is added once.
        val later = (1..6).map { tx(today.minusMonths(it.toLong()).withDayOfMonth(25), 5_000_00, category = "home", comment = "интернет") }
        val g = Insights.forecast(ledger(daily + later, categories), today)
        assertEquals(15_000_00 + 16 * 1_000_00 + 5_000_00, g.expected)
    }

    @Test
    fun anomalies() {
        val usual = (1..20).map { tx(today.minusDays(it * 5L), 500_00) }
        val big = tx(today.minusDays(1), 50_000_00)
        val found = Insights.anomalies(ledger(usual + big), today)
        assertEquals(listOf(big.uid), found.map { it.tx.uid })
    }

    @Test
    fun adviceNamesOptionalSpendingAndLimits() {
        val txs = (0..100).map { tx(today.minusDays(it.toLong()), 500_00, category = "smoke", comment = "киоск", necessity = 1) }
        val categories = listOf(category("smoke", limit = 5_000_00))
        val tips = Advice.tips(ledger(txs, categories), today)
        assertTrue(tips.any { it.id.startsWith("limit-over-smoke") })
        val optional = tips.first { it.id.startsWith("optional-smoke") }
        assertTrue(optional.saving > 0)
        assertTrue(tips.any { it.id.startsWith("habit-smoke") && (it.action as TipAction.Search).categoryId == "smoke" })
        assertEquals(tips.size, tips.map { it.id }.distinct().size)
    }

    @Test
    fun adviceOnEmptyAndTinyLedgers() {
        assertTrue(Advice.tips(Ledger(), today).isEmpty())
        Advice.tips(ledger(listOf(tx(today, 100))), today)
        assertNull(Insights.health(ledger(listOf(tx(today, 100))), today))
        assertTrue(Insights.trends(ledger(listOf(tx(today, 100))), today).isEmpty())
        val health = Insights.health(ledger((0..50).map { tx(today.minusDays(it.toLong()), 100_00) }), today)
        assertNotNull(health)
        assertTrue(health!!.score in 0..100)
    }

    @Test
    fun niceLimits() {
        assertEquals(12_000_00, Advice.roundNice(12_345_00))
        assertEquals(990_00, Advice.roundNice(987_65))
        assertEquals(0, Advice.roundNice(0))
    }

    private fun plan(
        repeat: Repeat,
        start: LocalDate,
        handled: LocalDate? = null,
        kind: PlanKind = PlanKind.PAYMENT,
        automatic: Boolean = false,
        end: LocalDate? = null,
    ) = Plan("p", kind, "p", "", repeat, TxType.EXPENSE, start, end, 100, automatic, true, false, "main", "food", handled)

    @Test
    fun monthlyPlansKeepTheirDay() {
        val p = plan(Repeat.MONTH, LocalDate.of(2026, 1, 31))
        assertEquals(
            listOf(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31)),
            Due.pending(p, LocalDate.of(2026, 4, 1)),
        )
        assertEquals(listOf(LocalDate.of(2026, 3, 31)), Due.pending(p.copy(handled = LocalDate.of(2026, 2, 28)), LocalDate.of(2026, 4, 1)))
        assertEquals(LocalDate.of(2026, 4, 30), Due.upcoming(p, LocalDate.of(2026, 4, 1)))
    }

    @Test
    fun oldDailyPlansDoNotExplode() {
        val p = plan(Repeat.DAY, LocalDate.of(2000, 1, 1))
        val pending = Due.pending(p, today)
        assertEquals(60, pending.size)
        assertEquals(today, pending.last())
        val reminder = plan(Repeat.DAY, LocalDate.of(2024, 6, 6), kind = PlanKind.REMINDER)
        assertEquals(listOf(today), Due.waiting(Ledger(plans = listOf(reminder)), today).map { it.date })
        assertTrue(Due.pending(p.copy(handled = today), today).isEmpty())
        assertTrue(Due.pending(p.copy(enabled = false), today).isEmpty())
    }

    @Test
    fun originalPeriodsAreUnderstood() {
        val start = LocalDate.of(2026, 1, 5)
        fun second(r: Repeat) = Due.occurrence(plan(r, start), 1)
        assertEquals(start.plusDays(14), second(Repeat.of("Week2")))
        assertEquals(start.plusDays(28), second(Repeat.of("Week4")))
        assertEquals(start.plusMonths(2), second(Repeat.of("Month2")))
        assertEquals(start.plusMonths(3), second(Repeat.of("Quarter")))
        assertEquals(start.plusMonths(6), second(Repeat.of("HalfYear")))
        assertEquals(Repeat.CUSTOM, Repeat.of("Custom"))
        assertTrue(Due.pending(plan(Repeat.CUSTOM, start), today).isEmpty())
        val old = plan(Repeat.QUARTER, LocalDate.of(2000, 1, 1), handled = LocalDate.of(2026, 10, 1))
        assertTrue(Due.pending(old, today).isEmpty())
        assertEquals(LocalDate.of(2027, 1, 1), Due.upcoming(old, today))
    }

    @Test
    fun automaticPaymentsAreNotAskedAbout() {
        val auto = plan(Repeat.MONTH, today.minusMonths(1), automatic = true)
        val l = Ledger(plans = listOf(auto))
        assertTrue(Due.waiting(l, today).isEmpty())
        assertEquals(2, Due.automatic(l, today).size)
        assertTrue(Due.pending(plan(Repeat.ONCE, today.plusDays(1)), today).isEmpty())
    }
}
