// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Uji NYATA di internet — tidak ikut `:core:test` biasa. Jalan hanya bila
 * `KILAT_UJI_NYATA=<magnet, jalur .torrent, atau URL mis. Reels Instagram publik>` dan `KILAT_UJI_DIR=<folder>`.
 * Log mesin + progres ditulis ke `<folder>/nyata.log`. Gunakan konten legal/terbuka.
 */
class TorrentNyataTest {
    @Test fun unduhTorrentPublik() {
        val src = System.getenv("KILAT_UJI_NYATA") ?: return
        val dir = File(System.getenv("KILAT_UJI_DIR") ?: return).apply { mkdirs() }
        val menit = (System.getenv("KILAT_UJI_MENIT") ?: "20").toLong()
        val log = File(dir, "nyata.log")
        fun tulis(s: String) = synchronized(log) { log.appendText("${System.currentTimeMillis() / 1000} $s\n") }
        Kilat.platform = NyataPlatform(dir, ::tulis)
        SslV4.supported = false // seperti desktop: pin IPv4 hanya untuk soket Android
        YouTubeBridge.preferMp4 = true  // platform uji tanpa ffmpeg: pasangan MP4 untuk Mp4Merger
        Engine.Limiter.kbps = 0
        val task = DownloadTask(url = src, fileName = "", quality = System.getenv("KILAT_UJI_KUALITAS"))
        // KILAT_UJI_JEDA=0.3: jeda saat progres 30%, lalu lanjutkan (uji resume sungguhan)
        System.getenv("KILAT_UJI_JEDA")?.toFloatOrNull()?.let { ambang ->
            val jeda = CountDownLatch(1)
            Engine.start(task, 4) { t -> if (t.status != Status.RUNNING) jeda.countDown() }
            while (task.status == Status.RUNNING && task.progress() < ambang) Thread.sleep(100)
            tulis("JEDA di ${task.downloadedBytes}/${task.totalSize} (${task.phase})")
            Engine.stop(task.id, paused = true)
            jeda.await(2, TimeUnit.MINUTES)
            tulis("SESUDAH JEDA status=${task.status} subParts=${task.subParts?.take(80)} subV=${task.subVInfo}")
        }
        val latch = CountDownLatch(1)
        var terakhir = 0L
        Engine.start(task, 4) { t ->
            val now = System.currentTimeMillis()
            if (now - terakhir > 5000) {
                terakhir = now
                tulis("PROGRES ${t.status} ${t.fileName} ${t.downloadedBytes}/${t.totalSize} ${"%.0f".format(t.speedBps / 1024)} KB/s")
            }
            if (t.status == Status.DONE || t.status == Status.ERROR) latch.countDown()
        }
        val selesai = latch.await(menit, TimeUnit.MINUTES)
        tulis("AKHIR selesai=$selesai status=${task.status} err=${task.error} saved=${task.savedPath}")
        if (!selesai) Engine.stop(task.id, true)
        assertEquals(Status.DONE, task.status, task.error)
    }

    /** `KILAT_UJI_IG=1`: alamat CDN kedaluwarsa diambil ulang & alasan penolakan terbaca (Instagram sungguhan). */
    @Test fun instagramNyata() {
        System.getenv("KILAT_UJI_IG") ?: return
        val dir = File(System.getenv("KILAT_UJI_DIR") ?: return).apply { mkdirs() }
        val log = File(dir, "ig.log")
        fun tulis(s: String) = synchronized(log) { log.appendText("$s\n") }
        Kilat.platform = NyataPlatform(dir, ::tulis)
        SslV4.supported = false
        Engine.Limiter.kbps = 0
        fun jalankan(t: DownloadTask): DownloadTask {
            val l = CountDownLatch(1)
            Engine.start(t, 4) { if (it.status == Status.DONE || it.status == Status.ERROR) l.countDown() }
            l.await(60, TimeUnit.SECONDS)
            tulis("${t.status} err=${t.error} url=${t.url.take(60)} asal=${t.asal} saved=${t.savedPath}")
            return t
        }
        val basi = "https://scontent-cgk1-1.cdninstagram.com/o1/v/tidak-ada.mp4?oe=60000000"
        // tugas versi lama (tanpa tautan asli) dan tugas baru dengan isi carousel ke-2
        val lama = jalankan(DownloadTask(url = basi, fileName = "enbiggen - x [Cop84x6u7CP].mp4"))
        assertEquals(Status.DONE, lama.status, lama.error)
        val isi2 = jalankan(DownloadTask(url = basi, fileName = "x", sourceUrl = "https://www.instagram.com/p/BQ0eAlwhDrw/", sourceIndex = 1))
        assertEquals(Status.DONE, isi2.status, isi2.error)
        // ditolak server (bukan lewat waktu) juga diambil ulang
        val tolak = jalankan(DownloadTask(url = basi.substringBefore('?'), fileName = "x", sourceUrl = "https://www.instagram.com/reel/CDUMkliABpa/", sourceIndex = 0))
        assertEquals(Status.DONE, tolak.status, tolak.error)
        System.getenv("KILAT_UJI_IG_USIA")?.let { u ->
            val t = jalankan(DownloadTask(url = u, fileName = ""))
            assertEquals(Status.ERROR, t.status)
            assertEquals(InstagramBridge.alasan(400, "{\"title\":\"People under 25\"}"), t.error)
        }
    }
}

