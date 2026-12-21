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
import kotlin.math.roundToLong
import kotlin.random.Random

/** An invented ten months of a student's money, in US dollars, for tests and screenshots. */
object Demo {
    class Ids(val coffee: String, val smoke: String, val savings: String, val cash: String)

    fun fill(editor: Editor, today: LocalDate): Ids = with(editor) {
        val random = Random(7)
        val start = today.minusDays(300)
        setLimit("DefaultProducts", 300_00)
        setLimit("DefaultCafe", 90_00)
        meta("monthBudget", "150000")
        val cash = saveAccount(AccountInput(title = "Cash", icon = "wallet", color = 0xFF3B74F5.toInt(), currency = "USD", ignoreInBalance = false, comment = "", balance = 0), start)
        val savings = saveAccount(AccountInput(title = "Savings", icon = "percent", color = 0xFFEAB540.toInt(), currency = "USD", ignoreInBalance = true, comment = "", balance = 0), start)
        saveAccount(AccountInput(uid = "main", title = "Card", icon = "cards", color = 0xFFB0404A.toInt(), currency = "USD", ignoreInBalance = false, comment = "", balance = 1_200_00), start)
        val coffee = saveCategory(CategoryInput(title = "Coffee", type = TxType.EXPENSE, icon = "coffee", color = 0xFF8A6A50.toInt(), limit = 40_00, necessity = 2, excluded = false))
        val smoke = saveCategory(CategoryInput(title = "Snacks", type = TxType.EXPENSE, icon = "fast_food", color = 0xFFD0362C.toInt(), limit = 0, necessity = 3, excluded = false))
        val tag = saveTag(null, "study")
        dev.moneylog.data.Seed.SUGGESTED.forEach { (uid, score) -> setCategoryExtra(uid, score, false) }

        fun spend(date: LocalDate, category: String, dollars: Double, comment: String, necessity: Int? = null, account: String = "main", tags: List<String> = emptyList()) {
            val amount = (dollars * 100).roundToLong()
            saveTx(
                TxInput(
                    type = TxType.EXPENSE, accountId = account, categoryId = category, amount = amount, currency = "USD",
                    amountOnAccount = amount, amountMain = amount, date = date, comment = comment, necessity = necessity, tagIds = tags,
                ),
            )
        }

        fun earn(date: LocalDate, category: String, dollars: Double, comment: String) {
            val amount = (dollars * 100).roundToLong()
            saveTx(
                TxInput(
                    type = TxType.INCOME, accountId = "main", categoryId = category, amount = amount, currency = "USD",
                    amountOnAccount = amount, amountMain = amount, date = date, comment = comment,
                ),
            )
        }

        var date = start
        while (date <= today) {
            val weekend = date.dayOfWeek >= DayOfWeek.SATURDAY
            val recent = date > today.minusDays(35)
            if (date.dayOfMonth == 5) earn(date, "DefaultSalary", 2000.0 + random.nextInt(0, 4) * 50, "salary")
            if (date.dayOfMonth == 20) earn(date, "other_income", 250.0 + random.nextInt(0, 30) * 10, "side job")
            if (date.dayOfMonth == 1) spend(date, "DefaultHome", 45.0, "home internet", 9)
            if (date.dayOfMonth == 6) spend(date, "DefaultHome", 650.0, "room rent", 10)
            if (date.dayOfMonth == 9) spend(date, "DefaultSport", 30.0, "gym membership", 6)
            if (date.dayOfMonth == 7) saveTransfer(TransferInput(fromId = "main", toId = savings, fromAmount = 150_00, toAmount = null, date = date, comment = ""))
            if (date.dayOfMonth == 12) saveTransfer(TransferInput(fromId = "main", toId = cash, fromAmount = 100_00, toAmount = null, date = date, comment = ""))
            if (!weekend) {
                spend(date, "DefaultTransport", 1.5, "bus to campus", if (recent) 9 else null, tags = listOf(tag))
                if (random.nextInt(10) < 8) spend(date, "DefaultTransport", 1.5, "bus home", if (recent) 9 else null)
                if (random.nextInt(10) < 5) spend(date, "DefaultProducts", 6.5 + random.nextInt(0, 8) * 0.5, "canteen", if (recent) 7 else null, tags = listOf(tag))
            }
            if (random.nextInt(10) < 5) spend(date, "DefaultProducts", 9.0 + random.nextInt(0, 60), listOf("corner shop", "supermarket", "farmers market")[random.nextInt(3)], if (recent) 8 else null)
            if (random.nextInt(10) < 6) spend(date, coffee, 3.0 + random.nextInt(0, 5) * 0.5, "cappuccino", if (recent) random.nextInt(0, 4) else null, if (random.nextBoolean()) cash else "main")
            if (random.nextInt(10) < if (recent) 5 else 3) spend(date, smoke, 2.0 + random.nextInt(0, 12) * 0.5, listOf("chips and soda", "shawarma", "ice cream")[random.nextInt(3)], if (recent) random.nextInt(1, 5) else null)
            if (weekend && random.nextInt(10) < 4) spend(date, "DefaultCafe", 15.0 + random.nextInt(0, 50) * 0.5, "cafe with friends", if (recent) random.nextInt(2, 7) else null)
            if (random.nextInt(60) == 0) spend(date, "DefaultHealth", 8.0 + random.nextInt(0, 60) * 0.5, "pharmacy", 9)
            if (random.nextInt(25) == 0) spend(date, "DefaultLeisure", 10.0 + random.nextInt(0, 40) * 0.5, "cinema", 3)
            date = date.plusDays(1)
        }
        spend(today.minusDays(12), "DefaultLeisure", 120.0, "headphones", 3)
        savePlan(PlanInput(kind = PlanKind.PAYMENT, title = "Music subscription", text = "", repeat = Repeat.MONTH, type = TxType.EXPENSE, start = today, end = null, amount = 9_99, automatic = false, enabled = true, accountId = "main", categoryId = "DefaultLeisure"))
        savePlan(PlanInput(kind = PlanKind.REMINDER, title = "Log your spending", text = "Don't forget to write down today's expenses", repeat = Repeat.DAY, type = null, start = today, end = null, amount = 0, automatic = false, enabled = true, accountId = null, categoryId = null))
        Ids(coffee, smoke, savings, cash)
    }
}
