package com.foldledger.util

import java.util.Calendar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** v16.11 新增的四个纯函数：金额表达式 / 标签 / 记账节奏 / 信用卡账单周期 */
class V1611UtilTest {

    // ---------------- 金额键盘的加减 ----------------

    @Test
    fun `带运算符的金额能算出结果`() {
        assertEquals(1550L, AmountExpr.valueCents("12.5+3"))
        assertEquals(1000L, AmountExpr.valueCents("12.5-2.5"))
        assertEquals(1980L, AmountExpr.valueCents("10+5.8+4"))
    }

    @Test
    fun `末尾悬空的运算符按还没输完处理`() {
        // 按了加号又改主意直接保存 —— 不能因此存成一个错数，也不能报错
        assertEquals(1250L, AmountExpr.valueCents("12.5+"))
    }

    @Test
    fun `结果不为正时判为无效`() {
        assertNull(AmountExpr.valueCents("3-5"), "负数金额不该能存")
        assertNull(AmountExpr.valueCents("+"))
        assertNull(AmountExpr.valueCents(""))
    }

    @Test
    fun `输入规则挡住双小数点和超长整数`() {
        assertEquals("12.", AmountExpr.applyKey("12", "."))
        assertEquals("12.3", AmountExpr.applyKey("12.", "3"))
        assertEquals("12.", AmountExpr.applyKey("12.", "."), "第二个小数点要被忽略")
        // 每段最多 9 位整数
        var e = ""
        repeat(12) { e = AmountExpr.applyKey(e, "9") }
        assertEquals(9, e.length)
    }

    @Test
    fun `前导零被替换 删除键逐字退`() {
        assertEquals("7", AmountExpr.applyKey("0", "7"))
        assertEquals("12.5+", AmountExpr.applyKey("12.5+3", "del"))
        assertEquals("12.5", AmountExpr.applyKey("12.5+", "del"))
        assertEquals("12.5-", AmountExpr.applyKey("12.5+", "-"), "连按运算符应替换而不是叠加")
        assertEquals("", AmountExpr.applyKey("12.5", "clear"))
    }

    // ---------------- 标签 ----------------

    @Test
    fun `标签规整去重去井号并限长`() {
        val out = Tags.normalize(listOf(" 出差 ", "#出差", "", "可报销", "一个特别特别长的标签名"))
        assertEquals(listOf("出差", "可报销", "一个特别特别长的"), out)
    }

    @Test
    fun `一个输入框里能用逗号打多个标签`() {
        assertEquals(listOf("出差", "可报销"), Tags.parseInput("出差, 可报销"))
        assertEquals(listOf("出差", "差旅"), Tags.parseInput("出差、差旅"))
    }

    @Test
    fun `标签编码解码往返且坏数据不炸`() {
        val json = Tags.encode(listOf("出差", "可报销"))
        assertEquals(listOf("出差", "可报销"), Tags.decode(json))
        assertEquals("", Tags.encode(emptyList()))
        assertEquals(emptyList(), Tags.decode(""))
        assertEquals(emptyList(), Tags.decode("这不是 JSON"))
    }

    @Test
    fun `标签库按使用次数排序`() {
        val lib = Tags.collect(
            listOf(
                Tags.encode(listOf("出差")),
                Tags.encode(listOf("出差", "可报销")),
                Tags.encode(listOf("装修"))
            )
        )
        assertEquals("出差", lib.first().first)
        assertEquals(2, lib.first().second)
    }

    @Test
    fun `搜索能命中标签`() {
        val json = Tags.encode(listOf("出差", "可报销"))
        assertTrue(Tags.contains(json, "出差"))
        assertTrue(Tags.contains(json, "报销"), "标签支持部分匹配")
        assertFalse(Tags.contains(json, "装修"))
    }

    // ---------------- 记账节奏 ----------------

    private fun day(y: Int, m: Int, d: Int, h: Int = 12): Long =
        Calendar.getInstance().apply {
            clear()
            set(y, m - 1, d, h, 0, 0)
        }.timeInMillis

    @Test
    fun `连续天数从今天往前数`() {
        val now = day(2026, 12, 3)
        val r = LedgerRhythm.compute(
            listOf(day(2026, 12, 3), day(2026, 12, 2), day(2026, 12, 1), day(2026, 11, 30)),
            now
        )
        assertEquals(4, r.streak)
        assertEquals(3, r.daysThisMonth)
    }

