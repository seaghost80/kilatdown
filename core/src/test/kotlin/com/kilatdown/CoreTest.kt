// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.util.Calendar
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoreTest {
    @Test fun limiterTetapDiBatasDenganDelapanKoneksi() {
        Engine.Limiter.kbps = 512
        val total = AtomicLong()
        val selesai = System.currentTimeMillis() + 3000
        (1..8).map {
            thread {
                while (System.currentTimeMillis() < selesai) { Engine.Limiter.acquire(65536); total.addAndGet(65536) }
            }
        }.forEach { it.join() }
        Engine.Limiter.kbps = 0
        val kbps = total.get() / 1024.0 / 3.0
        // batas 512 KB/s; beri ruang semburan awal + potongan terakhir tiap koneksi
        assertTrue(kbps in 400.0..800.0, "laju $kbps KB/s")
    }

    @Test fun jadwalMingguanW1AdalahSenin() {
        val from = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 20, 12, 0) }.timeInMillis // Minggu
        val next = Jadwal.computeNext("W1 07:30", from)!!
        val c = Calendar.getInstance().apply { timeInMillis = next }
        assertEquals(Calendar.MONDAY, c.get(Calendar.DAY_OF_WEEK))
        assertEquals(21, c.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, c.get(Calendar.HOUR_OF_DAY))
        val min = Calendar.getInstance().apply { timeInMillis = Jadwal.computeNext("W7 07:30", from)!! }
        assertEquals(Calendar.SUNDAY, min.get(Calendar.DAY_OF_WEEK))
        assertEquals(27, min.get(Calendar.DAY_OF_MONTH)) // 07.30 hari ini sudah lewat
    }

    @Test fun penjagaMenolakLayarRumah() {
        assertTrue(Guard.isBlocked("https://layarrumah.stream/apa/saja"))
        assertTrue(Guard.isBlocked("https://x.layarrumah.stream/"))
        assertTrue(Guard.isBlocked("http://10.0.2.2:8090/stream/abc/langsung"))
        assertTrue(Guard.isBlocked("http://10.0.2.2:8090/stream/hls/abc/index.m3u8"))
        assertTrue(Guard.isBlocked("http://10.0.2.2:8090/api/unduhan/berkas/1"))
        assertFalse(Guard.isBlocked("https://example.com/stream/berkas.zip"))
        assertTrue(Guard.isBlockedResponseBody("{\"galat\":\"Perlu masuk dengan PIN\"}"))
    }

    @Test fun bilahJalurMembagiBerkasPerKoneksi() {
        val t = DownloadTask(url = "https://example.com/a.bin", fileName = "a.bin")
        val total = 80L shl 20
        t.totalSize = total
        assertTrue(t.planChunks(total, 8))
        assertEquals(null, t.laneProgress()) // belum dijalankan mesin: belum ada jalur
        t.lanes = 8
        // isi penuh semua chunk di seperdelapan pertama, setengah di jalur terakhir
        t.chunks.forEach { c ->
            when (t.laneOf(c)) { 0 -> c.done = c.length; 7 -> c.done = c.length / 2 }
        }
        val p = t.laneProgress()!!
        assertEquals(8, p.size)
        assertEquals(1f, p[0])
        assertTrue(p[7] in 0.45f..0.55f, "jalur 7 = ${p[7]}")
        assertTrue((1..6).all { p[it] == 0f })
        // bilah gabungan YouTube: video (t, 80 MB) + audio 20 MB yang sudah lengkap
        val induk = DownloadTask(url = "https://youtu.be/x", fileName = "")
        val bagV = LanePart(total).apply { sub = t }
        val bagA = LanePart(20L shl 20)
        induk.laneParts = listOf(bagV, bagA)
        val g0 = induk.laneProgress()!!
        assertEquals(8, g0.size)
        assertEquals(0f, g0[7]) // audio belum mulai: ujung bilah kosong
        bagA.complete = true
        val g = induk.laneProgress()!!
        assertEquals(1f, g[7]) // 100 MB / 8 = 12,5 MB per jalur; jalur 7 = 87,5..100 MB = audio penuh
        // jalur gabungan 0 = 0..12,5 MB; video jalur 0 terisi s/d chunk ~11,7 MB
        assertTrue(g[0] in 0.8f..1f, "jalur 0 = ${g[0]}")
        assertTrue(g[1] < 0.1f, "jalur 1 = ${g[1]}")
        // roundtrip JSON menyimpan jumlah jalur (bilah tetap terbagi saat dijeda)
        assertEquals(8, DownloadTask.fromJson(t.toJson()).lanes)
    }

    @Test fun progresSubUnduhTersimpanDanPulih() {
        val induk = DownloadTask(url = "https://youtu.be/x", fileName = "")
        val sub = DownloadTask(url = "https://cdn/v", fileName = "")
        sub.totalSize = 30L shl 20
        sub.planChunks(sub.totalSize, 4)
        sub.chunks[0].done = sub.chunks[0].length; sub.chunks[1].done = 12345
        induk.saveSubProgress("ytv", sub)
        // lewat JSON (persistensi Repo) lalu pulihkan ke sub baru
        val pulih = DownloadTask.fromJson(induk.toJson())
        val sub2 = DownloadTask(url = "https://cdn/v-baru", fileName = "")
        assertTrue(pulih.loadSubProgress("ytv", sub2))
        assertEquals(sub.totalSize, sub2.totalSize)
        assertEquals(sub.downloadedBytes, sub2.downloadedBytes)
        assertFalse(pulih.loadSubProgress("yta", DownloadTask(url = "a", fileName = "")))
    }

    @Test fun bahasaBawaanInggrisIndonesiaBilaSistemIndonesia() {
        assertTrue(I18n.isIndonesian(java.util.Locale.forLanguageTag("id-ID")))
        assertTrue(I18n.isIndonesian(java.util.Locale("in", "ID"))) // kode warisan Android lama
        assertFalse(I18n.isIndonesian(java.util.Locale.US))
        val asal = I18n.indonesian
        try {
            I18n.indonesian = false; assertEquals("Downloading audio", tr("Mengunduh audio", "Downloading audio"))
            I18n.indonesian = true; assertEquals("Mengunduh audio", tr("Mengunduh audio", "Downloading audio"))
        } finally { I18n.indonesian = asal }
    }
}
