// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.net.URL

/**
 * Penjaga konten yang tidak boleh diunduh KilatDown.
 *
 * Layar Rumah (server media pribadi Seaghost Creative) sengaja ditolak, apa pun
 * jalan masuknya:
 *  1. domain publiknya beserta semua subdomain;
 *  2. pola alamat stream/unduhan khas servernya, di host mana pun (LAN, VPN, IP langsung);
 *  3. jawaban "perlu PIN" khas servernya saat dicek sebelum mengunduh.
 * Pemeriksaan dilakukan saat URL ditambahkan, saat tugas dimulai, dan pada URL akhir
 * sesudah redirect, supaya tautan pendek yang mengarah ke sana ikut tertolak.
 */
object Guard {
    val MESSAGE get() = tr("Konten Layar Rumah dilindungi dan tidak bisa diunduh lewat KilatDown",
        "Layar Rumah content is protected and cannot be downloaded with KilatDown")

    private val blockedDomains = listOf("layarrumah.stream")

    private val blockedPaths = listOf(
        Regex("^/stream/[^/]+/(langsung|remux)/?$"),
        Regex("^/stream/hls/[^/]+/(index\\.m3u8|seg\\d+\\.ts)$"),
        Regex("^/stream/yt/[^/]+(/.*)?$"),
        Regex("^/api/unduhan/berkas/.+")
    )

    /** Penanda jawaban 401 server Layar Rumah. */
    private const val PIN_MARKER = "Perlu masuk dengan PIN"

    class BlockedException : RuntimeException(MESSAGE)

    fun isBlocked(url: String): Boolean {
        val u = runCatching { URL(url.trim()) }.getOrNull() ?: return false
        val host = u.host.lowercase().trimEnd('.')
        if (blockedDomains.any { host == it || host.endsWith(".$it") }) return true
        val path = (u.path ?: "").replace(Regex("/{2,}"), "/")
        return blockedPaths.any { it.matches(path) }
    }

    fun isBlockedResponseBody(body: String?): Boolean = body?.contains(PIN_MARKER) == true

    /** Lempar BlockedException bila URL termasuk yang dilindungi. */
    fun check(url: String) { if (isBlocked(url)) throw BlockedException() }
}
