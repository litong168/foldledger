package com.foldledger.util

import com.foldledger.data.db.Direction

/**
 * 鲨鱼记账导出 CSV 解析器（v16.10）。
 *
 * 鲨鱼记账「我的 › 设置 › 导出数据」产物没有统一表头，见过这几种写法：
 * ```
 * 日期,类型,分类,金额,备注
 * 2024-01-15 12:33,支出,餐饮,32.50,午饭
 *
 * 账本,记账时间,收支,类别,金额(元),账户,备注
 * 日常,2024/01/15 12:33,支出,餐饮,32.50,微信,午饭
 * ```
 * 所以：
 *  1. 走**表头别名**，不按列序硬拆；金额、时间复用 [BillMapper] 的解析；
 *  2. 方向优先看「收入/支出」，没给类型时**只有负数金额才判支出**，正数不猜；
 *  3. **账本名列**（或文件名）决定这笔流水落到哪个账本 —— 鲨鱼支持按账本分别导出，
 *     一次选中多份文件就能自动建多个同名账本。
 *
 * 纯函数、无 IO、不依赖 Android —— desktopTest 可直测。
 */
object ShayuParser {

    /** 一条鲨鱼记账记录 */
    data class Row(
        /** 目标账本名（来自「账本」列，或调用方给的文件名兜底） */
        val ledgerName: String,
        val occurredAt: Long,
        val direction: Int,
        val amountCents: Long,
        val category: String,
        val account: String,
        val note: String,
        /** 商家/对方，鲨鱼新版才有 */
        val counterparty: String = ""
    )

    data class Result(
        val rows: List<Row>,
        /** 表里存在但认不出（金额/日期坏了、方向不明）的行数 */
        val skipped: Int,
        /** 表头之后的有效数据行数 */
        val totalRows: Int,
        /** 缺失的关键列，用于给用户看得懂的提示 */
        val missingColumns: List<String>
    ) {
        val isEmpty: Boolean get() = rows.isEmpty()
    }

    internal enum class Col { LEDGER, TIME, TYPE, CATEGORY, ACCOUNT, AMOUNT, NOTE, COUNTERPARTY }

    private val ALIASES: Map<Col, List<String>> = mapOf(
        Col.LEDGER to listOf("账本", "账本名称", "账本名", "所属账本"),
        Col.TIME to listOf("日期", "时间", "记账时间", "交易时间", "账单时间", "日期时间"),
        // "收支类型" 必须排在 "类型" 前，否则前缀匹配会把整列认成别的
        Col.TYPE to listOf("收支类型", "交易类型", "收支方向", "收支", "类型"),
        Col.CATEGORY to listOf("分类名称", "消费类型", "账单分类", "分类", "类别"),
        Col.ACCOUNT to listOf("支付账户", "支付方式", "账户", "钱包"),
        Col.AMOUNT to listOf("交易金额", "金额(元)", "金额（元）", "金额", "数额"),
        Col.NOTE to listOf("备注", "说明", "描述"),
        Col.COUNTERPARTY to listOf("交易对方", "商家", "商户", "对方")
    )

    /** 说明行：鲨鱼自己压在表头上面的文字 */
    private fun isBanner(cells: List<String>): Boolean {
        val first = cells.firstOrNull()?.trim().orEmpty()
        return first.startsWith("鲨鱼记账") || (first.contains("导出") && first.contains("账"))
    }

