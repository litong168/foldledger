package com.foldledger.util

import com.foldledger.data.db.Direction
import com.foldledger.data.db.TransactionEntity
import kotlin.math.abs

/**
 * 账户余额推算 + 对账（v16.14）。
 *
 * 两件事放一起的原因：对账的"账面余额"必须和余额显示**同一套口径**，
 * 否则对账对话框里的差额连自己都对不平。
 *
 * ⚠️ v16.14 修：转账的余额口径曾经有两份实现 —— 明细页算了「转出扣、转入加」，
 * 资产账户页只按 `accountId` 过滤、只认收/支 —— 同一笔转账在两个页面算出
 * 两个余额。现在收口到这里，只此一份。
 */
object AccountBalance {

    /**
     * 账户 id → 流水净额（分）。余额 = 初始余额 + 净额。
     *
     * 口径：
     * - 收入：+金额；支出：−金额；
     * - 转账：转出账户（accountId）−金额，转入账户（transferAccountId）+金额。
     *   两侧都要结算 —— 只算转出侧的话，卡对卡搬一次钱，转入卡凭空少一笔。
     * - accountId = 0（未指定）不归属任何账户，跳过。
     */
    fun deltas(txns: List<TransactionEntity>): Map<Long, Long> {
        val sums = HashMap<Long, Long>()
        txns.forEach { t ->
            if (t.direction == Direction.TRANSFER) {
                if (t.accountId > 0) {
                    sums[t.accountId] = (sums[t.accountId] ?: 0L) - t.amountCents
                }
                if (t.transferAccountId > 0) {
                    sums[t.transferAccountId] = (sums[t.transferAccountId] ?: 0L) + t.amountCents
                }
            } else if (t.accountId > 0) {
                val delta = if (t.direction == Direction.INCOME) t.amountCents else -t.amountCents
                sums[t.accountId] = (sums[t.accountId] ?: 0L) + delta
            }
        }
        return sums
    }

    /**
     * 这笔流水对某账户余额的影响（分，带符号）。
     *
     * 账户流水面板按 `accountId == x` 过滤会漏掉"转入侧"的转账 ——
     * 钱明明进来了流水里却看不见。用这个函数既判归属又给符号。
     */
    fun signedDelta(txn: TransactionEntity, accountId: Long): Long = when {
        txn.direction == Direction.TRANSFER -> when (accountId) {
            txn.transferAccountId -> if (txn.accountId == accountId) 0L else txn.amountCents
            txn.accountId -> -txn.amountCents
            else -> 0L
        }
        txn.accountId != accountId -> 0L
        txn.direction == Direction.INCOME -> txn.amountCents
        else -> -txn.amountCents
    }

    /** 归属判断：转账有两侧（转出 accountId / 转入 transferAccountId） */
    fun involves(txn: TransactionEntity, accountId: Long): Boolean =
        txn.accountId == accountId ||
            (txn.direction == Direction.TRANSFER && txn.transferAccountId == accountId)

    /**
     * 对账差额的一笔调整（v16.14）。
     *
     * 记账 App 对账的常规做法：拿银行真实余额和账面比，差多少就记一笔
     * 「余额调整」把账面拉平，而不是回头一条条找漏记（找了也未必找得到：
     * 手续费、利息、零头现金这种根本没单据）。
     *
     * - 实际 > 账面 → 账面少记 → 记**收入**补上；
     * - 实际 < 账面 → 账面多记 → 记**支出**减掉；
     * - 相等 → 无需调整，返回 null。
     *
     * 调整走普通收支（分类「余额调整」），会进统计 —— 这是故意的：
     * 调整本身是真实的钱的变动，藏起来统计反而对不上。
     */
    fun adjustment(bookCents: Long, actualCents: Long): Adjustment? {
        val diff = actualCents - bookCents
        if (diff == 0L) return null
        return Adjustment(
            direction = if (diff > 0) Direction.INCOME else Direction.EXPENSE,
            amountCents = abs(diff)
        )
    }

    /** 对账调整的方向与金额（分）。 */
    data class Adjustment(val direction: Int, val amountCents: Long)
}
