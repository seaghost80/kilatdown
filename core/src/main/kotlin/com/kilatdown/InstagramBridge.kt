// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pengambil media Instagram dari AKUN PUBLIK tanpa login: Reels, video, foto, dan carousel.
 *
 * Halaman postingan (www.instagram.com/p/KODE) yang diminta dengan header peramban memuat data
 * media di <script data-sjs> (objek `xig_polaris_media.if_not_gated_logged_out`). Dari situ:
 * `video_versions[0].url` = MP4 progresif berisi video+audio (bisa diunduh multi-koneksi),
 * `image_versions2.candidates[0]` = foto resolusi tertinggi, `carousel_media` = isi carousel.
 * Akun privat, Story, dan pembatasan anonim Instagram tidak bisa ditembus: pesan galatnya jujur.
 */
object InstagramBridge {
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** Satu berkas media: URL CDN langsung + nama berkas (tanpa ekstensi diganti engine). */
    data class Item(val url: String, val fileName: String, val isVideo: Boolean)

    private val CODE_RE = Regex("^/(?:[A-Za-z0-9_.]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]{5,})")

    fun isInstagramUrl(url: String): Boolean {
        val host = runCatching { URL(url).host.lowercase() }.getOrDefault("")
        return host == "instagram.com" || host.endsWith(".instagram.com") || host == "instagr.am"
    }

    /** Kode postingan dari tautan /p/, /reel/, /reels/, /tv/ (boleh berawalan nama akun). */
    fun shortcode(url: String): String? =
        runCatching { CODE_RE.find(URL(url).path)?.groupValues?.get(1) }.getOrNull()

    /** Semua media di postingan; satu item untuk Reels/foto, banyak untuk carousel. */
    fun extract(url: String): List<Item> {
        val code = shortcode(url) ?: shortcode(resolveShare(url))
            ?: throw RuntimeException(tr("Tautan Instagram ini bukan postingan/Reels (Story & profil belum didukung)", "This Instagram link is not a post or Reel (Stories and profiles are not supported)"))
        val html = fetch("https://www.instagram.com/p/$code")
        val media = findMedia(html)
            ?: throw RuntimeException(alasanDitolak(code))
        return items(media, code)
    }

    /** Halaman postingan kosong tanpa sebab; layanan oEmbed publik Instagram menyebut alasannya. */
    private fun alasanDitolak(code: String): String {
        val (status, body) = runCatching {
            val c = open("https://www.instagram.com/api/v1/oembed/?url=https://www.instagram.com/p/$code/")
            try {
                val s = c.responseCode
                val aliran = if (s >= 400) c.errorStream else c.inputStream
                s to aliran?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            } finally { c.disconnect() }
        }.getOrDefault(-1 to "")
        return alasan(status, body)
    }

    private val USIA_RE = Regex("under (\\d{1,2})", RegexOption.IGNORE_CASE)

    /** Terjemahkan jawaban oEmbed jadi pesan untuk pengguna; internal untuk uji. */
    internal fun alasan(status: Int, body: String): String {
        val o = runCatching { JSONObject(body) }.getOrNull()
        val pesan = o?.optString("message").orEmpty()
        val judul = o?.optString("title").orEmpty()
        if (status >= 400 && (o?.optString("blocks_logging_data").orEmpty().contains("AGE") || USIA_RE.containsMatchIn(judul))) {
            val usia = USIA_RE.find(judul)?.groupValues?.get(1)
            return if (usia != null)
                tr("Akun ini membatasi usia penonton (minimal $usia tahun). KilatDown membuka Instagram tanpa login, jadi tidak bisa mengambilnya.",
                    "This account limits viewers by age ($usia or older). KilatDown opens Instagram without a login, so it cannot fetch this post.")
            else tr("Akun ini membatasi usia penonton. KilatDown membuka Instagram tanpa login, jadi tidak bisa mengambilnya.",
                "This account limits viewers by age. KilatDown opens Instagram without a login, so it cannot fetch this post.")
        }
        if (pesan == "geoblock_required")
            return tr("Pemilik akun membatasi siapa yang bisa melihat postingan ini", "The account owner limits who can see this post") +
                (if (judul.isNotBlank()) ": $judul" else "")
        if (status == 404 || pesan == "No Media Match")
            return tr("Postingan tidak ditemukan: sudah dihapus, tautannya salah, atau akunnya privat.",
                "Post not found: deleted, wrong link, or the account is private.")
        return tr("Instagram tidak memberi data postingan ini: perlu login atau sedang dibatasi. Coba lagi beberapa menit lagi.",
            "Instagram did not return this post: login required or rate-limited. Try again in a few minutes.")
    }

    private val NAMA_RE = Regex("\\[([A-Za-z0-9_-]{5,})](?: (\\d{1,2}))?\\.(?:mp4|jpg)$")

    /** Tautan postingan + urutan carousel dari nama berkas buatan [items], untuk tugas versi lama. */
    internal fun asalDariNama(url: String, fileName: String): Pair<String, Int>? {
        val host = runCatching { URL(url).host.lowercase() }.getOrDefault("")
        if (!host.endsWith(".cdninstagram.com") && !host.endsWith(".fbcdn.net")) return null
        val m = NAMA_RE.find(fileName) ?: return null
        return "https://www.instagram.com/p/${m.groupValues[1]}/" to ((m.groupValues[2].toIntOrNull() ?: 1) - 1)
    }

