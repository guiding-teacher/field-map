package com.fieldmap.gis.gis

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** سياق صف لتعبيرات حاسبة الحقول */
interface RowContext {
    fun field(name: String): Any?
    fun special(name: String): Any?
}

/**
 * مقيّم تعبيرات آمن (بلا تنفيذ شيفرة): أرقام ونصوص 'نص'، حقول [الاسم]، متغيرات $area $length $perimeter $x $y $id،
 * عمليات + - * / % || = != < > <= >= and or، ودوال: upper lower round abs sqrt floor ceil len if coalesce concat substr min max to_int to_real to_text
 */
object Expr {
    class Parser(private val s: String) {
        var p = 0
        fun fail(msg: String): Nothing = throw IllegalArgumentException("خطأ في التعبير عند الموضع $p: $msg")
        private fun ws() { while (p < s.length && s[p].isWhitespace()) p++ }
        private fun eat(t: String): Boolean { ws(); return if (s.startsWith(t, p)) { p += t.length; true } else false }
        private fun eatWord(w: String): Boolean { ws(); return if (s.regionMatches(p, w, 0, w.length, true) && (p + w.length >= s.length || !s[p + w.length].isLetterOrDigit())) { p += w.length; true } else false }

        fun parse(): (RowContext) -> Any? { val e = orExpr(); ws(); if (p < s.length) fail("نص زائد"); return e }

        private fun orExpr(): (RowContext) -> Any? {
            var l = andExpr()
            while (eatWord("or")) { val a = l; val b = andExpr(); l = { c -> truthy(a(c)) || truthy(b(c)) } }
            return l
        }
        private fun andExpr(): (RowContext) -> Any? {
            var l = cmp()
            while (eatWord("and")) { val a = l; val b = cmp(); l = { c -> truthy(a(c)) && truthy(b(c)) } }
            return l
        }
        private fun cmp(): (RowContext) -> Any? {
            val l = concat()
            for (op in listOf("<=", ">=", "!=", "<>", "=", "<", ">")) if (eat(op)) {
                val r = concat()
                return { c -> compare(op, l(c), r(c)) }
            }
            return l
        }
        private fun concat(): (RowContext) -> Any? {
            var l = add()
            while (eat("||")) { val a = l; val b = add(); l = { c -> (a(c)?.let { text(it) } ?: "") + (b(c)?.let { text(it) } ?: "") } }
            return l
        }
        private fun add(): (RowContext) -> Any? {
            var l = mul()
            while (true) {
                ws()
                if (p < s.length && (s[p] == '+' || s[p] == '-')) {
                    val op = s[p++]; val a = l; val b = mul()
                    l = { c -> val x = num(a(c)); val y = num(b(c)); if (x == null || y == null) null else if (op == '+') x + y else x - y }
                } else return l
            }
        }
        private fun mul(): (RowContext) -> Any? {
            var l = unary()
            while (true) {
                ws()
                if (p < s.length && (s[p] == '*' || s[p] == '/' || s[p] == '%')) {
                    val op = s[p++]; val a = l; val b = unary()
                    l = { c ->
                        val x = num(a(c)); val y = num(b(c))
                        if (x == null || y == null) null else when (op) { '*' -> x * y; '/' -> if (y == 0.0) null else x / y; else -> if (y == 0.0) null else x % y }
                    }
                } else return l
            }
        }
        private fun unary(): (RowContext) -> Any? {
            if (eat("-")) { val a = unary(); return { c -> num(a(c))?.let { -it } } }
            return primary()
        }
        private fun primary(): (RowContext) -> Any? {
            ws()
            if (p >= s.length) fail("تعبير ناقص")
            val ch = s[p]
            if (ch == '(') { p++; val e = orExpr(); if (!eat(")")) fail("قوس غير مغلق"); return e }
            if (ch.isDigit() || ch == '.') {
                val st = p; while (p < s.length && (s[p].isDigit() || s[p] == '.')) p++
                val v = s.substring(st, p).toDoubleOrNull() ?: fail("رقم غير صالح"); return { _ -> v }
            }
            if (ch == '\'') { val st = ++p; while (p < s.length && s[p] != '\'') p++; if (p >= s.length) fail("نص غير مغلق"); val t = s.substring(st, p++); return { _ -> t } }
            if (ch == '[' || ch == '"') {
                val end = if (ch == '[') ']' else '"'; val st = ++p; while (p < s.length && s[p] != end) p++
                if (p >= s.length) fail("اسم حقل غير مغلق"); val n = s.substring(st, p++); return { c -> c.field(n) }
            }
            if (ch == '$') { val st = ++p; while (p < s.length && (s[p].isLetterOrDigit() || s[p] == '_')) p++; val n = s.substring(st, p).lowercase(); return { c -> c.special(n) } }
            if (ch.isLetter() || ch == '_') {
                val st = p; while (p < s.length && (s[p].isLetterOrDigit() || s[p] == '_')) p++
                val name = s.substring(st, p)
                ws()
                if (p < s.length && s[p] == '(') {
                    p++; val args = ArrayList<(RowContext) -> Any?>()
                    ws(); if (p < s.length && s[p] == ')') p++ else { do { args.add(orExpr()) } while (eat(",")); if (!eat(")")) fail("قوس الدالة غير مغلق") }
                    return func(name.lowercase(), args)
                }
                when (name.lowercase()) { "true" -> return { _ -> true }; "false" -> return { _ -> false }; "null" -> return { _ -> null } }
                return { c -> c.field(name) }
            }
            fail("رمز غير متوقع '$ch'")
        }

