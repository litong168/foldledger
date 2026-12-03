package com.foldledger.util

import com.foldledger.data.db.Direction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 鲨鱼记账 CSV 解析与分账本分组（v16.10）。
 *
 * 鲨鱼不同版本表头不一致，这里同时覆盖「日期/类型/分类」和
 * 「账本/记账时间/收支/类别/金额(元)/账户」两种写法。
 */
class ShayuParserTest {

    private fun table(vararg lines: String): List<List<String>> = lines.map { it.split(",") }

    @Test
    fun `识别鲨鱼表头并跳过说明行`() {
        val t = table(
            "鲨鱼记账账单导出",
            "日期,类型,分类,金额,备注",
            "2024-01-15 12:33,支出,餐饮,32.50,午饭"
        )
        assertTrue(ShayuParser.looksLikeShayu(t))
        assertEquals(1, ShayuParser.findHeaderRow(t))
    }

    @Test
    fun `不误判微信支付宝和随手记`() {
        val wechat = table(
            "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号",
            "2024-01-15 12:33:21,商户消费,星巴克,拿铁,支出,¥32.50,零钱,支付成功,123"
        )
        val alipay = table(
            "交易号,交易创建时间,类型,交易对方,金额（元）,收/支,交易状态,备注",
            "1,2024-01-15 12:33:21,消费,星巴克,32.50,支出,交易成功,拿铁"
        )
        val ssBook = table(
            "交易类型,日期,类别,子类别,项目,账户,账户币种,金额,成员,商家,备注,关联Id",
            "支出,2024-01-15 12:33:21,餐饮,早餐,,招行卡,人民币,32.50,本人,星巴克,和同事,"
        )
        assertFalse(ShayuParser.looksLikeShayu(wechat))
        assertFalse(ShayuParser.looksLikeShayu(alipay))
        assertFalse(ShayuParser.looksLikeShayu(ssBook))
    }

    @Test
    fun `基本收支解析方向与金额`() {
        val r = ShayuParser.parse(
            table(
                "日期,类型,分类,金额,备注",
                "2024-01-15 12:33,支出,餐饮,32.50,午饭",
                "2024-01-16 09:00,收入,工资,12000.00,一月薪资"
            ),
            "日常"
        )
        assertEquals(2, r.rows.size)
        assertEquals(0, r.skipped)
        val expense = r.rows.first { it.direction == Direction.EXPENSE }
        assertEquals(3250L, expense.amountCents)
        assertEquals("餐饮", expense.category)
        assertEquals("日常", expense.ledgerName)
        assertEquals("午饭", expense.note)
        val income = r.rows.first { it.direction == Direction.INCOME }
        assertEquals(1_200_000L, income.amountCents)
    }

    @Test
    fun `没有类型列时只有负金额判支出`() {
        val r = ShayuParser.parse(
            table(
                "日期,分类,金额,备注",
                "2024-01-15,餐饮,-32.50,午饭",
                "2024-01-16,工资,12000.00,薪资"
            ),
            "生活"
        )
        assertEquals(1, r.rows.size, "正数且没类型列时不能猜方向")
        assertEquals(Direction.EXPENSE, r.rows[0].direction)
        assertEquals(3250L, r.rows[0].amountCents)
        assertEquals(1, r.skipped)
    }

    @Test
    fun `按账本列分组并生成导入计划`() {
        val r = ShayuParser.parse(
            table(
                "账本,记账时间,收支,类别,金额(元),账户,备注,商家",
                "日常,2024-01-15 12:33,支出,餐饮,32.50,微信,午饭,沙县",
                "家庭,2024-01-16 09:00,支出,买菜,88.00,支付宝,周末采购,",
                "日常,2024-01-17 09:00,收入,工资,12000.00,银行卡,薪资,"
            ),
            "兜底账本"
        )
        assertEquals(3, r.rows.size)
        val batches = ShayuMapper.plan(r.rows)
        assertEquals(2, batches.size)
        assertEquals(listOf("日常", "家庭"), batches.map { it.ledgerName })

        val daily = batches.first { it.ledgerName == "日常" }
        assertEquals(2, daily.items.size)
        assertEquals("沙县", daily.items.first().counterparty)
        assertEquals("微信", daily.items.first().accountName)
        assertEquals(setOf("餐饮", "工资"), daily.categories.map { it.name }.toSet())
        assertEquals(1_200_000L, daily.items.last().amountCents, "组内按时间正序")
    }

    @Test
    fun `文件名兜底账本名并去掉鲨鱼前缀和时间戳`() {
        assertEquals("生活", ShayuParser.ledgerNameFromFileName("鲨鱼记账_生活_20240115.csv"))
        assertEquals("日常账本", ShayuParser.ledgerNameFromFileName("日常账本.csv"))
        assertEquals("鲨鱼记账导入", ShayuParser.ledgerNameFromFileName("鲨鱼记账_20240115_123456.csv"))
    }

    @Test
    fun `列顺序变化仍能解析`() {
        val r = ShayuParser.parse(
            table(
                "备注,金额,分类,日期,类型",
                "打车,25.00,交通,2024/01/15 08:30,支出"
            ),
            "通勤"
        )
        assertEquals(1, r.rows.size)
        assertEquals(2500L, r.rows[0].amountCents)
        assertEquals("交通", r.rows[0].category)
        assertEquals("打车", r.rows[0].note)
    }

    @Test
    fun `缺少必要列时明确报出`() {
        val r = ShayuParser.parse(
            table("日期,分类,备注", "2024-01-15,餐饮,午饭"),
            "日常"
        )
        assertEquals(listOf("金额"), r.missingColumns)
    }

    @Test
    fun `坏金额与坏日期计入跳过`() {
        val r = ShayuParser.parse(
            table(
                "日期,类型,分类,金额,备注",
                "2024-01-15,支出,餐饮,abc,午饭",
                "不是日期,收入,工资,100.00,薪资",
                "2024-01-16,支出,交通,12.50,地铁"
            ),
            "日常"
        )
        assertEquals(1, r.rows.size)
        assertEquals(2, r.skipped)
        assertEquals(3, r.totalRows)
    }

    @Test
    fun `收入支出同名分类分别建类`() {
        val r = ShayuParser.parse(
            table(
                "日期,类型,分类,金额,备注",
                "2024-01-15,支出,其他,10.00,零花",
                "2024-01-16,收入,其他,20.00,退款"
            ),
            "日常"
        )
        val batch = ShayuMapper.plan(r.rows).single()
        assertEquals(2, batch.categories.size)
        assertTrue(batch.categories.any { it.direction == Direction.EXPENSE && it.name == "其他" })
        assertTrue(batch.categories.any { it.direction == Direction.INCOME && it.name == "其他" })
    }
}
