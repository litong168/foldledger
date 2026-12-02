package com.foldledger.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.foldledger.ServiceLocator
import com.foldledger.data.db.AccountEntity
import com.foldledger.data.db.AccountType
import com.foldledger.data.db.CategoryEntity
import com.foldledger.data.db.Direction
import com.foldledger.data.db.TransactionEntity
import com.foldledger.data.repo.LedgerRepository
import com.foldledger.util.BillDedupe
import com.foldledger.util.BillMapper
import com.foldledger.util.BillParser
import com.foldledger.util.CategorySuggester
import com.foldledger.util.NLParser
import com.foldledger.util.SsBookMapper
import com.foldledger.util.SsBookParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.foldledger.ui.l10n.t

/**
 * 账单导入（v9.1，v16.9 起支持随手记）。
 *
 * 三步：**选文件 → 看预览 → 一键导入**。
 *
 * 两种来源走不同的翻译层：
 *  - 微信 / 支付宝：只有时间/金额/收付/对方，分类靠**推断**（[BillMapper]）；
 *  - 随手记：自带两级分类、账户、项目、成员、商家，直接**照搬**（[SsBookMapper]），
 *    还会自动补齐本机缺的分类/账户/项目。
 *
 * 导入时统一的两个讲究：
 *  - **去重**：同一账本里「同分钟 + 同金额 + 同方向」视为已存在（见 [BillDedupe]）；
 *  - **转账**：随手记的「转出 + 转入」在解析阶段已合成一条 `direction = 2`，
 *    本层只负责把它挂到两个账户上 —— 不进收支合计，只影响账户余额。
 */
