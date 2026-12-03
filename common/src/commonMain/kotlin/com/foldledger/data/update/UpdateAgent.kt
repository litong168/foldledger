package com.foldledger.data.update

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.foldledger.ServiceLocator
import com.foldledger.data.prefs.AppPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * 自动更新编排器（v16.15，双端共享）。
 *
 * ### 更新检测时机
 * 1. **冷启动**：进程起来约 8 秒后（首帧/DB 就绪后）检查一次 —— 完全退出再开就查，
 *    不受「距上次检查 6 小时」节流限制（用户预期"每次打开都能拿到新版"）；
 * 2. **运行期间**：每 6 小时再查一次。进程被杀自然停，下次冷启动接上。
 *
 * 两条路径都尊重「自动检查更新」开关（默认开）；设置页手动「检查更新」不受开关影响。
 *
 * ### 下载与安装流程
 * 检测到新版本 → **后台静默预下载**（复用 [UpdateManager.downloadAndVerify] 的
 * 三级换源 + 速率闸 + size/SHA256 校验）→ 就绪后**适当时机提醒安装**：
 * 记账浮层正在输入时不打扰，等浮层关闭再弹；用户可「稍后提醒」（本会话不再弹，
 * 下次冷启动预下载就绪后会再提醒一次）。「退出并安装」调用平台注入的安装动作
 * （桌面：起 setup 后退出本进程；手机：拉系统安装界面）。
 *
 * ### 异常处理
 * - 检查失败（网络/解析）：静默，下个周期再试，不弹错误；
 * - 下载失败 / 校验失败（半成品已删）：状态记 Failed，下个周期自动重试；
 * - 同版本已下载过（size+sha 匹配）：跳过下载直接就绪，进程重启不重复下；
 * - 用户「跳过此版本」：[UpdateManager] 的 evaluate 静默处理，不再预下载；
 * - 手动下载（设置页「立即更新」）前调用 [pauseAuto]，避免与预下载抢同一个目标文件。
 */
object UpdateAgent {

    /** 自动更新的可见状态（UI 用 mutableStateOf 直接读） */
    sealed class State {
        /** 还没有发现更新 / 检查后无更新 */
        object Idle : State()

        object Checking : State()

        /** 预下载进行中 */
        data class Downloading(val done: Long, val total: Long) : State()

        /** 预下载完成并校验通过，等安装 */
        data class Ready(val info: UpdateManager.Available, val file: File) : State()

        /** 预下载失败（下次周期自动重试） */
        data class Failed(val error: String) : State()
    }

    val state: MutableState<State> = mutableStateOf(State.Idle)

    /**
     * 是否弹「更新已就绪」提醒。Ready 后置 true；用户「稍后提醒」置 false。
     * 只弹一次/版本/会话 —— 冷启动重新预下载就绪后才再给一次机会。
     */
    var promptPending by mutableStateOf(false)

    /** 本次会话里被「稍后提醒」的版本号（该版本不再自动弹） */
    var promptDeferredVersion by mutableStateOf(-1)

    /** 共享的更新管理器（设置页手动检查/下载也用这一个，busy 互斥） */
    val manager: UpdateManager by lazy { UpdateManager(ServiceLocator.preferences) }

    private val prefs: AppPreferences get() = ServiceLocator.preferences

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var platform: String = ""
    private var downloadDir: File = File(".")
    private var installAction: (File) -> Unit = {}

    /** 「立即更新」按钮文案由 UI 按平台选（桌面：退出并安装；手机：立即安装） */
    var isDesktop: Boolean = false

    private var started = false
    private var autoJob: Job? = null

    /** 冷启动检查延迟：等首帧 + DB/偏好流就绪再查，避免和启动路径抢网络/主线程 */
    private const val COLD_START_DELAY_MS = 8_000L

    /** 运行期间的复查间隔（同时也是节流口径） */
    private const val PERIODIC_INTERVAL_MS = 6 * 3600_000L

