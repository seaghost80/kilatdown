// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * Gabungkan file video-only + audio-only menjadi satu MP4 (fallback WebM) memakai
 * MediaMuxer Android — tanpa ffmpeg. Sekuensial per-track (valid untuk MediaMuxer).
 */
object Mux {
    data class Result(val outFile: File, val container: String)

    fun merge(video: File, audio: File, outDir: File, baseName: String): Result {
        // Tentukan urutan kontainer berdasarkan codec Track sumber yang benar-benar ada
        val vMime = mimeOf(video, true)
        val aMime = mimeOf(audio, false)
        val mp4Ok = mp4VideoOk(vMime) && mp4AudioOk(aMime)
        val webmOk = webmVideoOk(vMime) && webmAudioOk(aMime)
        val order = when {
            mp4Ok && webmOk -> listOf(
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to ".mp4",
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to ".webm")
            mp4Ok -> listOf(MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to ".mp4")
            webmOk -> listOf(MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to ".webm")
            else -> listOf(
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to ".mp4",
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to ".webm")
        }
        var lastErr: Exception? = null
        val vLen = video.length(); val aLen = audio.length()
        for ((fmt, ext) in order) {
            val out = File(outDir, "$baseName$ext")
            if (out.exists()) out.delete()
            try {
                doMerge(video, audio, out, fmt)
                logVerify(out)
                // Validasi: mux yang sehat harus menyerap hampir semua byte sampel masuk.
                // (Kasus csd-hilang menghasilkan trak kosong -> file jauh lebih kecil.)
                if (out.length() < (vLen + aLen) * 0.75) {
                    throw RuntimeException("hasil mux terlalu kecil (${out.length()} vs sumber ${vLen + aLen})")
                }
                return Result(out, ext.trimStart('.'))
            } catch (e: Exception) {
                lastErr = e
                runCatching { out.delete() }
            }
        }
        throw RuntimeException(
            "Codec tidak bisa dimux (${vMime ?: "?"} + ${aMime ?: "?"}): ${lastErr?.message}"
        )
    }

    internal fun mimeOf(f: File, videoKind: Boolean): String? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(f.absolutePath)
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith(if (videoKind) "video/" else "audio/")) return mime
            }
            null
        } catch (e: Exception) { null } finally { runCatching { ex.release() } }
    }

    private fun mp4VideoOk(m: String?) = m != null && (
        m.startsWith("video/mp4") || m.startsWith("video/avc") || m.startsWith("video/h264") ||
            m.startsWith("video/hevc") || m.startsWith("video/mp4v") || m.startsWith("video/av01"))
    private fun mp4AudioOk(m: String?) = m != null && (
        m.startsWith("audio/mp4") || m.startsWith("audio/aac") || m.startsWith("audio/mp4a") ||
            m.startsWith("audio/opus") || m.startsWith("audio/ac-3") || m.startsWith("audio/eac3"))
    private fun webmVideoOk(m: String?) = m != null && (
        m.startsWith("video/webm") || m.startsWith("video/x-matroska") || m.startsWith("video/vp8") ||
            m.startsWith("video/vp9") || m.startsWith("video/av01") || m.startsWith("video/av1"))
    private fun webmAudioOk(m: String?) = m != null && (
        m.startsWith("audio/webm") || m.startsWith("audio/opus") || m.startsWith("audio/vorbis") ||
            m.startsWith("audio/aac") || m.startsWith("audio/mp4"))

    private fun doMerge(video: File, audio: File, out: File, fmt: Int) {
        val ev = MediaExtractor()
        val ea = MediaExtractor()
        val mux = MediaMuxer(out.absolutePath, fmt)
        try {
            ev.setDataSource(video.absolutePath)
            ea.setDataSource(audio.absolutePath)
            val vi = pickTrack(ev, videoKind = true)
            val ai = pickTrack(ea, videoKind = false)
            if (vi < 0 || ai < 0) throw RuntimeException("Track video/audio tidak ditemukan")
            val iv = mux.addTrack(ev.getTrackFormat(vi))
            val ia = mux.addTrack(ea.getTrackFormat(ai))
            android.util.Log.i(
                "KilatDown",
                "mux src vcsd=${ev.getTrackFormat(vi).containsKey("csd-0")} " +
                    "acsd=${ea.getTrackFormat(ai).containsKey("csd-0")}"
            )
            mux.start()
            // Catatan eksperimen v0.5: urutan pump (video/ audio-dulu) TIDAK memengaruhi bug
            // "trak video hilang dari moov" pada stagefright muxer stack ini — csd lengkap,
            // sampel tertulis semua, namun output hanya berisi trak audio. Lanjutan v0.3c:
            // gabung manual level ISO-BMFF atau transcode MediaCodec.
            pump(ev, vi, mux, iv)
            pump(ea, ai, mux, ia)
            mux.stop()
        } finally {
            runCatching { mux.release() }
            runCatching { ev.release() }
            runCatching { ea.release() }
        }
    }

    private fun pickTrack(ex: MediaExtractor, videoKind: Boolean): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            val isVideo = mime.startsWith("video/")
            if (isVideo == videoKind) return i
        }
        return -1
    }

    /** Log isi file hasil mux: track, durasi, keberadaan csd — fakta diagnosis bug trak kosong. */
    private fun logVerify(f: File) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(f.absolutePath)
            for (i in 0 until ex.trackCount) {
                val fm = ex.getTrackFormat(i)
                android.util.Log.i(
                    "KilatDown",
                    "verify out track=$i mime=${fm.getString(MediaFormat.KEY_MIME)} " +
                        "dur=${fm.getLong(MediaFormat.KEY_DURATION, -1)} csd0=${fm.containsKey("csd-0")}"
                )
            }
        } catch (e: Exception) {
            android.util.Log.w("KilatDown", "logVerify gagal", e)
        } finally {
            runCatching { ex.release() }
        }
    }

    private fun pump(ex: MediaExtractor, track: Int, mux: MediaMuxer, muxTrack: Int) {
        val fmt = ex.getTrackFormat(track)
        ex.selectTrack(track)   // WAJIB sebelum readSampleData
        val cap = runCatching { fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }
            .getOrDefault(0).takeIf { it > 0 } ?: (1 shl 20)
        val buf = java.nio.ByteBuffer.allocate(cap)
        val info = MediaCodec.BufferInfo()
        var nSamples = 0L; var nBytes = 0L
        while (true) {
            val size = ex.readSampleData(buf, 0)
            if (size < 0) break
            if (size > 0) {
                // normalisasi jendela buffer: posisi wajib 0 agar writeSampleData menulis semua byte
                buf.clear()
                buf.limit(size)
                buf.position(0)
                info.set(0, size, ex.sampleTime, 0)
                mux.writeSampleData(muxTrack, buf, info)
                nSamples++; nBytes += size
            }
            buf.clear()
            if (!ex.advance()) break
        }
        runCatching { ex.unselectTrack(track) }
        android.util.Log.i("KilatDown", "mux track=$muxTrack mime=${fmt.getString(MediaFormat.KEY_MIME)} samples=$nSamples bytes=$nBytes")
    }
}
