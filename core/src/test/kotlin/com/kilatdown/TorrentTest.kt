// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Uji mesin torrent KilatDown — semua localhost, tanpa internet:
 * tracker HTTP/UDP palsu + seeder BEP 3 palsu, unduhan end-to-end lewat Engine.
 */
class TorrentTest {

    // Uji ini LURING: sejak DHT juga dipakai saat tracker memberi peer sedikit (21 Des),
    // bootstrap publik bawaan harus dimatikan supaya uji tidak bertanya ke internet.
    private val bootstrapAsli = Dht.bootstrapHosts
    @BeforeTest fun dhtLuring() { Dht.bootstrapHosts = listOf("127.0.0.1:1") }
    @AfterTest fun dhtPulih() { Dht.bootstrapHosts = bootstrapAsli }

    private fun tempDir(tag: String): File =
        java.nio.file.Files.createTempDirectory("kd-torr-$tag").toFile()

    // ---------- uji ----------

    @Test fun bencodeDecodeDasar() {
        val src = mapOf(
            "num" to 42L,
            "str" to "halo".toByteArray(),
            "list" to listOf(1L, 2L, 3L),
            "nested" to mapOf("a" to 7L, "b" to "x".toByteArray())
        )
        @Suppress("UNCHECKED_CAST")
        val v = Bencode.decode(benc(src)) as Map<String, Any?>
        assertEquals(42L, v["num"])
        assertContentEquals("halo".toByteArray(), v["str"] as ByteArray)
        assertEquals(listOf(1L, 2L, 3L), v["list"])
        @Suppress("UNCHECKED_CAST")
        val n = v["nested"] as Map<String, Any?>
        assertEquals(7L, n["a"])
        assertContentEquals("x".toByteArray(), n["b"] as ByteArray)
        // bencode rusak -> IllegalArgumentException, bukan crash mentah
        assertFailsWith<IllegalArgumentException> { Bencode.decode("d4:spame".toByteArray()) }
    }

    @Test fun parseTorrentSatuBerkas() {
        val fx = fixture()
        val torrent = assembleTorrent(fx, "http://127.0.0.1:1/announce")
        val info = TorrentInfo.parse(torrent)
        assertEquals("tes.bin", info.name)
        assertEquals(300_000L, info.totalLength)
        assertEquals(65_536, info.pieceLength)
        assertEquals(5, info.nPieces) // 4 x 65536 + sisa 37856
        assertEquals(37_856L, info.pieceLenAt(4))
        assertTrue(info.singleFile)
        assertEquals(listOf("http://127.0.0.1:1/announce"), info.announceUrls)
        // infoHash = SHA-1 dict info apa adanya (lintas-cek encoder vs parser)
        assertContentEquals(fx.infoHash, info.infoHash)
        // hash piece benar
        val md = MessageDigest.getInstance("SHA-1")
        md.update(fx.content, 0, fx.pieceLength)
        assertContentEquals(md.digest(), info.pieceHashes[0])
    }

