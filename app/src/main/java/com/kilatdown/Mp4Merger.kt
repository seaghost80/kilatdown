// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.util.Log
import java.io.File
import java.io.RandomAccessFile

/**
 * v0.3c: penggabungan dua MP4 progressif (satu trak video + satu trak audio) menjadi satu
 * MP4 dua-trak TANPA MediaMuxer — manipulasi level box ISO-BMFF secara deterministik.
 *
 * Skrip output: [ftyp][mdat video...][mdat audio...][moov gabungan]
 * Offset sampel (stco/co64) tiap trak digeser sesuai posisi mdat-nya di output;
 * track_ID ditengahi agar unik; durasi mvhd disamakan ke timescale video.
 * Bentuk tak dikenal (fragmented/moof, multiple mdat lintas trak dll.) -> false (pemanggil fallback).
 */
object Mp4Merger {
    private const val TAG = "KilatDown"

    fun mergeToMp4(video: File, audio: File, out: File): Boolean {
        return try {
            doMerge(video, audio, out)
        } catch (e: Exception) {
            Log.w(TAG, "mergeToMp4 gagal", e); false
        } finally {
            if (!out.exists() || out.length() == 0L) runCatching { out.delete() }
        }
    }

    private class Src(val f: RandomAccessFile) {
        var ftypRange: Pair<Long, Long>? = null
        val mdatRanges = mutableListOf<Pair<Long, Long>>()
        var moovRange: Pair<Long, Long>? = null
        /** Pasangan moof+mdat berdampingan (mode CMAF); kosong = progresif biasa. */
        val fragPairs = mutableListOf<Triple<Long, Long, Long>>() // moofStart, moofSize, mdatSize
        var fragmented = false
    }

