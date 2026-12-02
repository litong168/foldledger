package com.foldledger.util

import com.foldledger.data.db.Direction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 随手记 CSV 解析（v16.9）。
 *
 * 样例取自随手记「导出全部数据 → CSV」的真实列结构：
 * 第一行是说明，第二行表头，12 列。
 */
class SsBookParserTest {

    private fun table(vararg lines: String): List<List<String>> =
        lines.map { it.split(",") }

    private val banner = "随手记导出文件,请勿修改文件格式"
    private val header = "交易类型,日期,类别,子类别,项目,账户,账户币种,金额,成员,商家,备注,关联Id"

    @Test
    fun `识别随手记文件并跳过说明行`() {
        val t = table(
            banner,
            header,
            "支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,32.50,本人,星巴克,和同事,"
        )
        assertTrue(SsBookParser.looksLikeSsBook(t))
        assertEquals(1, SsBookParser.findHeaderRow(t))
    }

    @Test
    fun `不误判微信支付宝账单`() {
        val t = table(
            "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号",
            "2024-01-15 12:33:21,商户消费,星巴克,拿铁,支出,¥32.50,零钱,支付成功,123"
        )
        assertFalse(SsBookParser.looksLikeSsBook(t))
    }

    @Test
    fun `基本收支解析`() {
        val t = table(
            banner, header,
            "支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,32.50,本人,星巴克,和同事,",
            "收入,2024-01-16 09:00:00,工资,,1月,招行卡,人民币,12000.00,本人,,,"
        )
        val r = SsBookParser.parse(t)
        assertEquals(2, r.rows.size)
        assertEquals(0, r.skipped)

        val expense = r.rows.first { it.type == "支出" }
        assertEquals(3250L, expense.amountCents)
        assertEquals("餐饮", expense.category)
        assertEquals("早餐", expense.subCategory)
        assertEquals("招行卡", expense.account)
        assertEquals("星巴克", expense.merchant)

        val income = r.rows.first { it.type == "收入" }
        assertEquals(1_200_000L, income.amountCents)
        assertEquals("工资", income.category)
    }

    @Test
    fun `转账按关联Id配对成一条`() {
        val t = table(
            banner, header,
            "转出,2024-01-16 09:00:00,,,,招行卡,人民币,5000.00,本人,,,abc123",
            "转入,2024-01-16 09:00:00,,,,微信钱包,人民币,5000.00,本人,,,abc123"
        )
        val r = SsBookParser.parse(t)
        val cols = SsBookParser.mapColumns(header.split(","))
        assertEquals(11, cols[SsBookParser.Col.RELATED], "关联Id 列映射错误：cols=$cols")
        assertEquals(
            1, r.rows.size,
            "两条应合并成一条；实际 rows=${r.rows.size} pairs=${r.transferPairs} " +
                "orphan=${r.orphanTransfers} missing=${r.missingColumns} " +
                "related=${r.rows.map { it.relatedId }} accounts=${r.rows.map { it.account }}"
        )
        assertEquals(1, r.transferPairs)
        assertEquals(0, r.orphanTransfers)

        val transfer = r.rows.single()
        assertEquals("转账", transfer.type)
        assertEquals(500_000L, transfer.amountCents)
        // 转出账户留在 account，转入账户进 transferTo
        assertEquals("招行卡", transfer.account)
        assertEquals("微信钱包", transfer.transferTo)
    }

    @Test
    fun `孤立转账不猜方向`() {
        val t = table(
            banner, header,
            "转出,2024-01-16 09:00:00,,,,招行卡,人民币,5000.00,本人,,,abc123"
        )
        val r = SsBookParser.parse(t)
        assertEquals(0, r.rows.size)
        assertEquals(1, r.orphanTransfers)
    }

    @Test
    fun `列顺序变化仍能解析`() {
        val t = table(
            banner,
            "日期,金额,交易类型,类别,子类别,账户,成员,商家,备注,账户币种,项目,关联Id",
            "2024-01-15 12:33:21,32.50,支出,餐饮,早餐,招行卡,本人,星巴克,和同事,人民币,,"
        )
        val r = SsBookParser.parse(t)
        assertEquals(1, r.rows.size)
        assertEquals(3250L, r.rows.single().amountCents)
        assertEquals("早餐", r.rows.single().subCategory)
    }

    @Test
    fun `缺少必要列时明确报出`() {
        val t = table(
            banner,
            "交易类型,日期,类别",
            "支出,2024-01-15,餐饮"
        )
        val r = SsBookParser.parse(t)
        assertTrue(r.rows.isEmpty())
        assertTrue(r.missingColumns.contains("金额"))
    }

    @Test
    fun `未知类型与坏金额计入跳过`() {
        val t = table(
            banner, header,
            "借入,2024-01-15 12:33:21,借贷,,,招行卡,人民币,1000.00,本人,,,",
            "支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,面议,本人,,,",
            "支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,12.00,本人,,,"
        )
        val r = SsBookParser.parse(t)
        assertEquals(1, r.rows.size)
        assertEquals(2, r.skipped)
    }

