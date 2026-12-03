package com.foldledger.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.foldledger.ui.l10n.t
import com.foldledger.util.BillImportFile
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/** 桌面文件选择：JFileChooser 多选，字节读出后交共享 VM。 */
@Composable
actual fun rememberBillFilePicker(onPicked: (files: List<BillImportFile>) -> Unit): () -> Unit =
    remember {
        val open: () -> Unit = {
            val chooser = JFileChooser().apply {
                fileSelectionMode = JFileChooser.FILES_ONLY
                isMultiSelectionEnabled = true
                fileFilter = FileNameExtensionFilter(t("账单文件 (xlsx / csv)"), "xlsx", "csv")
                isAcceptAllFileFilterUsed = true
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                val files = chooser.selectedFiles
                    ?.filter { it.isFile }
                    ?.map { BillImportFile(it.name, it.readBytes()) }
                    .orEmpty()
                if (files.isNotEmpty()) onPicked(files)
            }
        }
        open
    }