    /**
     * 启动自动更新。双端入口各调一次（幂等）。
     *
     * @param platform "android" / "windows"
     * @param downloadDir 预下载目录（手机 = files/updates；桌面 = ~/.foldledger/updates）
     * @param installAction 平台安装动作：桌面起 setup 并退出；手机拉系统安装界面
     */
    fun start(
        platform: String,
        downloadDir: File,
        isDesktop: Boolean = false,
        installAction: (File) -> Unit
    ) {
        if (started) return
        started = true
        this.platform = platform
        this.downloadDir = downloadDir
        this.isDesktop = isDesktop
        this.installAction = installAction
        // 1) 冷启动：延迟检查 + 预下载
        launchAutoCheck(delayMs = COLD_START_DELAY_MS)
        // 2) 运行期：周期复查 + 预下载（进程存活多久跑多久）。
        // 也走 launchAutoCheck：预下载挂在 autoJob 上，手动「立即更新」才能 pauseAuto 让路
        scope.launch {
            while (isActive) {
                delay(PERIODIC_INTERVAL_MS)
                launchAutoCheck()
            }
        }
    }

    /** 起一次可取消的自动检查（冷启动与手动让路都走这里） */
    private fun launchAutoCheck(delayMs: Long = 0L) {
        autoJob = scope.launch {
            if (delayMs > 0) delay(delayMs)
            runCheck()
        }
    }

    /**
     * 检查 + 预下载一次（自动路径）。
     *
     * 与手动「检查更新」的区别：这里尊重「自动检查更新」开关；开关关了直接返回。
     * 6 小时节流由本编排器的调用节奏保证（冷启动必查 + 每 6 小时一查），
     * 所以传 force=true 绕过 [UpdateManager] 内部的节流，避免两层节流互相卡。
     */
    suspend fun runCheck() {
        if (platform.isEmpty()) return
        if (state.value is State.Downloading) return
        if (state.value is State.Ready) return // 已就绪：等安装，不重复检查/下载
        try {
            if (!prefs.settings.first().autoCheckUpdate) return
        } catch (_: Exception) {
            return
        }
        state.value = State.Checking
        val has = try {
            manager.check(platform = platform, force = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        val info = manager.available
        if (!has || info == null) {
            if (state.value is State.Checking) state.value = State.Idle
            return
        }
        // 跳过此版本：evaluate 已让 check 返回 false，这里只是兜底
        autoDownload(info)
    }

    /** 后台预下载并校验；完成置 [State.Ready] 并挂起就绪提醒 */
    private suspend fun autoDownload(info: UpdateManager.Available) {
        downloadDir.mkdirs()
        val dest = File(downloadDir, info.asset.name)
        try {
            // 同版本已下载过（断点重启/上次会话留下的）：直接就绪，绝不重复下
            if (manager.fileValid(dest, info.asset)) {
                becomeReady(info, dest)
                return
            }
            state.value = State.Downloading(0L, -1L)
            val file = manager.downloadAndVerify(downloadDir) { done, total ->
                if (state.value is State.Downloading) {
                    state.value = State.Downloading(done, total)
                }
            }
            becomeReady(info, file)
        } catch (e: CancellationException) {
            if (state.value is State.Downloading) state.value = State.Idle
            throw e
        } catch (e: Exception) {
            // 失败不打扰用户：记状态，下个周期自动重试
            state.value = State.Failed(e.message ?: e::class.simpleName ?: "下载失败")
        }
    }

    private fun becomeReady(info: UpdateManager.Available, file: File) {
        state.value = State.Ready(info, file)
        // 本次会话没被「稍后提醒」过这个版本才弹
        promptPending = promptDeferredVersion != info.versionCode
    }

    /** 「稍后提醒」：本会话不再自动弹这个版本 */
    fun deferPrompt() {
        val st = state.value
        if (st is State.Ready) {
            promptDeferredVersion = st.info.versionCode
        }
        promptPending = false
    }

    /** 立即安装（「退出并安装」/「立即安装」按钮） */
    fun installNow() {
        val st = state.value
        if (st !is State.Ready) return
        try {
            installAction(st.file)
        } catch (_: Exception) {
            state.value = State.Failed("无法启动安装")
        }
    }

    /**
     * 手动下载前调用：取消自动预下载，让它让出目标文件。
     * 设置页「立即更新」与预下载共用同一个 [UpdateManager]（busy 互斥），
     * 但预下载可能在慢速硬磨阶段，先取消协程再手动下最干净。
     */
    fun pauseAuto() {
        autoJob?.cancel()
        autoJob = null
    }
}
