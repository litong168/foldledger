package com.foldledger.platform

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.Transactor
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.foldledger.data.db.AppDatabase
import com.foldledger.data.db.AppDatabase_Impl
import com.foldledger.ui.vm.BackupViewModel
import com.foldledger.util.DesktopIconStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import java.io.File

/** 桌面数据根目录：~/ .foldledger/（与 Android 的私有目录语义一致） */
private val dataDir: File by lazy {
    File(System.getProperty("user.home"), ".foldledger").apply { mkdirs() }
}

actual fun createAppDatabase(): AppDatabase {
    // 第二道防线（main 里已提前拦过一次）：撞上降级 Room 会直接抛，界面连提示都来不及给。
    DbGuard.checkOrThrow()
    return Room.databaseBuilder(
        name = File(dataDir, AppDatabase.DB_NAME).absolutePath,
        factory = { AppDatabase_Impl() }
    )
        .setDriver(BundledSQLiteDriver())
        .addMigrations(*AppDatabase.MIGRATIONS.toTypedArray())
        // ⚠️ 绝不能加 fallbackToDestructiveMigration：缺迁移时它会把老用户整库清空。
        .build()
}

/** 用 bundled driver 直接读 `PRAGMA user_version`，不经过 Room（避免触发迁移）。 */
actual fun readStoredDbVersion(): Int =
    readDbVersionFromFile(File(dataDir, AppDatabase.DB_NAME).absolutePath)

/**
 * 读指定库文件的 schema 版本；文件不存在/损坏/被占用一律返回 0。
 * 单独抽出来是为了能在 desktopTest 里造临时库验证（[readStoredDbVersion] 读的是用户真实数据）。
 */
internal fun readDbVersionFromFile(path: String): Int {
    val file = File(path)
    if (!file.isFile) return 0
    return runCatching {
        val conn = BundledSQLiteDriver().open(file.absolutePath)
        try {
            val st = conn.prepare("PRAGMA user_version")
            try {
                if (st.step()) st.getInt(0) else 0
            } finally {
                st.close()
            }
        } finally {
            conn.close()
        }
    }.getOrDefault(0)
}

actual suspend fun <R> AppDatabase.runInDbTransaction(block: suspend () -> R): R =
    withContext(Dispatchers.IO) {
        useWriterConnection { tx ->
            tx.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) { block() }
        }
    }

/** v16.3：桌面自定义分类图标走本地文件存储，与 Android 的 `img:` 引用完全兼容。 */
actual suspend fun loadIconBitmap(fileName: String): ImageBitmap? =
    withContext(Dispatchers.IO) { DesktopIconStore.load(fileName) }

/** 内置资产图片（classpath resources，如收款码）。 */
actual suspend fun loadAssetBitmap(name: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        try {
            val loader: ClassLoader? = Thread.currentThread().contextClassLoader
                ?: java.awt.image.BufferedImage::class.java.classLoader
            val stream = loader?.getResourceAsStream(name) ?: return@withContext null
            val buffered = stream.use { javax.imageio.ImageIO.read(it) }
            buffered?.toComposeImageBitmap()
        } catch (e: Exception) {
            null
        }
    }

actual fun dynamicColorSchemeIfAvailable(dark: Boolean): ColorScheme? =
    null // 桌面无壁纸取色，恒走固定色板

private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

actual fun createPreferencesDataStore(): DataStore<Preferences> =
    PreferenceDataStoreFactory.create(scope = prefsScope) {
        File(dataDir, "foldledger_settings.preferences_pb")
    }

@Composable
actual fun ApplySystemBarsStyle(dark: Boolean) {
    // 桌面无系统栏概念
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    // 桌面无系统返回键；窗口关闭由 :desktop 的 Window onCloseRequest 处理
}

@Composable
actual fun PlatformClearDialogDim() {
    // 桌面对话框无系统遮罩概念
}

/** 桌面没有软键盘，对话框不需要避让 */
@Composable
actual fun rememberDialogSafeInsets(): DialogSafeInsets = DialogSafeInsets(0.dp, 0.dp)

actual fun deleteIconFile(fileName: String) {
    DesktopIconStore.remove(fileName)
}

actual fun fileBackupSupported(): Boolean = true

// 桌面端不移植自动记账：不监听短信/通知，也不预置「自动记账」账本（M4 同步按 sceneKey=auto 排除该账本）
actual fun autoBookkeepingSupported(): Boolean = false

@Composable
actual fun BackupFolderGrantEffect(trigger: Boolean, backupVm: BackupViewModel) {
    // 桌面端目录选择在 BackupViewModel 内部完成（JFileChooser），AppRoot 无需触发授权
}

@Composable
actual fun ApplyHighRefreshRate() {
    // 桌面无刷新率顶帧需求
}

// 桌面进程常驻：SyncManager 的协程自动循环已覆盖同步，无需系统级后台调度
actual fun scheduleBackgroundSync(enabled: Boolean) {
}
