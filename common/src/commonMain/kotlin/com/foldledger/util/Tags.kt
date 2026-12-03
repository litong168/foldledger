package com.foldledger.util

import org.json.JSONArray
import org.json.JSONObject

/**
 * 标签（v16.11）。
 *
 * 存在流水的 `tagsJson` 列里，是个字符串数组：`["出差","可报销"]`。
 *
 * 为什么不用独立「标签表」：
 * - 标签是流水的属性，跟着行一起同步 / 备份 / 删除，零额外同步顺序；
 * - 标签库可以直接从现有流水里**归纳**出来（[collect]），不需要用户先建库再打标签；
 * - 代价是改不了标签名（没有独立实体可改）—— 记账场景里改标签名远不如"随手打个标签"重要。
 *
 * 所有入口都走 [normalize]：去空白、去重、限制条数与长度，避免出现
 * `["出差"," 出差"]` 这种看着一样却筛不到的脏数据。
 */
object Tags {

    /** 单条流水最多几个标签 */
    const val MAX_PER_TXN = 5

    /** 单个标签最长几个字 */
    const val MAX_LEN = 8

    /**
     * 规整一批标签：去首尾空白、丢掉空串、按第一次出现的顺序去重、截断超长与超量。
     * 顺手去掉用户输入的 `#`（很多人习惯带井号）。
     */
    fun normalize(raw: List<String>): List<String> {
        val out = ArrayList<String>(raw.size)
        for (t in raw) {
            val v = t.trim().trimStart('#').trim().take(MAX_LEN)
            if (v.isEmpty()) continue
            if (out.any { it.equals(v, ignoreCase = true) }) continue
            out.add(v)
            if (out.size >= MAX_PER_TXN) break
        }
        return out
    }

    /** 一个输入框里打了「出差, 可报销」→ 拆成两条 */
    fun parseInput(text: String): List<String> =
        normalize(text.split(',', '，', '、', ' ', '/').filter { it.isNotBlank() })

    fun encode(tags: List<String>): String {
        if (tags.isEmpty()) return ""
        val arr = JSONArray()
        normalize(tags).forEach { arr.put(it) }
        return if (arr.length() == 0) "" else arr.toString()
    }

    /** 解析失败一律当「没有标签」——绝不因为一条坏数据让整笔流水读不出来 */
    fun decode(json: String): List<String> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                arr.optString(i, "").trim().takeIf { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * 从一批流水里归纳标签库，按使用次数从多到少。
     * 用于「记账时给几个常用标签点选」，不需要用户先维护一个标签库。
     */
    fun collect(allTagsJson: List<String>): List<Pair<String, Int>> {
        val counter = HashMap<String, Int>()
        allTagsJson.forEach { j ->
            decode(j).forEach { t -> counter[t] = (counter[t] ?: 0) + 1 }
        }
        return counter.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key to it.value }
    }

    /** 标签的 JSON 里是否含某个词（搜索用；不区分大小写） */
    fun contains(json: String, keyword: String): Boolean =
        decode(json).any { it.contains(keyword, ignoreCase = true) }
}
