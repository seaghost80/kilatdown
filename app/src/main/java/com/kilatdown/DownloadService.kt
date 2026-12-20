// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** Foreground service yang menahan proses saat unduhan berjalan + notifikasi progres. */
class DownloadService : Service() {

    companion object {
        private const val CHANNEL_ID = "kilatdown_dl"
        private const val NOTIF_ID = 100

        fun start(context: Context) {
            // Jangan mulai service sama sekali kalau tidak ada yang dikerjakan —
            // startForegroundService()WAJIB diikuti startForeground() dalam 5 detik,
            // kalau tidak sistem membunuh proses (ForegroundServiceDidNotStartInTime).
            Repo.ensureLoaded(context)
            val snap = synchronized(Repo) { Repo.tasks.toList() }
            val hasWork = snap.any { it.status == Status.RUNNING || it.status == Status.QUEUED ||
                (it.status == Status.PAUSED && !it.userPaused) }
            val hasRepeat = snap.any { it.repeatRule != null }
            if (!hasWork && !hasRepeat) return
            val i = Intent(context, DownloadService::class.java)
            // Repeat-only cukup plain start (tanpa kontrak foreground); ada unduhan aktif baru pakai sFS
            if (hasWork && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, DownloadService::class.java).setAction(ACTION_STOP))
        }

        const val ACTION_STOP = "com.kilatdown.STOP"
        const val ACTION_PAUSE_ALL = "com.kilatdown.PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.kilatdown.RESUME_ALL"

