// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import com.kilatdown.tr
import com.kilatdown.Guard
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * Jembatan ke ekstensi browser (folder `ekstensi/` di repo).
 *
 * Server HTTP kecil yang hanya mendengar di 127.0.0.1, di port pertama yang kosong dari [PORTS].
 * Ekstensi mencoba port yang sama berurutan.
 *
 * Supaya halaman web biasa tidak bisa menyuntik unduhan (CSRF / DNS rebinding), setiap permintaan wajib:
 *  - Host = 127.0.0.1 / localhost (menolak DNS rebinding),
 *  - Origin = chrome-extension:// atau moz-extension:// (Origin tidak bisa dipalsukan oleh halaman web;
 *    permintaan tanpa Origin, mis. dari <img> atau formulir lama, ikut ditolak),
 *  - /tambah: POST dengan Content-Type application/json.
 * Setiap URL tetap melewati [Guard] (lewat [Aksi.tambah]).
 *
 * API:
 *  - POST /ping   -> {"app":"KilatDown","versi":"…","aktif":true}
 *  - POST /tambah {"urls":["…"], "referer":"…", "cookie":"…", "userAgent":"…", "nama":"…", "kualitas":"720"}
 *                 -> {"ditambah":n, "ditolak":n, "pesan":"…"}
 */
object Jembatan {
    val PORTS = 47127..47131
    private const val KUNCI_AKTIF = "integrasi_browser"
    private const val MAKS_BODY = 256 * 1024

    /** Dipanggil (di thread server) setelah unduhan dari browser ditambahkan: (jumlah, nama/URL pertama). */
    @Volatile var onDitambah: ((Int, String) -> Unit)? = null

    @Volatile var port: Int? = null
        private set
    private var server: HttpServer? = null

    var aktif: Boolean
        get() = Aksi.platform.prefs(DesktopPlatform.SETELAN).getBoolean(KUNCI_AKTIF, true)
        set(v) {
            Aksi.platform.prefs(DesktopPlatform.SETELAN).putBoolean(KUNCI_AKTIF, v)
            if (v) mulai() else henti()
        }

    @Synchronized fun mulai() {
        if (server != null || !aktif) return
        val lo = InetAddress.getLoopbackAddress()
        for (p in PORTS) {
            val s = runCatching { HttpServer.create(InetSocketAddress(lo, p), 8) }.getOrNull() ?: continue
            s.createContext("/") { ex -> runCatching { layani(ex) }.onFailure {
                Aksi.platform.log('W', "jembatan browser: galat", it)
                runCatching { kirim(ex, 500, JSONObject().put("pesan", "galat internal")) }
            } }
            s.executor = Executors.newSingleThreadExecutor { r -> Thread(r, "kilat-jembatan").apply { isDaemon = true } }
            s.start()
            server = s; port = p
            Aksi.platform.log('I', "jembatan browser mendengar di 127.0.0.1:$p")
            return
        }
        Aksi.platform.log('W', "jembatan browser: semua port ${PORTS.first}-${PORTS.last} terpakai")
    }

    @Synchronized fun henti() {
        server?.stop(0); server = null; port = null
    }

    // ---------- permintaan ----------

    private fun layani(ex: HttpExchange) {
        val origin = ex.requestHeaders.getFirst("Origin").orEmpty()
        if (!hostLokal(ex.requestHeaders.getFirst("Host")) || !originEkstensi(origin)) {
            return kirim(ex, 403, JSONObject().put("pesan", "ditolak"))
        }
        // Izinkan ekstensi membaca jawaban (fetch dari service worker / content script)
        ex.responseHeaders.add("Access-Control-Allow-Origin", origin)
        ex.responseHeaders.add("Vary", "Origin")
        if (ex.requestMethod == "OPTIONS") {
            ex.responseHeaders.add("Access-Control-Allow-Methods", "POST")
            ex.responseHeaders.add("Access-Control-Allow-Headers", "Content-Type")
            ex.sendResponseHeaders(204, -1); ex.close(); return
        }
        if (ex.requestMethod != "POST") return kirim(ex, 405, JSONObject().put("pesan", "pakai POST"))
        when (ex.requestURI.path) {
            "/ping" -> kirim(ex, 200, JSONObject().put("app", "KilatDown")
                .put("versi", Pembaruan.versiSaatIni).put("aktif", true))
            "/tambah" -> tambah(ex)
            else -> kirim(ex, 404, JSONObject().put("pesan", "tidak ada"))
        }
    }

