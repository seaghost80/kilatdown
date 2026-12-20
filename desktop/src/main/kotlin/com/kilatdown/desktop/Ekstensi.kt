// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import java.io.File
import java.util.zip.ZipInputStream

/**
 * Ekstensi browser yang dibundel di dalam app (resource `kilatdown-ekstensi.zip`).
 *
 * Diekstrak ke folder tetap `<data>/ekstensi-browser` supaya pengguna cukup sekali
 * memasangnya lewat "Load unpacked"; setelah app diperbarui, isi folder ikut diperbarui
 * dan browser memuat versi baru saat dibuka ulang (atau tombol muat ulang di halaman ekstensi).
 */
object Ekstensi {
    val folder: File get() = File(Folder.data, "ekstensi-browser")
    private val penanda get() = File(folder, ".versi-app")

    /** Pastikan isi folder sesuai versi app ini. Mengembalikan folder, atau null bila resource tidak ada. */
    @Synchronized fun siapkan(versi: String): File? {
        if (penanda.isFile && penanda.readText() == versi && File(folder, "manifest.json").isFile) return folder
        val res = Ekstensi::class.java.getResourceAsStream("/kilatdown-ekstensi.zip") ?: return null
        val tmp = File(Folder.data, "ekstensi-browser.tmp")
        tmp.deleteRecursively(); tmp.mkdirs()
        val akar = tmp.canonicalFile
        ZipInputStream(res).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val tujuan = File(tmp, e.name).canonicalFile
                // tolak entri yang keluar dari folder (zip slip)
                if (!tujuan.path.startsWith(akar.path + File.separator)) continue
                if (e.isDirectory) tujuan.mkdirs()
                else { tujuan.parentFile.mkdirs(); tujuan.outputStream().use { zip.copyTo(it) } }
            }
        }
        File(tmp, ".versi-app").writeText(versi)
        // ganti isi folder lama tanpa memindahkan folder itu sendiri (jalurnya diingat browser)
        folder.mkdirs()
        folder.listFiles()?.forEach { it.deleteRecursively() }
        tmp.listFiles()?.forEach { it.copyRecursively(File(folder, it.name), overwrite = true) }
        tmp.deleteRecursively()
        return folder
    }
}
