package com.foldledger.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.foldledger.ui.components.GlassDialog
import com.foldledger.ui.components.parseHexColor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.foldledger.data.db.AccountEntity
import com.foldledger.data.db.AccountType
import com.foldledger.data.db.Direction
import com.foldledger.ui.adaptive.AdaptiveScaffold
import com.foldledger.ui.adaptive.FoldEnv
import com.foldledger.ui.anim.clickableScale
import com.foldledger.ui.components.SectionCard
import com.foldledger.ui.components.ThinProgress
import com.foldledger.ui.theme.SurfaceCard
import com.foldledger.ui.theme.glassChip
import com.foldledger.ui.theme.glassSelectChip
import com.foldledger.ui.theme.Layout
import com.foldledger.ui.theme.LocalDirectionColors
import com.foldledger.ui.theme.Radius
import com.foldledger.ui.theme.Space
import com.foldledger.ui.vm.AccountViewModel
import com.foldledger.util.AccountBalance
import com.foldledger.util.CreditCycle
import com.foldledger.util.DateExt
import com.foldledger.util.Money
import com.foldledger.ui.l10n.t

/**
 * 资产账户管理（v6.1）。
 *
 * 「记账」管的是**流量**（钱怎么来的、怎么走的），「账户」管的是**存量**（我现在有多少钱）。
 * 只看流水永远不知道自己手里有多少钱 —— 这是很多记账 App 用户最终流失到资产管理 App 的原因。
 *
 * 这一页只回答两件事：**我有几个账户、每个账户现在有多少钱**。
 * 余额是 `初始余额 + Σ流水` 实时算出来的，不在库里存，所以改一笔流水余额立刻跟着变。
 */