class BillImportViewModel(
    private val repo: LedgerRepository,
    val ledgerId: Long
) : ViewModel() {

    /** 账单来源（决定预览文案与是否自动补分类） */
    enum class Source { WECHAT_ALIPAY, SS_BOOK }

    /** 解析结果预览 */
    data class Preview(
        val fileName: String,
        val items: List<BillMapper.Mapped>,
        /** 与已有流水重复（将被跳过） */
        val duplicates: Int,
        /** 表里存在但识别不了的行 */
        val unreadable: Int,
        val totalRows: Int,
        // ---------- v16.9 随手记 ----------
        val source: Source = Source.WECHAT_ALIPAY,
        /** 本次导入会新建的分类（已扣除本机已有的） */
        val newCategories: List<SsBookMapper.CategorySpec> = emptyList(),
        val newAccounts: List<String> = emptyList(),
        val newProjects: List<String> = emptyList(),
        /** 配对成功、会作为转账导入的笔数 */
        val transferCount: Int = 0,
        /** 只出现一半、被跳过的转账记录数 */
        val orphanTransfers: Int = 0
    ) {
        val expenseCents: Long get() = items.filter { it.direction == Direction.EXPENSE }.sumOf { it.amountCents }
        val incomeCents: Long get() = items.filter { it.direction == Direction.INCOME }.sumOf { it.amountCents }
        val transferCents: Long get() = items.filter { it.isTransfer }.sumOf { it.amountCents }
        val isSsBook: Boolean get() = source == Source.SS_BOOK
    }

    sealed interface State {
        data object Idle : State
        data object Loading : State
        data class Ready(val preview: Preview) : State
        data class Done(
            val imported: Int,
            val skipped: Int,
            /** v16.9：本次顺带新建了多少分类/账户/项目 */
            val newCategories: Int = 0,
            val newAccounts: Int = 0,
            val newProjects: Int = 0
        ) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** 读取并解析文件（调用方已把文件读成字节） */
    fun load(fileName: String, bytes: ByteArray) {
        _state.value = State.Loading
        viewModelScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                runCatching {
                    if (bytes.isEmpty()) return@runCatching null
                    val table = BillParser.parse(bytes, fileName)

                    // 随手记优先判断：它的表头同时含「交易类型」「金额」，
                    // 与微信/支付宝的「收/支」「金额」不会互相误判
                    if (SsBookParser.looksLikeSsBook(table)) {
                        val res = SsBookParser.parse(table)
                        if (res.missingColumns.isNotEmpty()) {
                            return@runCatching Parsed.Failed(
                                t("这份随手记导出文件缺少必要的列：") + res.missingColumns.joinToString("、")
                            )
                        }
                        if (res.rows.isEmpty()) {
                            return@runCatching Parsed.Failed(t("文件里没有可导入的记录。"))
                        }
                        val plan = SsBookMapper.plan(res.rows)
                        val headerIdx = SsBookParser.findHeaderRow(table)
                        Parsed.Ss(
                            plan = plan,
                            totalRows = (table.size - headerIdx - 1).coerceAtLeast(0),
                            orphanTransfers = res.orphanTransfers,
                            unreadable = res.skipped
                        )
                    } else {
                        if (!BillMapper.looksLikeBill(table)) return@runCatching null
                        val headerIdx = BillMapper.findHeaderRow(table)
                        val header = table[headerIdx]
                        val dataRows = table.drop(headerIdx + 1).filter { r -> r.any { it.isNotBlank() } }
                        Parsed.Bill(BillMapper.mapRows(header, dataRows), dataRows.size)
                    }
                }
            }.getOrNull()

            when (parsed) {
                null -> _state.value = State.Failed(
                    t("认不出这份账单。支持微信/支付宝/随手记导出的 Excel(.xlsx) 或 CSV。")
                )
                is Parsed.Failed -> _state.value = State.Failed(parsed.message)
                is Parsed.Bill -> {
                    if (parsed.items.isEmpty()) {
                        _state.value = State.Failed(t("文件里没找到可导入的流水（不含收支的转账行会被自动跳过）。"))
                    } else {
                        val dup = countDuplicates(parsed.items)
                        _state.value = State.Ready(
                            Preview(
                                fileName = fileName,
                                items = parsed.items,
                                duplicates = dup,
                                unreadable = (parsed.totalRows - parsed.items.size - dup).coerceAtLeast(0),
                                totalRows = parsed.totalRows
                            )
                        )
                    }
                }
                is Parsed.Ss -> {
                    val plan = parsed.plan
                    // 已经存在的分类/账户/项目不算"新建"——预览必须说人话
                    val haveCats = repo.categoriesAll(ledgerId).first()
                        .map { "${it.direction}|${it.name}" }.toHashSet()
                    val haveAccounts = repo.accounts(ledgerId).first().map { it.name }.toHashSet()
                    val haveProjects = repo.projects(ledgerId).first().map { it.name }.toHashSet()

                    val dup = countDuplicates(plan.items)
                    _state.value = State.Ready(
                        Preview(
                            fileName = fileName,
                            items = plan.items,
                            duplicates = dup,
                            unreadable = (parsed.totalRows - plan.items.size).coerceAtLeast(0) +
                                parsed.unreadable,
                            totalRows = parsed.totalRows,
                            source = Source.SS_BOOK,
                            newCategories = plan.categories.filter { "${it.direction}|${it.name}" !in haveCats },
                            newAccounts = plan.accounts.filter { it !in haveAccounts },
                            newProjects = plan.projects.filter { it !in haveProjects },
                            transferCount = plan.transferCount,
                            orphanTransfers = parsed.orphanTransfers
                        )
                    )
                }
            }
        }
    }

    /** 解析中间态（区分"认不出"和"认出了但缺列"） */
    private sealed interface Parsed {
        data class Bill(val items: List<BillMapper.Mapped>, val totalRows: Int) : Parsed
        data class Ss(
            val plan: SsBookMapper.Plan,
            val totalRows: Int,
            val orphanTransfers: Int,
            val unreadable: Int
        ) : Parsed
        data class Failed(val message: String) : Parsed
    }

    /**
     * 已有流水里有多少条与待导入的重合。
     *
     * ⚠️ v9.7.1 修：原键里带了"对方"，但库里对应字段是**分类名**（口径不同），
     * 两边永远拼不上 → 去重完全失效，重复导入会把整份账单翻倍。
     * 现在键只取 同分钟 + 同金额 + 同方向，并按多重性计数（见 [BillDedupe]）。
     */
    private suspend fun countDuplicates(mapped: List<BillMapper.Mapped>): Int {
        val existing = repo.transactions(ledgerId).first()
        return BillDedupe.duplicateCount(
            incoming = mapped.map { BillDedupe.keyOf(it.occurredAt, it.amountCents, it.direction) },
            existing = existing.map { BillDedupe.keyOf(it.occurredAt, it.amountCents, it.direction) }
        )
    }

    /** 真正导入 */
    fun import() {
        val ready = _state.value as? State.Ready ?: return
        _state.value = State.Loading
        viewModelScope.launch {
            // v9.7.2：原来 `repo.transactions(ledgerId).first()` 连查 3 次（分类/历史/去重各一次），
            // 同一份全量流水在内存里复制三份。现在查一次复用。
            val existing = repo.transactions(ledgerId).first()
            val cats = repo.categoriesAll(ledgerId).first()
            val history = existing.take(300).map {
                CategorySuggester.Sample(it.note, it.categoryName, it.amountCents, it.occurredAt)
            }

            // v16.9：先把「分类 / 账户 / 项目」补齐（只在随手记来源时非空）。
            // 必须在组装流水之前建，否则流水挂不上 id。
            val catIndex = HashMap<String, CategoryEntity>()
            cats.forEach { catIndex["${it.direction}|${it.name}"] = it }
            var newCats = 0
            for (spec in ready.preview.newCategories) {
                val key = "${spec.direction}|${spec.name}"
                if (catIndex.containsKey(key)) continue
                val id = repo.addCategory(ledgerId, spec.name, spec.emoji, spec.direction)
                catIndex[key] = CategoryEntity(
                    id = id, ledgerId = ledgerId, name = spec.name,
                    emoji = spec.emoji, direction = spec.direction
                )
                newCats++
            }

            val accountIndex = HashMap<String, Long>()
            repo.accounts(ledgerId).first().forEach { accountIndex[it.name] = it.id }
            var newAccounts = 0
            for (name in ready.preview.newAccounts) {
                if (accountIndex.containsKey(name)) continue
                val id = repo.createAccount(
                    AccountEntity(
                        ledgerId = ledgerId,
                        name = name,
                        type = guessAccountType(name),
                        emoji = AccountType.defaultEmoji(guessAccountType(name))
                    )
                )
                accountIndex[name] = id
                newAccounts++
            }

            val projectIndex = HashMap<String, Long>()
            repo.projects(ledgerId).first().forEach { projectIndex[it.name] = it.id }
            var newProjects = 0
            for (name in ready.preview.newProjects) {
                if (projectIndex.containsKey(name)) continue
                val id = repo.createProject(ledgerId, name)
                projectIndex[name] = id
                newProjects++
            }

            // 逐行的分类推断 + 关键词匹配是纯 CPU（上千行时在主线程会卡住进度动画），
            // 放到 Default 线程算完，最后一次性入库。
            val planned = withContext(Dispatchers.Default) {
                // 转账多带一维「账户对」：同分钟同额但转到不同账户的两笔转账不是重复。
                // 两侧都按 **账户 id** 拼，同一份文件重导时 id 一致，仍能正确判重。
                val isDup = BillDedupe.duplicates(
                    incoming = ready.preview.items.map {
                        BillDedupe.keyOf(
                            it.occurredAt, it.amountCents, it.direction,
                            if (it.isTransfer) {
                                "${accountIndex[it.accountName] ?: 0L}>${accountIndex[it.transferTarget] ?: 0L}"
                            } else ""
                        )
                    },
                    existing = existing.map {
                        BillDedupe.keyOf(
                            it.occurredAt, it.amountCents, it.direction,
                            if (it.direction == Direction.TRANSFER) {
                                "${it.accountId}>${it.transferAccountId}"
                            } else ""
                        )
                    }
                )
                val rows = ArrayList<TransactionEntity>(ready.preview.items.size)
                var skipped = 0
                ready.preview.items.forEachIndexed { index, item ->
                    if (isDup.getOrElse(index) { false }) {
                        skipped++
                        return@forEachIndexed
                    }
                    // 转账：不挂分类、挂两个账户，direction = 2 由统计层天然排除
                    if (item.isTransfer) {
                        rows += TransactionEntity(
                            ledgerId = ledgerId,
                            categoryId = null,
                            categoryName = SsBookMapper.TRANSFER_CATEGORY,
                            categoryEmoji = SsBookMapper.TRANSFER_EMOJI,
                            direction = Direction.TRANSFER,
                            amountCents = item.amountCents,
                            // 转账的「对方」就是转入账户，流水标题已经写成「招行卡 → 微信钱包」，
                            // 备注再写一遍账户名只会重复；这里只留用户自己写的备注与成员/币种
                            note = buildNote(item.copy(counterparty = "")),
                            occurredAt = item.occurredAt,
                            projectId = projectIndex[item.projectName] ?: 0L,
                            accountId = accountIndex[item.accountName] ?: 0L,
                            transferAccountId = accountIndex[item.transferTarget] ?: 0L
                        )
                        return@forEachIndexed
                    }
                    // 随手记自带分类名 → 按名字精确命中，不再猜
                    val cat = if (item.categoryName.isNotBlank()) {
                        catIndex["${item.direction}|${item.categoryName}"]
                            ?: catIndex.values.firstOrNull {
                                it.direction == item.direction && it.name == item.categoryName
                            }
                    } else {
                        pickCategory(item, cats, history)
                    }
                    rows += TransactionEntity(
                        ledgerId = ledgerId,
                        categoryId = cat?.id,
                        categoryName = cat?.name ?: item.categoryName.ifBlank { defaultCategoryName(item.direction) },
                        categoryEmoji = cat?.emoji ?: defaultCategoryEmoji(item.direction),
                        direction = item.direction,
                        amountCents = item.amountCents,
                        note = buildNote(item),
                        occurredAt = item.occurredAt,
                        projectId = projectIndex[item.projectName] ?: 0L,
                        accountId = accountIndex[item.accountName] ?: 0L
                    )
                }
                rows to skipped
            }

            val (rows, skipped) = planned
            // v9.7.2：单事务批量写入 —— 原来逐条 addTransaction，一千行就是一千个事务
            repo.addTransactionsBatch(rows)
            _state.value = State.Done(
                imported = rows.size,
                skipped = skipped,
                newCategories = newCats,
                newAccounts = newAccounts,
                newProjects = newProjects
            )
        }
    }

    fun reset() {
        _state.value = State.Idle
    }

    /** 按账户名猜类型（随手记只给名字，不给类型） */
    private fun guessAccountType(name: String): Int = when {
        name.contains("现金") -> AccountType.CASH
        name.contains("信用卡") || name.contains("花呗") || name.contains("白条") -> AccountType.CREDIT
        name.contains("微信") || name.contains("支付宝") || name.contains("钱包") -> AccountType.WALLET
        name.contains("卡") || name.contains("银行") -> AccountType.SAVINGS
        else -> AccountType.OTHER
    }

    /** 分类推断：历史 → 关键词表 → 同向第一个分类 */
    private fun pickCategory(
        item: BillMapper.Mapped,
        cats: List<CategoryEntity>,
        history: List<CategorySuggester.Sample>
    ): CategoryEntity? {
        val same = cats.filter { it.direction == item.direction }
        if (same.isEmpty()) return null
        val probe = "${item.counterparty} ${item.note}"
        val fromHistory = CategorySuggester.suggest(probe, history)
        same.firstOrNull { it.name == fromHistory }?.let { return it }
        val hint = NLParser.extractCategoryHint(probe)
        same.firstOrNull { it.name == hint }?.let { return it }
        // 名称里含线索词的也算（比如分类叫"交通出行"、线索是"交通"）
        if (hint != null) same.firstOrNull { it.name.contains(hint) }?.let { return it }
        return same.firstOrNull { it.name == "其他支出" || it.name == "其他收入" } ?: same.firstOrNull()
    }

    private fun defaultCategoryName(direction: Int) = if (direction == Direction.INCOME) t("其他收入") else t("其他支出")
    private fun defaultCategoryEmoji(direction: Int) = if (direction == Direction.INCOME) "✨" else "📦"

    private fun buildNote(item: BillMapper.Mapped): String {
        val parts = ArrayList<String>()
        if (item.counterparty.isNotBlank()) parts += item.counterparty
        if (item.note.isNotBlank() && item.note != item.counterparty) parts += item.note
        if (item.payMethod.isNotBlank() && item.payMethod != "-") parts += item.payMethod
        // v16.9 随手记附带信息：成员与非人民币币种不能丢，但也不该污染主标题
        if (item.member.isNotBlank() && item.member != "本人") parts += item.member
        if (item.currency.isNotBlank() && item.currency != "人民币" && item.currency != "CNY") {
            parts += item.currency
        }
        return parts.joinToString(" · ").take(80)
    }

    companion object {
        fun factory(ledgerId: Long) = viewModelFactory {
            initializer { BillImportViewModel(ServiceLocator.repository, ledgerId) }
        }
    }
}
