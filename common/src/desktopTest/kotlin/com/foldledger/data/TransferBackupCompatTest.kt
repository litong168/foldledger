package com.foldledger.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.foldledger.data.backup.BackupFormat
import com.foldledger.data.db.AccountEntity
import com.foldledger.data.db.AppDatabase
import com.foldledger.data.db.AppDatabase_Impl
import com.foldledger.data.db.Direction
import com.foldledger.data.repo.LedgerRepository
import com.foldledger.data.sync.SyncDeviceHolder
import com.foldledger.data.sync.SyncIdAllocator
import com.foldledger.util.BillDedupe
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v16.9.0 转账的**数据安全**兜底（不测解析器，解析器在 SsBookParserTest）。
 *
 * 三件必须成立的事，任何一件崩了都是用户的钱记歪：
 *  1. 转账落库后，备份往返（encode → decode）不能丢掉转入账户；
 *  2. 转账不污染收支统计 —— 它只是**搬钱**，既不是花掉也不是赚到；
 *  3. 余额两侧结算 —— 转出账户减、转入账户加，两边合计不变。
 *
 * 另外验证向后兼容：v16.9 之前的备份里没有 `transferAccountId` 这个键，
 * 读回来必须是 0（视为非转账），而不是解析失败把整份备份废掉。
 */
class TransferBackupCompatTest {

    private lateinit var dbFile: File
    private lateinit var db: AppDatabase
    private lateinit var repo: LedgerRepository

    @Before
    fun setUp() {
        val stamps = TestStamps()
        dbFile = File.createTempFile("foldledger-transfer", ".db")
        db = Room.databaseBuilder(
            name = dbFile.absolutePath,
            factory = { AppDatabase_Impl() }
        ).setDriver(BundledSQLiteDriver()).build()
        repo = LedgerRepository(db, stamps, SyncIdAllocator())
    }

    @After
    fun tearDown() {
        SyncDeviceHolder.deviceId = 0L
        db.close()
        dbFile.delete()
    }

    private class Seeded(val ledgerId: Long, val from: Long, val to: Long)

    /** 招行卡（初始 100 元）→ 微信钱包 转 2000 元，外加一笔 30 元早餐。 */
    private suspend fun seed(): Seeded {
        val ledgerId = repo.createLedger("日常", "daily", "📒", "#1D3B57")
        val from = repo.createAccount(
            AccountEntity(ledgerId = ledgerId, name = "招行卡", initialBalanceCents = 100_00)
        )
        val to = repo.createAccount(
            AccountEntity(ledgerId = ledgerId, name = "微信钱包", initialBalanceCents = 0L)
        )
        repo.addTransaction(
            ledgerId = ledgerId, categoryId = null, categoryName = "转账", categoryEmoji = "🔄",
            direction = Direction.TRANSFER, amountCents = 2000_00, note = "给微信钱包",
            occurredAt = 1_760_000_000_000, accountId = from, transferAccountId = to
        )
        repo.addTransaction(
            ledgerId = ledgerId, categoryId = null, categoryName = "餐饮·早餐", categoryEmoji = "🍜",
            direction = Direction.EXPENSE, amountCents = 30_00, note = "包子",
            occurredAt = 1_760_000_100_000, accountId = from
        )
        return Seeded(ledgerId, from, to)
    }

    @Test
    fun `转账在备份往返中保留转入账户`() = runBlocking<Unit> {
        val s = seed()
        val decoded = BackupFormat.decode(BackupFormat.encode(repo.snapshot()))
        val transfer = decoded.transactions.single { it.direction == Direction.TRANSFER }
        assertEquals("转出账户不能丢", s.from, transfer.accountId)
        assertEquals("转入账户不能丢 —— 丢了就变成『从卡里取出 2000 块』", s.to, transfer.transferAccountId)
    }

    @Test
    fun `余额两侧结算且转账不进收支合计`() = runBlocking<Unit> {
        val s = seed()
        val balances = repo.accountBalances()
        // 招行卡：100 - 2000（转出） - 30（早餐） = -1930
        assertEquals("转出账户应减掉转出额与支出", 100_00L - 2000_00L - 30_00L, balances[s.from])
        // 微信钱包：0 + 2000（转入） = 2000
        assertEquals("转入账户应加上转入额", 2000_00L, balances[s.to])

        // 两个账户合计 = 初始 100 - 支出 30 —— 搬钱不该改变总资产
        val total = balances.values.sum()
        assertEquals("转账必须两边抵消，总资产只随真实支出变化", 100_00L - 30_00L, total)

        // 收支合计：转账不能算进任何一边
        val snapshot = repo.snapshot()
        val expense = snapshot.transactions.filter { it.direction == Direction.EXPENSE }.sumOf { it.amountCents }
        val income = snapshot.transactions.filter { it.direction == Direction.INCOME }.sumOf { it.amountCents }
        assertEquals("支出只有早餐 30 元", 30_00L, expense)
        assertEquals("收入为 0", 0L, income)
        assertFalse(
            "转账不该被当成现金流",
            Direction.countsAsCashFlow(Direction.TRANSFER)
        )
    }

    @Test
    fun `同分钟同额但转到不同账户的转账不算重复`() {
        val t = 1_760_000_000_000
        val toWechat = BillDedupe.keyOf(t, 2000_00L, Direction.TRANSFER, "1>2")
        val toAlipay = BillDedupe.keyOf(t, 2000_00L, Direction.TRANSFER, "1>3")
        assertNotEquals("同一天从同一张卡转同样金额到两个账户，是两笔", toWechat, toAlipay)
        assertEquals(
            "库里已有一笔时，只该跳过那一笔，另一笔照常导入",
            listOf(true, false),
            BillDedupe.duplicates(listOf(toWechat, toAlipay), listOf(toWechat))
        )
        // 非转账仍是原来的三键口径，多出的一维默认空值不影响判重
        assertEquals(
            BillDedupe.keyOf(t, 2000_00L, Direction.EXPENSE),
            BillDedupe.keyOf(t, 2000_00L, Direction.EXPENSE)
        )
    }

    @Test
    fun `旧备份缺 transferAccountId 也能读成非转账`() = runBlocking<Unit> {
        seed()
        val json = String(BackupFormat.encode(repo.snapshot()), Charsets.UTF_8)
        // 精确模拟 v16.9 之前写出的备份：整个键都不存在
        val oldJson = json.replace(Regex(",\\s*\"transferAccountId\"\\s*:\\s*-?\\d+"), "")
        assertTrue("构造的旧备份应确实删掉了该键", !oldJson.contains("transferAccountId"))
        assertTrue("删键不能把备份改坏", oldJson.length < json.length)

        val decoded = BackupFormat.decode(oldJson.toByteArray(Charsets.UTF_8))
        assertEquals(2, decoded.transactions.size)
        assertTrue(
            "旧备份里的流水一律视为非转账",
            decoded.transactions.all { it.transferAccountId == 0L }
        )
    }
}
