package dev.moneylog.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.exp
import kotlin.math.ln

/** Why a comment is offered. */
enum class Reason { SIMILAR, CATEGORY, FREQUENT, RECENT }

/** A comment used before, with what usually goes with it. */
class Phrase(
    /** The comment as it was written last time. */
    val text: String,
    /** Lower-case, without punctuation at the edges: what phrases are told apart by. */
    val key: String,
    val words: List<String>,
    val count: Int,
    /** The newest operation that carried it: amount, account, tags and rating come from there. */
    val last: Tx,
    val categories: Map<String, Int>,
    /** Uses by day of week, Monday = 0. */
    val weekdays: IntArray,
)

class Suggestion(val phrase: Phrase, val reason: Reason) {
    /** The category this comment belongs to most often. */
    val categoryId: String? get() = phrase.categories.maxByOrNull { it.value }?.key ?: phrase.last.categoryId
}

/**
 * Offers comments for a new entry from the ones written before. With text typed, the most
 * similar come first (the same beginning, the same words, even a slip of the finger); with
 * nothing typed, the ones that belong to the chosen category and are used often, lately and
 * on this day of the week. The category, the account and the habits only decide between
 * comments that are equally similar.
 */
object Suggest {
    private val EDGES = Regex("^[\\p{Punct}\\s]+|[\\p{Punct}\\s]+$")
    private val SPACES = Regex("\\s+")
    private val WORDS = Regex("[\\p{L}\\p{N}]+")

    /** Lower case, "ё" as "е", one space between words. */
    fun normalise(text: String): String =
        text.lineSequence().firstOrNull().orEmpty().lowercase().replace('ё', 'е')
            .replace(EDGES, "").replace(SPACES, " ")

    private fun wordsOf(key: String): List<String> = WORDS.findAll(key).map { it.value }.toList()

    /** Every comment of [type] in the ledger, once per phrase. */
    fun index(ledger: Ledger, type: TxType): List<Phrase> {
        class Group(val key: String) {
            val txs = ArrayList<Tx>()
        }
        val groups = LinkedHashMap<String, Group>()
        // Newest first, so a group's first operation is its latest.
        for (tx in ledger.txs) {
            if (tx.type != type || tx.isAdjustment) continue
            val key = normalise(tx.comment)
            if (key.isEmpty()) continue
            groups.getOrPut(key) { Group(key) }.txs.add(tx)
        }
        return groups.values.map { g ->
            val last = g.txs.first()
            val days = IntArray(7)
            val categories = HashMap<String, Int>()
            for (tx in g.txs) {
                days[tx.date.dayOfWeek.value - 1]++
                tx.categoryId?.let { categories.merge(it, 1, Int::plus) }
            }
            Phrase(
                text = last.comment.lineSequence().firstOrNull().orEmpty().trim(), key = g.key, words = wordsOf(g.key),
                count = g.txs.size, last = last, categories = categories, weekdays = days,
            )
        }
    }

    /** True when the two differ by at most one letter added, dropped, changed or swapped. */
    fun close(a: String, b: String): Boolean {
        if (a == b) return true
        if (Math.abs(a.length - b.length) > 1) return false
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        if (i == n) return true
        return when {
            a.length == b.length -> {
                a.substring(i + 1) == b.substring(i + 1) ||
                    (i + 1 < n && a[i] == b[i + 1] && a[i + 1] == b[i] && a.substring(i + 2) == b.substring(i + 2))
            }
            a.length > b.length -> a.substring(i + 1) == b.substring(i)
            else -> b.substring(i + 1) == a.substring(i)
        }
    }

    /** How well the typed text fits a phrase: 0 = not at all, null = it is the phrase itself. */
    private fun similarity(typed: String, phrase: Phrase): Double? {
        if (phrase.key == typed) return null
        if (phrase.key.startsWith(typed)) return 100.0
        val whole = if (phrase.key.contains(typed)) 45.0 else 0.0
        val tokens = wordsOf(typed)
        var sum = 0.0
        for ((i, token) in tokens.withIndex()) {
            val still = i == tokens.lastIndex
            var score = 0.0
            for (word in phrase.words) {
                val fit = when {
                    word == token -> 30.0
                    still && word.startsWith(token) -> 26.0
                    token.length >= 2 && word.startsWith(token) -> 20.0
                    token.length >= 3 && word.contains(token) -> 10.0
                    token.length >= 4 && close(word, token) -> 14.0
                    // A slip while still typing: compare with the same number of letters.
                    still && token.length >= 4 && word.length > token.length && close(word.take(token.length), token) -> 12.0
                    else -> 0.0
                }
                if (fit > score) score = fit
            }
            if (score == 0.0) {
                sum = 0.0
                break
            }
            sum += score
        }
        return maxOf(whole, sum).takeIf { it > 0 }
    }

    /** What the circumstances add: category, use, how recent, day of the week, account. */
    private fun habit(p: Phrase, categoryId: String?, accountId: String?, today: LocalDate): Double {
        var score = 8 * ln(1.0 + p.count)
        val days = ChronoUnit.DAYS.between(p.last.date, today).coerceAtLeast(0)
        score += 10 * exp(-days / 60.0)
        score += 6.0 * p.weekdays[today.dayOfWeek.value - 1] / p.count
        if (categoryId != null) score += 40.0 * (p.categories[categoryId] ?: 0) / p.count
        if (accountId != null && p.last.accountId == accountId) score += 4
        return score
    }

    fun rank(
        phrases: List<Phrase>,
        typed: String,
        categoryId: String?,
        accountId: String?,
        today: LocalDate,
        limit: Int = 5,
    ): List<Suggestion> {
        val q = normalise(typed)
        val scored = ArrayList<Pair<Double, Suggestion>>()
        for (p in phrases) {
            val share = categoryId?.let { p.categories[it] } ?: 0
            val habit = habit(p, categoryId, accountId, today)
            if (q.isEmpty()) {
                // Nothing typed: with a category chosen, only what belongs to it.
                if (categoryId != null && share == 0) continue
                val reason = when {
                    share > 0 -> Reason.CATEGORY
                    p.count >= 3 -> Reason.FREQUENT
                    else -> Reason.RECENT
                }
                scored.add(habit to Suggestion(p, reason))
            } else {
                val fit = similarity(q, p) ?: continue
                scored.add(fit + habit / 2 to Suggestion(p, Reason.SIMILAR))
            }
        }
        return scored.sortedByDescending { it.first }.take(limit).map { it.second }
    }
}