    @Test fun multiFileKePohonFolder() {
        val dir = tempDir("multi-e2e")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val fx = fixtureMulti()
        val seeder = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash)
        FakeTracker(listOf("127.0.0.1" to seeder.port)).use { tracker ->
            val torrent = benc(
                linkedMapOf(
                    "announce" to "http://127.0.0.1:${tracker.port}/announce",
                    "info" to fx.infoMap
                )
            )
            val tf = File(dir, "multi.torrent").apply { writeBytes(torrent) }
            val task = DownloadTask(url = tf.absolutePath, fileName = "")
            val latch = CountDownLatch(1)
            Engine.start(task, 2) { t ->
                if (t.status == Status.DONE || t.status == Status.ERROR) latch.countDown()
            }
            assertTrue(latch.await(60, TimeUnit.SECONDS), "status=${task.status} err=${task.error}")
            assertEquals(Status.DONE, task.status, task.error)
            val base = File(task.savedPath!!)
            assertTrue(base.isDirectory, "savedPath harus folder pohon")
            assertEquals("folderku", base.name)
            val a = File(base, "a.bin")
            val b = File(base, "sub" + File.separator + "b.bin")
            assertTrue(a.exists(), "a.bin harus ada")
            assertTrue(b.exists(), "sub/b.bin harus ada")
            assertContentEquals(fx.content.copyOfRange(0, 100_000), a.readBytes())
            assertContentEquals(fx.content.copyOfRange(100_000, 150_000), b.readBytes())
        }
        seeder.close()
    }

    /** Metainfo multi-file seadanya (isi piece tidak diperiksa oleh parse). */
    private fun torrentBernama(vararg jalur: List<String>): TorrentInfo = TorrentInfo.parse(benc(linkedMapOf(
        "announce" to "http://127.0.0.1:1/announce",
        "info" to linkedMapOf<String, Any?>(
            "name" to "folderku", "piece length" to 65_536L, "pieces" to ByteArray(20),
            "files" to jalur.map { mapOf("length" to 10L, "path" to it) }
        )
    )))

    /** Nama film rilisan > 80 huruf dulu terpotong sampai .mp4/.srt hilang (laporan pemakai 29 Des 2026). */
    @Test fun namaPanjangTetapBerekstensi() {
        val dasar = "Contoh.Judul.Film.Yang.Panjang.Sekali.2026.1080p.AMZN.WEB-DL.DDP5.1.Atmos.H.264-KELOMPOKRILIS"
        assertTrue(dasar.length > 80)
        val n = torrentBernama(listOf("$dasar.mp4"), listOf("$dasar.id.srt"), listOf("Subs", "$dasar.en.srt")).fileEntries.map { it.relPath }
        assertEquals(listOf("$dasar.mp4", "$dasar.id.srt", "Subs/$dasar.en.srt"), n)
    }

    /** Nama yang tetap harus dipotong: ekstensi utuh, muat 255 byte (batas ext4/Android), dan tidak saling menimpa. */
    @Test fun namaKelewatPanjangDipotongDiDepanEkstensi() {
        for (huruf in listOf("a", "é", "映", "😀")) {
            val p = huruf.repeat(300)
            val n = torrentBernama(listOf("$p-1.mp4"), listOf("$p-2.mp4"), listOf("$p.srt")).fileEntries.map { it.relPath }
            assertTrue(n[0].endsWith(".mp4") && n[1].endsWith(".mp4") && n[2].endsWith(".srt"), "$n")
            assertEquals(3, n.toSet().size, "nama kembar: $n")
            for (x in n) {
                assertTrue(x.toByteArray(Charsets.UTF_8).size <= 255, "terlalu panjang: $x")
                assertFalse('\uFFFD' in String(x.toByteArray(Charsets.UTF_8), Charsets.UTF_8) || '?' in String(x.toByteArray(Charsets.UTF_8), Charsets.UTF_8), "huruf terbelah: $x")
            }
        }
    }

    /** Jalur > 240 huruf dulu membuat SELURUH torrent ditolak ("Daftar 'files' tidak konsisten"). */
    @Test fun jalurDalamTidakMenolakTorrent() {
        val f = "f".repeat(79)
        val n = torrentBernama(listOf(f, f, f, "film.mp4"), listOf("lain.srt")).fileEntries.map { it.relPath }
        assertTrue(n[0].endsWith("/film.mp4"), "$n")
        assertEquals("lain.srt", n[1])
    }

    /** Torrent multi-file: dua berkas (satu di subfolder) lintas aliran piece kontigu. */
    private fun fixtureMulti(): Fixture {
        val a = ByteArray(100_000) { ((it * 17 + 3) % 251).toByte() }
        val b = ByteArray(50_000) { ((it * 29 + 11) % 251).toByte() }
        val content = a + b
        val pieceLength = 65_536
        val pieces = ByteArrayOutputStream()
        val md = MessageDigest.getInstance("SHA-1")
        var off = 0
        while (off < content.size) {
            val end = minOf(off + pieceLength, content.size)
            md.update(content, off, end - off)
            pieces.write(md.digest())
            md.reset()
            off = end
        }
        val infoMap = linkedMapOf<String, Any?>(
            "name" to "folderku",
            "piece length" to pieceLength.toLong(),
            "pieces" to pieces.toByteArray(),
            "files" to listOf(
                mapOf("length" to a.size.toLong(), "path" to listOf("a.bin")),
                mapOf("length" to b.size.toLong(), "path" to listOf("sub", "b.bin"))
            )
        )
        val infoHash = sha1(benc(infoMap))
        return Fixture(content, pieceLength, infoMap, infoHash)
    }

    @Test fun magnetTanpaTrackerGagalJujurTanpaDht() {
        // bootstrap DHT mati (offline): ERROR jujur dengan pesan jelas, bukan hang
        Kilat.platform = TestPlatform(tempDir("magnet-nodht"))
        val old = Dht.bootstrapHosts
        try {
            Dht.bootstrapHosts = listOf("127.0.0.1:1") // port mati
            val task = DownloadTask(url = "magnet:?xt=urn:btih:" + "a".repeat(40), fileName = "")
            val latch = CountDownLatch(1)
            var err: String? = null
            Engine.start(task, 1) { t ->
                if (t.status == Status.ERROR) { err = t.error; latch.countDown() }
            }
            assertTrue(latch.await(30, TimeUnit.SECONDS), "task magnet tanpa DHT hidup harus ERROR")
            assertTrue(err!!.contains(tr("DHT tidak menemukan peer", "DHT found no peers")), "pesan: $err")
        } finally {
            Dht.bootstrapHosts = old
        }
    }

    @Test fun dhtGetPeersDariNodePalsu() {
        val node = FakeDhtNode("127.0.0.1", 6881)
        val old = Dht.bootstrapHosts
        try {
            Dht.bootstrapHosts = listOf("127.0.0.1:${node.port}")
            val peers = Dht.getPeers(ByteArray(20) { 7 }, Tracker.newPeerId(), AtomicBoolean(false))
            assertEquals(1, peers.size)
            assertEquals("127.0.0.1", peers[0].host)
            assertEquals(6881, peers[0].port)
            assertEquals(1, node.queries.get(), "satu get_peers cukup saat peer ditemukan")
        } finally {
            Dht.bootstrapHosts = old
            node.close()
        }
    }

    @Test fun dhtWalkingMelaluiNodeTerdekat() {
        // node A tidak punya peer tapi mengenali node B; klien harus walking ke B
        val b = FakeDhtNode("127.0.0.1", 6881)
        val a = FakeDhtNode("0.0.0.0", 1, extraNodes = listOf("127.0.0.1" to b.port), peersOverride = emptyList())
        val old = Dht.bootstrapHosts
        try {
            Dht.bootstrapHosts = listOf("127.0.0.1:${a.port}")
            val peers = Dht.getPeers(ByteArray(20) { 5 }, Tracker.newPeerId(), AtomicBoolean(false))
            assertEquals(1, peers.size)
            assertEquals(6881, peers[0].port)
            assertEquals(1, a.queries.get())
            assertEquals(1, b.queries.get(), "node hasil walking harus ikut ditanya")
            assertTrue(Dht.table.isNotEmpty(), "node respons harus masuk routing table")
        } finally {
            Dht.bootstrapHosts = old
            Dht.table.clear()
            a.close()
            b.close()
        }
    }

    @Test fun pexMenambahPeerKePool() {
        val dir = tempDir("pex")
        Kilat.platform = TestPlatform(dir)
        // throttle: unduhan cukup lambat supaya main-loop sempat spawn worker kedua
        // dari peer hasil pex (fixture 300 KB tanpa throttle selesai < satu tick loop)
        Engine.Limiter.kbps = 64
        val fx = fixture()
        val seederB = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash)
        val seederA = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash, pexPeer = Peer("127.0.0.1", seederB.port))
        FakeTracker(listOf("127.0.0.1" to seederA.port)).use { tracker ->
            val torrent = benc(
                linkedMapOf(
                    "announce" to "http://127.0.0.1:${tracker.port}/announce",
                    "info" to fx.infoMap
                )
            )
            val tf = File(dir, "pex.torrent").apply { writeBytes(torrent) }
            val task = DownloadTask(url = tf.absolutePath, fileName = "")
            val latch = CountDownLatch(1)
            Engine.start(task, 2) { t ->
                if (t.status == Status.DONE || t.status == Status.ERROR) latch.countDown()
            }
            // Engine.start menyetel ulang limiter dari preferensi; pasang ulang setelahnya
            Engine.Limiter.kbps = 64
            assertTrue(latch.await(60, TimeUnit.SECONDS), "status=${task.status} err=${task.error}")
            assertEquals(Status.DONE, task.status, task.error)
            assertTrue(seederB.handshakes.get() >= 1, "klien harus connects ke peer hasil pex")
            assertContentEquals(fx.content, File(task.savedPath!!).readBytes())
        }
        seederA.close()
        seederB.close()
    }

    @Test fun magnetTanpaTrackerEndToEndLewatDht() {
        val dir = tempDir("magnet-dht")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val fx = fixture()
        val metadata = benc(fx.infoMap)
        val seeder = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash, metadata = metadata)
        val node = FakeDhtNode("127.0.0.1", seeder.port)
        val old = Dht.bootstrapHosts
        try {
            Dht.bootstrapHosts = listOf("127.0.0.1:${node.port}")
            val hex = fx.infoHash.joinToString("") { "%02x".format(it) }
            val task = DownloadTask(url = "magnet:?xt=urn:btih:$hex&dn=tes.bin", fileName = "")
            val latch = CountDownLatch(1)
            Engine.start(task, 2) { t ->
                if (t.status == Status.DONE || t.status == Status.ERROR) latch.countDown()
            }
            assertTrue(latch.await(60, TimeUnit.SECONDS), "status=${task.status} err=${task.error}")
            assertEquals(Status.DONE, task.status, task.error)
            assertContentEquals(fx.content, File(task.savedPath!!).readBytes())
            assertTrue(seeder.sawExtBit, "klien harus memasang bit ekstensi BEP 10")
            assertTrue(node.queries.get() >= 1, "DHT harus benar-benar ditanya")
        } finally {
            Dht.bootstrapHosts = old
            node.close()
            seeder.close()
        }
    }

    @Test fun trackerHttpMemberiPeerKompak() {
        FakeTracker(listOf("127.0.0.1" to 6881, "10.0.0.5" to 9000)).use { tracker ->
            val peers = Tracker.announceHttp(
                "http://127.0.0.1:${tracker.port}/announce",
                ByteArray(20), Tracker.newPeerId(), 0, 1000, "started"
            )
            assertEquals(2, peers.size)
            assertEquals(Peer("127.0.0.1", 6881), peers[0])
            assertEquals(Peer("10.0.0.5", 9000), peers[1])
        }
    }

    @Test fun trackerHttpLewatGuardUntukLayarRumah() {
        // Guard.check sebelum koneksi apa pun -> BlockedException tanpa jaringan
        assertFailsWith<Guard.BlockedException> {
            Tracker.announceHttp("http://layarrumah.stream/announce", ByteArray(20), Tracker.newPeerId(), 0, 0, "started")
        }
    }

    @Test fun trackerUdpSesuaiBep15() {
        val sock = DatagramSocket(0)
        val serverPort = sock.localPort
        val receivedInfoHash = AtomicReference<ByteArray?>()
        val receivedMagic = AtomicReference<Long?>(null)
        val server = thread(isDaemon = true) {
            try {
                val buf = ByteArray(256)
                // connect
                val p1 = DatagramPacket(buf, buf.size)
                sock.receive(p1)
                receivedMagic.set(ByteBuffer.wrap(p1.data, 0, 8).long)
                val txn1 = ByteBuffer.wrap(p1.data, 12, 4).int
                val resp1 = ByteBuffer.allocate(16).putInt(0).putInt(txn1).putLong(0x0102030405060708L).array()
                sock.send(DatagramPacket(resp1, resp1.size, p1.address, p1.port))
                // announce
                val p2 = DatagramPacket(buf, buf.size)
                sock.receive(p2)
                receivedInfoHash.set(p2.data.copyOfRange(16, 36))
                val txn2 = ByteBuffer.wrap(p2.data, 12, 4).int
                val compact = byteArrayOf(127, 0, 0, 1, (6888 shr 8).toByte(), (6888 and 0xFF).toByte())
                val resp2 = ByteBuffer.allocate(20 + compact.size)
                    .putInt(1).putInt(txn2).putInt(60).putInt(0).putInt(1).put(compact).array()
                sock.send(DatagramPacket(resp2, resp2.size, p2.address, p2.port))
            } catch (_: Exception) {
            }
        }
        val fx = fixture(total = 1000, pieceLength = 512)
        val peers = Tracker.announceUdp(
            "udp://127.0.0.1:$serverPort/announce", fx.infoHash, Tracker.newPeerId(), 0, 1000, 2
        )
        server.join(5000)
        sock.close()
        assertEquals(1, peers.size)
        assertEquals(Peer("127.0.0.1", 6888), peers[0])
        // magic BEP 15 + info_hash terkirim benar
        assertEquals(0x41727101980L, receivedMagic.get())
        assertContentEquals(fx.infoHash, receivedInfoHash.get())
    }

    @Test fun bitmapResumeRoundTrip() {
        val done = BooleanArray(20).also { it[0] = true; it[7] = true; it[19] = true }
        val enc = TorrentClient.encodeDone(done)
        val raw = TorrentClient.decodeDone(enc, 20)
        assertNotNull(raw)
        val back = BooleanArray(20) { i -> (raw[i / 8].toInt() and (1 shl (i % 8))) != 0 }
        assertContentEquals(done, back)
        // rusak / panjang salah -> null (resume mulai bersih, bukan korup diam-diam)
        assertEquals(null, TorrentClient.decodeDone("bukan-base64!!!", 20))
        assertEquals(null, TorrentClient.decodeDone(enc, 40))
    }

    @Test fun unduhEndToEndLewatEngine() {
        val dir = tempDir("e2e")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val fx = fixture()
        val seeder = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash)
        FakeTracker(listOf("127.0.0.1" to seeder.port)).use { tracker ->
            val tf = File(dir, "tes.torrent").apply {
                writeBytes(assembleTorrent(fx, "http://127.0.0.1:${tracker.port}/announce"))
            }
            val task = DownloadTask(url = tf.absolutePath, fileName = "")
            val latch = CountDownLatch(1)
            Engine.start(task, 4) { t ->
                if (t.status == Status.DONE || t.status == Status.ERROR) latch.countDown()
            }
            assertTrue(latch.await(60, TimeUnit.SECONDS), "unduhan harus selesai; status=${task.status} err=${task.error}")
            assertEquals(Status.DONE, task.status, task.error)
            assertEquals("tes.bin", task.fileName)
            assertEquals(300_000L, task.totalSize)
            assertNotNull(task.savedPath)
            assertContentEquals(fx.content, File(task.savedPath!!).readBytes())
            assertNotNull(task.sha256)
            // SEKUENSIAL ala unduhan biasa: piece diminta urut 0,0,..,1,1,.. (satu peer)
            val order = seeder.requestOrder.toList()
            for (i in 1 until order.size) assertTrue(order[i] >= order[i - 1], "urutan piece rusak di $i: $order")
            assertEquals(listOf(0, 1, 2, 3, 4), order.distinct())
        }
        seeder.close()
    }

    @Test fun pieceRusakDiulangSampaiBenar() {
        val dir = tempDir("corrupt")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val fx = fixture()
        val seeder = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash, corruptFirstBlockOfPiece0 = true)
        try {
            val info = TorrentInfo.parse(assembleTorrent(fx, "http://127.0.0.1:1/announce"))
            val part = File(dir, "part_corrupt.bin")
            RandomAccessFile(part, "rw").use { it.setLength(info.totalLength) }
            val done = BooleanArray(info.nPieces)
            TorrentClient.download(
                info, listOf(Peer("127.0.0.1", seeder.port)), part, done, 1,
                AtomicBoolean(false), Engine.SpeedWindow(), Tracker.newPeerId(), AtomicLong(), { emptyList() }
            )
            assertTrue(done.all { it })
            assertContentEquals(fx.content, part.readBytes())
            // piece 0 pernah diminta ulang (retry hash)
            assertTrue(seeder.requestOrder.count { it == 0 } > 4, "harus ada retry piece 0")
        } finally {
            seeder.close()
        }
    }

    @Test fun peerJahatDiblokirPieceDiambilPeerLain() {
        // uji nyata 21 Des: satu peer swarm publik mengirim piece rusak berulang — dulu
        // seluruh unduhan gagal ("gagal verifikasi 3x"); kini peer itu diblokir
        val dir = tempDir("jahat")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val fx = fixture()
        val jahat = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash, alwaysCorruptPiece0 = true)
        val jujur = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash)
        try {
            val info = TorrentInfo.parse(assembleTorrent(fx, "http://127.0.0.1:1/announce"))
            val part = File(dir, "part_jahat.bin")
            RandomAccessFile(part, "rw").use { it.setLength(info.totalLength) }
            val done = BooleanArray(info.nPieces)
            // peer jahat lebih dulu dan diberi kembali tiap isi ulang: tetap harus diabaikan
            TorrentClient.download(
                info, listOf(Peer("127.0.0.1", jahat.port), Peer("127.0.0.1", jujur.port)), part, done, 1,
                AtomicBoolean(false), Engine.SpeedWindow(), Tracker.newPeerId(), AtomicLong(),
                { listOf(Peer("127.0.0.1", jahat.port), Peer("127.0.0.1", jujur.port)) }
            )
            assertTrue(done.all { it })
            assertContentEquals(fx.content, part.readBytes())
            assertEquals(1, jahat.handshakes.get(), "peer jahat tidak boleh disambung lagi setelah diblokir")
            // piece 64 KB = 4 blok 16 KB per permintaan; 2 kesempatan = 8 permintaan blok
            assertEquals(8, jahat.requestOrder.count { it == 0 }, "peer jahat diberi tepat 2 kesempatan untuk piece 0")
        } finally {
            jahat.close(); jujur.close()
        }
    }

    @Test fun resumeMelewatiPieceYangSudahSelesai() {
        val dir = tempDir("resume")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val fx = fixture()
        val seeder = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash)
        try {
            val info = TorrentInfo.parse(assembleTorrent(fx, "http://127.0.0.1:1/announce"))
            val part = File(dir, "part_resume.bin")
            // piece 0 "sudah diunduh" sebelumnya: isinya benar + bitmap say done
            RandomAccessFile(part, "rw").use { raf ->
                raf.setLength(info.totalLength)
                raf.seek(0)
                raf.write(fx.content, 0, info.pieceLenAt(0).toInt())
            }
            val done = BooleanArray(info.nPieces).also { it[0] = true }
            TorrentClient.download(
                info, listOf(Peer("127.0.0.1", seeder.port)), part, done, 1,
                AtomicBoolean(false), Engine.SpeedWindow(), Tracker.newPeerId(),
                AtomicLong(info.pieceLenAt(0)), { emptyList() }
            )
            assertTrue(done.all { it })
            assertContentEquals(fx.content, part.readBytes())
            // peer tidak pernah diminta piece 0
            assertFalse(seeder.requestOrder.contains(0), "piece done tidak boleh diminta ulang")
        } finally {
            seeder.close()
        }
    }

    @Test fun repoRemoveMenghapusSalinanTorrent() {
        val dir = tempDir("repo")
        val plat = TestPlatform(dir)
        Kilat.platform = plat
        val dirT = File(plat.workDir, "torrents").apply { mkdirs() }
        val f = File(dirT, "t_uji.torrent").apply { writeBytes("abc".toByteArray()) }
        val task = DownloadTask(url = f.absolutePath, fileName = "")
        Repo.add(task)
        assertTrue(f.exists(), "salinan harus ada sebelum remove")
        Repo.remove(task.id)
        assertFalse(f.exists(), "salinan .torrent harus ikut terhapus bersama task")
        // URL di luar folder torrents tidak boleh disentuh
        val luar = File(dir, "lain.torrent").apply { writeBytes("abc".toByteArray()) }
        val t2 = DownloadTask(url = luar.absolutePath, fileName = "")
        Repo.add(t2)
        Repo.remove(t2.id)
        assertTrue(luar.exists(), "berkas di luar torrents/ bukan milik engine")
    }

    @Test fun magnetParse() {
        val hex = "0123456789abcdef0123456789abcdef01234567"
        val m = Magnet.parse(
            "magnet:?xt=urn:btih:$hex&dn=Contoh%20Berkas" +
                "&tr=http%3A%2F%2Ftracker.example%3A80%2Fannounce&tr=udp%3A%2F%2Ftracker2.example%3A6969"
        )
        assertEquals(20, m.infoHash.size)
        assertEquals(hex.chunked(2).map { it.toInt(16).toByte() }.toList(), m.infoHash.toList())
        assertEquals("Contoh Berkas", m.name)
        assertEquals(
            listOf("http://tracker.example:80/announce", "udp://tracker2.example:6969"),
            m.trackers
        )
        // base32 32 karakter menghasilkan hash yang sama
        val m2 = Magnet.parse("magnet:?xt=urn:btih:" + b32encode(m.infoHash))
        assertEquals(m.infoHash.toList(), m2.infoHash.toList())
        // penolakan jujur: v2, hash pendek, tanpa xt
        assertFailsWith<IllegalArgumentException> { Magnet.parse("magnet:?xt=urn:btmh:" + "a".repeat(40)) }
        assertFailsWith<IllegalArgumentException> { Magnet.parse("magnet:?xt=urn:btih:pendek") }
        assertFailsWith<IllegalArgumentException> { Magnet.parse("magnet:?dn=tanpa-xt") }
    }

    private fun b32encode(bytes: ByteArray): String {
        val alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val sb = StringBuilder()
        var buf = 0
        var bits = 0
        for (b in bytes) {
            buf = (buf shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(alpha[(buf shr bits) and 31])
            }
        }
        if (bits > 0) sb.append(alpha[(buf shl (5 - bits)) and 31])
        return sb.toString()
    }

    @Test fun bencodeEncodeRoundTrip() {
        val v = mapOf("b" to listOf(1L, 2L), "a" to "x".toByteArray(), "i" to 7L)
        val dec = Bencode.decode(Bencode.encode(v)) as Map<*, *>
        assertEquals(listOf(1L, 2L), dec["b"])
        assertContentEquals("x".toByteArray(), dec["a"] as ByteArray)
        assertEquals(7L, dec["i"])
    }

    @Test fun magnetEndToEndLewatEngine() {
        val dir = tempDir("magnet-e2e")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val fx = fixture()
        val metadata = benc(fx.infoMap)
        val seeder = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash, metadata = metadata)
        FakeTracker(listOf("127.0.0.1" to seeder.port)).use { tracker ->
            val hex = fx.infoHash.joinToString("") { "%02x".format(it) }
            val magnet = "magnet:?xt=urn:btih:$hex&dn=tes.bin&tr=" +
                java.net.URLEncoder.encode("http://127.0.0.1:${tracker.port}/announce", "UTF-8")
            val task = DownloadTask(url = magnet, fileName = "")
            val latch = CountDownLatch(1)
            Engine.start(task, 2) { t ->
                if (t.status == Status.DONE || t.status == Status.ERROR) latch.countDown()
            }
            assertTrue(latch.await(60, TimeUnit.SECONDS), "status=${task.status} err=${task.error}")
            assertEquals(Status.DONE, task.status, task.error)
            assertEquals("tes.bin", task.fileName)
            assertContentEquals(fx.content, File(task.savedPath!!).readBytes())
            assertTrue(seeder.sawExtBit, "klien harus memasang bit ekstensi BEP 10")
            assertTrue(seeder.metadataServed.get() > 0, "metadata harus dilayani seeder")
        }
        seeder.close()
    }

    @Test fun peerSebagianPunyaSemuaPieceTetapSelesai() {
        val dir = tempDir("sebagian")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val fx = fixture()
        // seeder A hanya punya piece 1 dan 2; seeder B punya semuanya
        val seederA = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash, havePieces = { it == 1 || it == 2 })
        val seederB = FakeSeeder(fx.content, fx.pieceLength, fx.infoHash)
        try {
            val info = TorrentInfo.parse(assembleTorrent(fx, "http://127.0.0.1:1/announce"))
            val part = File(dir, "part_sebagian.bin")
            RandomAccessFile(part, "rw").use { it.setLength(info.totalLength) }
            val done = BooleanArray(info.nPieces)
            TorrentClient.download(
                info,
                listOf(Peer("127.0.0.1", seederA.port), Peer("127.0.0.1", seederB.port)),
                part, done, 2,
                AtomicBoolean(false), Engine.SpeedWindow(), Tracker.newPeerId(), AtomicLong(), { emptyList() }
            )
            assertTrue(done.all { it })
            assertContentEquals(fx.content, part.readBytes())
        } finally {
            seederA.close(); seederB.close()
        }
    }

    /** Unduhan HTTP multi-koneksi: tiap jalur (bagian bilah ala IDM) terisi BERSAMAAN, bukan
     *  berurutan dari depan, dan berkas hasilnya utuh. */
    @Test fun httpTiapJalurTerisiBersamaan() {
        val dir = tempDir("jalur-http")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val data = ByteArray(24 shl 20) { ((it * 31 + 7) % 251).toByte() }
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.executor = java.util.concurrent.Executors.newCachedThreadPool()
        srv.createContext("/f.bin") { ex ->
            val r = ex.requestHeaders.getFirst("Range")
            var a = 0L; var b = data.size - 1L
            if (r != null) {
                val m = Regex("bytes=(\\d+)-(\\d*)").find(r)!!
                a = m.groupValues[1].toLong(); m.groupValues[2].takeIf { it.isNotEmpty() }?.let { b = it.toLong() }
                ex.responseHeaders.add("Content-Range", "bytes $a-$b/${data.size}")
            }
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            val len = b - a + 1
            ex.sendResponseHeaders(if (r != null) 206 else 200, if (ex.requestMethod == "HEAD") -1 else len)
            if (ex.requestMethod != "HEAD") runCatching {
                ex.responseBody.use { os ->
                    var pos = a
                    while (pos <= b) { // diperlambat supaya keadaan di tengah jalan bisa diamati
                        val n = minOf(65_536L, b - pos + 1).toInt()
                        os.write(data, pos.toInt(), n); os.flush(); pos += n
                        Thread.sleep(15)
                    }
                }
            }
            ex.close()
        }
        srv.start()
        try {
            val task = DownloadTask(url = "http://127.0.0.1:${srv.address.port}/f.bin", fileName = "f.bin")
            val latch = CountDownLatch(1)
            Engine.start(task, 8) { t -> if (t.status == Status.DONE || t.status == Status.ERROR) latch.countDown() }
            var terbanyak = 0
            while (latch.count > 0 && task.status != Status.DONE) {
                if (task.progress() in 0.02f..0.25f) { // putaran pertama: 8 chunk pertama yang diambil
                    val p = task.laneProgress()
                    if (p != null) terbanyak = maxOf(terbanyak, p.count { it > 0f })
                }
                Thread.sleep(10)
            }
            assertTrue(latch.await(60, TimeUnit.SECONDS), "status=${task.status} err=${task.error}")
            assertEquals(Status.DONE, task.status, task.error)
            assertEquals(8, task.lanes)
            assertTrue(terbanyak >= 6, "jalur yang terisi bersamaan di tengah unduhan: $terbanyak dari 8")
            assertContentEquals(data, File(task.savedPath!!).readBytes())
        } finally { srv.stop(0) }
    }

    /** Sisa unduhan GAGAL tak disapu pembersih (dulu terhapus -> "Coba lagi" mulai dari nol). */
    @Test fun sisaUnduhanGagalTakDisapu() {
        val dir = tempDir("sapu-gagal")
        Kilat.platform = TestPlatform(dir)
        val t = DownloadTask(url = "https://example.com/a.bin", fileName = "a.bin", status = Status.ERROR)
        Repo.add(t)
        try {
            val part = t.partFile().apply { writeBytes(ByteArray(10)) }
            val ytv = File(Kilat.platform.workDir, "part_ytv-${t.id}.bin").apply { writeBytes(ByteArray(10)) }
            Repo.sweepOrphanParts()
            assertTrue(part.exists() && ytv.exists(), "sisa unduhan gagal harus tetap ada")
            t.status = Status.DONE
            Repo.sweepOrphanParts()
            assertFalse(part.exists() || ytv.exists(), "selesai: sisa boleh dibuang")
        } finally { Repo.remove(t.id) }
    }

    /** HTTP gagal di tengah (server galat) lalu "Coba lagi": lanjut dari sisa, bukan dari nol. */
    @Test fun httpGagalDiulangMelanjutkan() {
        val dir = tempDir("ulang-http")
        Kilat.platform = TestPlatform(dir)
        Engine.Limiter.kbps = 0
        val data = ByteArray(16 shl 20) { ((it * 13 + 5) % 251).toByte() }
        val terkirim = AtomicLong(0)
        val rusak = AtomicBoolean(false)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.executor = java.util.concurrent.Executors.newCachedThreadPool()
        srv.createContext("/f.bin") { ex ->
            val r = ex.requestHeaders.getFirst("Range")
            if (rusak.get() && r != null && !r.startsWith("bytes=0-0")) {
                ex.sendResponseHeaders(500, -1); ex.close(); return@createContext
            }
            var a = 0L; var b = data.size - 1L
            if (r != null) {
                val m = Regex("bytes=(\\d+)-(\\d*)").find(r)!!
                a = m.groupValues[1].toLong(); m.groupValues[2].takeIf { it.isNotEmpty() }?.let { b = it.toLong() }
                ex.responseHeaders.add("Content-Range", "bytes $a-$b/${data.size}")
            }
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            ex.sendResponseHeaders(if (r != null) 206 else 200, if (ex.requestMethod == "HEAD") -1 else b - a + 1)
            if (ex.requestMethod != "HEAD") runCatching {
                ex.responseBody.use { os ->
                    var pos = a
                    while (pos <= b) {
                        val n = minOf(65_536L, b - pos + 1).toInt()
                        os.write(data, pos.toInt(), n); pos += n; terkirim.addAndGet(n.toLong())
                        Thread.sleep(2)
                    }
                }
            }
            ex.close()
        }
        srv.start()
        try {
            val task = DownloadTask(url = "http://127.0.0.1:${srv.address.port}/f.bin", fileName = "f.bin")
            val l1 = CountDownLatch(1)
            Engine.start(task, 4) { t -> if (t.status == Status.DONE || t.status == Status.ERROR) l1.countDown() }
            // biarkan ±40% masuk, lalu server mulai galat -> unduhan GAGAL
            val batas = System.currentTimeMillis() + 30_000
            while (task.downloadedBytes < data.size * 0.4 && System.currentTimeMillis() < batas) Thread.sleep(5)
            rusak.set(true)
            assertTrue(l1.await(60, TimeUnit.SECONDS))
            assertEquals(Status.ERROR, task.status)
            val sudah = task.downloadedBytes
            assertTrue(sudah > 0, "harus ada progres sebelum gagal")
            Repo.sweepOrphanParts() // layanan nyala lagi saat "Coba lagi"
            rusak.set(false); terkirim.set(0)
            val l2 = CountDownLatch(1)
            Engine.start(task, 4) { t -> if (t.status == Status.DONE || t.status == Status.ERROR) l2.countDown() }
            assertTrue(l2.await(60, TimeUnit.SECONDS))
            assertEquals(Status.DONE, task.status, task.error)
            assertContentEquals(data, File(task.savedPath!!).readBytes())
            // ulangan hanya mengambil sisa (+ toleransi chunk yang sedang jalan saat gagal)
            assertTrue(terkirim.get() <= data.size - sudah + (4L shl 20),
                "ulangan mengunduh ${terkirim.get()} B padahal sisa ${data.size - sudah} B")
        } finally { srv.stop(0) }
    }
}

