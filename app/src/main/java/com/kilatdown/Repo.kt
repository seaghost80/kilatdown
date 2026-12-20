// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

/** In-memory task list + change notifications + settings. */
object Repo {
    private const val TAG = "KilatDown"

    /** Hapus file part sementara yatim: milik task tak dikenal ATAU task yang sudah tamat
     *  (DONE/CANCELED/ERROR tidak akan memakai part lagi); task aktif dilindungi. */
    fun sweepOrphanParts(context: android.content.Context) {
        try {
            val snap = synchronized(this) { tasks.map { it.id to it.status } }.toMap()
            val cutoff = System.currentTimeMillis() - 6 * 3600_000L
            context.filesDir?.listFiles()?.forEach { f ->
                val n = f.name
                if (!n.startsWith("part_") || !n.endsWith(".bin")) return@forEach
                val mid = n.removePrefix("part_").removeSuffix(".bin")
                // mid bisa uuid task biasa ATAU "prefix-taskId" untuk sub-stream merge
                val ownerId = if (mid.startsWith("ytv-") || mid.startsWith("yta-")) mid.substringAfter('-') else mid
                val st = snap[ownerId]
                val tamat = st == Status.DONE || st == Status.CANCELED || st == Status.ERROR
                val aktif = st == Status.QUEUED || st == Status.RUNNING || st == Status.PAUSED
                val hapus = if (tamat) true else if (!aktif) f.lastModified() < cutoff else false
                if (hapus) {
                    if (runCatching { f.delete() }.isSuccess) android.util.Log.i(TAG, "sweep orphan part: $n")
                }
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "sweepOrphanParts", e)
        }
    }
    private var loaded = false
    val tasks = mutableListOf<DownloadTask>()
    private val listeners = CopyOnWriteArrayList<(List<DownloadTask>) -> Unit>()
    private var lastPersist = 0L

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (!loaded) {
                tasks.addAll(TaskStore.load(context))
                loaded = true
            }
        }
    }

    fun find(id: String) = tasks.firstOrNull { it.id == id }

    fun add(context: Context, t: DownloadTask) {
        ensureLoaded(context)
        synchronized(this) { tasks.add(0, t) }
        persist(context, force = true)
    }

    fun remove(context: Context, id: String) {
        ensureLoaded(context)
        synchronized(this) { tasks.removeAll { it.id == id } }
        persist(context, force = true)
    }

    /** Called by engine callbacks; throttled disk writes, immediate on state changes. */
    fun touch(context: Context, force: Boolean) {
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        if (!force && now - lastPersist < 2000) { fire(); return }
        persist(context, force = true)
    }

    private fun persist(context: Context, force: Boolean) {
        synchronized(this) { TaskStore.save(context, tasks.toList()) }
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

    fun getMaxConn(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("num_connections", 8)

    fun setMaxConn(context: Context, n: Int) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("num_connections", n).apply()

    fun isIpv4Only(context: Context) =
        // Default true: mayoritas jaringan seluler/DC bermasalah pada IPv6; bisa dimatikan user
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("ipv4_only", true)

    /** Tema terang hanya bila dipilih pengguna; bawaannya gelap (sesuai logo). */
    fun isLightTheme(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("tema_terang", false)

    fun setLightTheme(context: Context, light: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("tema_terang", light).apply()
        applyTheme(context)
    }

    fun applyTheme(context: Context) = androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
        if (isLightTheme(context)) androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
        else androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
    )

    /** Berlaku setelah restart aplikasi (properti JVM dibaca sekali saat init). */
    fun setIpv4Only(context: Context, enabled: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("ipv4_only", enabled).apply()

    // --- batas kecepatan (0 = tanpa batas); berlaku live ke engine yang sedang jalan ---
    fun getSpeedLimitKbps(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("speed_limit_kbps", 0)

    fun setSpeedLimitKbps(context: Context, kbps: Int) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("speed_limit_kbps", kbps).apply()
}