    /** Uraikan HTML halaman postingan; publik untuk uji. */
    internal fun parse(html: String, code: String): List<Item> =
        items(findMedia(html) ?: throw RuntimeException("data media tak ditemukan"), code)

    private fun items(media: JSONObject, code: String): List<Item> {
        val user = media.optJSONObject("user")?.optString("username").orEmpty()
        val caption = media.optJSONObject("caption")?.optString("text").orEmpty()
        val base = buildString {
            if (user.isNotBlank()) append(user).append(" - ")
            val cap = caption.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(60)
            if (cap.isNotBlank()) append(cap).append(" ")
            append("[").append(code).append("]")
        }.replace(Regex("[\\\\/:*?\"<>|\r\n\t]"), "_")
        val carousel = media.optJSONArray("carousel_media")
        if (carousel != null && carousel.length() > 0) {
            val out = mutableListOf<Item>()
            for (i in 0 until carousel.length()) {
                val it = carousel.optJSONObject(i) ?: continue
                itemOf(it, "$base ${i + 1}")?.let(out::add)
            }
            if (out.isEmpty()) throw RuntimeException(tr("Carousel ini tak berisi media yang bisa diunduh", "This carousel has no downloadable media"))
            return out
        }
        return listOf(itemOf(media, base) ?: throw RuntimeException(tr("Postingan ini tak berisi video/foto yang bisa diunduh", "This post has no downloadable video or photo")))
    }

    private fun itemOf(m: JSONObject, name: String): Item? {
        val vv = m.optJSONArray("video_versions")
        bestUrl(vv)?.let { return Item(it, "$name.mp4", true) }
        val cands = m.optJSONObject("image_versions2")?.optJSONArray("candidates")
        bestUrl(cands)?.let { return Item(it, "$name.jpg", false) }
        return null
    }

    /** URL dengan luas (w×h) terbesar; tanpa ukuran = urutan pertama (Instagram menaruh terbaik di depan). */
    private fun bestUrl(arr: JSONArray?): String? {
        if (arr == null) return null
        var best: String? = null; var bestArea = -1L
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("url").takeIf { it.startsWith("https://") } ?: continue
            val area = o.optLong("width", 0) * o.optLong("height", 0)
            if (best == null || area > bestArea) { best = u; bestArea = area }
        }
        return best
    }

    /** Isi tiap <script … data-sjs>{…}</script> (pencarian teks biasa: halaman ±600 KB). */
    private fun findMedia(html: String): JSONObject? {
        var from = 0
        while (true) {
            val tag = html.indexOf("data-sjs>", from).takeIf { it >= 0 } ?: return null
            val start = tag + "data-sjs>".length
            val end = html.indexOf("</script>", start).takeIf { it >= 0 } ?: return null
            from = end
            if (html.startsWith("{", start)) {
                val body = html.substring(start, end)
                if (!body.contains("xig_polaris_media")) continue
                val root = runCatching { JSONObject(body) }.getOrNull() ?: continue
                walk(root)?.let { return it }
            }
        }
    }

    /** Cari objek `xig_polaris_media.if_not_gated_logged_out` di pohon JSON mana pun dalamnya. */
    private fun walk(o: Any?, depth: Int = 0): JSONObject? {
        if (depth > 60) return null
        when (o) {
            is JSONObject -> {
                o.optJSONObject("xig_polaris_media")?.optJSONObject("if_not_gated_logged_out")?.let { return it }
                val ks = o.keys()
                while (ks.hasNext()) walk(o.opt(ks.next()), depth + 1)?.let { return it }
            }
            is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i), depth + 1)?.let { return it }
        }
        return null
    }

    /** Tautan bagikan (instagram.com/share/…) dialihkan ke /reel/KODE; ikuti satu-satu agar terbaca. */
    private fun resolveShare(url: String): String {
        var cur = url
        repeat(5) {
            val c = open(cur).apply { instanceFollowRedirects = false; requestMethod = "GET" }
            try {
                val loc = c.getHeaderField("Location")
                if (c.responseCode !in 300..399 || loc.isNullOrBlank()) return cur
                cur = URL(URL(cur), loc).toString()
                if (shortcode(cur) != null) return cur
            } finally { c.disconnect() }
        }
        return cur
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url.also { Guard.check(it) }).openConnection() as HttpURLConnection).apply {
            SslV4.applyIfEnabled(this, Repo.isIpv4Only())
            connectTimeout = 15_000; readTimeout = 30_000
            // Tanpa header khas peramban Instagram menyajikan halaman kosong tanpa data media
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "en-us,en;q=0.5")
            setRequestProperty("Sec-Fetch-Mode", "navigate")
        }

    private fun fetch(url: String): String {
        val c = open(url)
        try {
            val code = c.responseCode
            val finalPath = c.url.path
            if (finalPath.startsWith("/accounts/login") || finalPath == "/")
                throw RuntimeException(tr("Instagram meminta login (batas akses tanpa akun tercapai). Coba lagi nanti.", "Instagram asks for a login (anonymous access limit reached). Try again later."))
            if (code == 404) throw RuntimeException(tr("Postingan Instagram tidak ditemukan (dihapus atau tautan salah)", "Instagram post not found (deleted or wrong link)"))
            if (code !in 200..299) throw RuntimeException(tr("Instagram menjawab", "Instagram answered") + " HTTP $code")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally { c.disconnect() }
    }
}
