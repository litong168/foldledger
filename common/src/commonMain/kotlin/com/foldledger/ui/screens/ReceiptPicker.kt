package com.foldledger.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap

/**
 * 收据照片的平台能力（v16.11）。
 *
 * 三个函数就够了：选图、压成缩略图、把缩略图解码回可显示的位图。
 * 之所以不落文件：缩略图 base64 进 `transactions.photosJson`，
 * 同步和备份都天然带上，不需要另开二进制通道，也不会出现"换设备票全丢"。
 */

/** 选一张图（Android SAF / 桌面 JFileChooser），回调原始字节 */
@Composable
expect fun rememberReceiptPicker(onPicked: (ByteArray) -> Unit): () -> Unit

/**
 * 任意图片字节 → 缩略图 base64（最长边 480、JPEG q65）。
 * 解不出来（不是图片 / 损坏）返回 null，调用方按"没选上"处理。
 */
expect fun encodeReceiptThumb(bytes: ByteArray): String?

/** base64 → 可显示的位图；解不出来返回 null（UI 显示占位，不崩） */
expect fun decodeReceiptThumb(base64: String): ImageBitmap?
