// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.util.concurrent.CopyOnWriteArrayList

/** In-memory task list + change notifications + settings. */
object Repo {
    private const val TAG = "KilatDown"

    /** Hapus file part sementara yatim: milik task tak dikenal ATAU task yang sudah tamat
     *  (DONE/CANCELED/ERROR tidak akan memakai part lagi); task aktif dilindungi. */
    fun sweepOrphanParts() {
        try {
            val snap = synchronized(this) { tasks.map { it.id to it.status } }.toMap()
            val now = System.currentTimeMillis()
            val cutoff = now - 6 * 3600_000L
            val cutoffGagal = now - 3 * 24 * 3600_000L // unduhan GAGAL: sisa disimpan 3 hari untuk "Coba lagi"
            Kilat.platform.workDir.listFiles()?.forEach { f ->
                val n = f.name
                if (!n.startsWith("part_") || !n.endsWith(".bin")) return@forEach
                val mid = n.removePrefix("part_").removeSuffix(".bin")
                // mid bisa uuid task biasa ATAU "prefix-taskId" untuk sub-stream merge
                val ownerId = if (mid.startsWith("ytv-") || mid.startsWith("yta-")) mid.substringAfter('-') else mid
                val st = snap[ownerId]
                // dulu ERROR ikut "tamat" -> sisa unduhan gagal terhapus tiap layanan nyala,
                // sehingga "Coba lagi" selalu mulai dari nol
                val tamat = st == Status.DONE || st == Status.CANCELED
                val aktif = st == Status.QUEUED || st == Status.RUNNING || st == Status.PAUSED
                val hapus = when {
                    tamat -> true
                    st == Status.ERROR -> f.lastModified() < cutoffGagal
                    !aktif -> f.lastModified() < cutoff
                    else -> false
                }
                if (hapus) {
                    if (runCatching { f.delete() }.isSuccess) Log.i(TAG, "sweep orphan part: $n")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "sweepOrphanParts", e)
        }
    }
    private var loaded = false
    val tasks = mutableListOf<DownloadTask>()
    private val listeners = CopyOnWriteArrayList<(List<DownloadTask>) -> Unit>()
    private var lastPersist = 0L

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) {
                tasks.addAll(TaskStore.load())
                loaded = true
            }
        }
    }

    fun find(id: String) = tasks.firstOrNull { it.id == id }

    fun add(t: DownloadTask) {
        ensureLoaded()
        synchronized(this) { tasks.add(0, t) }
        persist(force = true)
    }

    fun remove(id: String) {
        ensureLoaded()
        val t = synchronized(this) {
            val found = tasks.firstOrNull { it.id == id }
            tasks.removeAll { it.id == id }
            found
        }
        // salinan berkas .torrent (workDir/torrents) ikut dihapus bersama task-nya
        if (t != null) {
            // bandingkan folder induk, bukan awalan "/torrents/": Windows memakai '\' (uji CI Windows 21 Des)
            runCatching {
                val dirT = java.io.File(Kilat.platform.workDir, "torrents").canonicalFile
                val f = java.io.File(t.url)
                if (f.isAbsolute && f.canonicalFile.parentFile == dirT) f.delete()
            }
        }
        persist(force = true)
    }

    /** Called by engine callbacks; throttled disk writes, immediate on state changes. */
    fun touch(force: Boolean) {
        ensureLoaded()
        val now = System.currentTimeMillis()
        if (!force && now - lastPersist < 2000) { fire(); return }
        persist(force = true)
    }

    private fun persist(force: Boolean) {
        synchronized(this) { TaskStore.save(tasks.toList()) }
        lastPersist = System.currentTimeMillis()
        fire()
    }

    fun addListener(l: (List<DownloadTask>) -> Unit) { listeners.add(l) }
    fun removeListener(l: (List<DownloadTask>) -> Unit) { listeners.remove(l) }

    private fun fire() {
        val snap = synchronized(this) { tasks.toList() }
        listeners.forEach { it(snap) }
    }

    // --- settings ---
    private const val PREFS = "kilatdown_settings"
    private val prefs get() = Kilat.platform.prefs(PREFS)

    fun getMaxConn() = prefs.getInt("num_connections", 8)
    fun setMaxConn(n: Int) = prefs.putInt("num_connections", n)

    // Default true: mayoritas jaringan seluler/DC bermasalah pada IPv6; bisa dimatikan user
    fun isIpv4Only() = prefs.getBoolean("ipv4_only", true)
    /** Berlaku setelah restart aplikasi (properti JVM dibaca sekali saat init). */
    fun setIpv4Only(enabled: Boolean) = prefs.putBoolean("ipv4_only", enabled)

    /** Tema terang hanya bila dipilih pengguna; bawaannya gelap (sesuai logo). */
    fun isLightTheme() = prefs.getBoolean("tema_terang", false)
    fun setLightTheme(light: Boolean) = prefs.putBoolean("tema_terang", light)

    // --- batas kecepatan (0 = tanpa batas); berlaku live ke engine yang sedang jalan ---
    fun getSpeedLimitKbps() = prefs.getInt("speed_limit_kbps", 0)
    fun setSpeedLimitKbps(kbps: Int) = prefs.putInt("speed_limit_kbps", kbps)
}
