package com.foldledger.util

/**
 * 随手记（随手科技）导出 CSV 解析器（v16.9）。
 *
 * 随手记「数据管理 → 导出全部数据 → CSV」的产物长这样：
 * ```
 * 随手记导出文件 ...                       ← 第 1 行是说明，不是表头
 * 交易类型,日期,类别,子类别,项目,账户,账户币种,金额,成员,商家,备注,关联Id
 * 支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,32.50,本人,星巴克,和同事,
 * 转出,2024-01-16 09:00:00,,,,招行卡,人民币,5000.00,本人,,,,202401160900abc
 * 转入,2024-01-16 09:00:00,,,,微信钱包,人民币,5000.00,本人,,,,202401160900abc
 * ```
 *
 * 三条设计决定：
 *  1. **不按列序硬解析**，走表头别名匹配 —— 随手记改过版本，列顺序不一定稳定，
 *     而且用户可能用 Excel 打开再另存（多出空列、删掉不用的列）。
 *  2. **转入/转出靠「关联Id」配对成一条转账**，不是两条收支流水 ——
 *     否则卡对卡搬 5000 块会凭空产生 5000 支出 + 5000 收入。
 *  3. 认不出的行**不猜**，计数后交给调用方提示（宁可少导，也别把账做歪）。
 *
 * 纯函数、无 IO、不依赖 Android —— desktopTest 可直测。
 */
object SsBookParser {

    /** 一条随手记记录（已解析、已归一） */
    data class Row(
        /** 原始类型文本：支出 / 收入 / 转入 / 转出 / 其它 */
        val type: String,
        val occurredAt: Long,
        /** 一级类别（随手记叫「类别」） */
        val category: String,
        /** 二级类别（随手记叫「子类别」），常为空 */
        val subCategory: String,
        val project: String,
        val account: String,
        /** 账户币种，人民币 / 美元 … */
        val currency: String,
        val amountCents: Long,
        /** 家庭成员 */
        val member: String,
        /** 商家 */
        val merchant: String,
        val note: String,
        /** 转账两条记录共用的关联 Id；非转账为空 */
        val relatedId: String,
        /**
         * 转账的**转入账户**名；非转账为空。
         *
         * 只有 [type] == "转账" 的行才有值 —— 这是「转出 + 转入」两条合并后的结果，
         * 合并前的原始行里它永远是空串。
         */
        val transferTo: String = ""
    )

    /** 解析结果 */
    data class Result(
        val rows: List<Row>,
        /** 表里存在但认不出（金额/日期坏了、类型未知）的行数 */
        val skipped: Int,
        /** 配对成功的转账笔数（每对算 1 笔） */
        val transferPairs: Int,
        /** 转账只出现一半（缺转出或缺转入）的孤立记录数 */
        val orphanTransfers: Int,
        /** 表头缺失的关键列，用于给用户看得懂的提示 */
        val missingColumns: List<String>
    ) {
        val isEmpty: Boolean get() = rows.isEmpty()
    }

    /** 表头别名 → 逻辑列 */
    internal enum class Col { TYPE, TIME, CATEGORY, SUB, PROJECT, ACCOUNT, CURRENCY, AMOUNT, MEMBER, MERCHANT, NOTE, RELATED }

    private val ALIASES: Map<Col, List<String>> = mapOf(
        // "交易类型" 必须排在 "类型" 前，否则 startsWith 会把 "交易类型" 误判成别的
        Col.TYPE to listOf("交易类型", "类型", "收支类型", "交易方向"),
        Col.TIME to listOf("日期", "时间", "交易时间", "记账日期"),
        Col.CATEGORY to listOf("类别", "分类", "一级分类", "一级类别"),
        Col.SUB to listOf("子类别", "子分类", "二级分类", "二级类别"),
        Col.PROJECT to listOf("项目", "归属项目"),
        Col.ACCOUNT to listOf("账户", "账户1", "付款账户", "资金账户"),
        Col.CURRENCY to listOf("账户币种", "币种", "货币"),
        Col.AMOUNT to listOf("金额", "金额(元)", "金额（元）", "交易金额"),
        Col.MEMBER to listOf("成员", "家庭成员"),
        Col.MERCHANT to listOf("商家", "商户", "交易对方"),
        Col.NOTE to listOf("备注", "说明"),
        Col.RELATED to listOf("关联Id", "关联ID", "关联id", "关联编号")
    )

