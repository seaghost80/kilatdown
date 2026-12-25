// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import com.kilatdown.DownloadTask
import com.kilatdown.Engine
import com.kilatdown.Jadwal
import com.kilatdown.Repo
import com.kilatdown.Status
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pelayan antrian desktop (setara DownloadService Android, tanpa notifikasi foreground):
 * menjalankan tugas antre/terjadwal, melanjutkan tugas yang terputus karena app ditutup,
 * dan melahirkan tugas berulang ("D HH:mm" / "W<d> HH:mm").
 */
object Antrian {
    /** Dipanggil saat sebuah tugas selesai atau gagal (untuk notifikasi tray). */
    @Volatile var onFinished: ((DownloadTask) -> Unit)? = null

    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "kilat-antrian").apply { isDaemon = true } }

    fun mulai() {
        Repo.ensureLoaded()
        Repo.sweepOrphanParts()
        timer.scheduleWithFixedDelay({ runCatching { periksaUlang(); kick() } }, 0, 5, TimeUnit.SECONDS)
    }

    @Synchronized fun kick() {
        val now = System.currentTimeMillis()
        val snap = synchronized(Repo) { Repo.tasks.toList() }
        snap.filter {
            (it.status == Status.QUEUED || (it.status == Status.PAUSED && !it.userPaused)) &&
                (it.scheduleAt == null || it.scheduleAt!! <= now)
        }.forEach { t ->
            if (!Engine.isActive(t.id)) Engine.start(t, Repo.getMaxConn()) { ubah(it) }
        }
    }

    private fun ubah(t: DownloadTask) {
        Repo.touch(force = t.status != Status.RUNNING)
        if (t.status == Status.DONE || t.status == Status.ERROR) onFinished?.invoke(t)
    }

    private fun periksaUlang() {
        val now = System.currentTimeMillis()
        var touched = false
        synchronized(Repo) {
            val anak = mutableListOf<DownloadTask>()
            Repo.tasks.forEach { t ->
                val rule = t.repeatRule ?: return@forEach
                if (t.status == Status.DONE && t.nextRepeatAt == null) {
                    t.nextRepeatAt = Jadwal.computeNext(rule, now); touched = true
                } else if (t.nextRepeatAt != null && t.nextRepeatAt!! <= now) {
                    anak.add(DownloadTask(url = t.asal, fileName = "", quality = t.quality,
                        headers = t.headers, userAgent = t.userAgent, repeatRule = rule))
                    t.nextRepeatAt = Jadwal.computeNext(rule, now); touched = true
                }
            }
            if (anak.isNotEmpty()) Repo.tasks.addAll(0, anak)
        }
        if (touched) Repo.touch(force = true)
    }

    fun jedaSemua() {
        synchronized(Repo) { Repo.tasks.filter { it.status == Status.RUNNING || it.status == Status.QUEUED } }
            .forEach { it.userPaused = true; if (it.status == Status.QUEUED) it.status = Status.PAUSED }
        Engine.pauseAllRunning(pausedByUser = true)
        Repo.touch(force = true)
    }

    fun lanjutSemua() {
        synchronized(Repo) {
            Repo.tasks.filter { it.status != Status.DONE && it.status != Status.RUNNING }.forEach {
                it.status = Status.QUEUED; it.userPaused = false; it.error = null
            }
        }
        Repo.touch(force = true)
        kick()
    }

    fun adaYangJalan() = synchronized(Repo) { Repo.tasks.any { it.status == Status.RUNNING } }

    /** Saat keluar: jeda yang berjalan (bisa dilanjutkan saat app dibuka lagi) lalu simpan. */
    fun tutup() {
        val jalan = synchronized(Repo) { Repo.tasks.filter { it.status == Status.RUNNING } }
        Engine.pauseAllRunning(pausedByUser = true) // true = status PAUSED (false berarti BATAL)
        val batas = System.currentTimeMillis() + 3000
        while (jalan.any { Engine.isActive(it.id) } && System.currentTimeMillis() < batas) Thread.sleep(50)
        // yang masih RUNNING dianggap terputus -> dilanjutkan otomatis saat dibuka lagi
        jalan.forEach { if (it.status == Status.RUNNING || it.status == Status.PAUSED) { it.status = Status.PAUSED; it.userPaused = false } }
        // (userPaused=false: bukan jeda pengguna, jadi kick() melanjutkannya saat app dibuka lagi)
        Repo.touch(force = true)
    }
}