private class NyataPlatform(dir: File, val tulis: (String) -> Unit) : Platform {
    override val workDir: File = File(dir, "work").apply { mkdirs() }
    private val downloadsDir = File(dir, "downloads").apply { mkdirs() }
    private val prefsByName = HashMap<String, Prefs>()
    override fun prefs(name: String): Prefs = prefsByName.getOrPut(name) {
        object : Prefs {
            private val s = HashMap<String, String>()
            private val i = HashMap<String, Int>()
            private val b = HashMap<String, Boolean>()
            override fun getInt(key: String, def: Int) = i[key] ?: def
            override fun putInt(key: String, value: Int) { i[key] = value }
            override fun getBoolean(key: String, def: Boolean) = b[key] ?: def
            override fun putBoolean(key: String, value: Boolean) { b[key] = value }
            override fun getString(key: String, def: String?) = s[key] ?: def
            override fun putString(key: String, value: String?) { if (value == null) s.remove(key) else s[key] = value }
        }
    }
    override fun log(level: Char, msg: String, t: Throwable?) = tulis("$level $msg${t?.let { " :: $it" } ?: ""}")
    override fun exists(displayName: String) = File(downloadsDir, displayName).exists()
    override fun store(displayName: String, category: String, mime: String, source: File): String {
        val target = File(downloadsDir, displayName)
        source.renameTo(target) || run { source.copyTo(target, overwrite = true); source.delete() }
        return target.absolutePath
    }
    override fun storeTree(folderName: String, category: String, entries: List<TreeEntry>, source: File): String {
        val base = File(downloadsDir, folderName).apply { mkdirs() }
        RandomAccessFile(source, "r").use { raf ->
            for (e in entries) {
                val out = File(base, e.relPath.replace('/', File.separatorChar))
                out.parentFile?.mkdirs()
                raf.seek(e.offset)
                val buf = ByteArray(1 shl 20)
                out.outputStream().use { os ->
                    var left = e.length
                    while (left > 0) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n <= 0) break
                        os.write(buf, 0, n)
                        left -= n
                    }
                }
            }
        }
        source.delete()
        return base.absolutePath
    }
    // ffmpeg/ffprobe sungguhan (bila ada di PATH) supaya jalur gabung YouTube teruji apa adanya
    override fun mux(video: File, audio: File, outDir: File, baseName: String): MuxResult {
        val out = File(outDir, "$baseName.mkv")
        val p = ProcessBuilder("ffmpeg", "-nostdin", "-y", "-loglevel", "error", "-i", video.path, "-i", audio.path,
            "-map", "0:v", "-map", "1:a", "-c", "copy", out.path).redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0 || !out.exists()) throw RuntimeException("ffmpeg gagal: $log")
        return MuxResult(out, "mkv")
    }
    override fun mimeOf(f: File, videoKind: Boolean) = null
    override fun hasVideoAndAudio(f: File): Boolean = runCatching {
        val p = ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "stream=codec_type", "-of", "csv=p=0", f.path)
            .redirectErrorStream(true).start()
        val t = p.inputStream.bufferedReader().readText(); p.waitFor()
        t.contains("video") && t.contains("audio")
    }.getOrDefault(false)
    override fun onQueueChanged() {}
}
