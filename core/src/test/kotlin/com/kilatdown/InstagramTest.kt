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

    @Test fun alasanPenolakanDisebutkan() {
        val usia = """{"message":"geoblock_required","title":"People under 25 can't see this content","blocks_logging_data":"MIN_AGE_ACCOUNT","status":"fail"}"""
        assertTrue("25" in InstagramBridge.alasan(400, usia))
        val wilayah = """{"message":"geoblock_required","title":"Not available in your country","status":"fail"}"""
        assertTrue("Not available in your country" in InstagramBridge.alasan(400, wilayah))
        val hilang = InstagramBridge.alasan(404, """{"message":"No Media Match","status":"fail"}""")
        val lain = InstagramBridge.alasan(-1, "")
        assertTrue(hilang != lain)
        // postingan yang ada (200) dengan judul mirip pesan usia bukan batasan usia
        assertEquals(lain, InstagramBridge.alasan(200, """{"title":"toys for kids under 12"}"""))
    }

    @Test fun tautanAsalTugasLamaDariNamaBerkas() {
        val cdn = "https://scontent-cgk2-1.cdninstagram.com/o1/v/x.mp4?oe=6B3434C1"
        assertEquals("https://www.instagram.com/p/Cop84x6u7CP/" to 0, InstagramBridge.asalDariNama(cdn, "akun - Judul [Cop84x6u7CP].mp4"))
        assertEquals("https://www.instagram.com/p/BQ0eAlwhDrw/" to 2, InstagramBridge.asalDariNama(cdn, "akun [BQ0eAlwhDrw] 3.jpg"))
        assertEquals(null, InstagramBridge.asalDariNama("https://contoh.com/a.mp4", "a [Cop84x6u7CP].mp4"))
    }

    @Test fun waktuKedaluwarsaDibacaDariAlamat() {
        val oe = 0x6B3434C1L * 1000
        val ig = "https://x.cdninstagram.com/v.mp4?a=1&oe=6B3434C1&_nc=2"
        assertFalse(Engine.tautanKedaluwarsa(ig, oe - 3600_000))
        assertTrue(Engine.tautanKedaluwarsa(ig, oe + 1000))
        assertTrue(Engine.tautanKedaluwarsa("https://x.googlevideo.com/videoplayback?expire=1700000000&id=1", 1700000001000))
        assertTrue(Engine.tautanKedaluwarsa("https://m.googlevideo.com/api/manifest/hls/expire/1700000000/ei/x", 1700000001000))
        assertFalse(Engine.tautanKedaluwarsa("https://contoh.com/berkas.zip"))
    }

    @Test fun tautanAsalIkutTersimpan() {
        val t = DownloadTask(url = "https://cdn.example/v.mp4", fileName = "v.mp4", sourceUrl = "https://www.instagram.com/p/ABCDE/", sourceIndex = 2)
        val u = DownloadTask.fromJson(JSONObject(t.toJson().toString()))
        assertEquals("https://www.instagram.com/p/ABCDE/", u.asal); assertEquals(2, u.sourceIndex)
        val lama = JSONObject(t.toJson().toString()).apply { remove("sourceUrl"); remove("sourceIndex") }
        assertEquals("https://cdn.example/v.mp4", DownloadTask.fromJson(lama).asal)
    }

    @Test fun jawabanSesudahLogin() {
        assertEquals("3038227208318201999", InstagramBridge.idMedia("Cop84x6u7CP")) // cocok dengan media_id oEmbed
        val ok = InstagramBridge.uraiMasuk(200, """{"items":[{"code":"X","video_versions":[{"url":"https://a/v.mp4"}]}],"status":"ok"}""")
        assertEquals("X", ok.getString("code"))
        fun galat(s: Int, b: String) = runCatching { InstagramBridge.uraiMasuk(s, b) }.exceptionOrNull()!!.message!!
        val habis = galat(401, """{"message":"login_required","status":"fail"}""")
        assertEquals(habis, galat(302, ""))
        assertTrue(habis != galat(400, """{"message":"challenge_required"}"""))
        assertTrue("25" in galat(400, """{"message":"geoblock_required","title":"People under 25 can't see this content"}"""))
        assertTrue("HTTP 500" in galat(500, "<html>"))
        assertFalse("rahasia" in InstagramBridge.Sesi("sessionid=rahasia", "ua").toString())
    }
}
