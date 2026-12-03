package com.foldledger.util

import com.foldledger.data.db.Direction
import com.foldledger.data.db.TransactionEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 账户余额口径 + 对账调整（v16.14）。
 *
 * 锁两件事：① 转账必须两侧结算（v16.14 修的资产页漏算 bug）；
 * ② 对账差额的调整方向不能反 —— 反了就是越对越歪。
 */
class AccountBalanceTest {

    private fun txn(
        direction: Int,
        amountCents: Long,
        accountId: Long = 1L,
        transferAccountId: Long = 0L
    ) = TransactionEntity(
        ledgerId = 1L,
        direction = direction,
        amountCents = amountCents,
        occurredAt = 0L,
        accountId = accountId,
        transferAccountId = transferAccountId
    )

    // ---- deltas：账户净额 ----

    @Test
    fun incomePlusExpenseMinus() {
        val d = AccountBalance.deltas(
            listOf(
                txn(Direction.INCOME, 100_00),
                txn(Direction.EXPENSE, 30_00)
            )
        )
        assertEquals(70_00, d[1L])
    }

    @Test
    fun transferCountsBothSides() {
        // 卡对卡搬 50：转出卡 −50，转入卡 +50 —— 两侧都要结算
        val d = AccountBalance.deltas(
            listOf(txn(Direction.TRANSFER, 50_00, accountId = 1L, transferAccountId = 2L))
        )
        assertEquals(-50_00, d[1L])
        assertEquals(50_00, d[2L])
    }

    @Test
    fun unassignedAccountIgnored() {
        val d = AccountBalance.deltas(listOf(txn(Direction.EXPENSE, 10_00, accountId = 0L)))
        assertNull(d[0L])
        assertEquals(0, d.size)
    }

    // ---- signedDelta：账户流水面板的归属与符号 ----

    @Test
    fun signedDeltaForTransferInIsPositive() {
        val t = txn(Direction.TRANSFER, 50_00, accountId = 1L, transferAccountId = 2L)
        assertEquals(50_00, AccountBalance.signedDelta(t, 2L)) // 转入侧 +
        assertEquals(-50_00, AccountBalance.signedDelta(t, 1L)) // 转出侧 −
        assertEquals(0L, AccountBalance.signedDelta(t, 3L)) // 无关账户
    }

    @Test
    fun involvesBothTransferSides() {
        val t = txn(Direction.TRANSFER, 50_00, accountId = 1L, transferAccountId = 2L)
        assertEquals(true, AccountBalance.involves(t, 1L))
        assertEquals(true, AccountBalance.involves(t, 2L))
        assertEquals(false, AccountBalance.involves(t, 3L))
    }

    // ---- adjustment：对账差额调整 ----

    @Test
    fun actualAboveBookAddsIncome() {
        // 银行比账面多 20 → 账面少记了，补一笔收入
        val a = AccountBalance.adjustment(bookCents = 100_00, actualCents = 120_00)!!
        assertEquals(Direction.INCOME, a.direction)
        assertEquals(20_00, a.amountCents)
    }

    @Test
    fun actualBelowBookAddsExpense() {
        // 银行比账面少 3.5 → 账面多记了，补一笔支出
        val a = AccountBalance.adjustment(bookCents = 100_00, actualCents = 96_50)!!
        assertEquals(Direction.EXPENSE, a.direction)
        assertEquals(3_50, a.amountCents)
    }

    @Test
    fun noDiffMeansNoAdjustment() {
        assertNull(AccountBalance.adjustment(bookCents = 100_00, actualCents = 100_00))
    }

    @Test
    fun negativeBalancesSupported() {
        // 信用卡：账面欠 500，实际只欠 480 → 少欠 20 = 进账 20
        val a = AccountBalance.adjustment(bookCents = -500_00, actualCents = -480_00)!!
        assertEquals(Direction.INCOME, a.direction)
        assertEquals(20_00, a.amountCents)
    }
}
