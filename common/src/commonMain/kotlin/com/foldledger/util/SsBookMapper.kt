package com.foldledger.util

import com.foldledger.data.CategoryIconLibrary
import com.foldledger.data.db.Direction

/**
 * 随手记解析结果 → 待导入流水（v16.9）。
 *
 * 这一层只做「翻译」，不碰数据库：把随手记的 12 个字段摆到滴水记账的
 * 时间/方向/金额/分类/账户/项目/备注 上，并把"这次导入会新建哪些分类/账户/项目"
 * 先算出来 —— 预览页要如实告诉用户「将新增 12 个分类、3 个账户」，
 * 而不是等导入完才发现分类列表被塞满了。
 */
object SsBookMapper {

    /** 转账流水的分类名（转账不建分类，固定用这个） */
    const val TRANSFER_CATEGORY = "转账"
    const val TRANSFER_EMOJI = "🔄"

    /** 待建立的分类 */
    data class CategorySpec(val name: String, val emoji: String, val direction: Int)

    /** 一次导入的完整计划 */
    data class Plan(
        val items: List<BillMapper.Mapped>,
        val categories: List<CategorySpec>,
        val accounts: List<String>,
        val projects: List<String>,
        val transferCount: Int
    ) {
        val expenseCents: Long get() = items.filter { it.direction == Direction.EXPENSE }.sumOf { it.amountCents }
        val incomeCents: Long get() = items.filter { it.direction == Direction.INCOME }.sumOf { it.amountCents }
        val transferCents: Long get() = items.filter { it.isTransfer }.sumOf { it.amountCents }
    }

    /**
     * 分类显示名：「餐饮·早餐」。
     *
     * 随手记是两级分类，滴水记账是平铺的 —— 拼成「一级·二级」既保真又不丢层级语义，
     * 同级重复或二级为空时退化成一级，不会出现「餐饮·餐饮」或「·早餐」这种脏名字。
     */
    fun categoryLabel(category: String, subCategory: String): String {
        val a = category.trim()
        val b = subCategory.trim()
        return when {
            a.isEmpty() && b.isEmpty() -> ""
            a.isEmpty() -> b
            b.isEmpty() || b == a -> a
            else -> "$a·$b"
        }
    }

    /** 按分类名猜一个 emoji（猜不到给通用标签，不硬编） */
    fun emojiFor(name: String): String {
        val head = name.substringBefore('·').trim()
        if (head.isEmpty()) return "🏷️"
        CategoryIconLibrary.groups.firstOrNull { it.name == head }?.let { return it.emoji }
        CategoryIconLibrary.groups.firstOrNull { head.contains(it.name) || it.name.contains(head) }
            ?.let { return it.emoji }
        // 二级名有时比一级更好认（一级叫"其他"、二级叫"早餐"）
        val tail = name.substringAfter('·', "").trim()
        if (tail.isNotEmpty()) {
            CategoryIconLibrary.groups.firstOrNull { tail.contains(it.name) }?.let { return it.emoji }
            CategoryIconLibrary.search(tail)?.firstOrNull()?.let { return it.emoji }
        }
        return "🏷️"
    }

    /**
     * 生成导入计划。
     *
     * @param rows [SsBookParser.parse] 的产物（转账已配对合并）
     */
    fun plan(rows: List<SsBookParser.Row>): Plan {
        val items = ArrayList<BillMapper.Mapped>(rows.size)
        val categories = LinkedHashMap<String, CategorySpec>()
        val accounts = LinkedHashSet<String>()
        val projects = LinkedHashSet<String>()
        var transferCount = 0

        for (row in rows) {
            val isTransfer = row.type == "转账"
            val direction = when {
                isTransfer -> Direction.TRANSFER
                row.type == "收入" -> Direction.INCOME
                else -> Direction.EXPENSE
            }

            if (isTransfer) {
                // 防御：转入账户名缺失（转入行没填账户）时**不能落地** ——
                // 否则这条转账只从卡里扣钱、没有进账方，用户的钱在账上凭空消失。
                // 宁可少导一条，让它留在解析器的「孤立转账」计数里报给用户看。
                if (row.transferTo.isBlank()) continue
                transferCount++
                row.account.ifBlank { "" }.let { if (it.isNotEmpty()) accounts += it }
                row.transferTo.ifBlank { "" }.let { if (it.isNotEmpty()) accounts += it }
                // 转账行也可能带项目（随手记允许），漏收集会让 projectId 落成 0
                if (row.project.isNotBlank()) projects += row.project
                items += BillMapper.Mapped(
                    occurredAt = row.occurredAt,
                    direction = Direction.TRANSFER,
                    amountCents = row.amountCents,
                    counterparty = row.account,
                    note = row.note,
                    orderId = row.relatedId,
                    payMethod = "",
                    categoryName = TRANSFER_CATEGORY,
                    accountName = row.account,
                    projectName = row.project,
                    currency = row.currency,
                    member = row.member,
                    merchant = "",
                    transferTarget = row.transferTo
                )
                continue
            }

            val label = categoryLabel(row.category, row.subCategory)
            if (label.isNotEmpty()) {
                // 同名同向只建一次；收入/支出同名互不干扰（与 categories 表唯一索引口径一致）
                categories.getOrPut("$direction|$label") {
                    CategorySpec(label, emojiFor(label), direction)
                }
            }
            if (row.account.isNotBlank()) accounts += row.account
            if (row.project.isNotBlank()) projects += row.project

            items += BillMapper.Mapped(
                occurredAt = row.occurredAt,
                direction = direction,
                amountCents = row.amountCents,
                counterparty = row.merchant,
                note = row.note,
                orderId = "",
                payMethod = "",
                categoryName = label,
                accountName = row.account,
                projectName = row.project,
                currency = row.currency,
                member = row.member,
                merchant = row.merchant
            )
        }

        // 按时间正序，导入后明细的顺序与随手记一致
        items.sortBy { it.occurredAt }

        return Plan(
            items = items,
            categories = categories.values.toList(),
            accounts = accounts.toList(),
            projects = projects.toList(),
            transferCount = transferCount
        )
    }
}
