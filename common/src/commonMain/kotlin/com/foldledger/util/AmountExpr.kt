package com.foldledger.util

/**
 * 金额键盘的「加减算一笔」（v16.11）。
 *
 * 为什么需要：一顿饭 AA、超市小票几件、打车分两段 —— 现场心算再输一个总数，
 * 是最容易输错的一步。键盘上直接 `12.5+3.8+6` 比切计算器再切回来靠谱得多。
 *
 * 设计取舍：
 * - **表达式就是输入框里的字面量**，不另存一份中间态。删一个字符 = 删表达式一个字符，
 *   用户看到什么就是什么，不会出现「显示 15.5、实际 3」这种对不上的情况。
 * - 只支持 `+` / `-` 与小数点，不支持括号和乘除 —— 记账场景用不到，
 *   而多一种语法就多一处解析出错的可能。
 * - 所有解析失败一律返回 `null`，由调用方按「金额还没填好」处理，
 *   绝不猜一个值出来（猜错就是账目错）。
 */
object AmountExpr {

    /** 单个数的整数位上限，与旧键盘一致（9 位 ≈ 十亿，够记账用） */
    private const val MAX_INT_DIGITS = 9

    /** 小数位上限，与旧键盘一致 */
    private const val MAX_DECIMALS = 2

    private fun isOp(c: Char) = c == '+' || c == '-'

    /** 最后一个运算符之后的「当前这一段」 */
    private fun currentTerm(expr: String): String {
        val idx = expr.indexOfLast { isOp(it) }
        return if (idx < 0) expr else expr.substring(idx + 1)
    }

    /**
     * 按一个键，返回新的表达式。
     *
     * key 取值与 [com.foldledger.ui.vm.TxnFormViewModel.inputKey] 一致：
     * 数字、"、"、"."、"del"、"clear"，另加 "+" 与 "-"。
     */
    fun applyKey(expr: String, key: String): String = when (key) {
        "clear" -> ""
        "del" -> if (expr.isEmpty()) "" else expr.dropLast(1)
        "." -> appendDot(expr)
        "+", "-" -> appendOp(expr, key[0])
        else -> appendDigit(expr, key)
    }

    private fun appendDigit(expr: String, d: String): String {
        if (d.length != 1 || !d[0].isDigit()) return expr
        val term = currentTerm(expr)
        // 前导 0 被替换，避免出现 007
        if (term == "0") return expr.dropLast(1) + d
        val intDigits = term.substringBefore('.').count { it.isDigit() }
        if (!term.contains('.') && intDigits >= MAX_INT_DIGITS) return expr
        if (term.contains('.') && term.substringAfter('.').length >= MAX_DECIMALS) return expr
        return expr + d
    }

    private fun appendDot(expr: String): String {
        val term = currentTerm(expr)
        return when {
            term.contains('.') -> expr
            term.isEmpty() -> expr + "0."
            else -> expr + "."
        }
    }

    private fun appendOp(expr: String, op: Char): String {
        // 空表达式不能以运算符开头
        if (expr.isEmpty()) return expr
        val last = expr.last()
        if (isOp(last)) return expr.dropLast(1) + op
        return expr + op
    }

    /**
     * 求值（分）。无法解析、或结果不为正，一律返回 null。
     *
     * 末尾悬空的运算符（如 `12.5+`）按「还没输入完」处理：忽略空段，算作 12.5，
     * 这样用户按了加号又改主意直接保存，也不会存成一个错数。
     */
    fun valueCents(expr: String): Long? {
        if (expr.isBlank()) return null
        var total = 0L
        var sign = 1L
        var sawNumber = false
        val buf = StringBuilder()

        for (ch in expr) {
            if (isOp(ch)) {
                // 解析失败时 buf 里是坏数据，直接让整体判为不可用
                if (buf.isNotEmpty()) {
                    val v = Money.parseToCents(buf.toString()) ?: return null
                    total += sign * v
                    sawNumber = true
                    buf.clear()
                }
                sign = if (ch == '-') -1L else 1L
            } else {
                buf.append(ch)
            }
        }
        if (buf.isNotEmpty()) {
            val v = Money.parseToCents(buf.toString()) ?: return null
            total += sign * v
            sawNumber = true
        }
        if (!sawNumber || total <= 0L) return null
        return total
    }

    /** 表达式里是否含运算符 —— 决定金额区要不要额外提示「= 结果」 */
    fun hasOperator(expr: String): Boolean = expr.any { isOp(it) }
}
