package com.foldledger.util

import org.json.JSONArray

/**
 * 收据照片（v16.11）。
 *
 * 存的是**缩略图 base64**（最长边 480px、JPEG q65，约 20~40KB），不是原图文件。
 *
 * 为什么这么选（和"存文件路径"比）：
 * - 同步：走已有的行载荷，不用另开二进制通道，换设备/重装后台都能看到票；
 * - 备份：JSON 备份天然带上，不会出现"恢复了数据但票全丢了"；
 * - 代价：只能看小图。报销核对金额/单号够用，要看原图请直接翻相册。
 *
 * ⚠️ 绝不能走 [Tags.encode] —— 标签会 trim + 截断到 8 个字，base64 会被截成垃圾。
 */
object Receipts {

    /** 单笔最多几张（多了既撑同步载荷，也没人真看） */
    const val MAX_PHOTOS = 2

    fun encode(photos: List<String>): String {
        val clean = photos.filter { it.isNotBlank() }.take(MAX_PHOTOS)
        if (clean.isEmpty()) return ""
        val arr = JSONArray()
        clean.forEach { arr.put(it) }
        return arr.toString()
    }

    /** 解析失败一律当「没有收据」，绝不让一条坏数据把整笔流水读崩 */
    fun decode(json: String): List<String> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                arr.optString(i, "").takeIf { it.isNotBlank() }
            }.take(MAX_PHOTOS)
        }.getOrDefault(emptyList())
    }
}
