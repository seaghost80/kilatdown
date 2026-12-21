// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import com.kilatdown.releaseNotesFor
import com.kilatdown.Kilat
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cek rilis desktop baru di GitHub sekali sehari. Hanya rilis bertag "desktop-v…" yang punya
 * berkas untuk OS ini (.msi Windows, .deb/.tar.gz Linux) yang ditawarkan.
 * Ikut jadwal itu, satu hitungan pemakai anonim dikirim (lihat [hitungPemakai]).
 */
object Pembaruan {
    private const val API = "https://api.github.com/repos/seaghost80/kilatdown/releases?per_page=20"
    private const val PREFS = "kilatdown_pembaruan"

    data class Info(val versi: String, val catatan: String, val unduhUrl: String, val halaman: String)

    val versiSaatIni: String by lazy {
        Pembaruan::class.java.getResource("/kilatdown-versi.txt")?.readText()?.trim() ?: "0.0.0"
    }

    private val prefs get() = Kilat.platform.prefs(PREFS)

    fun perluCek(): Boolean = System.currentTimeMillis() - prefs.getString("terakhir", "0")!!.toLong() > 20 * 3600_000L

    /** Angka versi untuk statistik: 0.7.1 -> 701 (setara versionCode Android). */
    val kodeVersi: Int by lazy {
        val p = versiSaatIni.split('.', '-').map { it.toIntOrNull() ?: 0 }
        p.getOrElse(0) { 0 } * 10000 + p.getOrElse(1) { 0 } * 100 + p.getOrElse(2) { 0 }
    }

    /**
     * Hitungan pemakai anonim, sama seperti versi Android: versi app + ID acak 32 heksa yang dibuat sekali per
     * pemasangan, ke aplikasi.seaghostcreative.com (dicatat terpisah per OS: kilatdown-windows / kilatdown-linux).
     * Tidak ada nama, akun, alamat, atau daftar unduhan yang dikirim. Gagal diam-diam.
     */
    fun hitungPemakai() = runCatching {
        val id = prefs.getString("idPasang", null)
            ?: java.util.UUID.randomUUID().toString().replace("-", "").also { prefs.putString("idPasang", it) }
        val os = if (Folder.isWindows) "windows" else "linux"
        val c = (URL("https://aplikasi.seaghostcreative.com/unduh/kilatdown-$os-versi.json?v=$kodeVersi&id=$id")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 10_000
            setRequestProperty("User-Agent", "KilatDown-desktop/$versiSaatIni")
        }
        try { c.responseCode } finally { c.disconnect() }
    }

    /** null bila tak ada yang lebih baru atau versi itu sudah ditolak pengguna. */
    fun cek(): Info? {
        hitungPemakai()
        val info = ambil() ?: return null
        prefs.putString("terakhir", System.currentTimeMillis().toString())
        if (!lebihBaru(info.versi, versiSaatIni)) return null
        if (prefs.getString("abaikan", null) == info.versi) return null
        return info
    }

    fun abaikan(versi: String) = prefs.putString("abaikan", versi)

    private fun ambil(): Info? {
        val c = (URL(API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "KilatDown-desktop/$versiSaatIni")
        }
        try {
            if (c.responseCode != 200) return null
            val arr = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
            val akhiran = if (Folder.isWindows) listOf(".msi") else listOf(".deb", ".tar.gz")
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                val tag = r.optString("tag_name")
                if (r.optBoolean("draft") || !tag.startsWith("desktop-v")) continue
                val assets = r.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    if (akhiran.none { a.optString("name").endsWith(it) }) continue
                    return Info(tag.removePrefix("desktop-v"), ringkas(r.optString("body")),
                        a.getString("browser_download_url"), r.optString("html_url"))
                }
            }
            return null
        } finally { c.disconnect() }
    }

    private fun ringkas(body: String) = releaseNotesFor(body).lines().map { it.trim() }
        .filter { it.startsWith("- ") || it.startsWith("* ") }.take(3)
        .joinToString("\n") { "• " + it.drop(2).replace("**", "").replace("`", "") }

    fun lebihBaru(a: String, b: String): Boolean {
        val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }
}