        private fun dispatch(context: Context, action: String) {
            val i = Intent(context, DownloadService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
        }
        fun pauseAll(context: Context) = dispatch(context, ACTION_PAUSE_ALL)
        fun resumeAll(context: Context) = dispatch(context, ACTION_RESUME_ALL)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        // Wake lock: ensure CPU stays awake so downloads keep flowing with screen off
        val pm = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "KilatDown:dl")
            .apply { setReferenceCounted(false); acquire(12L * 60 * 60 * 1000) } // max 12h safety
        Repo.sweepOrphanParts(this)
    }

    private val TAG = "KilatDown"
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    override fun onDestroy() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        Repo.ensureLoaded(this)
        checkRepeats() // bangunkan/evaluasi aturan berulang sebelum keputusan lanjut/berhenti
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                Engine.pauseAllRunning(pausedByUser = true)
                Repo.touch(this, force = true)
            }
            ACTION_RESUME_ALL -> {
                synchronized(Repo) {
                    Repo.tasks.filter { it.status != Status.DONE && it.status != Status.RUNNING }.forEach {
                        it.status = Status.QUEUED
                        it.userPaused = false
                        it.error = null
                    }
                }
                Repo.touch(this, force = true)
            }
        }
        // Keputusan foreground: hanya jika memang ada unduhan aktif/Queued sekarang;
        // bangun repeat-only/alarm tanpa job yang tiba cukup keluar rapi tanpa notif ongoing.
        val anyActiveNow = synchronized(Repo) { Repo.tasks.toList() }
            .any { it.status == Status.RUNNING || it.status == Status.QUEUED ||
                (it.status == Status.PAUSED && !it.userPaused) }
        if (!anyActiveNow) {
            // kontrak sFS tetap dipenuhi sekilas lalu notif dilepas rapi
            promoteToForeground()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        promoteToForeground()
        kickPending()
        promoteToForeground()
        return START_STICKY
    }

    /** Task yang menjadi tanggung jawab service: aktif, antrian, jeda-crash, atau terjadwal ke depan. */
    private fun needsWork(t: DownloadTask): Boolean =
        t.status == Status.RUNNING || t.status == Status.QUEUED ||
            (t.status == Status.PAUSED && !t.userPaused) ||
            (t.scheduleAt != null && t.scheduleAt!! > System.currentTimeMillis())

    /** Jalankan yang sudah waktunya (antrian normal / jadwal tiba); pasang penagih jadwal berikutnya. */
    private fun kickPending() {
        val now = System.currentTimeMillis()
        val snapshot = synchronized(Repo) { Repo.tasks.toList() }
        // Jeda eksplisit user (userPaused) dihormati — user yang harus menekan Lanjut.
        snapshot.filter {
            (it.status == Status.QUEUED || (it.status == Status.PAUSED && !it.userPaused)) &&
                (it.scheduleAt == null || it.scheduleAt!! <= now)
        }.forEach { t ->
            if (!Engine.isActive(t.id)) {
                Engine.start(this, t, Repo.getMaxConn(this)) { onEngineChange(it) }
            }
        }
        armWake()
    }

    /** Evaluasi aturan berulang: hitung kejadian berikutnya / lahirkan task penerus yang waktunya tiba. */
    private fun checkRepeats() {
        var touched = false
        var spawned = false
        val now = System.currentTimeMillis()
        val newChildren = mutableListOf<DownloadTask>()
        synchronized(Repo) {
            Repo.tasks.forEach { t ->
                val rule = t.repeatRule ?: return@forEach
                if (t.status == Status.DONE && t.nextRepeatAt == null) {
                    t.nextRepeatAt = computeNext(rule, now)
                    touched = true
                } else if (t.nextRepeatAt != null && t.nextRepeatAt!! <= now) {
                    newChildren.add(DownloadTask(
                        url = t.url, fileName = "", quality = t.quality,
                        headers = t.headers, userAgent = t.userAgent, repeatRule = rule
                    ))
                    t.nextRepeatAt = computeNext(rule, now)
                    touched = true; spawned = true
                }
            }
            if (newChildren.isNotEmpty()) Repo.tasks.addAll(0, newChildren)
        }
        if (touched) {
            Repo.touch(this, force = true)
            synchronized(Repo) { Repo.tasks.toList() }
                .filter { it.repeatRule != null && it.nextRepeatAt != null }
                .forEach { armRepeatAlarm(it) }
        }
        if (spawned) kickPending()
    }

    /** Kejadian berikutnya > from untuk aturan "D HH:mm" atau "W<d> HH:mm" (d ISO 1=Sen..7=Min). */
    private fun computeNext(rule: String, from: Long): Long? {
        val m = Regex("^([DW])\\s*(\\d)?\\s+(\\d{1,2}):(\\d{2})$").find(rule.trim()) ?: return null
        val kind = m.groupValues[1]
        val dow = m.groupValues[2].toIntOrNull() ?: 0
        val hh = m.groupValues[3].toIntOrNull() ?: 0
        val mm = m.groupValues[4].toIntOrNull() ?: 0
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = from
            set(java.util.Calendar.HOUR_OF_DAY, hh)
            set(java.util.Calendar.MINUTE, mm)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        if (kind == "W") {
            val target = dow
            var guard = 0
            while (cal.get(java.util.Calendar.DAY_OF_WEEK) != isoToCalDow(target) || cal.timeInMillis <= from) {
                cal.add(java.util.Calendar.DAY_OF_YEAR, 1); guard++
                if (guard > 8) break
            }
        } else {
            if (cal.timeInMillis <= from) cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun isoToCalDow(iso: Int): Int =
        java.util.Calendar.SUNDAY + ((iso - 1) % 7) // ISO 1=Sen .. 7=Min -> kalender Sen..Min

    private fun armRepeatAlarm(t: DownloadTask) {
        val next = t.nextRepeatAt ?: return
        try {
            val am = getSystemService(android.app.AlarmManager::class.java) ?: return
            val pi = PendingIntent.getService(
                this, t.id.hashCode(),
                Intent(this, DownloadService::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, pi)
        } catch (e: Exception) {
            Log.w(TAG, "armRepeatAlarm", e)
        }
    }

    private val wakeHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val wakeTick = object : Runnable {
        override fun run() {
            kickPending()
            val stillPending = synchronized(Repo) {
                Repo.tasks.toList().any { it.status == Status.QUEUED && it.scheduleAt != null }
            }
            if (stillPending) wakeHandler.postDelayed(this, 15_000) else wakeHandler.removeCallbacks(this)
        }
    }

    /** Tick periodik ringan selama ada tugas terjadwal di depan (tanpa izin alarm exact). */
    private fun armWake() {
        val pending = synchronized(Repo) {
            Repo.tasks.toList().any { it.status == Status.QUEUED && it.scheduleAt != null }
        }
        if (!pending || wakeHandler.hasCallbacks(wakeTick)) return
        wakeHandler.postDelayed(wakeTick, 5_000)
    }

    private fun onEngineChange(task: DownloadTask) {
        Repo.touch(this, force = task.status != Status.RUNNING)
        updateNotification()
        // Hentikan service kalau tidak ada lagi yang aktif maupun terjadwal di depan
        val now = System.currentTimeMillis()
        if (synchronized(Repo) { Repo.tasks.toList() }
            .none { it.status == Status.RUNNING || it.status == Status.QUEUED ||
                (it.scheduleAt != null && it.scheduleAt!! > now) }) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun promoteToForeground() {
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        )
        updateNotification()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Menyiapkan unduhan…")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
    }

    private fun updateNotification() {
        val active = synchronized(Repo) { Repo.tasks.toList() }.filter { it.status == Status.RUNNING }
        val nm = getSystemService(NotificationManager::class.java)
        if (active.isEmpty()) return
        val first = active.first()
        val pct = (first.progress() * 100).toInt()
        val text = buildString {
            append(first.fileName)
            if (first.totalSize > 0) append(" • ${fmtSize(first.downloadedBytes)} / ${fmtSize(first.totalSize)}")
            val sp = fmtSpeed(active.sumOf { it.speedBps })
            if (sp.isNotEmpty()) append(" • $sp")
            if (active.size > 1) append(" (+${active.size - 1})")
        }
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("${active.size} unduhan aktif")
            .setContentText(text)
            .setProgress(100, pct, first.totalSize <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        nm.notify(NOTIF_ID, n)
    }
}
