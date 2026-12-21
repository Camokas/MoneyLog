package dev.moneylog.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * The calculator behind the amount keypad. The text uses digits, ',' and the operators + − × ÷.
 */
object Calc {
    private const val OPERATORS = "+−×÷"

    fun isOperator(c: Char) = c in OPERATORS

    /** Result in minor units, or null while the text is empty, divides by zero or is out of range. */
    fun evaluate(expression: String): Minor? {
        var text = expression
        while (text.isNotEmpty() && (isOperator(text.last()) || text.last() == ',')) text = text.dropLast(1)
        if (text.isEmpty()) return null

        val numbers = ArrayList<BigDecimal>()
        val operators = ArrayList<Char>()
        val current = StringBuilder()
        for (ch in text) {
            if (isOperator(ch)) {
                numbers.add(current.toString().replace(',', '.').toBigDecimalOrNull() ?: return null)
                current.clear()
                operators.add(ch)
            } else {
                current.append(ch)
            }
        }
        numbers.add(current.toString().replace(',', '.').toBigDecimalOrNull() ?: return null)

        // × and ÷ first, then + and −.
        var i = 0
        while (i < operators.size) {
            val op = operators[i]
            if (op == '×' || op == '÷') {
                if (op == '÷' && numbers[i + 1].signum() == 0) return null
                numbers[i] = if (op == '×') {
                    numbers[i].multiply(numbers[i + 1], MathContext.DECIMAL64)
                } else {
                    numbers[i].divide(numbers[i + 1], MathContext.DECIMAL64)
                }
                numbers.removeAt(i + 1)
                operators.removeAt(i)
            } else {
                i++
            }
        }
        var result = numbers[0]
        for (k in operators.indices) {
            result = if (operators[k] == '+') result.add(numbers[k + 1]) else result.subtract(numbers[k + 1])
        }
        if (result.abs() > BigDecimal(Money.MAX / 100)) return null
        return result.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()
    }

    /** The text after pressing [key]. Keys: digits, ",", operators, "<" (erase). */
    fun press(text: String, key: Char): String {
        if (key == '<') return text.dropLast(1)
        val last = text.lastOrNull()
        val number = text.takeLastWhile { !isOperator(it) }
        return when {
            isOperator(key) -> when {
                text.isEmpty() -> text
                isOperator(last!!) -> text.dropLast(1) + key
                last == ',' -> text.dropLast(1) + key
                text.length >= MAX_LENGTH -> text
                else -> text + key
            }
            key == ',' -> when {
                ',' in number -> text
                number.isEmpty() -> "${text}0,"
                else -> "$text,"
            }
            else -> when {
                text.length >= MAX_LENGTH -> text
                ',' in number && number.substringAfter(',').length >= 2 -> text
                ',' !in number && number.length >= 12 -> text
                number == "0" -> text.dropLast(1) + key
                else -> text + key
            }
        }
    }

    /** Text that evaluates back to [minor], used when editing an existing operation. */
    fun textOf(minor: Minor): String {
        if (minor <= 0) return ""
        val whole = minor / 100
        val cents = minor % 100
        return if (cents == 0L) "$whole" else "$whole,${cents.toString().padStart(2, '0').trimEnd('0')}"
    }

    fun hasOperator(text: String) = text.any { isOperator(it) }

    private const val MAX_LENGTH = 40
}