    /** 说明行特征：随手记自己在表头上面压的那几行 */
    private fun isBanner(cells: List<String>): Boolean {
        val first = cells.firstOrNull()?.trim().orEmpty()
        return first.startsWith("随手记导出文件") || first.startsWith("随手记") && first.contains("导出")
    }

    /** 是否像随手记导出的文件 */
    fun looksLikeSsBook(rows: List<List<String>>): Boolean {
        val headerIdx = findHeaderRow(rows)
        if (headerIdx < 0) return false
        val header = rows[headerIdx].map { it.trim().removePrefix("\uFEFF") }
        // 交易类型 + 金额 是硬特征；再加一个随手记特有列（关联Id / 类别 / 账户）佐证
        val hasType = header.any { it == "交易类型" || it.startsWith("交易类型") }
        val hasAmount = header.any { it.startsWith("金额") }
        val hasSignature = header.any { it.contains("关联Id", true) || it == "类别" || it.startsWith("账户") }
        return hasType && hasAmount && hasSignature
    }

    /** 在前 10 行里找表头（跳过说明行） */
    fun findHeaderRow(rows: List<List<String>>, limit: Int = 10): Int {
        for (i in rows.take(limit).indices) {
            val cells = rows[i].map { it.trim().removePrefix("\uFEFF") }
            if (isBanner(cells)) continue
            val hasType = cells.any { it == "交易类型" || it.startsWith("交易类型") }
            val hasAmount = cells.any { it.startsWith("金额") }
            if (hasType && hasAmount) return i
        }
        return -1
    }

