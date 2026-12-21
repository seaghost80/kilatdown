// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pemeriksa pembaruan lewat GitHub Releases (hanya untuk versi GitHub; versi Play
 * mematikannya lewat BuildConfig.UPDATE_CHECK karena Play melarang pembaruan mandiri).
 *
 * Alurnya menunggu izin pengguna: cek paling sering sekali sehari, tampilkan banner,
 * unduh hanya bila pengguna menekan Perbarui, lalu serahkan ke penginstal Android.
 * Android sendiri menolak APK yang tanda tangannya berbeda dari app terpasang.
 */
object Updater {
    private const val API = "https://api.github.com/repos/seaghost80/kilatdown/releases?per_page=10"
    private const val PREFS = "kilatdown_pembaruan"
    private const val STATS = "https://aplikasi.seaghostcreative.com/unduh/kilatdown-versi.json"
    private const val CHECK_INTERVAL_MS = 24L * 3600 * 1000

    data class Info(
        val version: String,   // tanpa awalan "v", mis. "0.6.2"
        val notes: String,     // ringkasan catatan rilis
        val apkUrl: String,
        val apkSize: Long,
        val pageUrl: String
    ) {
        fun toJson(): String = JSONObject()
            .put("v", version).put("n", notes).put("u", apkUrl).put("s", apkSize).put("p", pageUrl).toString()

        companion object {
            fun fromJson(s: String?): Info? = runCatching {
                val o = JSONObject(s ?: return null)
                Info(o.getString("v"), o.getString("n"), o.getString("u"), o.getLong("s"), o.getString("p"))
            }.getOrNull()
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun currentVersion(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0"

    /** Bandingkan "0.6.10" vs "0.6.9" per angka; akhiran setelah "-" diabaikan. */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-')
            .split('.').map { it.toIntOrNull() ?: 0 }
        val r = parts(remote); val l = parts(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Info pembaruan yang pantas ditawarkan sekarang (sudah dicek & belum ditolak), atau null. */
    fun pendingOffer(ctx: Context): Info? {
        val info = Info.fromJson(prefs(ctx).getString("info", null)) ?: return null
        if (!isNewer(info.version, currentVersion(ctx))) return null
        if (prefs(ctx).getString("dismissed", null) == info.version) return null
        return info
    }

    fun dismiss(ctx: Context, version: String) {
        prefs(ctx).edit().putString("dismissed", version).apply()
    }

    fun shouldCheck(ctx: Context): Boolean =
        System.currentTimeMillis() - prefs(ctx).getLong("lastCheck", 0) >= CHECK_INTERVAL_MS

    /** Panggil dari thread latar. Menyimpan hasil; return info terbaru (bisa sama dengan versi terpasang). */
    fun check(ctx: Context): Info? {
        countUsage(ctx)
        val info = fetchLatest(ctx)
        prefs(ctx).edit().apply {
            putLong("lastCheck", System.currentTimeMillis())
            if (info != null) putString("info", info.toJson())
        }.apply()
        return info
    }

    /**
     * Hitungan pemakai anonim (paling sering sekali sehari, ikut jadwal cek pembaruan): mengirim versionCode dan
     * ID acak 32 heksa yang dibuat sekali per pemasangan. Tidak ada nama, akun, atau daftar unduhan yang dikirim.
     * Dibaca di halaman statistik aplikasi.seaghostcreative.com. Gagal diam-diam: tak memengaruhi app.
     */
    private fun countUsage(ctx: Context) = runCatching {
        val p = prefs(ctx)
        val id = p.getString("idPasang", null) ?: java.util.UUID.randomUUID().toString().replace("-", "")
            .also { p.edit().putString("idPasang", it).apply() }
        val code = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
        val conn = (URL("$STATS?v=$code&id=$id").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 10_000
        }
        try { conn.responseCode } finally { conn.disconnect() }
    }

    private fun fetchLatest(ctx: Context): Info? {
        val conn = (URL(API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "KilatDown/${currentVersion(ctx)}")
        }
        try {
            if (conn.responseCode != 200) return null
            val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                if (r.optBoolean("draft")) continue
                val assets = r.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    val name = a.optString("name")
                    if (!name.endsWith(".apk") || name.contains("debug", ignoreCase = true)) continue
                    return Info(
                        version = r.optString("tag_name").removePrefix("v"),
                        notes = summarize(r.optString("body")),
                        apkUrl = a.getString("browser_download_url"),
                        apkSize = a.optLong("size", -1),
                        pageUrl = r.optString("html_url")
                    )
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    /** Ambil sampai 3 butir daftar dari catatan rilis (markdown) sebagai ringkasan banner. */
    private fun summarize(body: String): String =
        releaseNotesFor(body).lines().map { it.trim() }
            .filter { it.startsWith("- ") || it.startsWith("* ") }
            .take(3)
            .joinToString("\n") { "• " + it.drop(2).replace("**", "").replace("`", "") }

    private fun apkFile(ctx: Context, info: Info) =
        File(File(ctx.cacheDir, "pembaruan").apply { mkdirs() }, "KilatDown-${info.version}.apk")

    /** Unduh APK pembaruan ke cache (thread latar). onProgress(terunduh, total). */
    fun download(ctx: Context, info: Info, onProgress: (Long, Long) -> Unit): File {
        val dest = apkFile(ctx, info)
        if (dest.exists() && info.apkSize > 0 && dest.length() == info.apkSize) return dest
        dest.parentFile?.listFiles()?.forEach { it.delete() } // buang sisa versi lama
        val part = File(dest.path + ".part")
        val conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000; readTimeout = 30_000
            setRequestProperty("User-Agent", "KilatDown/${currentVersion(ctx)}")
        }
        try {
            if (conn.responseCode != 200) throw RuntimeException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.apkSize
            var done = 0L
            conn.inputStream.use { ins ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
            if (info.apkSize > 0 && part.length() != info.apkSize)
                throw RuntimeException(tr("Ukuran berkas tidak cocok", "File size mismatch") + " (${part.length()} ≠ ${info.apkSize})")
            if (!part.renameTo(dest)) throw RuntimeException(tr("Gagal menyimpan berkas pembaruan", "Could not save the update file"))
            return dest
        } finally {
            conn.disconnect()
        }
    }

    /** Serahkan APK ke penginstal Android (yang meminta izin "sumber tak dikenal" bila perlu). */
    fun install(activity: Activity, apk: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.berkas", apk)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }
}
