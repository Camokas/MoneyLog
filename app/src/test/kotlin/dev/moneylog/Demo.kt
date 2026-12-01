package dev.moneylog

import dev.moneylog.core.PlanKind
import dev.moneylog.core.Repeat
import dev.moneylog.core.TxType
import dev.moneylog.data.AccountInput
import dev.moneylog.data.CategoryInput
import dev.moneylog.data.Editor
import dev.moneylog.data.PlanInput
import dev.moneylog.data.TransferInput
import dev.moneylog.data.TxInput
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.random.Random

/** An invented ten months of a student's money, for tests and screenshots. */
object Demo {
    class Ids(val coffee: String, val smoke: String, val savings: String, val cash: String)

    fun fill(editor: Editor, today: LocalDate): Ids = with(editor) {
        val random = Random(7)
        val start = today.minusDays(300)
        setLimit("DefaultProducts", 70_000_00)
        setLimit("DefaultCafe", 20_000_00)
        meta("monthBudget", "22000000")
        val cash = saveAccount(AccountInput(title = "Наличные", icon = "wallet", color = 0xFF3B74F5.toInt(), currency = "KZT", ignoreInBalance = false, comment = "", balance = 0), start)
        val savings = saveAccount(AccountInput(title = "Депозит", icon = "percent", color = 0xFFEAB540.toInt(), currency = "KZT", ignoreInBalance = true, comment = "", balance = 0), start)
        saveAccount(AccountInput(uid = "main", title = "Карта", icon = "cards", color = 0xFFB0404A.toInt(), currency = "KZT", ignoreInBalance = false, comment = "", balance = 90_000_00), start)
        val coffee = saveCategory(CategoryInput(title = "Кофе", type = TxType.EXPENSE, icon = "coffee", color = 0xFF8A6A50.toInt(), limit = 8_000_00, necessity = 2, excluded = false))
        val smoke = saveCategory(CategoryInput(title = "Перекусы", type = TxType.EXPENSE, icon = "fast_food", color = 0xFFD0362C.toInt(), limit = 0, necessity = 3, excluded = false))
        val tag = saveTag(null, "учёба")
        dev.moneylog.data.Seed.SUGGESTED.forEach { (uid, score) -> setCategoryExtra(uid, score, false) }

        fun spend(date: LocalDate, category: String, tenge: Int, comment: String, necessity: Int? = null, account: String = "main", tags: List<String> = emptyList()) {
            val amount = tenge * 100L
            saveTx(
                TxInput(
                    type = TxType.EXPENSE, accountId = account, categoryId = category, amount = amount, currency = "KZT",
                    amountOnAccount = amount, amountMain = amount, date = date, comment = comment, necessity = necessity, tagIds = tags,
                ),
            )
        }

        fun earn(date: LocalDate, category: String, tenge: Int, comment: String) {
            val amount = tenge * 100L
            saveTx(
                TxInput(
                    type = TxType.INCOME, accountId = "main", categoryId = category, amount = amount, currency = "KZT",
                    amountOnAccount = amount, amountMain = amount, date = date, comment = comment,
                ),
            )
        }

        var date = start
        while (date <= today) {
            val weekend = date.dayOfWeek >= DayOfWeek.SATURDAY
            val recent = date > today.minusDays(35)
            if (date.dayOfMonth == 5) earn(date, "DefaultSalary", 205_000 + random.nextInt(0, 4) * 5_000, "зарплата")
            if (date.dayOfMonth == 20) earn(date, "other_income", 25_000 + random.nextInt(0, 30) * 1_000, "подработка")
            if (date.dayOfMonth == 1) spend(date, "DefaultHome", 4_500, "интернет дома", 9)
            if (date.dayOfMonth == 6) spend(date, "DefaultHome", 65_000, "аренда комнаты", 10)
            if (date.dayOfMonth == 9) spend(date, "DefaultSport", 9_000, "абонемент в зал", 6)
            if (date.dayOfMonth == 7) saveTransfer(TransferInput(fromId = "main", toId = savings, fromAmount = 15_000_00, toAmount = null, date = date, comment = ""))
            if (date.dayOfMonth == 12) saveTransfer(TransferInput(fromId = "main", toId = cash, fromAmount = 10_000_00, toAmount = null, date = date, comment = ""))
            if (!weekend) {
                spend(date, "DefaultTransport", 110, "автобус на учёбу", if (recent) 9 else null, tags = listOf(tag))
                if (random.nextInt(10) < 8) spend(date, "DefaultTransport", 110, "автобус домой", if (recent) 9 else null)
                if (random.nextInt(10) < 5) spend(date, "DefaultProducts", 650 + random.nextInt(0, 8) * 50, "столовая", if (recent) 7 else null, tags = listOf(tag))
            }
            if (random.nextInt(10) < 5) spend(date, "DefaultProducts", 900 + random.nextInt(0, 60) * 100, listOf("магазин у дома", "супермаркет", "рынок: овощи")[random.nextInt(3)], if (recent) 8 else null)
            if (random.nextInt(10) < 6) spend(date, coffee, 700 + random.nextInt(0, 5) * 100, "капучино", if (recent) random.nextInt(0, 4) else null, if (random.nextBoolean()) cash else "main")
            if (random.nextInt(10) < if (recent) 5 else 3) spend(date, smoke, 500 + random.nextInt(0, 12) * 100, listOf("чипсы и лимонад", "шаурма", "мороженое")[random.nextInt(3)], if (recent) random.nextInt(1, 5) else null)
            if (weekend && random.nextInt(10) < 4) spend(date, "DefaultCafe", 3_000 + random.nextInt(0, 50) * 100, "кафе с друзьями", if (recent) random.nextInt(2, 7) else null)
            if (random.nextInt(60) == 0) spend(date, "DefaultHealth", 2_000 + random.nextInt(0, 60) * 100, "аптека", 9)
            if (random.nextInt(25) == 0) spend(date, "DefaultLeisure", 2_500 + random.nextInt(0, 40) * 100, "кино", 3)
            date = date.plusDays(1)
        }
        spend(today.minusDays(12), "DefaultLeisure", 48_000, "наушники", 3)
        savePlan(PlanInput(kind = PlanKind.PAYMENT, title = "Подписка на музыку", text = "", repeat = Repeat.MONTH, type = TxType.EXPENSE, start = today, end = null, amount = 990_00, automatic = false, enabled = true, accountId = "main", categoryId = "DefaultLeisure"))
        savePlan(PlanInput(kind = PlanKind.REMINDER, title = "Внесите траты", text = "Не забудьте записать расходы за день", repeat = Repeat.DAY, type = null, start = today, end = null, amount = 0, automatic = false, enabled = true, accountId = null, categoryId = null))
        Ids(coffee, smoke, savings, cash)
    }
}
