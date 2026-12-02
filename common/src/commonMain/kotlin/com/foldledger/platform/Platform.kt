package com.foldledger.platform

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.foldledger.data.db.AppDatabase
import com.foldledger.ui.vm.BackupViewModel

/** 打开/创建滴水记账数据库（Android 走 Room+Context；桌面走 Room JVM 驱动）。 */
expect fun createAppDatabase(): AppDatabase

/**
 * 读取磁盘上数据库文件的 schema 版本（SQLite 的 `user_version`）。
 * 文件不存在、或读取失败一律返回 0（= 当作新库，不拦截）。
 *
 * 为什么需要它：MSI 实测**允许降级安装**（jpackage 的 `JpAllowDowngrades` 没挡住），
 * 用户手装旧版后，旧程序会打开新库。Room 不支持降级迁移、我们又没有
 * `fallbackToDestructiveMigration`，结果就是启动即闪退 —— 数据没丢，但用户打不开。
 * 所以在建库之前先看一眼版本号，超了就显示可读的提示。
 */
expect fun readStoredDbVersion(): Int

/** 数据库由更新版本的 App 创建，本程序无法打开（必须提示，不能崩）。 */
class DbTooNewException(val storedVersion: Int) :
    Exception("数据库 schema v$storedVersion 高于本程序支持的 v${AppDatabase.SCHEMA_VERSION}")

/**
 * 启动期致命状态。Android 的 `Application.onCreate` 里记录，`MainActivity` 据此
 * 显示提示页而不是白屏闪退；桌面端直接弹系统对话框后退出，用不到这个。
 */
object DbGuard {
    @Volatile
    var tooNew: DbTooNewException? = null

    /** 建库前调用：版本过高则抛 [DbTooNewException]，让调用方决定怎么提示。 */
    fun checkOrThrow() {
        val stored = readStoredDbVersion()
        if (stored > AppDatabase.SCHEMA_VERSION) throw DbTooNewException(stored)
    }
}

/**
 * 事务包装：Android 用 room-ktx 的原生 withTransaction（既有行为完全不变）；
 * 桌面用 Room KMP 的写连接事务（M1 验证语义，M4 同步前再做事务一致性测试）。
 */
expect suspend fun <R> AppDatabase.runInDbTransaction(block: suspend () -> R): R

/** 自定义分类图标加载（Android 走 IconStore 缓存；桌面暂无自定义图标 → null）。 */
expect suspend fun loadIconBitmap(fileName: String): ImageBitmap?

/**
 * 加载内置资产图片（按逻辑名）。目前用于「关于」页的微信收款码。
 * Android 从 assets/ 读，桌面从 classpath resources 读；找不到返回 null。
 */
expect suspend fun loadAssetBitmap(name: String): ImageBitmap?

/** 动态取色（Android S+ 壁纸色；桌面/低版本返回 null → 固定色板）。 */
expect fun dynamicColorSchemeIfAvailable(dark: Boolean): ColorScheme?

/** 偏好 DataStore（Android 存应用私有目录；桌面存用户主目录 .foldledger/）。 */
expect fun createPreferencesDataStore(): DataStore<Preferences>

/** 系统栏图标明暗（Android 状态栏/导航栏；桌面无此概念）。 */
@Composable
expect fun ApplySystemBarsStyle(dark: Boolean)

/** 平台返回键（Android 系统返回手势；桌面 no-op）。 */
@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)

/** 关掉系统对话框默认遮罩（Android Dialog.setDimAmount(0f)；桌面 no-op）。 */
@Composable
expect fun PlatformClearDialogDim()

/**
 * 对话框需要避让的系统区域（v16.9.1）。
 *
 * 为什么不用 Compose 的 `WindowInsets.safeDrawing`：在 **Dialog 自建窗口**里，
 * Compose 侧读到的 ime insets 实测恒为 0（Android 15 / 400dp 机型），
 * 于是键盘一弹，底部「取消 / 创建」被整行压住且滚不到 ——
 * 用户反馈的"新增资产账户没有保存按钮"就是这个。
 * 这里让平台自己监听窗口布局变化、从 rootWindowInsets 读真实值。
 */
data class DialogSafeInsets(val top: Dp, val bottom: Dp)

@Composable
expect fun rememberDialogSafeInsets(): DialogSafeInsets

/** 删除自定义分类图标文件（上传的图片；桌面端暂 no-op）。 */
expect fun deleteIconFile(fileName: String)

/** 平台是否支持文件型备份（Android SAF / 桌面 JFileChooser 均支持）。 */
expect fun fileBackupSupported(): Boolean

/** 平台是否有自动记账能力（Android 短信/通知监听；桌面端不移植，也不预置「自动记账」账本）。 */
expect fun autoBookkeepingSupported(): Boolean

/** 备份目录授权（Android SAF 目录选择器；桌面端在 BackupViewModel 内部自行弹 JFileChooser，此处 no-op）。 */
@Composable
expect fun BackupFolderGrantEffect(trigger: Boolean, backupVm: BackupViewModel)

/** 高刷新率（Android 顶帧率；桌面 no-op）。 */
@Composable
expect fun ApplyHighRefreshRate()

/**
 * M4.5 Android 后台同步调度：启用同步时由 WorkManager 周期执行（App 被杀也能同步）；
 * 桌面端 no-op —— 进程常驻，SyncManager 的协程循环已覆盖。
 * [SyncManager] 在状态变化（启用/注册/启动恢复）时调用。
 */
expect fun scheduleBackgroundSync(enabled: Boolean)