    /** 表头 → 列下标（内部实现细节，[Col] 不对外暴露） */
    internal fun mapColumns(header: List<String>): Map<Col, Int> {
        val out = HashMap<Col, Int>()
        header.forEachIndexed { idx, raw ->
            val cell = raw.trim().removePrefix("\uFEFF")
            if (cell.isEmpty()) return@forEachIndexed
            for ((col, names) in ALIASES) {
                if (out.containsKey(col)) continue
                // 精确优先，避免 "账户" 抢了 "账户币种"
                if (names.any { cell == it }) {
                    out[col] = idx
                    break
                }
            }
        }
        // 第二轮：精确没命中的再按前缀认（处理「金额(元)」「账户名称」这类带后缀的写法）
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
     * @param table 已经是「行 × 列」的原始表格（由 [BillParser] 负责解 CSV / XLSX 与编码）
     */
    fun parse(table: List<List<String>>): Result {
        val headerIdx = findHeaderRow(table)
        if (headerIdx < 0) {
            return Result(emptyList(), 0, 0, 0, listOf("交易类型", "金额"))
        }
        val header = table[headerIdx]
        val cols = mapColumns(header)

        val missing = buildList {
            if (!cols.containsKey(Col.TYPE)) add("交易类型")
            if (!cols.containsKey(Col.TIME)) add("日期")
            if (!cols.containsKey(Col.AMOUNT)) add("金额")
        }
        if (missing.isNotEmpty()) {
            return Result(emptyList(), 0, 0, 0, missing)
        }

        val rows = ArrayList<Row>()
        var skipped = 0
        for (r in table.drop(headerIdx + 1)) {
            if (r.all { it.isBlank() }) continue
            // 行宽先对齐：脏数据里多一个逗号，按索引取就会把「关联Id」错位到空列
            val row = parseRow(cols, normalizeWidth(r, header.size))
            if (row == null) skipped++ else rows += row
        }

        val (merged, pairs, orphans) = mergeTransfers(rows)
        return Result(
            rows = merged,
            skipped = skipped,
            transferPairs = pairs,
            orphanTransfers = orphans,
            missingColumns = emptyList()
        )
    }

    private fun cell(row: List<String>, cols: Map<Col, Int>, c: Col): String {
        val i = cols[c] ?: return ""
        return row.getOrNull(i)?.trim().orEmpty()
    }

    /**
     * 把一行的列数对齐到表头宽度。
     *
     * 两个真实场景：
     *  - 行**比表头短**：CSV 尾部空字段被吃掉（`a,b,,` 常被解析成 2 列）→ 补空串；
     *  - 行**比表头长**：备注里手打了逗号且没加引号（随手记导出确实会这样）→
     *    把超出的部分并回最后一列。宁可在备注里多留一个逗号，
     *    也不能让「关联Id」错位 —— 那会直接导致转账配不上对、被当成孤立记录丢掉。
     */
    private fun normalizeWidth(row: List<String>, width: Int): List<String> {
        if (width <= 0 || row.size == width) return row
        if (row.size < width) return row + List(width - row.size) { "" }
        val extra = row.subList(width - 1, row.size)
        // 多出来的都是空列（行尾多打了个逗号）→ 直接丢掉，别污染最后一列
        if (extra.all { it.isBlank() }) return row.subList(0, width)
        // 有实质内容 → 并回最后一列
        val head = row.subList(0, width - 1)
        return head + extra.joinToString(",")
    }

    private fun parseRow(cols: Map<Col, Int>, row: List<String>): Row? {
        val type = cell(row, cols, Col.TYPE)
        if (type.isEmpty()) return null
        // 只认这四类。借入/借出/还款等暂不支持 —— 猜错方向比不导更糟
        val known = type == "支出" || type == "收入" || type == "转入" || type == "转出"
        if (!known) return null

        val amount = BillMapper.parseAmount(cell(row, cols, Col.AMOUNT)) ?: return null
        val time = BillMapper.parseTime(cell(row, cols, Col.TIME)) ?: return null

        return Row(
            type = type,
            occurredAt = time,
            category = cell(row, cols, Col.CATEGORY),
            subCategory = cell(row, cols, Col.SUB),
            project = cell(row, cols, Col.PROJECT),
            account = cell(row, cols, Col.ACCOUNT),
            currency = cell(row, cols, Col.CURRENCY).ifEmpty { "人民币" },
            amountCents = amount,
            member = cell(row, cols, Col.MEMBER),
            merchant = cell(row, cols, Col.MERCHANT),
            note = cell(row, cols, Col.NOTE),
            relatedId = cell(row, cols, Col.RELATED)
        )
    }

    /**
     * 把「转出 + 转入」两条合成一条。
     *
     * 配对键是关联 Id（同一笔转账的两条记录共用）。
     * 合并后：转出账户 = [Row.account]，转入账户另存，金额取转出侧
     * （两侧理论上相等；不等时以转出为准，差额在备注里注明，绝不静默吞掉）。
     */
    private fun mergeTransfers(rows: List<Row>): Triple<List<Row>, Int, Int> {
        val plain = rows.filter { it.type != "转入" && it.type != "转出" }
        val transfers = rows.filter { it.type == "转入" || it.type == "转出" }
        if (transfers.isEmpty()) return Triple(plain, 0, 0)

        val used = BooleanArray(transfers.size)
        val merged = ArrayList<Row>()
        var pairs = 0
        var orphans = 0

        for (i in transfers.indices) {
            if (used[i]) continue
            val t = transfers[i]
            // 没有关联 Id 就无法判断哪条进哪条出 → 不猜
            if (t.relatedId.isEmpty()) {
                orphans++
                used[i] = true
                continue
            }
            var match = -1
            for (j in i + 1 until transfers.size) {
                if (!used[j] && transfers[j].relatedId == t.relatedId && transfers[j].type != t.type) {
                    match = j
                    break
                }
            }
            if (match < 0) {
                orphans++
                used[i] = true
                continue
            }
            used[i] = true
            used[match] = true

            val other = transfers[match]
            val outRow = if (t.type == "转出") t else other
            val inRow = if (t.type == "转出") other else t
            val diff = outRow.amountCents - inRow.amountCents
            val note = buildString {
                if (outRow.note.isNotBlank()) append(outRow.note)
                if (diff != 0L) {
                    if (isNotEmpty()) append(" · ")
                    append("两端金额不一致，以转出为准（转入 ¥${formatYuan(inRow.amountCents)}）")
                }
            }
            merged += outRow.copy(
                type = "转账",
                note = note,
                transferTo = inRow.account
            )
            pairs++
        }
        return Triple(plain + merged, pairs, orphans)
    }

    private fun formatYuan(cents: Long): String {
        val sign = if (cents < 0) "-" else ""
        val abs = kotlin.math.abs(cents)
        return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
    }
}