    /** 是否像鲨鱼记账导出的文件 */
    fun looksLikeShayu(rows: List<List<String>>): Boolean {
        val headerIdx = findHeaderRow(rows)
        if (headerIdx < 0) return false
        val header = rows[headerIdx].map { it.trim().removePrefix("\uFEFF") }
        val hasAmount = header.any { it == "金额" || it.startsWith("金额") || it == "交易金额" || it == "数额" }
        val hasCategory = header.any { it == "分类" || it == "类别" || it.startsWith("分类") || it.startsWith("类别") }
        // 「日期」或「…时间」都要认（鲨鱼不同版本分别用过 日期 / 记账时间 / 交易时间）
        val hasTime = header.any { it == "日期" || it.startsWith("日期") || it == "时间" || it.endsWith("时间") }
        // 随手记也带「类别/金额/日期」，靠它独有的列让位，避免两份解析器抢同一份文件
        val isSsBook = header.any {
            it == "交易类型" || it == "子类别" || it == "账户币种" || it.contains("关联Id", true)
        }
        return hasAmount && hasCategory && hasTime && !isSsBook
    }

    /** 在前 12 行里找表头（跳过说明行） */
    fun findHeaderRow(rows: List<List<String>>, limit: Int = 12): Int {
        for (i in rows.take(limit).indices) {
            val cells = rows[i].map { it.trim().removePrefix("\uFEFF") }
            if (isBanner(cells)) continue
            val hasAmount = cells.any { it == "金额" || it.startsWith("金额") || it == "交易金额" || it == "数额" }
            val hasCategory = cells.any { it == "分类" || it == "类别" || it.startsWith("分类") || it.startsWith("类别") }
            if (hasAmount && hasCategory) return i
        }
        return -1
    }

    /** 表头 → 列下标。精确优先，再按前缀兜底（处理「金额(元)」「分类名称」） */
    internal fun mapColumns(header: List<String>): Map<Col, Int> {
        val out = HashMap<Col, Int>()
        header.forEachIndexed { idx, raw ->
            val cell = raw.trim().removePrefix("\uFEFF")
            if (cell.isEmpty()) return@forEachIndexed
            for ((col, names) in ALIASES) {
                if (out.containsKey(col)) continue
                if (names.any { cell == it }) {
                    out[col] = idx
                    break
                }
            }
        }
        header.forEachIndexed { idx, raw ->
            val cell = raw.trim().removePrefix("\uFEFF")
            if (cell.isEmpty()) return@forEachIndexed
            for ((col, names) in ALIASES) {
                if (out.containsKey(col)) continue
                if (names.any { cell.startsWith(it) }) {
                    out[col] = idx
                    break
                }
            }
        }
        return out
    }

    /**
     * 解析整份文件。
     *
     * @param table 已由 [BillParser] 解好的「行 × 列」
     * @param fallbackLedgerName 表里没有「账本」列时用的账本名（通常来自文件名）
     */
    fun parse(table: List<List<String>>, fallbackLedgerName: String): Result {
        val headerIdx = findHeaderRow(table)
        if (headerIdx < 0) {
            // 表头缺列时 findHeaderRow 认不出来，但仍要告诉用户到底缺哪一列 ——
            // 不能一律报「日期、分类、金额」三列全缺，那样用户根本没法修文件
            val guessed = table.take(12).indexOfFirst { row ->
                row.any { c ->
                    val cell = c.trim().removePrefix("\uFEFF")
                    cell == "日期" || cell == "分类" || cell == "类别" ||
                        cell == "金额" || cell.startsWith("金额") || cell.endsWith("时间")
                }
            }
            if (guessed < 0) {
                return Result(emptyList(), 0, table.size, listOf("日期", "分类", "金额"))
            }
            val guessedCols = mapColumns(table[guessed])
            return Result(
                emptyList(), 0, 0,
                buildList {
                    if (!guessedCols.containsKey(Col.TIME)) add("日期")
                    if (!guessedCols.containsKey(Col.CATEGORY)) add("分类")
                    if (!guessedCols.containsKey(Col.AMOUNT)) add("金额")
                }
            )
        }
        val header = table[headerIdx]
        val cols = mapColumns(header)
        val missing = buildList {
            if (!cols.containsKey(Col.TIME)) add("日期")
            if (!cols.containsKey(Col.CATEGORY)) add("分类")
            if (!cols.containsKey(Col.AMOUNT)) add("金额")
        }
        if (missing.isNotEmpty()) return Result(emptyList(), 0, 0, missing)

        val dataRows = table.drop(headerIdx + 1).filter { it.any { cell -> cell.isNotBlank() } }
        val rows = ArrayList<Row>()
        var skipped = 0
        for (r in dataRows) {
            val row = parseRow(cols, normalizeWidth(r, header.size), fallbackLedgerName)
            if (row == null) skipped++ else rows += row
        }
        return Result(rows = rows, skipped = skipped, totalRows = dataRows.size, missingColumns = emptyList())
    }

