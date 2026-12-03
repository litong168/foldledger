package com.foldledger.util

/**
 * 平台文件选择器读上来的一个待导入文件。
 *
 * 字节留在平台层读（Android SAF / 桌面 JFileChooser），共享层只认「名字 + 内容」，
 * 这样解析逻辑在 desktopTest 里也能直接跑。
 */
data class BillImportFile(val name: String, val bytes: ByteArray)
