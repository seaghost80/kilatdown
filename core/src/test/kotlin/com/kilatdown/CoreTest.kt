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
}
