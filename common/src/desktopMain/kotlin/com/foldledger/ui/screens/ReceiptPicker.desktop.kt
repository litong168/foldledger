package com.foldledger.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.foldledger.ui.l10n.t
import java.io.File
import java.util.Base64
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

/** 桌面：JFileChooser 选一张图 */
@Composable
actual fun rememberReceiptPicker(onPicked: (ByteArray) -> Unit): () -> Unit = remember {
    {
        val chooser = JFileChooser().apply {
            fileSelectionMode = JFileChooser.FILES_ONLY
            isMultiSelectionEnabled = false
            fileFilter = FileNameExtensionFilter(
                t("图片 (jpg / png / webp)"), "jpg", "jpeg", "png", "webp", "bmp"
            )
            isAcceptAllFileFilterUsed = true
        }
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            val file: File? = chooser.selectedFile
            if (file != null && file.isFile) {
                runCatching { file.readBytes() }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(onPicked)
            }
        }
    }
}

private const val THUMB_MAX_SIDE = 480
private const val THUMB_QUALITY = 65

actual fun encodeReceiptThumb(bytes: ByteArray): String? = runCatching {
    val img = Image.makeFromEncoded(bytes)
    val longest = maxOf(img.width, img.height)
    if (longest <= 0) return null
    val k = if (longest > THUMB_MAX_SIDE) THUMB_MAX_SIDE.toFloat() / longest else 1f
    val w = (img.width * k).toInt().coerceAtLeast(1)
    val h = (img.height * k).toInt().coerceAtLeast(1)

    val surface = Surface.makeRasterN32Premul(w, h)
    surface.canvas.drawImageRect(
        img,
        Rect.makeWH(img.width.toFloat(), img.height.toFloat()),
        Rect.makeWH(w.toFloat(), h.toFloat())
    )
    val data = surface.makeImageSnapshot()
        .encodeToData(EncodedImageFormat.JPEG, THUMB_QUALITY)
        ?: return null
    Base64.getEncoder().encodeToString(data.bytes)
}.getOrNull()

actual fun decodeReceiptThumb(base64: String): ImageBitmap? = runCatching {
    val bytes = Base64.getDecoder().decode(base64)
    Image.makeFromEncoded(bytes).toComposeImageBitmap()
}.getOrNull()
