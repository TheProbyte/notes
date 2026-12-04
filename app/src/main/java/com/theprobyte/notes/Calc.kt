package com.theprobyte.notes

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Sums in a note: a line ending in "=" works itself out ("12.50 + 8 =" becomes "12.50 + 8 = 20.50"), and a
 * list whose items carry prices adds them up. Plain arithmetic (+ − × ÷, brackets, %), so it can be tested
 * off the phone.
 */
object Calc {
    /** The answer for [line] just as "=" was typed at its end (without the "="), or null if it isn't a sum. */
    fun answer(line: String): String? {
        val t = line.trimEnd()
        if (t.isEmpty()) return null
        // The longest sum at the end of the line: "Dinner 12.50 + 8" works on "12.50 + 8".
        var i = 0
        while (i < t.length) {
            val c = t[i]
            val starts = (c.isDigit() || c == '(' || c in CURRENCY || c == '-' || c == '.') && (i == 0 || !t[i - 1].isLetterOrDigit())
            if (starts) {
                val expr = t.substring(i)
                if (expr.drop(1).any { it in OPS }) eval(expr)?.let { return format(it, places(expr), currency(expr)) }
            }
            i++
        }
        return null
    }

    /** The prices in a list's items added up, as "Total 42.50", or null if fewer than 2 have one. */
    fun total(texts: List<String>): Pair<String, BigDecimal>? {
        var sum = BigDecimal.ZERO
        var n = 0
        var sym: Char? = null
        var dp = 0
        for (t in texts) {
            val m = PRICE.find(t) ?: continue
            val s = m.value
            val c = s.firstOrNull { it in CURRENCY }
            if (c != null) sym = c
            val digits = s.filter { it.isDigit() || it == '.' || it == ',' }.replace(',', '.')
            val v = digits.toBigDecimalOrNull() ?: continue
            dp = maxOf(dp, v.scale().coerceAtLeast(0))
            sum += v
            n++
        }
        if (n < 2) return null
        return format(sum, dp, sym) to sum
    }

    private const val OPS = "+-*/×÷x%"
    private const val CURRENCY = "$€£¥"
    private val PRICE = Regex("""[$€£¥]\s?\d+(?:[.,]\d{1,2})?|\b\d+[.,]\d{2}\b""")

    private fun places(expr: String): Int =
        Regex("""\d+[.,](\d+)""").findAll(expr).maxOfOrNull { it.groupValues[1].length } ?: 0

    private fun currency(expr: String): Char? = expr.firstOrNull { it in CURRENCY }

    private fun format(v: BigDecimal, places: Int, sym: Char?): String {
        val dp = if (sym != null) maxOf(places, if (v.stripTrailingZeros().scale() > 0) 2 else 0) else places
        val r = if (dp > 0) v.setScale(dp, RoundingMode.HALF_UP).toPlainString()
        else v.round(MathContext(12)).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()
        return (sym?.toString() ?: "") + r
    }

    /** [s] worked out, or null if it isn't plain arithmetic. */
    fun eval(s: String): BigDecimal? {
        val p = Parser(s.filter { it !in CURRENCY && it != ' ' && it != ' ' }.replace('×', '*').replace('x', '*').replace('÷', '/').replace(',', '.'))
        return try {
            val v = p.sum()
            if (p.at != p.s.length) null else v
        } catch (_: ArithmeticException) { null } catch (_: NumberFormatException) { null } catch (_: IllegalStateException) { null }
    }

    private class Parser(val s: String) {
        var at = 0
        private fun peek() = if (at < s.length) s[at] else '\u0000'

        fun sum(): BigDecimal {
            var v = product()
            while (peek() == '+' || peek() == '-') {
                val op = s[at++]
                val r = product()
                v = if (op == '+') v + r else v - r
            }
            return v
        }

        private fun product(): BigDecimal {
            var v = unary()
            while (peek() == '*' || peek() == '/') {
                val op = s[at++]
                val r = unary()
                v = if (op == '*') v * r else v.divide(r, MathContext.DECIMAL64)
            }
            return v
        }

        private fun unary(): BigDecimal {
            if (peek() == '-') { at++; return unary().negate() }
            var v = atom()
            // "20%" is a fifth of 100.
            if (peek() == '%') { at++; v = v.divide(BigDecimal(100), MathContext.DECIMAL64) }
            return v
        }

        private fun atom(): BigDecimal {
            if (peek() == '(') {
                at++
                val v = sum()
                check(peek() == ')')
                at++
                return v
            }
            val start = at
            while (peek().isDigit() || peek() == '.') at++
            check(at > start)
            return BigDecimal(s.substring(start, at))
        }
    }
}
