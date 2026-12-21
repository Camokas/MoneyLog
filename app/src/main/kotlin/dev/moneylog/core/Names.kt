package dev.moneylog.core

/**
 * The original app stores an empty title for its built-in categories and the main account and
 * translates them by uid. We do the same, so files stay interchangeable.
 */
object Names {
    private val BUILT_IN: Map<String, Pair<String, String>> = mapOf(
        "DefaultSalary" to ("Зарплата" to "Paycheck"),
        "DefaultPresent" to ("Подарок" to "Gift"),
        "DefaultPercents" to ("Проценты" to "Interest"),
        "other_income" to ("Другое" to "Other"),
        "DefaultHealth" to ("Здоровье" to "Health"),
        "DefaultLeisure" to ("Досуг" to "Leisure"),
        "DefaultHome" to ("Дом" to "Home"),
        "DefaultCafe" to ("Кафе" to "Cafe"),
        "DefaultEducation" to ("Образование" to "Education"),
        "DefaultPresents" to ("Подарки" to "Gifts"),
        "DefaultProducts" to ("Продукты" to "Groceries"),
        "DefaultFamily" to ("Семья" to "Family"),
        "DefaultSport" to ("Спорт" to "Workout"),
        "DefaultTransport" to ("Транспорт" to "Transport"),
        "other_expense" to ("Другое" to "Other"),
        "main" to ("Основной" to "Main"),
    )

    fun of(uid: String, title: String): String {
        if (title.isNotBlank()) return title
        val pair = BUILT_IN[uid] ?: return tr("Без названия", "Untitled")
        return tr(pair.first, pair.second)
    }
}

val Account.name: String get() = Names.of(uid, title)
val Category.name: String get() = Names.of(uid, title)

fun Ledger.accountName(uid: String?): String = uid?.let { accountById[it]?.name } ?: tr("счёт удалён", "no account")

fun Ledger.categoryName(uid: String?): String =
    if (uid == null) tr("Корректировка баланса", "Balance adjustment")
    else categoryById[uid]?.name ?: tr("категория удалена", "deleted category")