        private fun func(n: String, a: List<(RowContext) -> Any?>): (RowContext) -> Any? {
            fun need(k: Int) { if (a.size != k) fail("الدالة $n تحتاج $k معاملات") }
            return when (n) {
                "upper" -> { need(1); { c -> a[0](c)?.let { text(it).uppercase() } } }
                "lower" -> { need(1); { c -> a[0](c)?.let { text(it).lowercase() } } }
                "len" -> { need(1); { c -> a[0](c)?.let { text(it).length.toDouble() } } }
                "abs" -> { need(1); { c -> num(a[0](c))?.let { abs(it) } } }
                "sqrt" -> { need(1); { c -> num(a[0](c))?.takeIf { it >= 0 }?.let { sqrt(it) } } }
                "floor" -> { need(1); { c -> num(a[0](c))?.let { floor(it) } } }
                "ceil" -> { need(1); { c -> num(a[0](c))?.let { ceil(it) } } }
                "round" -> { if (a.size !in 1..2) fail("round(x[,n])"); { c -> num(a[0](c))?.let { x -> val d = if (a.size == 2) (num(a[1](c)) ?: 0.0).toInt() else 0; val f = Math.pow(10.0, d.toDouble()); Math.round(x * f) / f } } }
                "if" -> { need(3); { c -> if (truthy(a[0](c))) a[1](c) else a[2](c) } }
                "coalesce" -> { { c -> a.firstNotNullOfOrNull { it(c) } } }
                "concat" -> { { c -> a.joinToString("") { f -> f(c)?.let { text(it) } ?: "" } } }
                "substr" -> { if (a.size !in 2..3) fail("substr(s,start[,len])"); { c ->
                    a[0](c)?.let { v -> val t = text(v); val st = ((num(a[1](c)) ?: 1.0).toInt() - 1).coerceIn(0, t.length); val en = if (a.size == 3) (st + (num(a[2](c)) ?: 0.0).toInt()).coerceIn(st, t.length) else t.length; t.substring(st, en) } } }
                "min" -> { { c -> a.mapNotNull { num(it(c)) }.minOrNull() } }
                "max" -> { { c -> a.mapNotNull { num(it(c)) }.maxOrNull() } }
                "to_int" -> { need(1); { c -> num(a[0](c))?.let { Math.round(it).toDouble() } } }
                "to_real" -> { need(1); { c -> num(a[0](c)) } }
                "to_text" -> { need(1); { c -> a[0](c)?.let { text(it) } } }
                else -> fail("دالة غير معروفة: $n")
            }
        }
    }

    fun compile(text: String): (RowContext) -> Any? = Parser(text).parse()

    fun num(v: Any?): Double? = when (v) { null -> null; is Number -> v.toDouble(); is Boolean -> if (v) 1.0 else 0.0; else -> v.toString().trim().replace(',', '.').toDoubleOrNull() }
    fun text(v: Any): String = if (v is Double && v == Math.rint(v) && abs(v) < 1e15) v.toLong().toString() else v.toString()
    fun truthy(v: Any?): Boolean = when (v) { null -> false; is Boolean -> v; is Number -> v.toDouble() != 0.0; else -> v.toString().isNotEmpty() }
    private fun compare(op: String, x: Any?, y: Any?): Boolean {
        val nx = num(x); val ny = num(y)
        val c = if (nx != null && ny != null && !(x is String && y is String)) nx.compareTo(ny) else (x?.toString() ?: "").compareTo(y?.toString() ?: "")
        return when (op) { "=" -> c == 0; "!=", "<>" -> c != 0; "<" -> c < 0; ">" -> c > 0; "<=" -> c <= 0; else -> c >= 0 }
    }
}

/** إحصاءات حقل */
data class FieldStats(val count: Int, val nulls: Int, val numeric: Boolean, val sum: Double, val mean: Double, val min: Double, val max: Double, val unique: Int)

object Stats {
    fun of(values: List<Any?>): FieldStats {
        val nn = values.filterNotNull().filter { !(it is String && it.isEmpty()) }
        val nums = nn.mapNotNull { if (it is Number) it.toDouble() else null }
        val numeric = nn.isNotEmpty() && nums.size == nn.size
        return FieldStats(values.size, values.size - nn.size, numeric, if (numeric) nums.sum() else 0.0, if (numeric) nums.average() else 0.0,
            if (numeric) nums.min() else 0.0, if (numeric) nums.max() else 0.0, nn.toSet().size)
    }
}
