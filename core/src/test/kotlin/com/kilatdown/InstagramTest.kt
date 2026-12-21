// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Penguraian halaman postingan Instagram (HTML buatan, meniru bentuk data-sjs aslinya). */
class InstagramTest {
    private fun halaman(media: JSONObject): String {
        // bentuk asli: require -> … -> __bbox -> result -> data -> xig_polaris_media
        val bbox = JSONObject().put("__bbox", JSONObject().put("result",
            JSONObject().put("data", JSONObject().put("xig_polaris_media",
                JSONObject().put("if_not_gated_logged_out", media)))))
        val sjs = JSONObject().put("require", JSONArray().put(JSONArray().put("ScheduledServerJS").put("handle")
            .put(JSONArray().put(JSONObject().put("__bbox", JSONObject().put("require",
                JSONArray().put(JSONArray().put("RelayPrefetchedStreamCache").put("next").put(JSONArray())
                    .put(JSONArray().put("adp").put(bbox)))))))))
        return """<html><script type="application/json" data-sjs>{"lain":1}</script>
            <script type="application/json" nonce="x" data-content-len="9" data-sjs>$sjs</script></html>"""
    }

    private fun video(url: String) = JSONArray().put(JSONObject().put("type", 101).put("url", url))
    private fun foto(vararg wh: Pair<Int, String>) = JSONObject().put("candidates", JSONArray().apply {
        wh.forEach { (w, u) -> put(JSONObject().put("width", w).put("height", w).put("url", u)) }
    })

    @Test fun kodeDariBerbagaiBentukTautan() {
        assertEquals("CDUMkliABpa", InstagramBridge.shortcode("https://www.instagram.com/reel/CDUMkliABpa/?igsh=abc"))
        assertEquals("Cop84x6u7CP", InstagramBridge.shortcode("https://www.instagram.com/reels/Cop84x6u7CP/"))
        assertEquals("BQ0eAlwhDrw", InstagramBridge.shortcode("https://instagram.com/p/BQ0eAlwhDrw"))
        assertEquals("CWqAgUZgCku", InstagramBridge.shortcode("https://www.instagram.com/marvelskies.fc/reel/CWqAgUZgCku/"))
        assertEquals(null, InstagramBridge.shortcode("https://www.instagram.com/instagram/"))
        assertTrue(InstagramBridge.isInstagramUrl("https://m.instagram.com/reel/x"))
        assertFalse(InstagramBridge.isInstagramUrl("https://notinstagram.com/reel/x"))
    }

    @Test fun reelsJadiSatuVideoBernama() {
        val m = JSONObject().put("media_type", 2)
            .put("user", JSONObject().put("username", "akun_publik"))
            .put("caption", JSONObject().put("text", "\nDanau / gunung: \"indah\"\nbaris dua"))
            .put("video_versions", video("https://cdn.example/v.mp4"))
            .put("image_versions2", foto(1080 to "https://cdn.example/sampul.jpg"))
        val items = InstagramBridge.parse(halaman(m), "KODE123")
        assertEquals(1, items.size)
        assertEquals("https://cdn.example/v.mp4", items[0].url)
        assertTrue(items[0].isVideo)
        assertEquals("akun_publik - Danau _ gunung_ _indah_ [KODE123].mp4", items[0].fileName)
    }

    @Test fun fotoAmbilResolusiTerbesar() {
        val m = JSONObject().put("media_type", 1)
            .put("image_versions2", foto(320 to "https://cdn.example/kecil.jpg", 1440 to "https://cdn.example/besar.jpg"))
        val it = InstagramBridge.parse(halaman(m), "F1").single()
        assertEquals("https://cdn.example/besar.jpg", it.url)
        assertEquals("[F1].jpg", it.fileName)
    }

    @Test fun carouselJadiBanyakBerkas() {
        val m = JSONObject().put("media_type", 8).put("carousel_media", JSONArray()
            .put(JSONObject().put("media_type", 2).put("video_versions", video("https://cdn.example/1.mp4")))
            .put(JSONObject().put("media_type", 1).put("image_versions2", foto(1080 to "https://cdn.example/2.jpg"))))
        val items = InstagramBridge.parse(halaman(m), "C9")
        assertEquals(listOf("[C9] 1.mp4", "[C9] 2.jpg"), items.map { it.fileName })
        assertEquals(listOf(true, false), items.map { it.isVideo })
    }
}
