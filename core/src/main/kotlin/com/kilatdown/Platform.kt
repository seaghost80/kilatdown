// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.io.File

/**
 * Semua hal yang berbeda antara Android dan desktop. Mesin unduh (modul core) hanya
 * berbicara lewat antarmuka ini, sehingga Engine/Guard/YouTube/HLS yang sama dipakai
 * oleh aplikasi Android dan aplikasi Windows/Linux.
 */
interface Platform {
    /** Folder kerja privat untuk berkas part_*.bin dan hasil gabung sementara. */
    val workDir: File

    /** Folder salinan diagnosis (boleh null). */
    val debugDir: File? get() = null

    /** Penyimpanan kunci-nilai bernama (Android: SharedPreferences dengan nama yang sama). */
    fun prefs(name: String): Prefs

    fun log(level: Char, msg: String, t: Throwable? = null)

    /** Apakah nama berkas ini sudah ada di tempat simpan akhir (untuk penomoran "(1)"). */
    fun exists(displayName: String): Boolean

    /**
     * Pindahkan [source] ke tempat simpan akhir dengan nama [displayName] di folder [category].
     * Kembalikan URI/jalur yang tersimpan. [source] boleh dihapus/dipindah.
     */
    fun store(displayName: String, category: String, mime: String, source: File): String

    /** Simpan pohon torrent multi-file: potong [source] pada offset tiap entri ke
     *  [entries] di bawah folder [folderName] (folder [category]). Kembalikan jalur
     *  folder (desktop) atau jalur relatif MediaStore (Android); [source] dihapus. */
    fun storeTree(folderName: String, category: String, entries: List<TreeEntry>, source: File): String

    /** Nama akhir berkas yang tersimpan bila platform menggantinya sendiri (Android MediaStore: "x (1).zip"). */
    fun storedName(saved: String): String? = null

    /** Penggabung cadangan bila Mp4Merger menolak (Android: MediaMuxer; desktop: ffmpeg bila ada). */
    fun mux(video: File, audio: File, outDir: File, baseName: String): MuxResult

    /** Mime trak pertama sejenis (video/audio) di berkas media; null bila tak terbaca. */
    fun mimeOf(f: File, videoKind: Boolean): String?

    /** Hasil gabung dianggap sehat bila punya trak video dan audio. */
    fun hasVideoAndAudio(f: File): Boolean

    /** Ada tugas baru di antrian (mis. hasil rip playlist): pastikan pelayan antrian berjalan. */
    fun onQueueChanged()
}

data class MuxResult(val outFile: File, val container: String)

interface Prefs {
    fun getInt(key: String, def: Int): Int
    fun putInt(key: String, value: Int)
    fun getBoolean(key: String, def: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getString(key: String, def: String?): String?
    fun putString(key: String, value: String?)
}

/** Titik pasang platform; diisi sekali saat aplikasi mulai. */
object Kilat {
    @Volatile private var p: Platform? = null
    var platform: Platform
        get() = p ?: error("Kilat.platform belum dipasang")
        set(v) { p = v }
}

/** Log internal modul core (nama sengaja sama dengan android.util.Log agar kode lama tetap terbaca). */
internal object Log {
    fun i(tag: String, msg: String) = Kilat.platform.log('I', "$tag: $msg")
    fun w(tag: String, msg: String, t: Throwable? = null) = Kilat.platform.log('W', "$tag: $msg", t)
}
