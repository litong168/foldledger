package com.foldledger.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 更新日志提取（v16.15）：发版脚本与 App 共用同一套约定，锁住格式兼容 */
class ChangelogExtractTest {

    private val sample = """
        # 更新日志

        ## 16.15.0（2026-12-03）

        - **自动检测更新**：启动后自动检查
        - 更新日志：弹窗展示本次更新内容

        ## 16.14.0

        - 账户对账
    """.trimIndent()

    @Test
    fun extractsOnlyRequestedVersion() {
        val text = ChangelogExtract.extract(sample, "16.15.0")
        assertEquals(
            "· 自动检测更新：启动后自动检查\n· 更新日志：弹窗展示本次更新内容",
            text
        )
    }

    @Test
    fun stripsMarkdownMarks() {
        // 弹窗当纯文本渲染：** 加粗、反引号都要清掉，列表转 ·
        val text = ChangelogExtract.toPlainText("- **加粗** 与 `代码`")
        assertEquals("· 加粗 与 代码", text)
    }

    @Test
    fun missingVersionFails() {
        // 发版必须写更新日志：缺段直接抛，不让脚本蒙混过关
        assertFailsWith<IllegalArgumentException> {
            ChangelogExtract.extract(sample, "9.9.9")
        }
    }

    @Test
    fun emptyBodyFails() {
        val md = "## 1.0.0\n\n## 1.1.0\n内容"
        assertFailsWith<IllegalArgumentException> {
            ChangelogExtract.extract(md, "1.0.0")
        }
    }
}
