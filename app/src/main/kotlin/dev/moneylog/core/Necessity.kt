package dev.moneylog.core

/**
 * "Necessity": 0..10, how hard it would have been not to spend the money.
 * 0 — a whim, 10 — there was no way around it.
 */
object Necessity {
    const val MAX = 10

    /** From this score an expense counts as necessary. */
    const val NECESSARY_FROM = 8

    /** From this score it is useful but could be reduced; below it is optional. */
    const val USEFUL_FROM = 5

    enum class Tier {
        NECESSARY, USEFUL, OPTIONAL, UNRATED;

        val label: String
            get() = when (this) {
                NECESSARY -> tr("необходимое", "necessary")
                USEFUL -> tr("полезное", "useful")
                OPTIONAL -> tr("необязательное", "optional")
                UNRATED -> tr("без оценки", "unrated")
            }
    }

    fun tier(score: Int?): Tier = when {
        score == null -> Tier.UNRATED
        score >= NECESSARY_FROM -> Tier.NECESSARY
        score >= USEFUL_FROM -> Tier.USEFUL
        else -> Tier.OPTIONAL
    }

    fun word(score: Int): String = when (score) {
        0 -> tr("чистая прихоть", "pure whim")
        1, 2 -> tr("легко обойтись", "easy to skip")
        3, 4 -> tr("скорее лишнее", "mostly extra")
        5 -> tr("спорно", "debatable")
        6, 7 -> tr("полезно", "useful")
        8, 9 -> tr("важно", "important")
        else -> tr("не избежать", "unavoidable")
    }

    /** The part of [amount] that could have been avoided: all of it at 0, none at 10. */
    fun avoidable(amount: Minor, score: Int): Minor = amount * (MAX - score.coerceIn(0, MAX)) / MAX
}