// ---------- platform uji ----------

private class TestPlatform(dir: File) : Platform {
    override val workDir: File = File(dir, "work").apply { mkdirs() }
    private val downloadsDir = File(dir, "downloads").apply { mkdirs() }
    private val prefsByName = HashMap<String, Prefs>()
    override fun prefs(name: String): Prefs = prefsByName.getOrPut(name) {
        object : Prefs {
            private val s = HashMap<String, String>()
            private val i = HashMap<String, Int>()
            private val b = HashMap<String, Boolean>()
            override fun getInt(key: String, def: Int) = i[key] ?: def
            override fun putInt(key: String, value: Int) { i[key] = value }
            override fun getBoolean(key: String, def: Boolean) = b[key] ?: def
            override fun putBoolean(key: String, value: Boolean) { b[key] = value }
            override fun getString(key: String, def: String?) = s[key] ?: def
            override fun putString(key: String, value: String?) { if (value == null) s.remove(key) else s[key] = value }
        }
    }
    override fun log(level: Char, msg: String, t: Throwable?) { /* diem */ }
    override fun exists(displayName: String) = File(downloadsDir, displayName).exists()
    override fun store(displayName: String, category: String, mime: String, source: File): String {
        val target = File(downloadsDir, displayName)
        source.copyTo(target, overwrite = true)
        source.delete()
        return target.absolutePath
    }
    override fun storeTree(folderName: String, category: String, entries: List<TreeEntry>, source: File): String {
        val base = File(downloadsDir, folderName).apply { mkdirs() }
        RandomAccessFile(source, "r").use { raf ->
            for (e in entries) {
                val out = File(base, e.relPath.replace('/', File.separatorChar))
                out.parentFile?.mkdirs()
                raf.seek(e.offset)
                val buf = ByteArray(1 shl 20)
                out.outputStream().use { os ->
                    var left = e.length
                    while (left > 0) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n <= 0) break
                        os.write(buf, 0, n)
                        left -= n
                    }
                }
            }
        }
        source.delete()
        return base.absolutePath
    }
    override fun mux(video: File, audio: File, outDir: File, baseName: String) =
        MuxResult(File(outDir, "$baseName.mp4"), "mp4")
    override fun mimeOf(f: File, videoKind: Boolean) = null
    override fun hasVideoAndAudio(f: File) = false
    override fun onQueueChanged() {}
}

