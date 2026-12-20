// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI

/** Jembatan ke OS: buka berkas/folder/tautan dan papan klip. */
object Sistem {
    private fun jalankan(vararg cmd: String) = runCatching { ProcessBuilder(*cmd).start(); true }.getOrDefault(false)

    fun buka(f: File): Boolean {
        if (!f.exists()) return false
        if (Folder.isWindows) return runCatching { Desktop.getDesktop().open(f); true }.getOrDefault(false)
        return jalankan("xdg-open", f.absolutePath) ||
            runCatching { Desktop.getDesktop().open(f); true }.getOrDefault(false)
    }

    /** Buka folder tempat berkas berada (Windows: berkasnya ikut disorot). */
    fun tampilkanDiFolder(f: File): Boolean {
        if (Folder.isWindows && f.exists()) return jalankan("explorer.exe", "/select,", f.absolutePath)
        val dir = if (f.isDirectory) f else f.parentFile ?: return false
        dir.mkdirs()
        return buka(dir)
    }

    fun bukaTautan(url: String) {
        if (!Folder.isWindows && jalankan("xdg-open", url)) return
        runCatching { Desktop.getDesktop().browse(URI(url)) }
    }

    fun salin(teks: String) = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(teks), null)
    }

    fun bacaPapanKlip(): String? = runCatching {
        val cb = Toolkit.getDefaultToolkit().systemClipboard
        if (cb.isDataFlavorAvailable(DataFlavor.stringFlavor)) cb.getData(DataFlavor.stringFlavor) as String else null
    }.getOrNull()
}