@Composable
fun AccountManageScreen(
    env: FoldEnv,
    ledgerId: Long,
    onBack: () -> Unit
) {
    val vm: AccountViewModel = viewModel(
        key = "account-$ledgerId",
        factory = AccountViewModel.factory(ledgerId)
    )
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val balances by vm.balances.collectAsStateWithLifecycle()
    val netWorth by vm.netWorth.collectAsStateWithLifecycle()
    // v16.11：信用卡本期账单 / 还款倒计时
    val creditInfo by vm.creditInfo.collectAsStateWithLifecycle()
    val allTxns by vm.transactions.collectAsStateWithLifecycle()
    /** v16.13：点「流水」看这个账户的钱怎么动的 */
    var flowsFor by remember { mutableStateOf<AccountEntity?>(null) }

    /** v16.14：对账 —— 输入银行真实余额，记一笔调整把账面拉平 */
    var reconcileFor by remember { mutableStateOf<AccountEntity?>(null) }

    /** null = 关闭；id=0 表示新建 */
    var editing by remember { mutableStateOf<AccountEntity?>(null) }
    var deleting by remember { mutableStateOf<AccountEntity?>(null) }

    val side = Layout.sidePadding(env.widthDp)

    AdaptiveScaffold(
        env = env,
        title = t("资产账户"),
        subtitle = "${accounts.size} 个账户 · 余额按流水实时推算",
        onBack = onBack
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            // 分组在组合期算好再交给 LazyColumn —— remember 不能写在 LazyListScope 里
            val accountGroups = remember(accounts) {
                accounts.groupBy { it.type }.toSortedMap().toList()
            }
            LazyColumn(
                contentPadding = PaddingValues(
                    start = side, end = side, top = Space.sm, bottom = Space.huge
                ),
                verticalArrangement = Arrangement.spacedBy(Space.sm)
            ) {
                item(key = "net") {
                    NetWorthCard(netWorth = netWorth, accountCount = accounts.size)
                }

                item(key = "hint") {
                    Text(
                        "点账户可改名称、类型、初始余额；删账户只会把它名下的流水退回「未指定」，不会动你的钱。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 2.dp)
                    )
                }

                if (accounts.isEmpty()) {
                    item(key = "empty") {
                        SectionCard(overline = "开始", title = "还没有资产账户") {
                            Text(
                                "建一个「现金」「支付宝」或者你的工资卡，记一笔时就能选「这笔钱从哪个账户出」，" +
                                    "这里也就有了余额。",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // v16.13：按类型分组 —— 五张卡混在一起时找不到"我有几张信用卡"
                accountGroups.forEach { (type, list) ->
                    item(key = "type-$type") {
                        Text(
                            AccountType.label(type),
                            style = com.foldledger.ui.theme.OverlineLabel,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp, start = 2.dp)
                        )
                    }
                    items(list, key = { it.id }) { acc ->
                        AccountRow(
                            account = acc,
                            balanceCents = balances[acc.id] ?: acc.initialBalanceCents,
                            credit = creditInfo[acc.id],
                            onClick = { editing = acc },
                            onDelete = { deleting = acc },
                            onFlows = { flowsFor = acc },
                            onReconcile = { reconcileFor = acc }
                        )
                    }
                }
            }

            // 右下角浮一个「新增账户」，与账本页的「记一笔」FAB 同一套位
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = side, bottom = 20.dp)
                    .glassChip(
                        shape = RoundedCornerShape(50),
                        tint = MaterialTheme.colorScheme.primary,
                        strength = 1.9f,
                        elevation = 4.dp
                    )
                    .clickableScale(pressedScale = 0.95f) {
                        editing = AccountEntity(id = 0L, ledgerId = ledgerId, name = "")
                    }
            ) {
                Text(
                    "＋ 新增账户",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                )
            }
        }
    }

    editing?.let { acc ->
        AccountEditorDialog(
            initial = acc,
            onDismiss = { editing = null },
            onSave = { name, type, emoji, colorHex, initial, includeNet, note, limit, billingDay, dueDay ->
                if (acc.id == 0L) {
                    vm.create(
                        name, type, emoji, colorHex, initial, includeNet, note,
                        creditLimitCents = limit, billingDay = billingDay, dueDay = dueDay
                    )
                } else {
                    vm.update(
                        acc.copy(
                            name = name,
                            type = type,
                            emoji = emoji,
                            colorHex = colorHex,
                            initialBalanceCents = initial,
                            includeInNetWorth = includeNet,
                            note = note,
                            creditLimitCents = limit,
                            billingDay = billingDay,
                            dueDay = dueDay
                        )
                    )
                }
                editing = null
            }
        )
    }

    // v16.13：账户流水面板 —— "这个账户的钱怎么动的"，只读不改
    // ⚠️ remember 必须在组合作用域里：`flowsFor?.let {}` 是普通 lambda，写在它里面会编译报错
    val flowsAcc = flowsFor
    if (flowsAcc != null) {
        val dc = LocalDirectionColors.current
        val flows = remember(flowsAcc.id, allTxns) {
            // v16.14：involves 而不是 accountId == —— 转入侧的转账原来整行看不见，
            // 钱进来了流水里却没有，对账时根本查不了
            allTxns.filter { AccountBalance.involves(it, flowsAcc.id) }
                .sortedByDescending { it.occurredAt }
                .take(30)
        }
        val acc = flowsAcc
        GlassDialog(
            scrollable = true,
            onDismissRequest = { flowsFor = null },
            title = { Text("${acc.emoji} ${acc.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "最近 ${flows.size} 笔 · 余额 ${Money.format(balances[acc.id] ?: acc.initialBalanceCents)}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (flows.isEmpty()) {
                        Text(
                            t("这个账户还没有流水"),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    flows.forEach { t0 ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    t0.categoryName,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    DateExt.shortDay(t0.occurredAt) +
                                        if (t0.note.isNotBlank()) " · ${t0.note}" else "",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            // v16.14：符号按"对本账户的净影响"算 —— 转入侧的转账是 +，
                            // 原来按 direction 只会显示 −
                            val delta = AccountBalance.signedDelta(t0, acc.id)
                            Text(
                                (if (delta >= 0) "+" else "-") +
                                    Money.format(kotlin.math.abs(delta)),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (delta >= 0) dc.income else dc.expense
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Text(
                    t("关闭"),
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickableScale(pressedScale = 0.92f) { flowsFor = null }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        )
    }

    reconcileFor?.let { acc ->
        val book = balances[acc.id] ?: acc.initialBalanceCents
        var actualText by remember(acc.id) {
            mutableStateOf(if (book != 0L) Money.centsToPlain(book) else "")
        }
        val actual = Money.parseToCents(actualText)
        val diff = if (actual != null) actual - book else null
        val dc = LocalDirectionColors.current
        GlassDialog(
            onDismissRequest = { reconcileFor = null },
            title = { Text(t("对账") + " · ${acc.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "账面余额 ${Money.format(book)}（按流水实时推算）",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = actualText,
                        onValueChange = { actualText = it },
                        label = { Text(t("银行真实余额（元，可为负）")) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    when {
                        diff == null -> Text(
                            t("输入银行 App 里的真实余额，差额会自动算出来"),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        diff == 0L -> Text(
                            t("账实相符，无需调整"),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = dc.income
                        )
                        else -> Text(
                            (if (diff > 0) t("账面少记") else t("账面多记")) +
                                " ${Money.format(kotlin.math.abs(diff))} · " +
                                t("保存将记一笔「余额调整」把账面拉平"),
                            fontSize = 12.sp,
                            color = if (diff > 0) dc.income else dc.expense
                        )
                    }
                }
            },
            confirmButton = {
                Text(
                    t("记一笔调整"),
                    color = if (diff != null && diff != 0L) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickableScale(pressedScale = 0.92f) {
                            if (actual != null && diff != null && diff != 0L) {
                                vm.reconcile(acc.id, book, actual)
                                reconcileFor = null
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            },
            dismissButton = {
                Text(
                    t("取消"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickableScale(pressedScale = 0.92f) { reconcileFor = null }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        )
    }

    deleting?.let { acc ->
        GlassDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除账户「${acc.name}」？") },
            text = {
                Text("它名下的流水会退回「未指定」，不会被删除。账户本身（含初始余额设置）会消失。")
            },
            confirmButton = {
                Text(
                    t("删除"),
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickableScale(pressedScale = 0.92f) {
                            vm.delete(acc.id)
                            deleting = null
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            },
            dismissButton = {
                Text(
                    t("取消"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickableScale(pressedScale = 0.92f, onClick = { deleting = null })
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        )
    }
}

@Composable
private fun NetWorthCard(netWorth: Long, accountCount: Int) {
    val dc = LocalDirectionColors.current
    SurfaceCard(
        shape = RoundedCornerShape(Radius.card),
        elevation = 3.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(Space.lg)) {
            Text(
                t("净资产"),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                Money.format(netWorth),
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold,
                color = if (netWorth >= 0) dc.income else dc.expense
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "计入汇总的 $accountCount 个账户 · 余额随流水实时变化",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AccountRow(
    account: AccountEntity,
    balanceCents: Long,
    /** v16.11：信用卡的本期账单 / 还款倒计时；null = 不显示 */
    credit: CreditCycle.Info? = null,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    /** v16.13：查看这个账户的流水 */
    onFlows: () -> Unit = {},
    /** v16.14：对账 —— 用银行真实余额核对账面 */
    onReconcile: () -> Unit = {}
) {
    val dc = LocalDirectionColors.current
    SurfaceCard(
        shape = RoundedCornerShape(Radius.card),
        elevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickableScale(pressedScale = 0.98f) { onClick() }
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 账户图标：小玻璃砖（与分类图标块同一套内光影）
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(Radius.sm))
                    .background(
                        parseHexColor(account.colorHex)
                            .copy(alpha = 0.18f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(account.emoji, fontSize = 20.sp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        account.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        AccountType.label(account.type),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            )
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                    if (!account.includeInNetWorth) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "不计入",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .border(
                                    0.8.dp,
                                    MaterialTheme.colorScheme.outlineVariant,
                                    RoundedCornerShape(50)
                                )
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                if (account.closed) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "已停用",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    )
                }
                // v16.13：额度进度条 —— 填了额度就该看得见"用了几成"
                if (credit?.limitUsed != null) {
                    Spacer(Modifier.height(4.dp))
                    ThinProgress(
                        fraction = credit.limitUsed.coerceIn(0f, 1f),
                        color = if (credit.limitUsed >= 0.9f) dc.expense
                        else MaterialTheme.colorScheme.primary
                    )
                }
                // v16.11：信用卡一行说清「本期刷了多少、还有几天要还」。
                // 3 天内用琥珀、今天到期用支出红 —— 颜色是最后一道提醒，不做弹窗。
                if (credit != null) {
                    Spacer(Modifier.height(3.dp))
                    val urgent = credit.daysLeft <= 0
                    val soon = credit.daysLeft in 1..3
                    val color = when {
                        urgent -> dc.expense
                        soon -> DueAmber
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        buildString {
                            append("本期 ${Money.format(credit.billCents)} · ")
                            append(
                                when {
                                    urgent -> "今天还款"
                                    credit.daysLeft == 1 -> "明天还款"
                                    else -> "${credit.daysLeft} 天后还款"
                                }
                            )
                            credit.limitUsed?.let {
                                append(" · 额度已用 ${(it * 100).toInt()}%")
                            }
                        },
                        fontSize = 11.sp,
                        fontWeight = if (urgent || soon) FontWeight.Medium else FontWeight.Normal,
                        color = color
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    Money.format(balanceCents),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (balanceCents >= 0) MaterialTheme.colorScheme.onSurface
                    else dc.expense
                )
                Spacer(Modifier.height(4.dp))
                // v16.13：点卡片只能改信息，看不到钱怎么动的 —— 补一个流水入口
                Text(
                    t("流水"),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickableScale(pressedScale = 0.9f) { onFlows() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
                // v16.14：流水看完顺手对账 —— 银行 App 的真实余额输进来，
                // 差多少记一笔「余额调整」拉平，不用回头一条条找漏记
                Text(
                    t("对账"),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickableScale(pressedScale = 0.9f) { onReconcile() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
                Text(
                    t("删除"),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.9f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        // v9.8.0：原来只有约 17dp 高、紧贴余额数字，几乎点不中还会误触整行（整行=编辑）。
                        // 撑到 30dp 的可点区，并和上方余额拉开 4dp。
                        .clickableScale(pressedScale = 0.9f) { onDelete() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

/**
 * 新建 / 编辑账户。
 *
 * 关键字段是**初始余额**：新账户第一次录入时用它把"我现在有多少钱"锚定下来，
 * 之后所有余额都是 `初始 + Σ流水` 推算，不需要手动调。
 */
@Composable
private fun AccountEditorDialog(
    initial: AccountEntity,
    onDismiss: () -> Unit,
    onSave: (
        name: String, type: Int, emoji: String, colorHex: String, initial: Long,
        includeNet: Boolean, note: String,
        /** v16.11 信用卡三件套（非信用卡恒传 0） */
        creditLimitCents: Long, billingDay: Int, dueDay: Int
    ) -> Unit
) {
    var name by remember { mutableStateOf(initial.name) }
    var type by remember { mutableStateOf(initial.type) }
    var emoji by remember { mutableStateOf(initial.emoji) }
    var colorHex by remember { mutableStateOf(initial.colorHex) }
    var balanceText by remember {
        mutableStateOf(if (initial.initialBalanceCents != 0L) Money.centsToPlain(initial.initialBalanceCents) else "")
    }
    var includeNet by remember { mutableStateOf(initial.includeInNetWorth) }
    var note by remember { mutableStateOf(initial.note) }
    // v16.11：信用卡的额度 / 账单日 / 还款日
    var limitText by remember {
        mutableStateOf(if (initial.creditLimitCents > 0L) Money.centsToPlain(initial.creditLimitCents) else "")
    }
    var billingText by remember {
        mutableStateOf(if (initial.billingDay > 0) initial.billingDay.toString() else "")
    }
    var dueText by remember {
        mutableStateOf(if (initial.dueDay > 0) initial.dueDay.toString() else "")
    }
    // v16.9.1：自定义图标 / 自定义 HEX 默认收起，见下方说明
    var advanced by remember { mutableStateOf(false) }

    GlassDialog(
        scrollable = true,
        actionsInHeader = true,
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id == 0L) "新增资产账户" else "编辑账户") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("账户名称（必填）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // 类型：五个胶囊，点一下就选
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "类型",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            AccountType.CASH, AccountType.SAVINGS, AccountType.CREDIT,
                            AccountType.WALLET, AccountType.OTHER
                        ).forEach { t ->
                            val active = t == type
                            Box(
                                Modifier
                                    .glassSelectChip(active)
                                    .clickableScale(pressedScale = 0.92f) {
                                        type = t
                                        // 新建时跟着类型换图标，省一次手点
                                        if (initial.id == 0L) {
                                            emoji = AccountType.defaultEmoji(t)
                                        }
                                    }
                            ) {
                                Text(
                                    AccountType.label(t),
                                    fontSize = 13.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                // v9.9.0：原来只给一个空输入框让用户"打个 emoji 进去" ——
                // 大部分输入法打不出 emoji。给一排常用图标点选，想自定义再用下面的输入框。
                Text(t("图标"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("💳", "💰", "🏦", "📱", "🐷", "📈", "🪙", "🧾").forEach { e ->
                        val active = emoji == e
                        Box(
                            Modifier
                                .size(38.dp)
                                .glassSelectChip(active, shape = CircleShape)
                                .clickableScale(pressedScale = 0.9f, clipShape = CircleShape) { emoji = e },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(e, fontSize = 17.sp)
                        }
                    }
                }

                OutlinedTextField(
                    value = balanceText,
                    onValueChange = { balanceText = it },
                    label = { Text("初始余额（元，可为负，如信用卡欠款）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )

                // v16.11：信用卡才有这三项。额度只是参考值（不参与余额计算），
                // 真正有用的是账单日/还款日 —— 明细页会按它们提示"还有几天要还"。
                if (type == AccountType.CREDIT) {
                    OutlinedTextField(
                        value = limitText,
                        onValueChange = { limitText = it },
                        label = { Text("额度（元，可留空）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = billingText,
                            onValueChange = { v -> billingText = v.filter { it.isDigit() }.take(2) },
                            label = { Text("账单日") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = dueText,
                            onValueChange = { v -> dueText = v.filter { it.isDigit() }.take(2) },
                            label = { Text("还款日") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        "每月几号（1~28），留空就不提醒。账单日算的是「上期账单之后到今天」的消费。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // v9.9.0：让普通用户手打 #3B82F6 是不现实的 —— 给一排色点，选中的带描边。
                Text(t("颜色"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    listOf(
                        // v11：色点换成墨白体系的低饱和九色，和场景/图表共用一套
                        "#1D3B57", "#2C6E5A", "#B06B3A", "#8A5A6E",
                        "#A9803A", "#5E5A8C", "#3E6C82", "#9C4A3C"
                    ).forEach { hex ->
                        val active = colorHex.equals(hex, ignoreCase = true)
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(parseHexColor(hex))
                                .then(
                                    if (active) Modifier.border(
                                        2.dp,
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                        CircleShape
                                    ) else Modifier
                                )
                                .clickableScale(pressedScale = 0.88f, clipShape = CircleShape) { colorHex = hex }
                        )
                    }
                }
                // v16.9.1 直板机（400dp 实测）：这两个是「手动填」的兜底入口 ——
                // 大部分输入法打不出 emoji，手写 HEX 的机会更少，但各占一整个输入框，
                // 把弹窗撑到一屏以外，用户点完名称就看不到底部的「创建」，以为按钮不存在。
                // 默认收起，需要时点开；点选那两排本来就能覆盖 95% 的用法。
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickableScale(pressedScale = 0.96f) { advanced = !advanced }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        (if (advanced) "▾ " else "▸ ") + t("自定义图标与颜色"),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                AnimatedVisibility(visible = advanced) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = emoji,
                            onValueChange = { if (it.length <= 2) emoji = it },
                            label = { Text(t("图标（也可自己输入一个 emoji）")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = colorHex,
                            onValueChange = { colorHex = it },
                            label = { Text(t("颜色值（也可自己填 HEX，如 #3B82F6）")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注（可留空）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("计入净资产", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "关掉后资产总览不加这个账户的余额",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = includeNet, onCheckedChange = { includeNet = it })
                }
            }
        },
        confirmButton = {
            Text(
                if (initial.id == 0L) t("创建") else t("保存"),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickableScale(pressedScale = 0.92f, enabled = name.isNotBlank()) {
                        if (name.isNotBlank()) {
                            val cents = Money.parseToCents(balanceText.ifBlank { "0" }) ?: 0L
                            onSave(
                                name.trim(),
                                type,
                                emoji.ifBlank { AccountType.defaultEmoji(type) },
                                colorHex.ifBlank { "#3B82F6" },
                                cents,
                                includeNet,
                                note.trim(),
                                // 只有信用卡才保存这三项 —— 换成储蓄卡时残留的值要清掉，
                                // 否则以后又切回信用卡会冒出莫名其妙的账单日
                                if (type == AccountType.CREDIT) {
                                    Money.parseToCents(limitText.ifBlank { "0" }) ?: 0L
                                } else 0L,
                                if (type == AccountType.CREDIT) billingText.toIntOrNull()?.coerceIn(1, 28) ?: 0 else 0,
                                if (type == AccountType.CREDIT) dueText.toIntOrNull()?.coerceIn(1, 28) ?: 0 else 0
                            )
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
        },
        dismissButton = {
            Text(
                t("取消"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickableScale(pressedScale = 0.92f, onClick = onDismiss)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    )
}

/** 还款日临近时的琥珀色（与统计页「快到上限」同一个值，别再各写一个色号） */
private val DueAmber = Color(0xFFB07A22)