    @Test
    fun `分类拼成一级点二级`() {
        assertEquals("餐饮·早餐", SsBookMapper.categoryLabel("餐饮", "早餐"))
        assertEquals("餐饮", SsBookMapper.categoryLabel("餐饮", ""))
        assertEquals("早餐", SsBookMapper.categoryLabel("", "早餐"))
        // 二级与一级同名时不重复拼
        assertEquals("餐饮", SsBookMapper.categoryLabel("餐饮", "餐饮"))
    }

    @Test
    fun `导入计划正确统计新建项`() {
        val t = table(
            banner, header,
            "支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,32.50,本人,星巴克,,",
            "支出,2024-01-15 18:00:00,餐饮,午餐,,招行卡,人民币,45.00,本人,,,",
            "收入,2024-01-16 09:00:00,工资,,1月,招行卡,人民币,12000.00,本人,,,"
        )
        val plan = SsBookMapper.plan(SsBookParser.parse(t).rows)

        assertEquals(3, plan.items.size)
        // 餐饮·早餐 / 餐饮·午餐 / 工资 → 三个分类
        assertEquals(3, plan.categories.size)
        assertEquals(1, plan.accounts.size)
        assertEquals(1, plan.projects.size)
        assertEquals(3250L + 4500L, plan.expenseCents)
        assertEquals(1_200_000L, plan.incomeCents)
    }

    @Test
    fun `转账不进收支合计`() {
        val t = table(
            banner, header,
            "支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,32.50,本人,,,",
            "转出,2024-01-16 09:00:00,,,,招行卡,人民币,5000.00,本人,,,abc",
            "转入,2024-01-16 09:00:00,,,,微信钱包,人民币,5000.00,本人,,,abc"
        )
        val plan = SsBookMapper.plan(SsBookParser.parse(t).rows)
        assertEquals(2, plan.items.size)
        assertEquals(1, plan.transferCount)
        // 转账 5000 不计入支出
        assertEquals(3250L, plan.expenseCents)
        assertEquals(0L, plan.incomeCents)
        assertEquals(500_000L, plan.transferCents)
        assertEquals(2, plan.accounts.size)
    }

    @Test
    fun `转账行带的项目不会被丢掉`() {
        val t = table(
            banner, header,
            "转出,2024-01-16 09:00:00,,,装修,招行卡,人民币,5000.00,本人,,,abc",
            "转入,2024-01-16 09:00:00,,,装修,微信钱包,人民币,5000.00,本人,,,abc"
        )
        val plan = SsBookMapper.plan(SsBookParser.parse(t).rows)
        assertEquals(1, plan.transferCount)
        // 转账也要收集项目，否则导入时 projectId 落成 0，项目里少一笔
        assertEquals(listOf("装修"), plan.projects)
        assertEquals("装修", plan.items.single().projectName)
    }

    @Test
    fun `转入账户缺失的转账宁可不落地`() {
        // 解析器不会产出这种行，但真出现（转入行没填账户）时绝不能落地 ——
        // 否则这条转账只从卡里扣钱、没有进账方，用户的钱在账上凭空消失
        val bad = SsBookParser.Row(
            type = "转账", occurredAt = 1_760_000_000_000,
            category = "", subCategory = "", project = "", account = "招行卡",
            currency = "人民币", amountCents = 500_00L, member = "", merchant = "",
            note = "", relatedId = "abc", transferTo = ""
        )
        val plan = SsBookMapper.plan(listOf(bad))
        assertTrue(plan.items.isEmpty(), "没有进账方的转账不能落地")
        assertEquals(0, plan.transferCount)
    }

    @Test
    fun `GBK 编码的随手记文件能正确解码`() {
        val text = "$banner\n$header\n支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,32.50,本人,,,\n"
        val bytes = text.toByteArray(charset("GBK"))
        val decoded = BillParser.decodeText(bytes)
        assertTrue(decoded.contains("餐饮"))
        val rows = BillParser.parseCsv(bytes)
        assertTrue(SsBookParser.looksLikeSsBook(rows))
    }

    @Test
    fun `转账金额两端不一致时以转出为准并留痕`() {
        val t = table(
            banner, header,
            "转出,2024-01-16 09:00:00,,,,招行卡,人民币,5000.00,本人,,,abc",
            "转入,2024-01-16 09:00:00,,,,微信钱包,人民币,4998.00,本人,,,abc"
        )
        val r = SsBookParser.parse(t)
        val transfer = r.rows.single()
        assertEquals(500_000L, transfer.amountCents)
        assertTrue(transfer.note.contains("不一致"))
    }

    @Test
    fun `随手记流水的方向映射正确`() {
        val t = table(
            banner, header,
            "支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,32.50,本人,,,",
            "收入,2024-01-16 09:00:00,工资,,,招行卡,人民币,12000.00,本人,,,"
        )
        val plan = SsBookMapper.plan(SsBookParser.parse(t).rows)
        assertEquals(Direction.EXPENSE, plan.items.first { it.amountCents == 3250L }.direction)
        assertEquals(Direction.INCOME, plan.items.first { it.amountCents == 1_200_000L }.direction)
    }
}