    @Test
    fun `今天还没记但昨天记了，连续不算断`() {
        val now = day(2026, 12, 3, 9)
        val r = LedgerRhythm.compute(listOf(day(2026, 12, 2), day(2026, 12, 1)), now)
        assertEquals(2, r.streak, "一天没过完就归零会让人放弃")
    }

    @Test
    fun `隔了一天就断了`() {
        val now = day(2026, 12, 3)
        val r = LedgerRhythm.compute(listOf(day(2026, 11, 30), day(2026, 11, 29)), now)
        assertEquals(0, r.streak)
        assertEquals(0, r.daysThisMonth)
    }

    @Test
    fun `同一天记多笔只算一天`() {
        val now = day(2026, 12, 3)
        val r = LedgerRhythm.compute(
            listOf(day(2026, 12, 3, 8), day(2026, 12, 3, 12), day(2026, 12, 3, 20)),
            now
        )
        assertEquals(1, r.streak)
        assertEquals(1, r.daysThisMonth)
    }

    @Test
    fun `没有流水时全为零`() {
        val r = LedgerRhythm.compute(emptyList(), day(2026, 12, 3))
        assertEquals(0, r.streak)
        assertNull(r.lastAt)
    }

    @Test
    fun `本月剩余天数含今天`() {
        assertEquals(29, LedgerRhythm.daysLeftInMonth(day(2026, 12, 3)), "12 月 3 日 → 3~31 共 29 天")
        assertEquals(1, LedgerRhythm.daysLeftInMonth(day(2026, 12, 31)))
    }

    // ---------------- 信用卡账单周期 ----------------

    @Test
    fun `还款日没设就不出账单信息`() {
        assertNull(
            CreditCycle.compute(
                now = day(2026, 12, 3), billingDay = 5, dueDay = 0,
                limitCents = 0L, spent = emptyList(), balanceCents = 0L
            )
        )
    }

    @Test
    fun `本期账单只算上一个账单日之后的支出`() {
        val now = day(2026, 12, 3)
        // 账单日 5 号：12/3 属于「11/5 之后」这一期
        val spent = listOf(
            day(2026, 11, 4) to 100_00L,  // 上一期，不算
            day(2026, 11, 6) to 200_00L,  // 本期
            day(2026, 12, 1) to 50_00L    // 本期
        )
        val info = CreditCycle.compute(
            now = now, billingDay = 5, dueDay = 20,
            limitCents = 1000_00L, spent = spent, balanceCents = -250_00L
        )!!
        assertEquals(250_00L, info.billCents)
        assertEquals(17, info.daysLeft, "12/3 → 12/20 还有 17 天")
    }

    @Test
    fun `还款日已过就顺延到下个月`() {
        val info = CreditCycle.compute(
            now = day(2026, 12, 25), billingDay = 5, dueDay = 20,
            limitCents = 0L, spent = emptyList(), balanceCents = 0L
        )!!
        assertEquals(26, info.daysLeft, "12/25 → 次年 1/20 还有 26 天")
    }

    @Test
    fun `额度使用率按欠款算`() {
        val info = CreditCycle.compute(
            now = day(2026, 12, 3), billingDay = 5, dueDay = 20,
            limitCents = 1000_00L, spent = emptyList(), balanceCents = -300_00L
        )!!
        assertEquals(0.3f, info.limitUsed!!, 0.001f)
    }

    // ---------------- 收据照片（base64 缩略图） ----------------

    @Test
    fun `收据编解码往返 且最多两张`() {
        val a = "AAAA"; val b = "BBBB"; val c = "CCCC"
        val json = Receipts.encode(listOf(a, b, c))
        assertEquals(listOf(a, b), Receipts.decode(json), "第三张要被截掉")
        assertEquals("", Receipts.encode(emptyList()))
        assertEquals(emptyList(), Receipts.decode(""))
        assertEquals(emptyList(), Receipts.decode("坏数据"))
    }

    @Test
    fun `收据不能走标签编码 否则 base64 被截断`() {
        val b64 = "aGVsbG8gd29ybGQgdGhpcyBpcyBhIGxvbmcgYmFzZTY0IHN0cmluZw=="
        val viaReceipts = Receipts.encode(listOf(b64))
        assertEquals(listOf(b64), Receipts.decode(viaReceipts))
        assertTrue(Tags.decode(Tags.encode(listOf(b64))).first().length < b64.length, "这就是为什么必须分开编码")
    }
}
