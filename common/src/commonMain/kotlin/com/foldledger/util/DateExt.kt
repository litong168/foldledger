package com.foldledger.util

import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 日期工具。围绕「自然日」与「账期月」的边界，用于统计与流水分组。
 *
 * v16.12：`startOfMonth` 不再等于「自然月」，而是按 [monthStartDay] 切分的**账期**。
 * 发薪日记账的人（比如每月 25 号发薪）按自然月统计会把工资和上月消费混在一起；
 * 「每月 25 号开始」之后，一个账期正好是一份工资。
 *
 * 设计上只有一个开关 [monthStartDay]：全部 32 处 `startOfMonth/endOfMonth`
 * 调用点（统计、预算、日历、导出）自动跟随，不逐个改口径 —— 口径只有一个真相源。
 */
object DateExt {

    /**
     * 每月几号开始（1~28）。1 = 自然月（默认）。
     *
     * 限制在 28 是为了避免"31 号起"这种月份缺日的口径争议；
     * 启动时由偏好灌入，运行期改动立即对新查询生效。
     *
     * 用 StateFlow 而不是 @Volatile：SQL 月度汇总要按这个值分组，
     * 改了之后那些 Flow 需要重新查询 —— 只有状态流能触发 flatMapLatest。
     */
    private val _monthStartDay = MutableStateFlow(1)

    /** 供 SQL 分组的查询参数消费（见 LedgerRepository.monthlyTotals） */
    val monthStartDayFlow: StateFlow<Int> = _monthStartDay

    var monthStartDay: Int
        get() = _monthStartDay.value
        set(value) {
            _monthStartDay.value = value.coerceIn(1, 28)
        }

    /**
     * SQL 里把时间戳往前挪这么多毫秒，`strftime('%Y-%m')` 就按账期分组了：
     * 25 号起的账期里，1/25 的流水被挪到 1/1 → 归到 1 月；
     * 1/24 的流水被挪到 12/31 → 归到 12 月。
     *
     * ⚠️ 只用于**分组键**，不做展示时间。中国大陆不实行夏令时，固定 24h 步长安全。
     */
    val monthShiftMillis: Long
        get() = (monthStartDay - 1) * 86_400_000L

    private val dayFmt = ThreadLocalLocalFormat("yyyy-MM-dd")
    private val monthFmt = ThreadLocalLocalFormat("yyyy年M月")

    fun startOfDay(ts: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ts
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun endOfDay(ts: Long): Long = startOfDay(ts) + TimeUnit.DAYS.toMillis(1) - 1

    /**
     * 账期起点（含）。ts 落在哪段，就返回那段的起点。
     *
     * 账期起始日为 [monthStartDay]：本月该日 0 点之前的时间戳属于**上一个**账期。
     * [monthStartDay] = 1 时与自然月完全一致，老数据口径零变化。
     */
    fun startOfMonth(ts: Long): Long {
        val day = monthStartDay
        return Calendar.getInstance().apply {
            timeInMillis = ts
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            // ts 还没到本月的账期起点 → 往前退一个账期
            if (timeInMillis > ts) add(Calendar.MONTH, -1)
        }.timeInMillis
    }

    /** 账期终点（含），= 下一个账期起点 - 1ms */
    fun endOfMonth(ts: Long): Long = Calendar.getInstance().apply {
        timeInMillis = startOfMonth(ts)
        add(Calendar.MONTH, 1)
        timeInMillis -= 1
    }.timeInMillis

    /**
     * 整段整段地挪：按账期起点平移 delta 个账期。
     *
     * 原实现是"把日号抹成 1 号再加月"，账期化之后要先取起点再平移，
     * 否则 25 号起的账期会在 12/25 上把日期抹成 12/1，位置就错了。
     */
    fun shiftMonth(ts: Long, delta: Int): Long = Calendar.getInstance().apply {
        timeInMillis = startOfMonth(ts)
        add(Calendar.MONTH, delta)
    }.timeInMillis

    fun dayKey(ts: Long): String = dayFmt.get().format(ts)

    /** 账期归属月的标签（如「2026年1月」），跟 [startOfMonth] 同口径 */
    fun monthLabel(ts: Long): String = monthFmt.get().format(startOfMonth(ts))

    fun isSameDay(a: Long, b: Long): Boolean = startOfDay(a) == startOfDay(b)

    private val weekdayCn = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")

    /** 今天 / 昨天 / 10月13日 周一 */
    fun dayHeader(ts: Long): String {
        val today = startOfDay(System.currentTimeMillis())
        val target = startOfDay(ts)
        val diffDays = ((today - target) / TimeUnit.DAYS.toMillis(1)).toInt()
        val prefix = when (diffDays) {
            0 -> "今天"
            1 -> "昨天"
            2 -> "前天"
            else -> {
                val c = Calendar.getInstance().apply { timeInMillis = ts }
                "${c.get(Calendar.MONTH) + 1}月${c.get(Calendar.DAY_OF_MONTH)}日"
            }
        }
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        return "$prefix ${weekdayCn[c.get(Calendar.DAY_OF_WEEK) - 1]}"
    }

    fun fullDateTime(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        return String.format(
            Locale.CHINA, "%d年%d月%d日 %02d:%02d",
            c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)
        )
    }

    /**
     * 相对今天的说法：今天 / 昨天 / 前天 / 3 天前 / 明天 / 2 天后。
     * 用于记账页「日期」一栏的副标题 —— 用户扫一眼就知道选的是哪天。
     */
    fun dayRelation(ts: Long): String {
        val today = startOfDay(System.currentTimeMillis())
        val target = startOfDay(ts)
        val diff = ((target - today) / TimeUnit.DAYS.toMillis(1)).toInt()
        return when (diff) {
            0 -> "今天"
            -1 -> "昨天"
            -2 -> "前天"
            1 -> "明天"
            in Int.MIN_VALUE..-3 -> "${-diff} 天前"
            else -> "$diff 天后"
        }
    }

    /** 短日期时间：10月13日 15:40（不带年份，窄屏也放得下） */
    fun shortDateTime(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        return String.format(
            Locale.CHINA, "%d月%d日 %02d:%02d",
            c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)
        )
    }

    /** 用于 X 轴：10/13 */
    fun shortDay(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        return "${c.get(Calendar.MONTH) + 1}/${c.get(Calendar.DAY_OF_MONTH)}"
    }
}

/** 简单包装，避免每次 format 都新建 SimpleDateFormat（非线程安全，用 ThreadLocal） */
private class ThreadLocalLocalFormat(private val pattern: String) {
    private val holder = ThreadLocal.withInitial {
        java.text.SimpleDateFormat(pattern, Locale.CHINA)
    }

    fun get(): java.text.SimpleDateFormat = holder.get()!!
}