    private fun cell(row: List<String>, cols: Map<Col, Int>, c: Col): String =
        cols[c]?.let { row.getOrNull(it)?.trim() }.orEmpty()

    /**
     * 方向：先看类型列；没给类型时只有负金额判支出，正数一律不猜。
     * 金额统一存正数，方向单独存 —— 与滴水记账库里的口径一致。
     */
    internal fun directionOf(typeText: String, negativeAmount: Boolean): Int? {
        val t = typeText.trim()
        if (t.isNotEmpty()) {
            when {
                t.contains("收入") || t.equals("收", true) || t.equals("income", true) ||
                    t.contains("入账") || t.contains("转入") -> return Direction.INCOME
                t.contains("支出") || t.equals("支", true) || t.equals("expense", true) ||
                    t.contains("出账") || t.contains("转出") -> return Direction.EXPENSE
            }
        }
        return if (negativeAmount) Direction.EXPENSE else null
    }

    private fun parseRow(cols: Map<Col, Int>, row: List<String>, fallbackLedgerName: String): Row? {
        val rawAmount = cell(row, cols, Col.AMOUNT)
        val negative = rawAmount.startsWith("-") || rawAmount.startsWith("−")
        val magnitude = rawAmount.removePrefix("-").removePrefix("−").removePrefix("+")
        val amount = BillMapper.parseAmount(magnitude) ?: return null
        val direction = directionOf(cell(row, cols, Col.TYPE), negative) ?: return null
        val time = BillMapper.parseTime(cell(row, cols, Col.TIME)) ?: return null

        val ledger = cell(row, cols, Col.LEDGER).ifBlank { fallbackLedgerName }
            .replace(Regex("\\s+"), " ").trim()
            .ifBlank { "鲨鱼记账导入" }

        return Row(
            ledgerName = ledger,
            occurredAt = time,
            direction = direction,
            amountCents = amount,
            category = cell(row, cols, Col.CATEGORY),
            account = cell(row, cols, Col.ACCOUNT),
            note = cell(row, cols, Col.NOTE),
            counterparty = cell(row, cols, Col.COUNTERPARTY)
        )
    }

    /** 行宽对齐：短行补空，备注里手打逗号导致的多列并回最后一列 */
    private fun normalizeWidth(row: List<String>, width: Int): List<String> {
        if (width <= 0 || row.size == width) return row
        if (row.size < width) return row + List(width - row.size) { "" }
        val extra = row.subList(width - 1, row.size)
        if (extra.all { it.isBlank() }) return row.subList(0, width)
        return row.subList(0, width - 1) + extra.joinToString(",")
    }

    /**
     * 从导出文件名猜账本名。
     *
     * 「日常账本.csv」→「日常账本」；
     * 「鲨鱼记账_生活_20240115.csv」→「生活」；纯时间戳文件兜底为「鲨鱼记账导入」。
     */
    fun ledgerNameFromFileName(fileName: String): String {
        var n = fileName.substringBeforeLast('.', fileName).trim()
        n = n.replace(Regex("^鲨鱼记账[_\\-\\s]*"), "")
        n = n.replace(Regex("[_-]?20\\d{6,8}([_-]?\\d{4,6})?$"), "")
        n = n.replace(Regex("[_-]?\\d{6,8}$"), "")
        n = n.replace(Regex("[_\\-]+"), " ").trim()
        return n.ifBlank { "鲨鱼记账导入" }
    }
}