    private fun tambah(ex: HttpExchange) {
        val ct = ex.requestHeaders.getFirst("Content-Type").orEmpty().lowercase()
        if (!ct.startsWith("application/json")) return kirim(ex, 415, JSONObject().put("pesan", "perlu JSON"))
        val raw = ex.requestBody.use { it.readNBytes(MAKS_BODY + 1) }
        if (raw.size > MAKS_BODY) return kirim(ex, 413, JSONObject().put("pesan", "terlalu besar"))
        val j = runCatching { JSONObject(String(raw, Charsets.UTF_8)) }.getOrNull()
            ?: return kirim(ex, 400, JSONObject().put("pesan", "JSON rusak"))

        val urls = (j.optJSONArray("urls") ?: JSONArray()).let { a -> (0 until a.length()).map { a.optString(it).trim() } }
            .filter { it.startsWith("http://") || it.startsWith("https://") }.distinct().take(200)
        if (urls.isEmpty()) return kirim(ex, 400, JSONObject().put("pesan", "tidak ada URL"))

        val headers = buildList {
            satuBaris(j.optString("referer"))?.let { add("Referer: $it") }
            satuBaris(j.optString("cookie"))?.let { add("Cookie: $it") }
        }.joinToString("\n").ifBlank { null }
        val n = Aksi.tambah(urls.joinToString("\n"), satuBaris(j.optString("kualitas")),
            headers = headers, userAgent = satuBaris(j.optString("userAgent")),
            nama = if (urls.size == 1) namaAman(j.optString("nama")) else null)
        val ditolak = Aksi.lastBlocked
        val pesan = when {
            ditolak > 0 && n == 0 -> Guard.MESSAGE
            n == 0 -> tr("Sudah ada di antrian KilatDown", "Already in the KilatDown queue")
            else -> tr("$n unduhan ditambahkan ke KilatDown", "$n downloads added to KilatDown")
        }
        if (n > 0) onDitambah?.invoke(n, namaAman(j.optString("nama")) ?: urls.first())
        kirim(ex, 200, JSONObject().put("ditambah", n).put("ditolak", ditolak).put("pesan", pesan))
    }

    // ---------- pembantu ----------

    internal fun hostLokal(host: String?): Boolean {
        val h = host?.substringBeforeLast(':')?.lowercase()?.trim() ?: return false
        return h == "127.0.0.1" || h == "localhost"
    }

    internal fun originEkstensi(origin: String): Boolean =
        Regex("^(chrome-extension|moz-extension)://[A-Za-z0-9._-]+/?$").matches(origin)

    /** Buang CR/LF & karakter kendali supaya nilai tidak bisa menyisipkan header lain. */
    internal fun satuBaris(s: String?): String? =
        s?.replace(Regex("[\\x00-\\x1F\\x7F]"), "")?.trim()?.take(8192)?.ifBlank { null }

    /** Nama berkas tanpa folder/karakter terlarang (Windows & Linux). */
    internal fun namaAman(s: String?): String? =
        satuBaris(s)?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.replace(Regex("[<>:\"|?*]"), "_")?.trim('.', ' ')?.take(200)?.ifBlank { null }

    private fun kirim(ex: HttpExchange, kode: Int, isi: JSONObject) {
        val b = isi.toString().toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(kode, b.size.toLong())
        ex.responseBody.use { it.write(b) }
    }

    /** Untuk pemeriksaan di layar setelan. */
    fun ringkasan(): String = port?.let { tr("Aktif di ", "Active on ") + "127.0.0.1:$it" }
        ?: if (aktif) tr("Tidak bisa mulai (port ${PORTS.first}-${PORTS.last} terpakai)", "Could not start (ports ${PORTS.first}-${PORTS.last} in use)") else tr("Nonaktif", "Off")
}
