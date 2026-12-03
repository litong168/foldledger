package com.foldledger.util

/**
 * 鲨鱼解析结果 → 分账本导入计划（v16.10）。
 *
 * 鲨鱼是「一个文件一本账」或「一列写账本名」，所以这里按账本名分组，
 * 每组独立收集分类/账户 —— 导入层才能一账本一事务地建分类、写流水。
 * 本层只翻译，不碰数据库。
 */
object ShayuMapper {

    /** 一个目标账本的一批流水 */
    data class LedgerBatch(
        val ledgerName: String,
        val items: List<BillMapper.Mapped>,
        val categories: List<SsBookMapper.CategorySpec>,
        val accounts: List<String>
    )

    /** 按账本名分组，组内按时间正序 */
    fun plan(rows: List<ShayuParser.Row>): List<LedgerBatch> {
        val grouped = LinkedHashMap<String, ArrayList<ShayuParser.Row>>()
        for (row in rows) grouped.getOrPut(row.ledgerName) { ArrayList() } += row

        return grouped.map { (ledgerName, groupRows) ->
            val items = ArrayList<BillMapper.Mapped>(groupRows.size)
            val categories = LinkedHashMap<String, SsBookMapper.CategorySpec>()
            val accounts = LinkedHashSet<String>()

            for (row in groupRows) {
                val label = row.category.trim()
                if (label.isNotEmpty()) {
                    categories.getOrPut("${row.direction}|$label") {
                        SsBookMapper.CategorySpec(label, SsBookMapper.emojiFor(label), row.direction)
                    }
                }
                if (row.account.isNotBlank()) accounts += row.account.trim()

                items += BillMapper.Mapped(
                    occurredAt = row.occurredAt,
                    direction = row.direction,
                    amountCents = row.amountCents,
                    counterparty = row.counterparty,
                    note = row.note,
                    orderId = "",
                    payMethod = "",
                    categoryName = label,
                    accountName = row.account.trim(),
                    projectName = "",
                    currency = "人民币",
                    member = "",
                    merchant = row.counterparty
                )
            }
            items.sortBy { it.occurredAt }
            LedgerBatch(
                ledgerName = ledgerName,
                items = items,
                categories = categories.values.toList(),
                accounts = accounts.toList()
            )
        }
    }
}
