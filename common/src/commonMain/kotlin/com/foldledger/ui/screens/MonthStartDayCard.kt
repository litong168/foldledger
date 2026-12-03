package com.foldledger.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.foldledger.ui.components.SectionCard
import com.foldledger.ui.l10n.t
import com.foldledger.ui.theme.glassSelectChip

/**
 * 「每月开始于」设置卡（v16.12）。
 *
 * 发薪日不是 1 号的人，按自然月统计会把工资和上个月的消费混在一个"月"里。
 * 把账期起点设成发薪日，一份工资正好覆盖一个账期，预算和统计才有参考价值。
 *
 * 只给常用发薪日的几个档（1/5/10/15/20/25/28），不做滑杆 ——
 * 这是"一辈子调一次"的设置，选项少比精确更重要。
 */
@Composable
fun MonthStartDayCard(current: Int, onSelect: (Int) -> Unit) {
    val days = listOf(1, 5, 10, 15, 20, 25, 28)
    SectionCard(
        overline = t("账期"),
        title = t("每月开始于"),
        subtitle = t("统计、预算、消费日历都按这个口径切月")
    ) {
        // 7 个档位在 400dp 窄屏会挤爆，横滑而不是换行 —— 这排选项不值得占两行
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            days.forEach { day ->
                val active = day == current
                Box(
                    Modifier
                        .glassSelectChip(active)
                        .clickable { onSelect(day) }
                ) {
                    Text(
                        if (day == 1) t("1号 · 自然月") else "${day}号",
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            t("比如选 25 号：12/25~1/24 的流水都算「1 月」"),
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