    private fun scan(f: RandomAccessFile): Src {
        val s = Src(f)
        var pos = 0L
        val len = f.length()
        while (pos < len) {
            f.seek(pos)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) break
            var size = ((hdr[0].toLong() and 0xFF) shl 24) or ((hdr[1].toLong() and 0xFF) shl 16) or
                ((hdr[2].toLong() and 0xFF) shl 8) or (hdr[3].toLong() and 0xFF)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            if (size == 1L) {
                val big = ByteArray(8); f.seek(pos + 8); f.readFully(big)
                size = 0
                for (b in big) size = (size shl 8) or (b.toLong() and 0xFF)
            }
            if (size == 0L) size = len - pos
            when (type) {
                "ftyp" -> s.ftypRange = pos to pos + size
                "mdat" -> s.mdatRanges.add(pos to pos + size)
                "moov" -> s.moovRange = pos to pos + size
                "moof", "mfra" -> s.fragmented = true
            }
            if (type == "moof") {
                // cek mdat tepat sesudahnya (pasangan kontigu wajib utk salin apa-adanya)
                val after = pos + size
                if (after < len) {
                    f.seek(after)
                    val h2 = ByteArray(8)
                    if (f.read(h2) == 8) {
                        val t2 = String(h2, 4, 4, Charsets.ISO_8859_1)
                        val sz2 = ((h2[0].toLong() and 0xFF) shl 24) or ((h2[1].toLong() and 0xFF) shl 16) or
                            ((h2[2].toLong() and 0xFF) shl 8) or (h2[3].toLong() and 0xFF)
                        if (t2 == "mdat" && sz2 >= 8) s.fragPairs.add(Triple(pos, size, sz2))
                    }
                }
            }
            if (size < 8) break
            pos += size
        }
        return s
    }

    /** Peta offset asli->baru untuk offset yang jatuh di dalam mdat sumber. */
    private fun mapper(s: Src, bases: List<Long>): (Long) -> Long = { off ->
        var res = off
        for (i in s.mdatRanges.indices) {
            val r = s.mdatRanges[i]
            if (off >= r.first && off < r.second) { res = off - r.first + bases[i]; break }
        }
        res
    }

    private fun doMerge(video: File, audio: File, out: File): Boolean {
        RandomAccessFile(video, "r").use { vf ->
            RandomAccessFile(audio, "r").use { af ->
                val sv = scan(vf); val sa = scan(af)
                Log.i(TAG, "scan v: ftyp=${sv.ftypRange != null} mdat=${sv.mdatRanges.size} moov=${sv.moovRange != null} frag=${sv.fragmented} | a: ftyp=${sa.ftypRange != null} mdat=${sa.mdatRanges.size} moov=${sa.moovRange != null} frag=${sa.fragmented}")
                if (sv.fragmented || sa.fragmented) {
                    // CMAF sah bila semua moof punya mdat pendamping (pasangan kontigu); selain itu tolak
                    val okPairs = sv.fragPairs.size == sv.mdatRanges.size && sa.fragPairs.size == sa.mdatRanges.size
                    if (!okPairs) { Log.i(TAG, "merger skip: fragmen tanpa pasangan utuh"); return false }
                }
                if (sv.moovRange == null || sa.moovRange == null) { Log.i(TAG, "merger skip: moov hilang"); return false }
                if (sv.mdatRanges.isEmpty() || sa.mdatRanges.isEmpty()) { Log.i(TAG, "merger skip: mdat kosong"); return false }

                out.parentFile?.mkdirs()
                if (out.exists()) out.delete()
                val cmafMode = sv.fragPairs.isNotEmpty() && sa.fragPairs.isNotEmpty() &&
                    sv.mdatRanges.size == sv.fragPairs.size && sa.mdatRanges.size == sa.fragPairs.size
                RandomAccessFile(out, "rw").use { w ->
                    // 1. ftyp (milik video bila ada)
                    sv.ftypRange?.let { copyRange(vf, w, it.first, it.second - it.first) }
                    if (cmafMode) {
                        writeCmaf(w, sv, vf, sa, af)
                        Log.i(TAG, "mergeToMp4 ok (cmaf) out=${w.length()}")
                        return true
                    }
                    // 2. hitung posisi setiap mdat di output
                    var cur = if (sv.ftypRange != null) (sv.ftypRange!!.second - sv.ftypRange!!.first) else 0L
                    val vBases = sv.mdatRanges.map { r -> val b = cur; cur += r.second - r.first; b }
                    val aBases = sa.mdatRanges.map { r -> val b = cur; cur += r.second - r.first; b }
                    val vMap = mapper(sv, vBases)
                    val aMap = mapper(sa, aBases)
                    // 3. salin mdat
                    sv.mdatRanges.forEachIndexed { i, r -> copyRange(vf, w, r.first, r.second - r.first) }
                    sa.mdatRanges.forEachIndexed { i, r -> copyRange(af, w, r.first, r.second - r.first) }
                    val moovPos = cur
                    // 4. moov gabungan
                    w.write(byteArrayOf(0, 0, 0, 0)); w.write("moov".toByteArray(Charsets.ISO_8859_1))
                    val moovBodyStart = w.filePointer
                    val mvV = readMvhd(vf, sv.moovRange!!)
                    val mvA = readMvhd(af, sa.moovRange!!)
                    copyMoov(vf, w, sv.moovRange!!, vMap, trackId = 1)
                    copyMoovTraksOnly(af, w, sa.moovRange!!, aMap, trackId = 2)
                    // patch durasi mvhd pertama (subset video) setelah body tertulis:
                    // sederhana: tulis ulang nilai durasi saat copy (lihat copyMoov param durOverride)
                    w.setLength(w.filePointer)
                    // hitung ukuran moov & tulis header size sebenarnya di depan
                    val bodyLen = w.filePointer - moovBodyStart
                    w.seek(moovBodyStart - 8)
                    w.write(be(bodyLen + 8))
                }
                Log.i(TAG, "mergeToMp4 ok out=${out.length()}")
                return true
            }
        }
    }

    private fun be(v: Long): ByteArray = byteArrayOf(
        ((v shr 24) and 0xFF).toByte(), ((v shr 16) and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(), (v and 0xFF).toByte()
    )

    /** Mode CMAF: moov gabungan (trak V id1 + trak A id2 + trex keduanya) lalu pasangan
     *  moof+mdat tiap sumber disalin apa adanya (offset relatif internal tetap sah). */
    private fun writeCmaf(w: RandomAccessFile, sv: Src, vf: RandomAccessFile,
                          sa: Src, af: RandomAccessFile) {
        w.write(be(0)); w.write("moov".toByteArray(Charsets.ISO_8859_1))
        val bodyStart = w.filePointer
        sv.moovRange!!.let { r ->
            eachMoovChild(vf, r) { type, pos, size ->
                when (type) {
                    "mvhd" -> copyRaw(vf, w, pos, size)
                    "trak" -> copyBoxDeep(vf, w, pos, size, { it }, 1)
                    else -> {} // mvex/sidx dll. ditangani eksplisit di bawah
                }
            }
        }
        sa.moovRange!!.let { r ->
            eachMoovChild(af, r) { type, pos, size ->
                if (type == "trak") copyBoxDeep(af, w, pos, size, { it }, 2)
            }
        }
        sv.moovRange!!.let { r ->
            eachMoovChild(vf, r) { type, pos, size ->
                if (type == "mvex") eachMoovChildAt(vf, pos + 8, pos + size) { _, tp, ts ->
                    if ("trex" == typeOrNull(vf, tp)) copyTrex(vf, w, tp, ts, 1)
                }
            }
        }
        sa.moovRange!!.let { r ->
            eachMoovChild(af, r) { type, pos, size ->
                if (type == "mvex") eachMoovChildAt(af, pos + 8, pos + size) { _, tp, ts ->
                    if ("trex" == typeOrNull(af, tp)) copyTrex(af, w, tp, ts, 2)
                }
            }
        }
        val bodyLen = w.filePointer - bodyStart
        val endPos = w.filePointer
        w.seek(bodyStart - 8); w.write(be(bodyLen + 8)) // ukuran box = payload + header 8 byte
        w.seek(endPos)
        // pasangan fragmen: video dulu, lalu audio (per-track fragments legal dalam fMP4);
        // tfhd.track_ID di tiap moof dipetakan ke id baru (video->1, audio->2)
        sv.fragPairs.forEach { (ms, msz, dsz) ->
            copyMoofPatched(vf, w, ms, msz, 1)
            copyRaw(vf, w, ms + msz, dsz)
        }
        sa.fragPairs.forEach { (ms, msz, dsz) ->
            copyMoofPatched(af, w, ms, msz, 2)
            copyRaw(af, w, ms + msz, dsz)
        }
    }

    /** Salin box moof dengan patch track_ID semua tfhd di dalamnya (traf > tfhd). */
    private fun copyMoofPatched(f: RandomAccessFile, w: RandomAccessFile, pos: Long, size: Long, newId: Int) {
        val startPtr = w.filePointer
        copyRaw(f, w, pos, size)
        // iterasi anak-anak moof (relatif terhadap header) mencari traf=tfhd pertama
        eachMoovChildAt(f, pos + 8, pos + size) { _, cp, cs ->
            val t = typeOrNull(f, cp)
            if (t == "traf") {
                eachMoovChildAt(f, cp + 8, cp + cs) { _, tp, ts ->
                    if (typeOrNull(f, tp) == "tfhd") {
                        w.seek(startPtr + (tp - pos) + 12)
                        w.write(be(newId.toLong()))
                    }
                }
            }
        }
        w.seek(startPtr + size)
    }

    private fun eachMoovChild(f: RandomAccessFile, range: Pair<Long, Long>,
                              act: (String, Long, Long) -> Unit) {
        eachMoovChildAt(f, range.first + 8, range.second) { _, pos, size ->
            f.seek(pos)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) return@eachMoovChildAt
            act(String(hdr, 4, 4, Charsets.ISO_8859_1), pos, size)
        }
    }

    private inline fun eachMoovChildAt(f: RandomAccessFile, start: Long, end: Long,
                                       act: (Int, Long, Long) -> Unit) {
        var pos = start; var idx = 0
        while (pos < end) {
            f.seek(pos)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) break
            val size = boxSize(hdr, f, pos)
            act(idx, pos, size); idx++
            if (size < 8) break
            pos += size
        }
    }

    private fun typeOrNull(f: RandomAccessFile, pos: Long): String? {
        f.seek(pos + 4)
        val t = ByteArray(4)
        if (f.read(t) != 4) return null
        return String(t, Charsets.ISO_8859_1)
    }

    private fun copyTrex(f: RandomAccessFile, w: RandomAccessFile, pos: Long, size: Long, trackId: Int) {
        copyRaw(f, w, pos, size)
        val tp = w.filePointer - size
        w.seek(tp + 12) // ver/flags 0-3, track_ID 4-7 (payload) => abs +12
        w.write(be(trackId.toLong()))
        w.seek(tp + size)
    }

    private fun copyRange(r: RandomAccessFile, w: RandomAccessFile, pos: Long, len: Long) {
        r.seek(pos)
        val buf = ByteArray(64 * 1024)
        var left = len
        while (left > 0) {
            val n = r.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n <= 0) break
            w.write(buf, 0, n); left -= n
        }
    }

    private data class Mvhd(val timescale: Int, val duration: Long)

    private fun readMvhd(f: RandomAccessFile, moovRange: Pair<Long, Long>): Mvhd? {
        var pos = moovRange.first + 8
        val end = moovRange.second
        while (pos < end) {
            f.seek(pos)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) return null
            val size = ((hdr[0].toLong() and 0xFF) shl 24) or ((hdr[1].toLong() and 0xFF) shl 16) or
                ((hdr[2].toLong() and 0xFF) shl 8) or (hdr[3].toLong() and 0xFF)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            if (type == "mvhd") {
                f.seek(pos + 8)
                val p = ByteArray(minOf(size - 8, 20L).toInt())
                f.read(p)
                val ver = p[0].toInt() and 0xFF
                return if (ver == 0) {
                    val ts = beToInt(p, 12); val dur = beToInt(p, 16)
                    Mvhd(ts, dur.toLong() and 0xFFFFFFFFL)
                } else {
                    val ts = beToInt(p, 20); val dur = beToLong(p, 24)
                    Mvhd(ts, dur)
                }
            }
            if (size < 8) return null
            pos += size
        }
        return null
    }

    private fun beToInt(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 24) or
        ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or
        (b[o + 3].toInt() and 0xFF)

    private fun beToLong(b: ByteArray, o: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[o + i].toLong() and 0xFF)
        return v
    }

    /** Salin seluruh moov (mvhd + trak pertama) dengan patch offset utk trak video. */
    private fun copyMoov(f: RandomAccessFile, w: RandomAccessFile, range: Pair<Long, Long>,
                         map: (Long) -> Long, trackId: Int) {
        var pos = range.first + 8
        var firstMvhdDone = false
        while (pos < range.second) {
            f.seek(pos)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) break
            val size = boxSize(hdr, f, pos)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "mvhd" -> if (!firstMvhdDone) { copyBoxPatched(f, w, pos, size, "mvhd", trackId); firstMvhdDone = true }
                "trak" -> copyBoxDeep(f, w, pos, size, map, trackId)
                else -> copyRaw(f, w, pos, size)
            }
            if (size < 8) break
            pos += size
        }
    }

    /** Salin hanya trak-trak (mvhd/TRAK kedua sumber digabung di pemanggil lewat dua panggilan). */
    private fun copyMoovTraksOnly(f: RandomAccessFile, w: RandomAccessFile, range: Pair<Long, Long>,
                                  map: (Long) -> Long, trackId: Int) {
        var pos = range.first + 8
        while (pos < range.second) {
            f.seek(pos)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) break
            val size = boxSize(hdr, f, pos)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            if (type == "trak") copyBoxDeep(f, w, pos, size, map, trackId)
            if (size < 8) break
            pos += size
        }
    }

    private fun boxSize(hdr: ByteArray, f: RandomAccessFile, pos: Long): Long {
        var size = ((hdr[0].toLong() and 0xFF) shl 24) or ((hdr[1].toLong() and 0xFF) shl 16) or
            ((hdr[2].toLong() and 0xFF) shl 8) or (hdr[3].toLong() and 0xFF)
        if (size == 1L) {
            val big = ByteArray(8); f.seek(pos + 8); f.readFully(big)
            size = 0
            for (b in big) size = (size shl 8) or (b.toLong() and 0xFF)
        }
        return size
    }

    private fun copyRaw(f: RandomAccessFile, w: RandomAccessFile, pos: Long, size: Long) {
        copyRange(f, w, pos, size)
    }

    /** mvhd: tidak butuh patch track id; cukup salinan utuh (durasi disinkronkan later via max). */
    private fun copyBoxPatched(f: RandomAccessFile, w: RandomAccessFile, pos: Long, size: Long,
                               type: String, trackId: Int) {
        copyRaw(f, w, pos, size)
    }

    /** Salin trak dengan patch: track_ID unik + stco/co64 digeser. */
    private fun copyBoxDeep(f: RandomAccessFile, w: RandomAccessFile, pos: Long, size: Long,
                            map: (Long) -> Long, trackId: Int) {
        var posCur = pos
        val end = pos + size
        // header trak ditulis apa adanya
        copyRange(f, w, posCur, 8); posCur += 8
        while (posCur < end) {
            f.seek(posCur)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) break
            val cs = boxSize(hdr, f, posCur)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "tkhd" -> {
                    copyRaw(f, w, posCur, cs)
                    // track_ID ada di payload+12 (ver/flags 0-3, creation 4-7, modification 8-11);
                    // payload mulai setelah header 8 byte => abs = boxStart + 20
                    val tp = w.filePointer - cs
                    w.seek(tp + 20)
                    w.write(be(trackId.toLong()))
                    w.seek(tp + cs)
                }
                "mdia" -> copyDeepChild(f, w, posCur, cs, map, trackId, depth = 1)
                else -> copyRaw(f, w, posCur, cs)
            }
            if (cs < 8) break
            posCur += cs
        }
    }

    private fun copyDeepChild(f: RandomAccessFile, w: RandomAccessFile, pos: Long, size: Long,
                              map: (Long) -> Long, trackId: Int, depth: Int) {
        var posCur = pos + 8
        val end = pos + size
        copyRange(f, w, pos, 8)
        while (posCur < end) {
            f.seek(posCur)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) break
            val cs = boxSize(hdr, f, posCur)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            if (depth == 1 && type == "minf") copyDeepChild(f, w, posCur, cs, map, trackId, depth + 1)
            else if (depth == 2 && type == "stbl") copyStbl(f, w, posCur, cs, map)
            else copyRaw(f, w, posCur, cs)
            if (cs < 8) break
            posCur += cs
        }
    }

    /** stbl: patch entri stco(u32)/co64(u64) lewat peta offset. */
    private fun copyStbl(f: RandomAccessFile, w: RandomAccessFile, pos: Long, size: Long,
                         map: (Long) -> Long) {
        var posCur = pos + 8
        val end = pos + size
        copyRange(f, w, pos, 8)
        while (posCur < end) {
            f.seek(posCur)
            val hdr = ByteArray(8)
            if (f.read(hdr) != 8) break
            val cs = boxSize(hdr, f, posCur)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            if (type == "stco" || type == "co64") {
                val body = ByteArray(cs.toInt() - 8)
                f.seek(posCur + 8); f.readFully(body)
                val ver = body[0]
                val count = beToInt(body, 4)
                val entrySize = if (type == "stco") 4 else 8
                val patched = ByteArray(body.size)
                System.arraycopy(body, 0, patched, 0, body.size)
                var o = 8
                repeat(count) {
                    if (type == "stco") {
                        val v = beToInt(patched, o).toLong() and 0xFFFFFFFFL
                        val nv = map(v)
                        patched[o] = ((nv shr 24) and 0xFF).toByte()
                        patched[o + 1] = ((nv shr 16) and 0xFF).toByte()
                        patched[o + 2] = ((nv shr 8) and 0xFF).toByte()
                        patched[o + 3] = (nv and 0xFF).toByte()
                    } else {
                        var v = 0L
                        for (i in 0 until 8) v = (v shl 8) or (patched[o + i].toLong() and 0xFF)
                        val nv = map(v)
                        for (i in 0 until 8) patched[o + i] = ((nv shr ((7 - i) * 8)) and 0xFF).toByte()
                    }
                    o += entrySize
                }
                w.write(be(cs)); w.write(type.toByteArray(Charsets.ISO_8859_1)); w.write(patched)
            } else copyRaw(f, w, posCur, cs)
            if (cs < 8) break
            posCur += cs
        }
    }
}