// ---------- bencode encoder (untuk membuat torrent uji) ----------

private fun benc(v: Any?): ByteArray {
    val o = ByteArrayOutputStream()
    fun w(s: String) = o.write(s.toByteArray(Charsets.UTF_8))
    fun enc(v: Any?) {
        when (v) {
            is Long -> w("i${v}e")
            is Int -> w("i${v}e")
            is ByteArray -> { w("${v.size}:"); o.write(v) }
            is String -> { val b = v.toByteArray(Charsets.UTF_8); w("${b.size}:"); o.write(b) }
            is List<*> -> { w("l"); v.forEach { enc(it) }; w("e") }
            is Map<*, *> -> {
                w("d")
                @Suppress("UNCHECKED_CAST")
                (v as Map<String, Any?>).entries.sortedBy { it.key }.forEach { e ->
                    w("${e.key.length}:"); o.write(e.key.toByteArray(Charsets.UTF_8)); enc(e.value)
                }
                w("e")
            }
            else -> throw IllegalArgumentException("benc: $v")
        }
    }
    enc(v)
    return o.toByteArray()
}

private fun sha1(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(b)

/** compact peer 6 byte: IPv4 + port big-endian. */
private fun compact6(host: String, port: Int): ByteArray {
    val ip = host.split(".").map { it.toInt().toByte() }.toByteArray()
    return ip + byteArrayOf(((port shr 8) and 0xFF).toByte(), (port and 0xFF).toByte())
}

/** compact node info BEP 5: node ID 20 byte + IP:port 6 byte. */
private fun compactNode(host: String, port: Int, seed: Int): ByteArray =
    ByteArray(20) { (it + seed).toByte() } + compact6(host, port)

/** Konten uji deterministik + torrent satu berkas + infoHash-nya. */
private class Fixture(val content: ByteArray, val pieceLength: Int, val infoMap: Map<String, Any?>, val infoHash: ByteArray)

private fun fixture(total: Int = 300_000, pieceLength: Int = 65_536, name: String = "tes.bin"): Fixture {
    val content = ByteArray(total) { ((it.toLong() * 31 + 7) % 251).toByte() }
    val pieces = ByteArrayOutputStream()
    val md = MessageDigest.getInstance("SHA-1")
    var off = 0
    while (off < content.size) {
        val end = minOf(off + pieceLength, content.size)
        md.update(content, off, end - off)
        pieces.write(md.digest())
        md.reset()
        off = end
    }
    val infoMap = linkedMapOf<String, Any?>(
        "length" to content.size.toLong(),
        "name" to name,
        "piece length" to pieceLength.toLong(),
        "pieces" to pieces.toByteArray()
    )
    val infoHash = sha1(benc(infoMap))
    return Fixture(content, pieceLength, infoMap, infoHash)
}

private fun assembleTorrent(fx: Fixture, announce: String): ByteArray =
    benc(linkedMapOf("announce" to announce, "info" to fx.infoMap))

// ---------- tracker HTTP palsu ----------

private class FakeTracker(val peers: List<Pair<String, Int>>) : AutoCloseable {
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val port: Int get() = server.address.port
    init {
        server.createContext("/announce") { ex ->
            val compact = ByteArrayOutputStream()
            peers.forEach { (ip, p) ->
                ip.split(".").forEach { compact.write(it.toInt()) }
                compact.write((p shr 8) and 0xFF); compact.write(p and 0xFF)
            }
            val body = benc(mapOf("interval" to 60L, "peers" to compact.toByteArray()))
            ex.responseHeaders.add("Content-Type", "text/plain")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
    }
    override fun close() = server.stop(0)
}

// ---------- seeder peer BEP 3 palsu ----------

/** Node DHT palsu (BEP 5 / KRPC atas UDP): menjawab get_peers dengan satu peer tetap. */
private class FakeDhtNode(
    private val peerHost: String,
    private val peerPort: Int,
    /** node DHT tambahan dalam respons `nodes` (compact 26 byte ber-IP, BEP 5). */
    private val extraNodes: List<Pair<String, Int>> = emptyList(),
    /** ganti daftar peer respons `values`; null = [peerHost:peerPort]. */
    private val peersOverride: List<Pair<String, Int>>? = null
) : AutoCloseable {
    val sock = DatagramSocket(0)
    val port: Int get() = sock.localPort
    val queries = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile private var stop = false
    private val worker = thread(isDaemon = true) {
        val buf = ByteArray(8192)
        while (!stop) {
            try {
                sock.soTimeout = 300
                val p = DatagramPacket(buf, buf.size)
                sock.receive(p)
                queries.incrementAndGet()
                @Suppress("UNCHECKED_CAST")
                val d = Bencode.decode(p.data.copyOf(p.length)) as? Map<String, Any?> ?: continue
                if ((d["y"] as? ByteArray)?.toString(Charsets.ISO_8859_1) != "q") continue
                if ((d["q"] as? ByteArray)?.toString(Charsets.ISO_8859_1) != "get_peers") continue
                val txn = d["t"] as? ByteArray ?: continue
                val list = peersOverride ?: listOf(peerHost to peerPort)
                val r = mutableMapOf<String, Any?>(
                    "id" to ByteArray(20) { (it + 3).toByte() },
                    "token" to "tok".toByteArray()
                )
                if (list.isNotEmpty()) r["values"] = list.map { compact6(it.first, it.second) }
                if (extraNodes.isNotEmpty()) {
                    r["nodes"] = extraNodes.mapIndexed { i, n -> compactNode(n.first, n.second, i + 11) }
                        .fold(ByteArray(0)) { acc, b -> acc + b }
                }
                val resp = benc(mapOf("t" to txn, "y" to "r".toByteArray(), "r" to r))
                sock.send(DatagramPacket(resp, resp.size, p.address, p.port))
            } catch (_: Exception) {
            }
        }
    }

    override fun close() {
        stop = true
        runCatching { sock.close() }
    }
}

private class FakeSeeder(
    private val content: ByteArray,
    private val pieceLength: Int,
    private val infoHash: ByteArray,
    private val havePieces: (Int) -> Boolean = { true },
    private val corruptFirstBlockOfPiece0: Boolean = false,
    /** Peer jahat: piece 0 SELALU rusak (uji blokir peer). */
    private val alwaysCorruptPiece0: Boolean = false,
    /** dict `info` bencoded — bila ada, seeder melayani metadata BEP 9 (jalur magnet). */
    private val metadata: ByteArray? = null,
    /** Peer tambahan untuk pesan BEP 11 ut_pex (added). */
    private val pexPeer: Peer? = null
) : AutoCloseable {
    val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val requestOrder = java.util.Collections.synchronizedList(mutableListOf<Int>())
    /** true bila klien memasang bit ekstensi BEP 10 di handshake. */
    @Volatile var sawExtBit = false
    val metadataServed = java.util.concurrent.atomic.AtomicInteger(0)
    /** Jumlah koneksi handshake diterima (amati pex: klien connects ke peer hasil pex). */
    val handshakes = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile private var stop = false
    private val corrupted = AtomicBoolean(corruptFirstBlockOfPiece0)
    private val acceptor = thread(isDaemon = true) {
        while (!stop) {
            val s = try { server.accept() } catch (e: Exception) { break }
            thread(isDaemon = true) { handle(s) }
        }
    }

    private fun handle(s: Socket) {
        try {
            handshakes.incrementAndGet()
            s.tcpNoDelay = true
            s.soTimeout = 30_000
            val input = DataInputStream(s.getInputStream())
            val output = DataOutputStream(s.getOutputStream())
            // kirim handshake dulu (jangan baca dulu: deadlock seperti di klien)
            output.write(19)
            output.write("BitTorrent protocol".toByteArray(Charsets.ISO_8859_1))
            output.write(ByteArray(8).also { it[5] = 0x10 }) // bit ekstensi BEP 10/11
            output.write(infoHash)
            output.write(ByteArray(20))
            output.flush()
            // handshake klien: pstrlen + pstr + reserved + info_hash + peer_id
            val psl = input.readUnsignedByte()
            val hs = ByteArray(psl + 8 + 20 + 20)
            input.readFully(hs)
            if (!hs.copyOfRange(psl + 8, psl + 28).contentEquals(infoHash)) { s.close(); return }
            // bit ekstensi BEP 10 di reserved klien: hs = pstr(19)+reserved(8)+ih+pid
            if ((hs[psl + 5].toInt() and 0x10) != 0) sawExtBit = true
            // bitfield (MSB-first) lalu unchoke — urutan penting: bitfield dibaca sebelum claim
            val nPieces = (content.size + pieceLength - 1) / pieceLength
            val bf = ByteArray((nPieces + 7) / 8)
            for (i in 0 until nPieces) {
                if (havePieces(i)) bf[i / 8] = (bf[i / 8].toInt() or (1 shl (7 - (i % 8)))).toByte()
            }
            send(output, 5, bf)
            send(output, 1, ByteArray(0))
            // extended handshake (BEP 9/10): metadata_size kunci TOP-LEVEL, m berisi daftar ekstensi
            val meta = metadata
            val mDict = mutableMapOf<String, Any?>("ut_pex" to 1L)
            val extTop = mutableMapOf<String, Any?>("m" to mDict)
            if (meta != null) {
                mDict["ut_metadata"] = 1L
                extTop["metadata_size"] = meta.size.toLong()
            }
            send(output, 20, byteArrayOf(0) + benc(extTop))
            // BEP 11: pesan pex — added = peer baru (compact 6 byte)
            val pex = pexPeer
            if (pex != null) {
                send(output, 20, byteArrayOf(1) + benc(mapOf("added" to compact6(pex.host, pex.port))))
            }
            while (!stop) {
                val msg = readMsg(input) ?: continue // keep-alive
                when (msg.first) {
                    20 -> {
                        // BEP 9: ext id 1 = request metadata (klien memakai id yang kami iklankan)
                        val pl = msg.second
                        if (meta != null && pl.isNotEmpty() && pl[0] == 1.toByte()) {
                            @Suppress("UNCHECKED_CAST")
                            val rq = runCatching { Bencode.decode(pl.copyOfRange(1, pl.size)) }.getOrNull() as? Map<String, Any?>
                            if ((rq?.get("msg_type") as? Long) == 0L) {
                                val piece = (rq["piece"] as? Long)?.toInt() ?: -1
                                val off = piece * 16384
                                if (piece >= 0 && off < meta.size) {
                                    val end = minOf(off + 16384, meta.size)
                                    metadataServed.incrementAndGet()
                                    send(output, 20, byteArrayOf(1) +
                                        benc(mapOf(
                                            "msg_type" to 1L,
                                            "piece" to piece.toLong(),
                                            "total_size" to meta.size.toLong()
                                        )) +
                                        meta.copyOfRange(off, end))
                                }
                            }
                        }
                        // ext id 0 (handshake klien) diabaikan
                    }
                    6 -> { // request: index, begin, length
                        val idx = intAt(msg.second, 0)
                        val begin = intAt(msg.second, 4)
                        val len = intAt(msg.second, 8)
                        requestOrder.add(idx)
                        if (!havePieces(idx)) continue // peer jujur: tidak punya = tidak melayani
                        val start = idx.toLong() * pieceLength + begin
                        if (start >= content.size) continue
                        val end = minOf(start + len, content.size.toLong()).toInt()
                        val data = content.copyOfRange(start.toInt(), end)
                        if (alwaysCorruptPiece0 && idx == 0 && begin == 0 ||
                            corruptFirstBlockOfPiece0 && idx == 0 && begin == 0 && corrupted.compareAndSet(true, false)) {
                            data[0] = (data[0].toInt() xor 0xFF).toByte()
                        }
                        send(output, 7, piecePayload(idx, begin, data))
                    }
                    // 2 interested, 8 cancel, 20 extended: diabaikan
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { s.close() }
        }
    }

    private fun piecePayload(idx: Int, begin: Int, data: ByteArray): ByteArray {
        val out = ByteArray(8 + data.size)
        ByteBuffer.wrap(out).putInt(0, idx).putInt(4, begin)
        System.arraycopy(data, 0, out, 8, data.size)
        return out
    }

    override fun close() {
        stop = true
        runCatching { server.close() }
        runCatching { acceptor.interrupt() }
    }
}

private fun send(out: DataOutputStream, id: Int, payload: ByteArray) {
    out.write(ByteBuffer.allocate(4).putInt(1 + payload.size).array())
    out.write(id)
    out.write(payload)
    out.flush()
}

private fun readMsg(input: DataInputStream): Pair<Int, ByteArray>? {
    val lenB = ByteArray(4)
    input.readFully(lenB)
    val len = ByteBuffer.wrap(lenB).int
    if (len == 0) return null // keep-alive
    val body = ByteArray(len)
    input.readFully(body)
    return (body[0].toInt() and 0xFF) to body.copyOfRange(1, body.size)
}

private fun intAt(b: ByteArray, off: Int): Int =
    ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
        ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
