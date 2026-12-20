// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.net.HttpURLConnection
import java.net.URL

/**
 * Jembatan ke NewPipeExtractor (GPL-3.0-or-later, dipakai tanpa modifikasi via artifact JitPack).
 * Mengembalikan pilihan stream terbaik: muxed langsung, manifest HLS, atau video+audio terpisah.
 */
object YouTubeBridge {
    private const val TAG = "KilatDown"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    data class Package(
        val title: String?,
        val muxedUrl: String?,
        val hlsUrl: String?,
        val videoUrl: String?,
        val audioUrl: String?
    )

    /** Desktop tanpa ffmpeg: utamakan pasangan MP4 (H.264+AAC) supaya Mp4Merger bisa menggabung. */
    @Volatile var preferMp4 = false

    @Volatile private var inited = false

    private fun ensureInit() {
        if (inited) return
        synchronized(this) {
            if (!inited) {
                NewPipe.init(KDownloader())
                inited = true
            }
        }
    }

    fun extract(pageUrl: String, cap: Int = Int.MAX_VALUE): Package {
        ensureInit()
        val info = StreamInfo.getInfo(pageUrl)
        val title = runCatching { info.name }.getOrNull()?.ifBlank { null }
        // muxed (video+audio satu file) paling praktis; cap = batas resolusi pemilih kualitas
        val muxed = pickByHeight(info.videoStreams, { resHeight(it.getResolution()) }, cap)
        val vSrc = if (preferMp4) info.videoOnlyStreams.filter { familyOf(it) == "mp4" }.ifEmpty { info.videoOnlyStreams }
        else info.videoOnlyStreams
        val vOnly = pickByHeight(vSrc, { resHeight(it.getResolution()) }, cap)
        // Pair audio sederasi kontainer video (mp4↔mp4, webm↔webm) agar MediaMuxer menerima track-nya
        val vFam = familyOf(vOnly) ?: familyOf(muxed)
        val audioPool = if (vFam != null) info.audioStreams.filter { familyOf(it) == vFam }
        else info.audioStreams
        val audio = (audioPool.ifEmpty { info.audioStreams })
            .maxByOrNull { runCatching { it.averageBitrate }.getOrDefault(0) }
        var hls: String? = null
        if (muxed == null && vOnly == null) {
            hls = (info.videoStreams + info.videoOnlyStreams + info.audioStreams)
                .mapNotNull { it.manifestUrl?.ifBlank { null } }.firstOrNull()
        }
        Log.i(TAG, "extract '${title ?: pageUrl}': muxed=${muxed != null} vonly=${vOnly != null} hls=$hls")
        return Package(title, muxed?.content?.ifBlank { null }, hls, vOnly?.content?.ifBlank { null }, audio?.content?.ifBlank { null })
    }

    /** Item playlist (halaman pertama) sebagai pasangan (judul, url video) untuk rip massal. */
    fun ripList(pageUrl: String, maxItems: Int): List<Pair<String, String>> {
        ensureInit()
        val info = org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(pageUrl)
        return info.relatedItems.mapNotNull { item ->
            val u = item.url
            if (u.isNullOrBlank()) null else (item.name ?: u) to u
        }.take(maxItems)
    }

    private fun resHeight(label: String?): Int =
        Regex("(\\d+)\\s*p", RegexOption.IGNORE_CASE).find(label ?: "")?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** Stream tertinggi dengan resolusi <= cap; bila tak ada yang memenuhi, terendah yang tersedia. */
    private fun <T> pickByHeight(list: List<T>, h: (T) -> Int, cap: Int): T? =
        list.filter { h(it) <= cap }.maxByOrNull(h) ?: list.minByOrNull(h)

    /** Keluarga kontainer dari mimeType NewPipe: "mp4" / "webm" / null. */
    private fun familyOf(s: org.schabi.newpipe.extractor.stream.Stream?): String? {
        val mime = runCatching { s?.format?.mimeType }.getOrNull() ?: return null
        return when {
            mime.contains("webm") || mime.contains("matroska") -> "webm"
            mime.contains("mp4") || mime.contains("3gpp") || mime.contains("flv") -> "mp4"
            else -> null
        }
    }

    /** Downloader minimal berbasis HttpURLConnection untuk NewPipeExtractor. */
    private class KDownloader : Downloader() {
        // Retry ringan pada gagal koneksi (jaringan v6/DC sering reject percobaan pertama)
        override fun execute(request: Request): Response {
            var last: Exception? = null
            repeat(3) { i ->
                try {
                    return doExecute(request)
                } catch (e: java.io.IOException) {
                    last = e
                    if (i < 2) Thread.sleep(400L * (i + 1))
                }
            }
            throw last ?: RuntimeException("gagal memuat stream")
        }

        private fun doExecute(request: Request): Response {
            val c = URL(request.url()).openConnection() as HttpURLConnection
            SslV4.applyIfEnabled(c, Repo.isIpv4Only())
            try {
                c.instanceFollowRedirects = true
                c.connectTimeout = 20_000
                c.readTimeout = 30_000
                c.requestMethod = request.httpMethod()
                val headers = request.headers()
                var hasUA = false
                headers.forEach { (k, vs) ->
                    if (k.equals("user-agent", true)) hasUA = true
                    vs.forEach { v -> c.addRequestProperty(k, v) }
                }
                if (!hasUA) c.setRequestProperty("User-Agent", UA)
                request.dataToSend()?.let { body ->
                    c.doOutput = true
                    c.outputStream.use { it.write(body) }
                }
                val code = c.responseCode
                val stream = if (code in 200..399) c.inputStream else c.errorStream
                val text = stream?.use { s ->
                    val buf = ByteArray(16 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    while (true) {
                        val n = s.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.toString(Charsets.UTF_8.name())
                } ?: ""
                val hdrs: Map<String, List<String>> = c.headerFields
                    .filterKeys { it != null }
                    .mapKeys { it.key!! }
                    .mapValues { it.value.toList() }
                return Response(code, c.responseMessage ?: "", hdrs, text, c.url.toString())
            } finally {
                runCatching { c.disconnect() }
            }
        }
    }
}
