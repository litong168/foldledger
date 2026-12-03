package com.foldledger.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream

/** Android：SAF 选一张图（MIME 用 image/…），字节交给共享层压缩略图 */
@Composable
actual fun rememberReceiptPicker(onPicked: (ByteArray) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) onPicked(bytes)
        }
    }
    return remember { { launcher.launch("image/*") } }
}

/** 最长边 480、JPEG q65 —— 一张小票约 25~40KB，同步载荷扛得住 */
private const val THUMB_MAX_SIDE = 480
private const val THUMB_QUALITY = 65

actual fun encodeReceiptThumb(bytes: ByteArray): String? = runCatching {
    // 先只读尺寸，按 2 的幂降采样 —— 直接解一张 12MP 图再缩，手机会卡一下
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > THUMB_MAX_SIDE * 2) sample *= 2

    val decoded = BitmapFactory.decodeByteArray(
        bytes, 0, bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample }
    ) ?: return null

    val longest = maxOf(decoded.width, decoded.height)
    val scaled = if (longest > THUMB_MAX_SIDE) {
        val k = THUMB_MAX_SIDE.toFloat() / longest
        Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * k).toInt().coerceAtLeast(1),
            (decoded.height * k).toInt().coerceAtLeast(1),
            true
        )
    } else {
        decoded
    }

    val out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out)
    if (scaled !== decoded) scaled.recycle()
    decoded.recycle()
    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}.getOrNull()

actual fun decodeReceiptThumb(base64: String): ImageBitmap? = runCatching {
    val bytes = Base64.decode(base64, Base64.NO_WRAP)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()
