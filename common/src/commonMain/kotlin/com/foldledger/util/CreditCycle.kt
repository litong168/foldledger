package com.foldledger.util

import java.util.Calendar

/**
 * 信用卡账单周期（v16.11）。
 *
 * 只回答两个问题：**本期刷了多少、还有几天要还**。
 *
 * 口径说明（和银行 App 不完全一样，但和用户直觉一致）：
 * - 「本期账单」= 上一次账单日**之后**到现在的**支出**（不含转账，也不扣退款）。
 *   真正的银行账单还含上期未还、利息、分期，那些滴水没有数据，不假装算得出来。
 * - 账单日/还款日留空（0）就什么都不显示 —— 不给用户看半截数字。
 */
object CreditCycle {

    data class Info(
        /** 本期已刷（分） */
        val billCents: Long,
        /** 还款日的时间戳（当天 0 点） */
        val dueAt: Long,
        /** 距还款日还有几天（0 = 今天） */
        val daysLeft: Int,
        /** 额度使用率（0~1+）；额度没设时为 null */
        val limitUsed: Float?
    )

    private fun cal(ts: Long) = Calendar.getInstance().apply {
        timeInMillis = ts
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    /**
     * @param billingDay 账单日 1~28；0 = 没设（此时按"本月 1 号起"统计）
     * @param dueDay 还款日 1~28；0 = 没设 → 返回 null（没有还款日就没有"还剩几天"）
     * @param spent 该账户的支出流水（occurredAt 与金额），由调用方过滤好方向
     */
    fun compute(
        now: Long,
        billingDay: Int,
        dueDay: Int,
        limitCents: Long,
        spent: List<Pair<Long, Long>>,
        balanceCents: Long
    ): Info? {
        if (dueDay !in 1..28) return null
        val today = cal(now)

        // 本期起点：最近的账单日（含今天）。没设账单日就按本月 1 号。
        val billStart = if (billingDay in 1..28) {
            cal(now).apply {
                val day = get(Calendar.DAY_OF_MONTH)
                if (day >= billingDay) {
                    set(Calendar.DAY_OF_MONTH, billingDay)
                } else {
                    add(Calendar.MONTH, -1)
                    set(Calendar.DAY_OF_MONTH, billingDay)
                }
            }.timeInMillis
        } else {
            DateExt.startOfMonth(now)
        }

        val bill = spent.asSequence()
            .filter { it.first >= billStart }
            .sumOf { it.second }

        // 还款日：本月该日还没到就是本月，否则下月
        val due = cal(now).apply {
            val day = get(Calendar.DAY_OF_MONTH)
            if (day > dueDay) add(Calendar.MONTH, 1)
            set(Calendar.DAY_OF_MONTH, dueDay)
        }
        val daysLeft = ((due.timeInMillis - today.timeInMillis) / 86_400_000L).toInt().coerceAtLeast(0)

        return Info(
            billCents = bill,
            dueAt = due.timeInMillis,
            daysLeft = daysLeft,
            limitUsed = if (limitCents > 0L) {
                // 用「已用额度」= 初始欠款 + 本期消费 近似，负数（多还了）记 0
                (-balanceCents).coerceAtLeast(0L).toFloat() / limitCents.toFloat()
            } else null
        )
    }
}
