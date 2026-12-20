// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.io.File
import java.io.RandomAccessFile

/**
 * Pembaca kontainer media murni-JVM (tanpa MediaExtractor) untuk platform desktop:
 * tebak mime dari byte awal, dan hitung trak video/audio sebuah MP4 dari box `hdlr`.
 */
object MediaSniff {
    /** "video/mp4", "audio/mp4", "video/webm", "audio/webm" atau null. */
    fun mimeOf(f: File, videoKind: Boolean): String? = runCatching {
        val head = ByteArray(16)
        val n = f.inputStream().use { it.read(head) }
        val kind = if (videoKind) "video" else "audio"
        when {
            n >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "$kind/mp4"
            n >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
                head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> "$kind/webm"
            else -> null
        }
    }.getOrNull()

    /** Jumlah trak (video, audio) di MP4: telusuri moov/trak/mdia/hdlr. */
    fun mp4Tracks(f: File): Pair<Int, Int> {
        var v = 0; var a = 0
        RandomAccessFile(f, "r").use { raf ->
            fun walk(start: Long, end: Long, depth: Int) {
                var pos = start
                while (pos + 8 <= end) {
                    raf.seek(pos)
                    var size = raf.readInt().toLong() and 0xFFFFFFFFL
                    val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.ISO_8859_1)
                    var hdr = 8L
                    if (size == 1L) { size = raf.readLong(); hdr = 16 }
                    if (size == 0L) size = end - pos
                    if (size < hdr) return
                    when (type) {
                        "moov", "trak", "mdia" -> if (depth < 4) walk(pos + hdr, pos + size, depth + 1)
                        "hdlr" -> {
                            raf.seek(pos + hdr + 8) // version/flags(4) + pre_defined(4)
                            when (ByteArray(4).also { raf.readFully(it) }.toString(Charsets.ISO_8859_1)) {
                                "vide" -> v++
                                "soun" -> a++
                            }
                        }
                    }
                    pos += size
                }
            }
            walk(0, raf.length(), 0)
        }
        return v to a
    }

    fun hasVideoAndAudio(f: File): Boolean = runCatching {
        val (v, a) = mp4Tracks(f); v >= 1 && a >= 1
    }.getOrDefault(false)
}
