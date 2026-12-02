package com.foldledger.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext

/**
 * 更新用的传输层：取远端 update-manifest.json + 流式下载安装包。
 *
 * 双端都是 JVM 目标，用 java.net.HttpURLConnection（零新增依赖，与 SyncHttp 一致）。
 * 请求统一带 User-Agent（GitHub API 不带会 403，Gitee 也认这个头）。
 *
 * ⚠️ 国内到 GitHub（api.github.com / release-assets.githubusercontent.com）**又慢又不稳**：
 * 检查更新常要十几秒甚至超时，下载实测 6~23KB/s。所以 **v16.9.2 起 Gitee 为主源**，
 * GitHub 只在 Gitee 拿不到清单时兜底；[RETRIES] 次重试 + 短退避对两边都保留。
 */
object UpdateHttp {

    /**
     * **主源**：Gitee 仓库里 `release/update-manifest.json` 的 raw 直链。
     *
     * 为什么不走 Gitee API：Release 附件 API 需要鉴权且对小文件限流，raw 直链更简单稳。
     * 发版脚本会把 manifest 覆盖到这个固定路径；清单里的资产 `url` 指向 Gitee Release 附件
     * （大文件走 raw 会被强制登录，附件不用）。
     */
    const val GITEE_MANIFEST_URL =
        "https://gitee.com/litong168/foldledger/raw/master/release/update-manifest.json"

    /** 兜底源：GitHub Releases API（带完整 assets 列表）。 */
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/litong168/foldledger/releases/latest"

    /** Gitee 资产直链（manifest 里的 name 若是固定名，可直接拼；否则用 manifest 的 url 字段） */
    fun giteeAssetUrl(name: String): String =
        "https://gitee.com/litong168/foldledger/raw/master/release/$name"

    private const val UA = "DripLedger-Updater/1.0"
    private const val RETRIES = 4

    /**
     * 主源（Gitee）用的短超时：国内正常 1 秒内返回，超过 8 秒基本就是被墙/抽风，
     * 与其让用户干等 15s×4 次，不如早点回退 GitHub。重试也减到 2 次。
     */
    const val FAST_CONNECT_MS = 8_000
    const val FAST_READ_MS = 20_000
    const val FAST_RETRIES = 2

    /** GET 一段文本（JSON）。非 2xx 抛异常。带重试。 */
    suspend fun get(
        url: String,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 45_000,
        retries: Int = RETRIES
    ): String = withContext(Dispatchers.IO) {
        retry("GET", retries) { getOnce(url, connectTimeoutMs, readTimeoutMs) }
    }

    private fun getOnce(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw UpdateHttpException(code, text)
            return text
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 下载文件到 [dest]（先写 .part，成功后 rename；失败留 .part 供重试）。
     *
     * 重试策略：每次从头重下并覆盖 .part（不做 Range 续传 —— 该下载域对 Range 支持不稳，
     * 且重定向后的签名 URL 每次都变，续传反而更容易拿到拼接坏包）。大文件下载慢，
     * 只有连接类瞬时错误才重试；"下载不完整"这类已传了一部分的失败也重试（从头）。
     *
     * [detectSlow] = true 时挂 [DownloadSpeedGate]：速率长期低于阈值抛 [UpdateTooSlowException]
     * （不重试，交给上层换源），读超时也收紧到 45s；取消（用户点「取消下载」）会立刻中断并删 .part。
     */
    suspend fun download(
        url: String,
        dest: File,
        detectSlow: Boolean = false,
        onProgress: ((Long, Long) -> Unit)? = null
    ): File = withContext(Dispatchers.IO) {
        retry("下载") { downloadOnce(url, dest, detectSlow, onProgress) }
    }

    private suspend fun downloadOnce(
        url: String,
        dest: File,
        detectSlow: Boolean,
        onProgress: ((Long, Long) -> Unit)?
    ): File {
        dest.parentFile?.mkdirs()
        val part = File(dest.absolutePath + ".part")
        val conn = URL(url).openConnection() as HttpURLConnection
        // 取消时从别的线程 disconnect，让阻塞中的 read() 立刻抛错退出，不必等读超时
        val cancelHook = coroutineContext[Job]?.invokeOnCompletion { conn.disconnect() }
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 20_000
            // 下安装包很慢（国内约 23KB/s，94MB 可能 >1 小时），读超时要足够长；
            // 带速率闸时收紧，好让"完全卡死"更快暴露出来
            conn.readTimeout = if (detectSlow) 45_000 else 300_000
            conn.setRequestProperty("User-Agent", UA)
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                throw UpdateHttpException(code, err)
            }
            val total = conn.contentLengthLong
            var downloaded = 0L
            val gate = if (detectSlow) DownloadSpeedGate() else null
            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        onProgress?.invoke(downloaded, total)
                        val slow = gate?.onBytes(n.toLong(), System.currentTimeMillis())
                        if (slow != null) throw UpdateTooSlowException(slow)
                    }
                }
            }
            if (total > 0 && downloaded != total) {
                throw UpdateHttpException(-1, "下载不完整：$downloaded/$total")
            }
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
            return dest
        } catch (e: Throwable) {
            // 过慢/取消都放弃这份半成品，避免下次误用或白占空间
            if (e is UpdateTooSlowException || e is CancellationException) part.delete()
            throw e
        } finally {
            cancelHook?.dispose()
            conn.disconnect()
        }
    }

    /**
     * 瞬时网络错误重试（指数退避：0.4s / 0.8s / 1.6s）。4xx（除 429）不重试，
     * 过慢不重试（换源更有意义），取消直接向上抛。
     */
    private suspend fun <T> retry(label: String, attempts: Int = RETRIES, block: suspend () -> T): T {
        var last: Exception? = null
        for (attempt in 0 until attempts) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 取消可能表现为 IO 异常（disconnect 打断 read），这里先确认协程是否还活着
                coroutineContext.ensureActive()
                last = e
                val noRetry = e is UpdateTooSlowException ||
                    (e is UpdateHttpException && e.code in 400..499 && e.code != 429)
                if (noRetry || attempt == attempts - 1) break
                delay(400L * (1 shl attempt))
            }
        }
        throw last ?: IllegalStateException("$label 失败")
    }

    /** 计算文件 SHA-256（小写十六进制） */
    suspend fun sha256(file: File): String = withContext(Dispatchers.IO) {
        val md = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        UpdateChecker.hex(md.digest())
    }
}

class UpdateHttpException(val code: Int, body: String) :
    Exception("HTTP $code：${body.take(200)}")
