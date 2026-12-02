package com.foldledger

import android.app.Application
import android.content.Context
import com.foldledger.data.db.AppDatabase
import com.foldledger.data.prefs.AppPreferences
import com.foldledger.data.repo.LedgerRepository
import com.foldledger.data.sync.SyncEngine
import com.foldledger.data.sync.SyncManager
import com.foldledger.platform.DbGuard
import com.foldledger.platform.DbTooNewException
import com.foldledger.platform.createAppDatabase
import com.foldledger.platform.createPreferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 极简依赖容器（Android 实现）。commonMain 的 [ServiceLocator] expect 声明
 * repository/preferences/db/init；这里额外持有 [appContext]（供 SAF / WorkManager /
 * 桌面组件等 Android 专属模块使用），并新增 [attach] 由 Application.onCreate 调用。
 */
actual object ServiceLocator {

    @Volatile
    private var initialized = false

    /**
     * 数据库由更高版本创建 → 本进程不再初始化任何依赖。
     * 置位后 [init] 直接返回，避免 WorkManager / 桌面组件（无 Activity 的进程）
     * 反复进来重新抛异常；UI 侧由 [DbGuard.tooNew] 决定显示提示页。
     */
    @Volatile
    private var dbBlocked = false

    private lateinit var _db: AppDatabase

    private lateinit var _repository: LedgerRepository

    private lateinit var _preferences: AppPreferences

    private lateinit var _syncManager: SyncManager

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 应用级 Context，供需要 ContentResolver / SAF 的模块使用 */
    lateinit var appContext: Context
        private set

    actual val repository: LedgerRepository get() = _repository

    actual val preferences: AppPreferences get() = _preferences

    actual val db: AppDatabase get() = _db

    actual val syncManager: SyncManager get() = _syncManager

    actual fun init() {
        if (initialized || dbBlocked) return
        synchronized(this) {
            if (initialized || dbBlocked) return
            _db = try {
                createAppDatabase()
            } catch (e: DbTooNewException) {
                // 装了旧版去开新库：不闪退，记下来让界面给提示（数据原样保留）。
                DbGuard.tooNew = e
                dbBlocked = true
                return
            }
            _repository = LedgerRepository(_db)
            _preferences = AppPreferences(createPreferencesDataStore())
            _syncManager = SyncManager(_repository, _preferences, SyncEngine(_db), syncScope)
            // 异步恢复同步状态（prefs 是异步 DataStore）
            syncScope.launch { _syncManager.initFromPrefs() }
            initialized = true
        }
    }

    fun attach(context: Context) {
        appContext = context.applicationContext
    }
}

class FoldLedgerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ServiceLocator.attach(this)
        ServiceLocator.init()
    }
}
