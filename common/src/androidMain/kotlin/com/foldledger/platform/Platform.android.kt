package com.foldledger.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.Transactor
import androidx.room.useWriterConnection
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.foldledger.ServiceLocator
import com.foldledger.data.db.AppDatabase
import com.foldledger.ui.adaptive.findActivity
import com.foldledger.ui.vm.BackupViewModel
import com.foldledger.util.FrameRate
import com.foldledger.util.IconStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

actual fun createAppDatabase(): AppDatabase {
    // 第二道防线：万一启动入口漏了检查，这里也不让 Room 去撞降级（撞了就是闪退）。
    DbGuard.checkOrThrow()
    return Room.databaseBuilder(
        ServiceLocator.appContext,
        AppDatabase::class.java,
        AppDatabase.DB_NAME
    )
        .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .addMigrations(*AppDatabase.MIGRATIONS.toTypedArray())
        // ⚠️ 绝不能加 fallbackToDestructiveMigration：缺迁移时它会把老用户整库清空。
        .build()
}

/**
 * 只读打开库文件读 `PRAGMA user_version`。
 *
 * ⚠️ 一定不能用 `SQLiteOpenHelper`：它会在打开时自己触发 onUpgrade/onDowngrade，
 * 而我们要的恰恰是"在不惊动迁移的前提下先看版本"。裸 `SQLiteDatabase.openDatabase`
 * 不做版本检查。读失败一律返回 0（宁可漏拦，也不能误拦让用户打不开）。
 */
actual fun readStoredDbVersion(): Int {
    val file = runCatching {
        ServiceLocator.appContext.getDatabasePath(AppDatabase.DB_NAME)
    }.getOrNull() ?: return 0
    if (!file.exists()) return 0
    return runCatching {
        android.database.sqlite.SQLiteDatabase.openDatabase(
            file.absolutePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            db.rawQuery("PRAGMA user_version", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
        }
    }.getOrDefault(0)
}

actual suspend fun <R> AppDatabase.runInDbTransaction(block: suspend () -> R): R =
    useWriterConnection { tx ->
        tx.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) { block() }
    }

actual suspend fun loadIconBitmap(fileName: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        IconStore.load(ServiceLocator.appContext, fileName)?.asImageBitmap()
    }

actual suspend fun loadAssetBitmap(name: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            ServiceLocator.appContext.assets.open(name).use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull()
    }

actual fun dynamicColorSchemeIfAvailable(dark: Boolean): ColorScheme? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val ctx = ServiceLocator.appContext
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else null

private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

actual fun createPreferencesDataStore(): DataStore<Preferences> =
    PreferenceDataStoreFactory.create(scope = prefsScope) {
        ServiceLocator.appContext.preferencesDataStoreFile("foldledger_settings")
    }

@Composable
actual fun ApplySystemBarsStyle(dark: Boolean) {
    val context = LocalContext.current
    SideEffect {
        // 状态栏/导航栏图标明暗由主题决定，配合 edge-to-edge
        val window = (context as? Activity)?.window ?: return@SideEffect
        val nav = WindowCompat.getInsetsController(window, window.decorView)
        nav.isAppearanceLightStatusBars = !dark
        // v13.9.2：导航栏对比 scrim 已关（MainActivity），这里只接管 Home 指示条的明暗，
        // 让它在浅色页上是深灰、深色页上是浅灰，始终看得清。
        nav.isAppearanceLightNavigationBars = !dark
    }
}

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
}

@Composable
actual fun PlatformClearDialogDim() {
    val view = LocalView.current
    // ⚠️ 必须在 Dialog 的内容里取 LocalView —— 这里的 view 才是对话框窗口自己的
    // DecorView，它的 parent 是 DialogWindowProvider。写在 GlassDialog 外层
    // 拿到的是 Activity 的 view，改了没用。
    androidx.compose.runtime.LaunchedEffect(view) {
        (view.parent as? DialogWindowProvider)?.window?.let { w ->
            w.setDimAmount(0f)
            // v16.9.1 直板机修复：Compose 的 Dialog 自建窗口默认 fit system windows，
            // 于是 Compose 侧读到的 ime insets 恒为 0 —— 弹层完全感知不到键盘，
            // 「取消 / 创建」被键盘压住后怎么都够不到（真机 400dp 复现）。
            // 关掉 fit 之后 ime / 状态栏 insets 才会上报，
            // GlassDialog 用 windowInsetsPadding(WindowInsets.safeDrawing) 收回安全区。
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
            // ⚠️ 这里**不能**用 ADJUST_RESIZE：系统一旦选择"自己把窗口缩小"，
            // ime insets 就不上报了（实测 400dp 机型 ime=0），Compose 侧依旧拿不到键盘高度。
            // 设成 NOTHING 让系统别动窗口，键盘高度通过 insets 交给我们自己排。
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        }
    }
}

/**
 * v16.9.1：Dialog 自建窗口里 Compose 的 ime insets 恒为 0，只能自己听。
 *
 * 用 `OnGlobalLayoutListener` + 只读的 `getRootWindowInsets`，
 * **不改写** Compose 自己的 insets listener（改写会连带把主界面的 insets 搞坏）。
 * 键盘弹起必然引起一次布局，所以这个回调足够灵敏。
 */
@Composable
actual fun rememberDialogSafeInsets(): DialogSafeInsets {
    val view = LocalView.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val topState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
    val bottomState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
    androidx.compose.runtime.DisposableEffect(view) {
        val observer = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            val ins = androidx.core.view.ViewCompat.getRootWindowInsets(view)
            if (ins != null) {
                topState.value =
                    ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
                val ime = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
                val nav =
                    ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
                bottomState.value = maxOf(ime, nav)
            }
        }
        view.viewTreeObserver.addOnGlobalLayoutListener(observer)
        onDispose { view.viewTreeObserver.removeOnGlobalLayoutListener(observer) }
    }
    return with(density) {
        DialogSafeInsets(topState.value.toDp(), bottomState.value.toDp())
    }
}

actual fun deleteIconFile(fileName: String) {
    // 只删自己上传的图片；预置 Emoji 没有文件可删
    runCatching { IconStore.remove(ServiceLocator.appContext, fileName) }
}

actual fun fileBackupSupported(): Boolean = true

actual fun autoBookkeepingSupported(): Boolean = true

/** 让系统目录选择器默认落在「下载」目录 —— 这是"傻瓜式"的关键一步 */
private val DOWNLOADS_HINT: Uri? = runCatching {
    Uri.parse("content://com.android.external.documents/document/primary%3ADownload")
}.getOrNull()

@Composable
actual fun BackupFolderGrantEffect(trigger: Boolean, backupVm: BackupViewModel) {
    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) backupVm.onFolderGranted(uri.toString()) else backupVm.onFolderPickCancelled()
    }
    LaunchedEffect(trigger) {
        if (trigger) folderLauncher.launch(DOWNLOADS_HINT)
    }
}

@Composable
actual fun ApplyHighRefreshRate() {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    LaunchedEffect(activity) {
        activity?.window?.let { FrameRate.apply(it, true) }
    }
}

/** 后台同步专用 Work 名（unique name） */
const val SYNC_WORK_NAME = "foldledger-sync"

actual fun scheduleBackgroundSync(enabled: Boolean) {
    val wm = WorkManager.getInstance(ServiceLocator.appContext)
    if (enabled) {
        wm.enqueueUniquePeriodicWork(
            SYNC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
        )
    } else {
        wm.cancelUniqueWork(SYNC_WORK_NAME)
    }
}
