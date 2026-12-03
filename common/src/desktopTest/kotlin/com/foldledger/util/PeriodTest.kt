package com.foldledger.util

import java.util.Calendar
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 账期（v16.12）：「每月几号开始」对切月口径的影响。
 *
 * ⚠️ DateExt.monthStartDay 是全局开关，跑完必须还原成 1 ——
 * 否则同 JVM 里其它按自然月写的用例会被污染。
 */
class PeriodTest {

    @BeforeTest
    @AfterTest
    fun reset() {
        DateExt.monthStartDay = 1
    }

    private fun ts(y: Int, m: Int, d: Int, h: Int = 10): Long =
        Calendar.getInstance().apply {
            clear()
            set(y, m - 1, d, h, 30, 0)
        }.timeInMillis

    private fun dayOf(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        return "${c.get(Calendar.YEAR)}-${c.get(Calendar.MONTH) + 1}-${c.get(Calendar.DAY_OF_MONTH)}"
    }

    @Test
    fun `默认自然月与旧口径一致`() {
        assertEquals("2026-1-1", dayOf(DateExt.startOfMonth(ts(2026, 1, 17))))
        assertEquals("2026-1-31", dayOf(DateExt.endOfMonth(ts(2026, 1, 17))))
        assertEquals("2026-2-1", dayOf(DateExt.shiftMonth(ts(2026, 1, 17), 1)))
    }

    @Test
    fun `25 号起的账期 跨自然月归到起始月`() {
        DateExt.monthStartDay = 25
        // 1/30 已过 1/25 → 属于 1 月账期
        assertEquals("2026-1-25", dayOf(DateExt.startOfMonth(ts(2026, 1, 30))))
        // 1/20 还没到 1/25 → 属于 12 月账期
        assertEquals("2025-12-25", dayOf(DateExt.startOfMonth(ts(2026, 1, 20))))
        // 账期终点是 2/24
        assertEquals("2026-2-24", dayOf(DateExt.endOfMonth(ts(2026, 1, 30))))
    }

    @Test
    fun `平移按账期整段挪`() {
        DateExt.monthStartDay = 25
        val jan = ts(2026, 1, 30)
        assertEquals("2026-2-25", dayOf(DateExt.shiftMonth(jan, 1)))
        assertEquals("2025-12-25", dayOf(DateExt.shiftMonth(jan, -1)))
    }

    @Test
    fun `月度标签按账期归属月`() {
        DateExt.monthStartDay = 25
        assertEquals("2026年1月", DateExt.monthLabel(ts(2026, 2, 10)))  // 2/10 属于 1 月账期
        assertEquals("2026年2月", DateExt.monthLabel(ts(2026, 2, 26)))
    }

    @Test
    fun `剩余天数按账期算`() {
        DateExt.monthStartDay = 25
        // 1/30 在 1 月账期（1/25~2/24）里，剩 2/24-1/30+1 = 26 天
        assertEquals(26, LedgerRhythm.daysLeftInMonth(ts(2026, 1, 30)))
    }

    @Test
    fun `SQL 分组位移让 25 号流水归对月份`() {
        DateExt.monthStartDay = 25
        // 1/25 的流水前移 24 天 → 1/1 → strftime 归 2026-01
        val shift = DateExt.monthShiftMillis
        val c = Calendar.getInstance().apply { timeInMillis = ts(2026, 1, 25) - shift }
        assertEquals(1, c.get(Calendar.MONTH) + 1)
        // 1/24 的流水前移 24 天 → 12/31 → 归 2025-12
        val c2 = Calendar.getInstance().apply { timeInMillis = ts(2026, 1, 24) - shift }
        assertEquals(12, c2.get(Calendar.MONTH) + 1)
    }
}
