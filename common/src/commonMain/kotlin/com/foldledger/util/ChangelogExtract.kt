package com.foldledger.util

/**
 * 从 CHANGELOG.md 提取指定版本的更新日志（v16.15）。
 *
 * 发版脚本（publish_github_release.sh / publish_gitee_mirror.sh）用它生成
 * update-manifest.json 的 `notes` 与 Release body —— 客户端更新弹窗直接展示，
 * 用户能看懂这次到底更新了什么。
 *
 * 约定：
 * - 版本段标题形如 `## 16.15.0`（可带括号补充，如 `## 16.15.0（2026-12-03）`）；
 * - 段内容到下一个 `## ` 或文末；
 * - 输出**纯文本**：`**加粗**` 去星号，`- ` 列表转 `· `，反引号去掉
 *   （App 的更新弹窗当纯文本显示，不渲染 Markdown）。
 *
 * 找不到版本段抛 [IllegalArgumentException] —— 发版必须写更新日志，不让脚本蒙混过关。
 */
object ChangelogExtract {

    fun extract(changelog: String, version: String): String {
        val lines = changelog.replace("\r\n", "\n").split("\n")
        val heading = Regex("""^##\s+${Regex.escape(version)}(\s|（|$)""")
        val start = lines.indexOfFirst { heading.containsMatchIn(it) }
        if (start < 0) {
            throw IllegalArgumentException("CHANGELOG.md 里没有 v$version 的更新日志段（## $version）")
        }
        val body = ArrayList<String>()
        for (i in (start + 1) until lines.size) {
            val l = lines[i]
            if (l.startsWith("## ")) break
            body.add(l)
        }
        val text = body.joinToString("\n").trim()
        if (text.isEmpty()) {
            throw IllegalArgumentException("CHANGELOG.md 里 v$version 的更新日志段是空的")
        }
        return toPlainText(text)
    }

    /** Markdown 片段 → 弹窗可直接显示的纯文本 */
    fun toPlainText(md: String): String = md
        .replace("**", "")
        .replace("`", "")
        .lines()
        .joinToString("\n") { l ->
            val t = l.trimEnd()
            when {
                t.startsWith("- ") || t.startsWith("* ") -> "· " + t.drop(2)
                else -> t
            }
        }
        .trim()
}
