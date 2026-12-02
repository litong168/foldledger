package com.foldledger.platform

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * v16.9.4：跨版本降级防护。
 *
 * 背景：桌面 MSI 实测允许降级安装，旧版程序打开 schema 更低的库会直接闪退。
 * 这里验证"先读版本号再决定"这条路本身是可靠的 —— 读不出就返回 0（不拦），
 * 读得出就如实返回，绝不因为读失败把正常用户挡在门外。
 */
class DbVersionGuardTest {

    private val temps = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        temps.forEach { runCatching { it.delete() } }
        temps.clear()
    }

    private fun newDb(userVersion: Int?): File {
        val f = File.createTempFile("drip-ver-", ".db")
        temps += f
        val conn = BundledSQLiteDriver().open(f.absolutePath)
        try {
            if (userVersion != null) conn.execSQL("PRAGMA user_version = $userVersion")
        } finally {
            conn.close()
        }
        return f
    }

    @Test
    fun missingFileReadsAsZero() {
        // 首次安装：库还不存在 → 0，不能拦
        val missing = File(System.getProperty("java.io.tmpdir"), "drip-absent-${System.nanoTime()}.db")
        assertEquals(0, readDbVersionFromFile(missing.absolutePath))
    }

    @Test
    fun freshDatabaseReadsAsZero() {
        // 新建但没写过版本 → 0
        assertEquals(0, readDbVersionFromFile(newDb(null).absolutePath))
    }

    @Test
    fun readsWrittenUserVersion() {
        // 正常升级后的库（= 当前 schema）
        assertEquals(12, readDbVersionFromFile(newDb(12).absolutePath))
    }

    @Test
    fun readsFutureVersion() {
        // 未来版本写下的库：必须如实读出，上层才能拦住旧程序
        val v = readDbVersionFromFile(newDb(99).absolutePath)
        assertEquals(99, v)
        assertTrue(v > 12, "高版本库应被识别为需要拦截")
    }

    @Test
    fun corruptFileDoesNotThrow() {
        // 损坏文件 / 非 SQLite 内容：吞掉异常返回 0（宁可漏拦也不能误拦）
        val f = File.createTempFile("drip-bad-", ".db")
        temps += f
        f.writeText("not a sqlite database at all, just text padding to be safe ............")
        assertEquals(0, readDbVersionFromFile(f.absolutePath))
    }
}
