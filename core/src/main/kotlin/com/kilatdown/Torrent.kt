// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Alamat peer (IP:port) hasil announce tracker. */
class Peer(val host: String, val port: Int) {
    override fun toString() = "$host:$port"
    override fun equals(other: Any?) = other is Peer && host == other.host && port == other.port
    override fun hashCode() = host.hashCode() * 31 + port
}

/**
 * Decoder bencode (BEP 3). Nilai decoded: Long | ByteArray | List<Any?> | Map<String, Any?>.
 * String diperlakukan sebagai byte mentah (aman untuk data biner seperti hash piece);
 * teks nama/judul tinggal di-UTF-8-kan pemakainya.
 */
object Bencode {
    fun decode(bytes: ByteArray): Any? = Cursor(bytes).value()

    /** Decode dict teratas sekaligus rentang byte mentah nilai kunci "info" (untuk info-hash). */
    fun decodeTopWithInfoSpan(bytes: ByteArray): Pair<Map<String, Any?>, ByteArray> {
        val c = Cursor(bytes)
        c.expect('d'.code.toByte())
        val map = LinkedHashMap<String, Any?>()
        var infoStart = -1
        var infoEnd = -1
        while (c.peek() != 'e'.code.toByte()) {
            val k = String(c.rawString(), Charsets.UTF_8)
            val s = c.pos
            val v = c.value()
            map[k] = v
            if (k == "info") { infoStart = s; infoEnd = c.pos }
        }
        c.expect('e'.code.toByte())
        if (infoStart < 0) throw IllegalArgumentException("Metadata 'info' tidak ditemukan")
        return Pair(map, bytes.copyOfRange(infoStart, infoEnd))
    }

    private class Cursor(val b: ByteArray) {
        var pos = 0
        private var depth = 0

        fun peek(): Byte {
            if (pos >= b.size) throw IllegalArgumentException("bencode: data habis di offset $pos")
            return b[pos]
        }

        fun expect(x: Byte) {
            val p = peek()
            if (p != x) {
                throw IllegalArgumentException("bencode: offset $pos diharapkan '${x.toInt().toChar()}', dapat '${p.toInt().toChar()}'")
            }
            pos++
        }

        fun value(): Any? {
            if (++depth > 64) throw IllegalArgumentException("bencode: nesting terlalu dalam")
            try {
                return when (peek()) {
                    'd'.code.toByte() -> dict()
                    'l'.code.toByte() -> list()
                    'i'.code.toByte() -> integer()
                    else -> rawString()
                }
            } finally { depth-- }
        }

        private fun dict(): Map<String, Any?> {
            expect('d'.code.toByte())
            val m = LinkedHashMap<String, Any?>()
            while (peek() != 'e'.code.toByte()) {
                val k = String(rawString(), Charsets.UTF_8)
                m[k] = value()
            }
            expect('e'.code.toByte())
            return m
        }

        private fun list(): List<Any?> {
            expect('l'.code.toByte())
            val l = ArrayList<Any?>()
            while (peek() != 'e'.code.toByte()) l.add(value())
            expect('e'.code.toByte())
            return l
        }

        private fun integer(): Long {
            expect('i'.code.toByte())
            val sb = StringBuilder()
            while (peek() != 'e'.code.toByte()) { sb.append(peek().toInt().toChar()); pos++ }
            expect('e'.code.toByte())
            val s = sb.toString()
            return s.toLongOrNull() ?: throw IllegalArgumentException("bencode: integer rusak '$s'")
        }

        fun rawString(): ByteArray {
            val sb = StringBuilder()
            while (peek() != ':'.code.toByte()) { sb.append(peek().toInt().toChar()); pos++ }
            expect(':'.code.toByte())
            if (sb.length > 9) throw IllegalArgumentException("bencode: panjang string tidak wajar")
            val n = sb.toString().toIntOrNull() ?: throw IllegalArgumentException("bencode: panjang string rusak")
            if (n < 0 || pos + n > b.size) throw IllegalArgumentException("bencode: string di luar batas data")
            val out = b.copyOfRange(pos, pos + n)
            pos += n
            return out
        }

        /** Dict di awal data + jumlah byte yang dikonsumsi (untuk pesan data BEP 9:
         *  dict + ekor metadata mentah; prefix panjang message mencakup keduanya).
         *  dict() sendiri sudah mengonsumsi 'd' pembuka — jangan expect dua kali. */
        fun dictSpan(): Pair<Map<String, Any?>, Int> {
            val m = dict()
            return m to pos
        }
    }

    /** Encoder bencode kanonik (kunci dict terurut) — extended handshake BEP 10
     *  dan request/piece metadata BEP 9. */
    fun encode(v: Any?): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        fun enc(v: Any?) {
            when (v) {
                is Long -> o.write("i${v}e".toByteArray(Charsets.ISO_8859_1))
                is Int -> o.write("i${v}e".toByteArray(Charsets.ISO_8859_1))
                is ByteArray -> {
                    o.write("${v.size}:".toByteArray(Charsets.ISO_8859_1)); o.write(v)
                }
                is String -> {
                    val b = v.toByteArray(Charsets.UTF_8)
                    o.write("${b.size}:".toByteArray(Charsets.ISO_8859_1)); o.write(b)
                }
                is List<*> -> {
                    o.write('l'.code.toInt()); v.forEach { enc(it) }; o.write('e'.code.toInt())
                }
                is Map<*, *> -> {
                    o.write('d'.code.toInt())
                    @Suppress("UNCHECKED_CAST")
                    (v as Map<String, Any?>).entries.sortedBy { it.key }.forEach { e ->
                        val kb = e.key.toByteArray(Charsets.UTF_8)
                        o.write("${kb.size}:".toByteArray(Charsets.ISO_8859_1)); o.write(kb); enc(e.value)
                    }
                    o.write('e'.code.toInt())
                }
                else -> throw IllegalArgumentException("bencode encode: ${v?.let { it::class.simpleName } ?: "null"}")
            }
        }
        enc(v)
        return o.toByteArray()
    }

    /** Lihat Cursor.dictSpan(). */
    fun dictSpan(bytes: ByteArray): Pair<Map<String, Any?>, Int> = Cursor(bytes).dictSpan()
}

/** Satu berkas dalam pohon torrent multi-file: relPath '/'-separated, offset di
 *  aliran piece kontigu, mime untuk platform simpan. */
data class TreeEntry(val relPath: String, val length: Long, val offset: Long, val mime: String = "")

/** Potong nama ke [maksByte] byte UTF-8 TANPA membuang ekstensi: yang dipendekkan bagian depannya.
 *  Batasnya byte, bukan huruf: ext4/Android membatasi 255 byte per nama. */
internal fun potongNama(nama: String, maksByte: Int = 200): String {
    if (nama.toByteArray(Charsets.UTF_8).size <= maksByte) return nama
    val ext = Regex("\\.[A-Za-z0-9]{1,10}$").find(nama)?.value ?: ""
    val sisa = maksByte - ext.length
    val sb = StringBuilder()
    var byte = 0
    var i = 0
    while (i < nama.length - ext.length) {
        val cp = nama.codePointAt(i)
        byte += when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
        if (byte > sisa) break
        sb.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    return sb.toString().trimEnd(' ', '.') + ext
}

/** Segmen path aman: buang ".."/kosong, karakter terlarang diganti "_"; nama berkas tetap berekstensi. */
private fun sanitizeRelPath(segs: List<String>): String? {
    val clean = segs.map { s ->
        s.replace(Regex("[\\\\/:*?\"<>|\r\n\t]"), "_").trim().trim('.').trim()
    }.filter { it.isNotEmpty() }
    if (clean.isEmpty()) return null
    fun susun(folder: Int, berkas: Int) =
        (clean.dropLast(1).map { potongNama(it, folder) } + potongNama(clean.last(), berkas)).joinToString("/")
    val biasa = susun(folder = 80, berkas = 200)
    return if (biasa.length <= 240) biasa else susun(folder = 40, berkas = 120)
}

/** Dua berkas bernama sama (mis. sesudah dipotong) diberi " (2)" di depan ekstensi supaya tidak saling menimpa. */
private fun jalurUnik(rel: String, terpakai: MutableSet<String>): String {
    var calon = rel
    var n = 2
    while (!terpakai.add(calon.lowercase())) {
        val titik = rel.lastIndexOf('.').takeIf { it > rel.lastIndexOf('/') + 1 } ?: rel.length
        calon = "${rel.substring(0, titik)} ($n)${rel.substring(titik)}"
        n++
    }
    return calon
}

/** Metadata .torrent hasil parse (satu berkas atau pohon multi-file). */
class TorrentInfo private constructor(
    val name: String,
    val totalLength: Long,
    val pieceLength: Int,
    val pieceHashes: List<ByteArray>,
    val infoHash: ByteArray,
    val announceUrls: List<String>,
    val singleFile: Boolean,
    /** Kunci `nodes` torrent tanpa tracker (BEP 5): node DHT ber-IP known untuk seed. */
    val seedNodes: List<Peer> = emptyList(),
    /** Pohon berkas torrent multi-file (kosong untuk torrent satu berkas). */
    val fileEntries: List<TreeEntry> = emptyList()
) {
    val nPieces: Int get() = pieceHashes.size

    /** Panjang byte piece ke-i (piece terakhir boleh lebih pendek). */
    fun pieceLenAt(i: Int): Long = minOf(pieceLength.toLong(), totalLength - i.toLong() * pieceLength)

    companion object {
        fun parse(bytes: ByteArray): TorrentInfo {
            val (root, infoRaw) = Bencode.decodeTopWithInfoSpan(bytes)
            val infoHash = MessageDigest.getInstance("SHA-1").digest(infoRaw)
            @Suppress("UNCHECKED_CAST")
            val info = root["info"] as? Map<String, Any?>
                ?: throw IllegalArgumentException("Metadata 'info' bukan dict")
            val urls = buildList {
                (root["announce"] as? ByteArray)?.toString(Charsets.UTF_8)?.trim()
                    ?.takeIf { it.isNotEmpty() }?.let { add(it) }
                (root["announce-list"] as? List<*>)?.forEach { tier ->
                    (tier as? List<*>)?.forEach { u ->
                        (u as? ByteArray)?.toString(Charsets.UTF_8)?.trim()
                            ?.takeIf { it.isNotEmpty() }?.let { add(it) }
                    }
                }
            }
            // torrent tanpa tracker: kunci `nodes` = daftar [host, port] node DHT (BEP 5)
            val seedNodes = (root["nodes"] as? List<*>)?.mapNotNull { e ->
                @Suppress("UNCHECKED_CAST")
                val pair = e as? List<*>
                val host = (pair?.get(0) as? ByteArray)?.toString(Charsets.UTF_8)?.trim()
                val port = (pair?.get(1) as? Long)?.toInt()
                if (!host.isNullOrBlank() && port != null && port in 1..65535) Peer(host, port) else null
            } ?: emptyList()
            return fromInfo(info, infoHash, urls, seedNodes)
        }

        /** Bangun dari dict `info` polos (metadata BEP 9 — jalur magnet). announce
         *  datang dari pemanggil (tracker tr= magnet), bukan dari metainfo. */
        fun fromInfoBytes(infoBytes: ByteArray, announceUrls: List<String>, expectHash: ByteArray? = null): TorrentInfo {
            val infoHash = MessageDigest.getInstance("SHA-1").digest(infoBytes)
            if (expectHash != null && !expectHash.contentEquals(infoHash)) {
                throw IllegalArgumentException("Metadata tidak cocok dengan info_hash")
            }
            @Suppress("UNCHECKED_CAST")
            val info = Bencode.decode(infoBytes) as? Map<String, Any?>
                ?: throw IllegalArgumentException("Metadata bukan dict bencode")
            return fromInfo(info, infoHash, announceUrls)
        }

        private fun fromInfo(
            info: Map<String, Any?>, infoHash: ByteArray, urls: List<String>,
            seedNodes: List<Peer> = emptyList()
        ): TorrentInfo {
            val name = (info["name"] as? ByteArray)?.toString(Charsets.UTF_8)?.trim()?.ifBlank { null } ?: "torrent"
            val pieceLength = (info["piece length"] as? Long)?.toInt() ?: 0
            if (pieceLength <= 0 || pieceLength > (1 shl 25)) {
                throw IllegalArgumentException("'piece length' tidak wajar: $pieceLength")
            }
            val piecesRaw = info["pieces"] as? ByteArray
                ?: throw IllegalArgumentException("'pieces' tidak ada")
            if (piecesRaw.isEmpty() || piecesRaw.size % 20 != 0) {
                throw IllegalArgumentException("'pieces' rusak (ukuran ${piecesRaw.size} byte)")
            }
            val hashes = ArrayList<ByteArray>(piecesRaw.size / 20)
            for (i in piecesRaw.indices step 20) hashes.add(piecesRaw.copyOfRange(i, i + 20))
            val single = info["length"] as? Long
            val files = info["files"] as? List<*>
            if (single == null && files == null) throw IllegalArgumentException("Torrent tanpa 'length' maupun 'files'")
            val total = single ?: files!!.sumOf { f ->
                @Suppress("UNCHECKED_CAST")
                ((f as? Map<String, Any?>)?.get("length") as? Long) ?: 0L
            }
            if (total <= 0) throw IllegalArgumentException("Ukuran torrent tidak valid: $total")
            val nExpected = ((total + pieceLength - 1) / pieceLength).toInt()
            if (hashes.size != nExpected) {
                throw IllegalArgumentException("Jumlah hash piece (${hashes.size}) tidak cocok dengan ukuran torrent ($nExpected)")
            }
            // multi-file: daftar berkas + offset dalam aliran piece kontigu
            val entries = ArrayList<TreeEntry>()
            val terpakai = HashSet<String>()
            if (single == null) {
                var off = 0L
                for (f in files!!) {
                    @Suppress("UNCHECKED_CAST")
                    val m = f as? Map<String, Any?> ?: continue
                    val len = (m["length"] as? Long) ?: 0L
                    @Suppress("UNCHECKED_CAST")
                    val segs = (m["path"] as? List<*>)?.mapNotNull { s ->
                        (s as? ByteArray)?.toString(Charsets.UTF_8)?.trim()?.ifBlank { null }
                    } ?: emptyList()
                    val rel = sanitizeRelPath(segs)
                    if (rel != null && len > 0) entries.add(TreeEntry(jalurUnik(rel, terpakai), len, off))
                    off += len
                }
                if (entries.isEmpty() || entries.sumOf { it.length } != total) {
                    throw IllegalArgumentException("Daftar 'files' tidak konsisten dengan ukuran torrent")
                }
            }
            return TorrentInfo(
                potongNama(name), total, pieceLength, hashes, infoHash,
                urls.filter { it.isNotEmpty() }.distinct(), single != null, seedNodes, entries
            )
        }
    }
}

/**
 * Magnet link (BEP 9): info-hash v1 (hex 40 karakter atau base32 32), nama
 * tampilan (dn), dan tracker (tr=, boleh banyak). Magnet v2 (btmh) dan magnet
 * tanpa tracker (butuh DHT) ditolak dengan pesan jujur — belum didukung.
 */
object Magnet {
    class Link(val infoHash: ByteArray, val name: String?, val trackers: List<String>)

    fun parse(url: String): Link {
        val u = url.trim()
        require(u.startsWith("magnet:", true)) { "Bukan magnet link" }
        val q = u.substringAfter('?', "")
        var infoHash: ByteArray? = null
        var name: String? = null
        val trackers = mutableListOf<String>()
        for (pair in q.split('&')) {
            if (pair.isEmpty()) continue
            val k = pair.substringBefore('=').lowercase()
            val v = pair.substringAfter('=', "")
            val dec = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            when (k) {
                "xt" -> {
                    if (!dec.startsWith("urn:btih:", true)) {
                        throw IllegalArgumentException(
                            if (dec.startsWith("urn:btmh:", true)) tr("Magnet v2 (btmh) belum didukung di versi ini", "Magnet v2 (btmh) is not supported yet")
                            else "'xt' bukan urn:btih:"
                        )
                    }
                    val h = dec.substring(9).trim()
                    infoHash = when {
                        h.length == 40 && h.all { it.isDigit() || it.isLetter() } ->
                            h.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                        h.length == 32 && h.uppercase().all { it in "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567" } ->
                            base32(h.uppercase())
                        else -> throw IllegalArgumentException("info-hash magnet tak dikenal (${h.length} karakter)")
                    }
                }
                "dn" -> name = dec
                "tr" -> if (dec.isNotBlank() && (dec.startsWith("http", true) || dec.startsWith("udp", true))) {
                    trackers.add(dec.trim())
                }
            }
        }
        val ih = infoHash ?: throw IllegalArgumentException(tr("Magnet tanpa xt=urn:btih:", "Magnet link without xt=urn:btih:"))
        return Link(ih, name?.take(200), trackers.distinct())
    }

    /** RFC 4648 base32 (A-Z2-7): 32 karakter = 20 byte. */
    private fun base32(s: String): ByteArray {
        val out = ByteArray(s.length * 5 / 8)
        var buf = 0L
        var bits = 0
        var oi = 0
        for (c in s) {
            val v = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c)
            require(v >= 0) { "base32 rusak" }
            buf = (buf shl 5) or v.toLong()
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out[oi++] = ((buf shr bits) and 0xFF).toByte()
            }
        }
        return out
    }
}

/**
 * Tracker announce: HTTP (compact peer list) dan UDP (BEP 15).
 * Semua koneksi HTTP melewati Guard.check() sesuai aturan repo.
 */
object Tracker {
    private const val UDP_MAGIC = 0x41727101980L
    private const val HEX = "0123456789ABCDEF"

    /** peer_id 20 byte: 12+ byte acak, lalu ditimpa prefiks "-KT0001-" di depan. */
    fun newPeerId(): ByteArray {
        val id = ByteArray(20)
        SecureRandom().nextBytes(id)
        "-KT0001-".encodeToByteArray().copyInto(id)
        return id
    }

    fun announceHttp(baseUrl: String, infoHash: ByteArray, peerId: ByteArray, downloaded: Long, left: Long, event: String): List<Peer> {
        Guard.check(baseUrl)
        require(infoHash.size == 20 && peerId.size == 20) { "info_hash/peer_id harus 20 byte" }
        val qs = StringBuilder()
        qs.append("info_hash=").append(pct(infoHash))
        qs.append("&peer_id=").append(pct(peerId))
        qs.append("&port=6881&uploaded=0&downloaded=").append(downloaded)
        qs.append("&left=").append(left).append("&compact=1")
        if (event.isNotEmpty()) qs.append("&event=").append(event)
        val full = baseUrl + (if (baseUrl.contains('?')) '&' else '?') + qs
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(full).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "KilatDown (torrent)")
            }
            if (conn.responseCode !in 200..299) throw RuntimeException("Tracker HTTP ${conn.responseCode}")
            val body = conn.inputStream.use { ins ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                val cap = 1 shl 20
                while (out.size() < cap) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, minOf(n, cap - out.size()))
                }
                out.toByteArray()
            }
            @Suppress("UNCHECKED_CAST")
            val root = Bencode.decode(body) as? Map<String, Any?>
                ?: throw RuntimeException("Respons tracker bukan bencode")
            (root["failure reason"] as? ByteArray)?.let {
                throw RuntimeException("Tracker: " + it.toString(Charsets.UTF_8))
            }
            return parsePeers(root["peers"])
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /** event UDP BEP 15: 0=none, 1=completed, 2=started, 3=stopped. */
    fun announceUdp(baseUrl: String, infoHash: ByteArray, peerId: ByteArray, downloaded: Long, left: Long, event: Int): List<Peer> {
        Guard.check(baseUrl)
        require(infoHash.size == 20 && peerId.size == 20) { "info_hash/peer_id harus 20 byte" }
        // java.net.URL tak mengenal protokol udp -> urai manual: udp://[user@]host[:port]/path
        val hostPort = baseUrl.substringAfter("://").substringBefore('/')
            .substringAfter('@') // buang userinfo bila ada
        val host = hostPort.substringBefore(':').ifBlank { throw RuntimeException("Host tracker UDP kosong: $baseUrl") }
        val port = if (hostPort.contains(':')) hostPort.substringAfter(':').toIntOrNull() ?: 6969 else 6969
        val addr = InetAddress.getByName(host)
        val sock = java.net.DatagramSocket()
        sock.soTimeout = 5_000
        val rnd = SecureRandom()
        try {
            fun xfer(req: ByteArray, valid: (ByteBuffer) -> Boolean): ByteArray {
                var last: Exception? = null
                repeat(3) {
                    try {
                        sock.send(java.net.DatagramPacket(req, req.size, addr, port))
                        val resp = java.net.DatagramPacket(ByteArray(4096), 4096)
                        sock.receive(resp)
                        val bb = ByteBuffer.wrap(resp.data, 0, resp.length)
                        if (valid(bb)) return resp.data.copyOf(resp.length)
                        throw RuntimeException("Respons tracker UDP tidak valid")
                    } catch (e: Exception) { last = e }
                }
                throw RuntimeException("Tracker UDP tidak merespons (${last?.message ?: "timeout"})")
            }
            val txn = rnd.nextInt()
            val connResp = xfer(
                ByteBuffer.allocate(16).putLong(UDP_MAGIC).putInt(0).putInt(txn).array()
            ) { bb -> bb.getInt(0) == 0 && bb.getInt(4) == txn }
            val connId = ByteBuffer.wrap(connResp).getLong(8)
            val txn2 = rnd.nextInt()
            val annResp = xfer(
                ByteBuffer.allocate(98)
                    .putLong(connId).putInt(1).putInt(txn2)
                    .put(infoHash).put(peerId)
                    .putLong(downloaded).putLong(left).putLong(0)
                    .putInt(event).putInt(0).putInt(rnd.nextInt()).putInt(-1).putShort(6881.toShort())
                    .array()
            ) { bb -> bb.getInt(0) == 1 && bb.getInt(4) == txn2 && bb.limit() >= 20 }
            val ab = ByteBuffer.wrap(annResp)
            if (ab.getInt(0) == 3) {
                val msg = runCatching {
                    (Bencode.decode(annResp.copyOfRange(8, annResp.size)) as? ByteArray)
                        ?.toString(Charsets.UTF_8)
                }.getOrNull() ?: "tanpa pesan"
                throw RuntimeException("Tracker UDP: $msg")
            }
            return parsePeers(annResp.copyOfRange(20, annResp.size))
        } finally {
            sock.close()
        }
    }

    internal fun parsePeers(v: Any?): List<Peer> {
        val ipv4Only = Repo.isIpv4Only()
        return when (v) {
            is ByteArray -> {
                if (v.size < 6 || v.size % 6 != 0) emptyList()
                else (0 until v.size / 6).mapNotNull { i ->
                    val port = ((v[i * 6 + 4].toInt() and 0xFF) shl 8) or (v[i * 6 + 5].toInt() and 0xFF)
                    if (port < 1 || port > 65535) null
                    else Peer(
                        "${v[i * 6].toInt() and 0xFF}.${v[i * 6 + 1].toInt() and 0xFF}." +
                            "${v[i * 6 + 2].toInt() and 0xFF}.${v[i * 6 + 3].toInt() and 0xFF}",
                        port
                    )
                }
            }
            is List<*> -> v.mapNotNull { e ->
                @Suppress("UNCHECKED_CAST")
                val m = e as? Map<String, Any?> ?: return@mapNotNull null
                val host = (m["ip"] as? ByteArray)?.toString(Charsets.UTF_8)?.trim()?.ifBlank { null }
                    ?: return@mapNotNull null
                val port = (m["port"] as? Long)?.toInt() ?: 0
                if (port < 1 || port > 65535) return@mapNotNull null
                if (ipv4Only && host.contains(':')) null else Peer(host, port)
            }
            else -> emptyList()
        }
    }

    private fun pct(b: ByteArray): String {
        val sb = StringBuilder(b.size * 3)
        for (x in b) {
            val v = x.toInt() and 0xFF
            val ok = v in 0x30..0x39 || v in 0x41..0x5A || v in 0x61..0x7A ||
                v == '-'.code || v == '.'.code || v == '_'.code || v == '~'.code
            if (ok) sb.append(v.toChar())
            else { sb.append('%'); sb.append(HEX[v ushr 4]); sb.append(HEX[v and 0xF]) }
        }
        return sb.toString()
    }
}

/**
 * Client peer BEP 3 + orkestrasi unduhan. Piece diambil SEKUENSIAL (0,1,2,...)
 * supaya berkas terisi dari depan — rasa unduhan biasa, bukan swarm acak.
 * Satu piece dikerjakan satu peer; piece gagal verifikasi diulang maks 3x lalu
 * gagal jujur (bukan diam-diam korup).
 */
object TorrentClient {
    private const val TAG = "KilatDown"
    private const val BLOCK = 1 shl 14 // 16 KiB
    /** Total kegagalan hash satu piece (dari peer mana pun) sebelum unduhan dinyatakan gagal. */
    private const val BAD_PIECE_LIMIT = 8
    /** Kegagalan hash dari SATU peer sebelum peer itu diblokir. Uji nyata 21 Des: satu peer
     *  di swarm publik mengirim piece rusak berulang — dulu mesin meminta ulang ke peer yang
     *  sama sampai batas lalu menyerah seluruh unduhan. */
    private const val PEER_STRIKES = 2
    private const val MAX_MSG = 4 shl 20
    private const val STALL_LIMIT_MS = 10 * 60_000L
    /** Peer yang terus men-choke kita selama ini dilepas (slot untuk peer lain),
     *  lalu dikembalikan ke ekor pool untuk dicoba lagi nanti. Uji nyata 21 Des:
     *  peer choke + keep-alive memegang slot tanpa batas. */
    internal var CHOKE_LIMIT_MS = 45_000L

    /** Bitmap piece -> base64 (disimpan di task untuk resume). */
    fun encodeDone(done: BooleanArray): String =
        java.util.Base64.getEncoder().encodeToString(
            ByteArray((done.size + 7) / 8).also { out ->
                for (i in done.indices) if (done[i]) out[i / 8] = (out[i / 8].toInt() or (1 shl (i % 8))).toByte()
            }
        )

    /** base64 -> bitmap; null bila rusak/panjang tidak cocok. */
    fun decodeDone(encoded: String?, n: Int): ByteArray? {
        if (encoded.isNullOrBlank()) return null
        val raw = runCatching { java.util.Base64.getDecoder().decode(encoded) }.getOrNull() ?: return null
        return if (raw.size == (n + 7) / 8) raw else null
    }

    private fun sendMsg(out: DataOutputStream, id: Int, payload: ByteArray) {
        val bb = ByteBuffer.allocate(5 + payload.size)
        bb.putInt(1 + payload.size).put(id.toByte()).put(payload)
        out.write(bb.array())
        out.flush()
    }

    private fun readMsg(input: DataInputStream): Pair<Int, ByteArray> {
        val lenB = ByteArray(4)
        input.readFully(lenB)
        val len = intAt(lenB, 0)
        if (len == 0) return -1 to ByteArray(0) // keep-alive
        if (len < 1 || len > MAX_MSG) throw RuntimeException("Panjang pesan peer aneh: $len")
        val body = ByteArray(len)
        input.readFully(body)
        return (body[0].toInt() and 0xFF) to body.copyOfRange(1, body.size)
    }

    /**
     * BEP 9/10: ambil dict info (metadata) dari peer lewat ekstensi ut_metadata —
     * jalur magnet (tanpa berkas .torrent). Banyak peer dicoba SEKALIGUS (swarm publik
     * penuh peer basi/tertutup); peer pertama yang berhasil menang. Daftar habis ->
     * [refill] (announce ulang + DHT) sampai batas waktu. Metadata diverifikasi
     * terhadap info_hash dari link magnet sebelum dipercaya (SHA-1).
     */
    internal fun fetchMetadata(
        peers: List<Peer>,
        infoHash: ByteArray,
        peerId: ByteArray,
        cancel: AtomicBoolean,
        parallel: Int = 12,
        budgetMs: Long = 4 * 60_000L,
        refill: (() -> List<Peer>)? = null
    ): TorrentInfo {
        require(infoHash.size == 20) { "info_hash harus 20 byte" }
        val lock = Object()
        val queue = ArrayDeque(peers)
        val tried = HashSet<String>()
        var result: TorrentInfo? = null
        var lastErr: String? = null
        var active = 0
        var finished = false // utas utama menyerah (isi ulang habis)
        val deadline = System.currentTimeMillis() + budgetMs
        fun stopNow() = finished || cancel.get() || result != null || System.currentTimeMillis() > deadline
        val workers = (1..parallel).map {
            Thread {
                while (true) {
                    val peer = synchronized(lock) {
                        var p: Peer? = null
                        while (p == null && !stopNow()) {
                            val c = queue.removeFirstOrNull()
                            if (c == null) lock.wait(500) // utas utama mengisi ulang bila semua menganggur
                            else if (tried.add("${c.host}:${c.port}")) p = c
                        }
                        if (p != null) active++
                        p
                    } ?: break
                    try {
                        val info = fetchMetadataFrom(peer, infoHash, peerId, cancel)
                        synchronized(lock) { if (result == null) result = info; lock.notifyAll() }
                    } catch (e: Exception) {
                        synchronized(lock) { lastErr = e.message }
                        Log.w(TAG, "metadata dari peer ${peer.host}:${peer.port} gagal: ${e.message}")
                    } finally {
                        synchronized(lock) { active--; lock.notifyAll() }
                    }
                }
            }.apply { isDaemon = true; start() }
        }
        // utas utama: isi ulang daftar peer bila habis, selama waktu masih ada
        var refills = 0
        while (true) {
            val needRefill = synchronized(lock) {
                if (stopNow()) return@synchronized null
                if (queue.isEmpty() && active == 0) true else { lock.wait(1000); false }
            } ?: break
            if (!needRefill) continue
            if (refill == null || refills >= 6) break
            refills++
            val more = runCatching { refill() }.getOrElse { lastErr = it.message; emptyList() }
            synchronized(lock) {
                val fresh = more.filter { "${it.host}:${it.port}" !in tried }
                queue.addAll(fresh)
                Log.i(TAG, "metadata: isi ulang #$refills, ${fresh.size} peer baru")
                lock.notifyAll()
            }
            if (more.none { "${it.host}:${it.port}" !in tried }) Thread.sleep(5000)
        }
        synchronized(lock) { finished = true; lock.notifyAll() }
        workers.forEach { it.join(100) }
        result?.let { return it }
        if (cancel.get()) throw RuntimeException("Dibatalkan")
        throw RuntimeException(
            tr("Tidak ada peer yang bisa memberi metadata (BEP 9, ${tried.size} peer dicoba)", "No peer could provide the metadata (BEP 9, ${tried.size} peers tried)") +
                (lastErr?.let { ": $it" } ?: "")
        )
    }

    private fun fetchMetadataFrom(
        peer: Peer, infoHash: ByteArray, peerId: ByteArray, cancel: AtomicBoolean
    ): TorrentInfo {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(peer.host, peer.port), 7_000)
            s.soTimeout = 20_000
            s.tcpNoDelay = true
            val input = DataInputStream(s.getInputStream())
            val output = DataOutputStream(s.getOutputStream())
            // handshake: TULIS dulu baru baca (aturan sama seperti unduhan piece)
            val reserved = ByteArray(8).also { it[5] = 0x10 } // BEP 10: bit ekstensi
            val hsOut = ByteBuffer.allocate(68)
                .put(19.toByte()).put("BitTorrent protocol".toByteArray(Charsets.ISO_8859_1))
                .put(reserved).put(infoHash).put(peerId)
            output.write(hsOut.array())
            output.flush()
            val psl = input.readUnsignedByte()
            if (psl != 19) throw RuntimeException("Peer bukan BitTorrent (pstrlen=$psl)")
            input.readFully(ByteArray(19 + 8 + 20 + 20))
            // extended handshake kita (BEP 10: ext id 0) — iklankan ut_metadata
            sendMsg(output, 20, byteArrayOf(0) + Bencode.encode(mapOf("m" to mapOf("ut_metadata" to 2))))
            // tunggu extended handshake peer: id ut_metadata + metadata_size
            var utId = -1
            var metaSize = -1
            val t0 = System.currentTimeMillis()
            while ((utId < 0 || metaSize < 0) && !cancel.get()) {
                if (System.currentTimeMillis() - t0 > 20_000) throw RuntimeException("Peer tidak mengirim extended handshake")
                val (id, pl) = readMsg(input)
                if (id == 20 && pl.isNotEmpty() && pl[0] == 0.toByte()) {
                    @Suppress("UNCHECKED_CAST")
                    val d = runCatching { Bencode.decode(pl.copyOfRange(1, pl.size)) as? Map<String, Any?> }.getOrNull()
                    if (d != null) {
                        @Suppress("UNCHECKED_CAST")
                        val m = d["m"] as? Map<String, Any?>
                        val adv = (m?.get("ut_metadata") as? Long)?.toInt()
                        if (adv != null && adv > 0) utId = adv
                        val sz = (d["metadata_size"] as? Long)?.toInt()
                        if (sz != null && sz > 0) metaSize = sz
                    }
                }
            }
            if (cancel.get()) throw RuntimeException("Dibatalkan")
            if (utId < 0) throw RuntimeException("Peer tidak mendukung ut_metadata (BEP 9)")
            if (metaSize > 4 shl 20) throw RuntimeException("metadata_size tak wajar: $metaSize")
            val nBlocks = (metaSize + BLOCK - 1) / BLOCK
            // minta semua blok sekaligus (metadata kecil); kumpulkan sampai lengkap
            for (i in 0 until nBlocks) {
                sendMsg(output, 20, byteArrayOf(utId.toByte()) +
                    Bencode.encode(mapOf("msg_type" to 0L, "piece" to i.toLong())))
            }
            val chunks = arrayOfNulls<ByteArray>(nBlocks)
            var got = 0
            val t1 = System.currentTimeMillis()
            while (got < nBlocks && !cancel.get()) {
                if (System.currentTimeMillis() - t1 > 30_000) throw RuntimeException("Metadata tidak lengkap (timeout)")
                val (id, pl) = readMsg(input)
                if (id != 20 || pl.isEmpty() || (pl[0].toInt() and 0xFF) != utId) continue
                val body = pl.copyOfRange(1, pl.size)
                val (d, consumed) = Bencode.dictSpan(body)
                when ((d["msg_type"] as? Long)?.toInt()) {
                    1 -> {
                        val piece = (d["piece"] as? Long)?.toInt() ?: -1
                        val raw = body.copyOfRange(consumed, body.size)
                        if (piece in 0 until nBlocks && raw.isNotEmpty() && chunks[piece] == null) {
                            chunks[piece] = raw
                            got++
                        }
                    }
                    2 -> throw RuntimeException("Peer menolak permintaan metadata")
                }
            }
            if (cancel.get()) throw RuntimeException("Dibatalkan")
            if (got < nBlocks) throw RuntimeException("Metadata tidak lengkap ($got/$nBlocks)")
            val info = ByteArray(metaSize)
            var off = 0
            for (i in 0 until nBlocks) {
                val c = chunks[i] ?: throw RuntimeException("Blok metadata $i hilang")
                val take = minOf(c.size, metaSize - off)
                c.copyInto(info, off, 0, take)
                off += take
            }
            val digest = MessageDigest.getInstance("SHA-1").digest(info)
            if (!digest.contentEquals(infoHash)) throw RuntimeException("Metadata tidak cocok dengan info_hash")
            // announce diisi pemanggil (tracker tr= magnet); dict info dari metadata
            return TorrentInfo.fromInfoBytes(info, emptyList(), infoHash)
        } finally {
            runCatching { s.close() }
        }
    }

    internal fun download(
        info: TorrentInfo,
        peers: List<Peer>,
        part: File,
        done: BooleanArray,
        maxConn: Int,
        cancel: AtomicBoolean,
        speed: Engine.SpeedWindow,
        peerId: ByteArray,
        progress: AtomicLong,
        refillPeers: () -> List<Peer>,
        onPieceDone: ((BooleanArray) -> Unit)? = null
    ) {
        require(done.size == info.nPieces) { "ukuran bitmap != jumlah piece" }
        require(info.totalLength <= Int.MAX_VALUE.toLong()) { "torrent terlalu besar untuk prototipe ini" }
        val n = info.nPieces
        val lock = Any()
        val inFlight = HashMap<Int, Thread>()
        val badPieces = ConcurrentHashMap<Int, Int>()
        val doneCount = AtomicInteger(0)
        val fatal = AtomicReference<Exception?>()
        val sockets = CopyOnWriteArrayList<Socket>()
        val raf = RandomAccessFile(part, "rw")
        for (i in 0 until n) if (done[i]) doneCount.incrementAndGet()

        fun allDone() = doneCount.get() >= n

        fun claim(t: Thread, skip: (Int) -> Boolean): Int? = synchronized(lock) {
            for (i in 0 until n) {
                if (!done[i] && !inFlight.containsKey(i) && !skip(i)) {
                    inFlight[i] = t
                    return@synchronized i
                }
            }
            null
        }

        fun release(i: Int) = synchronized(lock) { inFlight.remove(i) }

        // dideklarasikan sebelum worker: worker menambah peer hasil PEX ke pool
        val pool = ArrayDeque<Peer>()
        pool.addAll(peers)
        val banned = ConcurrentHashMap.newKeySet<String>() // host:port pengirim piece rusak

        fun worker(peer: Peer) {
            var sock: Socket? = null
            var claimed = -1
            var buf: ByteArray? = null
            var gotBlocks: BooleanArray? = null // flag per blok (anti hitung ganda saat retry)
            var gotCount = 0
            var blockCount = 0
            var pieceLen = 0L
            var strikes = 0 // kegagalan hash dari peer ini
            fun requestPiece(out: DataOutputStream, idx: Int, len: Long) {
                var begin = 0L
                while (begin < len) {
                    val l = minOf(BLOCK.toLong(), len - begin).toInt()
                    sendMsg(out, 6, ByteBuffer.allocate(12).putInt(idx).putInt(begin.toInt()).putInt(l).array())
                    begin += l
                }
            }
            try {
                val s = Socket()
                sock = s
                sockets.add(s)
                s.connect(InetSocketAddress(peer.host, peer.port), 10_000)
                s.soTimeout = 30_000
                s.tcpNoDelay = true
                val input = DataInputStream(s.getInputStream())
                val output = DataOutputStream(s.getOutputStream())
                // --- handshake ---
                // KIRIM dulu baru baca: kalau dua-duanya baca dulu, deadlock (kedua pihak
                // menunggu read yang tak akan pernah datang) sampai soTimeout membunuh worker.
                val reserved = ByteArray(8).also { it[5] = 0x10 } // BEP 10: bit ekstensi
                val outHs = ByteBuffer.allocate(68)
                    .put(19.toByte()).put("BitTorrent protocol".toByteArray(Charsets.ISO_8859_1))
                    .put(reserved).put(info.infoHash).put(peerId)
                output.write(outHs.array())
                output.flush()
                val psl = input.readUnsignedByte()
                if (psl != 19) throw RuntimeException("Peer bukan BitTorrent (pstrlen=$psl)")
                val hs = ByteArray(19 + 8 + 20 + 20)
                input.readFully(hs)
                if (!hs.copyOfRange(27, 47).contentEquals(info.infoHash)) {
                    throw RuntimeException("Info hash peer tidak cocok (torrent berbeda?)")
                }
                // BEP 11 peer exchange: iklankan ut_pex bila peer memasang bit ekstensi
                // hs = pstr(19)+reserved(8)+ih(20)+pid(20); bit ekstensi = reserved[5]
                val peerExt = (hs[19 + 5].toInt() and 0x10) != 0
                var peerPexId = -1
                if (peerExt) {
                    sendMsg(output, 20, byteArrayOf(0) + Bencode.encode(mapOf("m" to mapOf("ut_pex" to 1))))
                }
                sendMsg(output, 2, ByteArray(0)) // interested
                var bitfield: BooleanArray? = null
                var unchoked = false
                var chokedSince = System.currentTimeMillis()
                val missing = HashSet<Int>() // piece yang dilaporkan TIDAK dimiliki peer ini
                while (!cancel.get() && !allDone() && fatal.get() == null) {
                    if (!unchoked && System.currentTimeMillis() - chokedSince > CHOKE_LIMIT_MS) {
                        synchronized(pool) { if (peer !in pool) pool.addLast(peer) }
                        throw RuntimeException("di-choke > ${CHOKE_LIMIT_MS / 1000} dtk, coba lagi nanti")
                    }
                    // ambil kerja bila di-uncoke dan belum memegang piece
                    if (unchoked && claimed < 0) {
                        val idx = claim(Thread.currentThread()) { it in missing }
                        if (idx != null) {
                            val bf = bitfield
                            val punya = bf == null || (idx < bf.size && bf[idx])
                            if (!punya) {
                                missing += idx // peer ini tidak punya piece itu; coba piece lain segera
                                release(idx)
                                continue
                            } else {
                                claimed = idx
                                pieceLen = info.pieceLenAt(idx)
                                val pl2 = pieceLen.toInt()
                                buf = ByteArray(pl2)
                                blockCount = (pl2 + BLOCK - 1) / BLOCK
                                gotBlocks = BooleanArray(blockCount)
                                gotCount = 0
                                requestPiece(output, idx, pieceLen)
                            }
                        }
                    }
                    val (id, pl) = readMsg(input)
                    when (id) {
                        20 -> if (peerExt && pl.isNotEmpty()) {
                            if (pl[0] == 0.toByte()) {
                                // extended handshake peer: pelajari id ut_pex peer
                                @Suppress("UNCHECKED_CAST")
                                val d = runCatching { Bencode.decode(pl.copyOfRange(1, pl.size)) as? Map<String, Any?> }.getOrNull()
                                @Suppress("UNCHECKED_CAST")
                                val m = d?.get("m") as? Map<String, Any?>
                                peerPexId = (m?.get("ut_pex") as? Long)?.toInt() ?: -1
                            } else if (peerPexId >= 0 && pl[0] == peerPexId.toByte()) {
                                // BEP 11: added = peer baru (compact), nodes = node DHT (compact ber-IP)
                                @Suppress("UNCHECKED_CAST")
                                val d = runCatching { Bencode.decode(pl.copyOfRange(1, pl.size)) as? Map<String, Any?> }.getOrNull()
                                if (d != null) {
                                    (d["added"] as? ByteArray)?.let { extra ->
                                        val np = Tracker.parsePeers(extra).filter { it != peer }
                                        if (np.isNotEmpty()) synchronized(pool) {
                                            np.forEach { p -> if (p !in pool && "${p.host}:${p.port}" !in banned) pool.addLast(p) }
                                        }
                                    }
                                    (d["nodes"] as? ByteArray)?.let { Dht.addNodes(it) }
                                }
                            }
                        }
                        0 -> { if (unchoked) chokedSince = System.currentTimeMillis(); unchoked = false }
                        1 -> unchoked = true
                        5 -> {
                            val bf = parseBitfield(pl)
                            bitfield = bf
                            // peer menyatakan punya piece ini -> keluarkan dari daftar "tidak punya"
                            missing.removeIf { it < bf.size && bf[it] }
                        }
                        4 -> if (pl.size >= 4) {
                            val idx = intAt(pl, 0)
                            if (bitfield != null && idx < bitfield!!.size) bitfield!![idx] = true
                            missing.remove(idx)
                        }
                        7 -> {
                            val gb = gotBlocks
                            if (claimed >= 0 && buf != null && gb != null && pl.size >= 8) {
                                val idx = intAt(pl, 0)
                                val begin = intAt(pl, 4)
                                val data = pl.copyOfRange(8, pl.size)
                                if (idx == claimed && data.isNotEmpty() && begin + data.size <= pieceLen.toInt()) {
                                    val bi = begin / BLOCK
                                    if (bi in gb.indices && !gb[bi]) {
                                        gb[bi] = true
                                        gotCount++
                                        System.arraycopy(data, 0, buf!!, begin, data.size)
                                        speed.tick(data.size.toLong())
                                        progress.addAndGet(data.size.toLong())
                                        Engine.Limiter.acquire(data.size.toLong())
                                    }
                                    if (gotCount >= blockCount) {
                                        val digest = MessageDigest.getInstance("SHA-1").digest(buf!!)
                                        if (digest.contentEquals(info.pieceHashes[claimed])) {
                                            synchronized(raf) {
                                                raf.seek(claimed.toLong() * info.pieceLength)
                                                raf.write(buf!!, 0, pieceLen.toInt())
                                            }
                                            synchronized(lock) {
                                                done[claimed] = true
                                                inFlight.remove(claimed)
                                                doneCount.incrementAndGet()
                                                // bitmap di-snapshot di dalam lock yang sama dengan penandaan done
                                                onPieceDone?.invoke(done.copyOf())
                                            }
                                            Log.i(TAG, "piece ${claimed + 1}/$n selesai (${fmtSize(pieceLen)})")
                                            claimed = -1; buf = null; gotBlocks = null; gotCount = 0
                                        } else {
                                            val tries = badPieces.merge(claimed, 1, Int::plus) ?: 1
                                            strikes++
                                            if (tries >= BAD_PIECE_LIMIT) {
                                                fatal.set(
                                                    RuntimeException(
                                                        tr("Piece ${claimed + 1} gagal verifikasi ${BAD_PIECE_LIMIT}x — torrent korup atau peer jahat",
                                                            "Piece ${claimed + 1} failed verification ${BAD_PIECE_LIMIT}x — corrupt torrent or malicious peers")
                                                    )
                                                )
                                            } else if (strikes >= PEER_STRIKES) {
                                                // piece dilepas di finally -> peer lain mengambilnya
                                                banned += "${peer.host}:${peer.port}"
                                                throw RuntimeException("hash piece ${claimed + 1} salah ${strikes}x dari peer ini — diblokir")
                                            } else {
                                                Log.w(TAG, "hash piece ${claimed + 1} salah — minta ulang ($tries/$BAD_PIECE_LIMIT)")
                                                gotBlocks = BooleanArray(blockCount)
                                                gotCount = 0
                                                requestPiece(output, claimed, pieceLen)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        // 4 (have), 5 (bitfield), 8 (cancel), 20 (extended): belum dipakai
                    }
                }
            } catch (e: Exception) {
                if (!cancel.get() && !allDone() && fatal.get() == null) {
                    Log.w(TAG, "peer ${peer.host}:${peer.port} putus: ${e.message}")
                }
            } finally {
                if (claimed >= 0) release(claimed)
                sock?.let { sockets.remove(it); runCatching { it.close() } }
            }
        }

        val active = AtomicInteger(0)
        val workers = CopyOnWriteArrayList<Thread>()
        fun sleepCancel(ms: Long) {
            val end = System.currentTimeMillis() + ms
            while (!cancel.get() && System.currentTimeMillis() < end) {
                try { Thread.sleep(minOf(100L, end - System.currentTimeMillis())) } catch (_: InterruptedException) { return }
            }
        }
        try {
            var emptyAnnounces = 0
            var lastBytes = progress.get()
            var lastProgressAt = System.currentTimeMillis()
            while (!cancel.get() && !allDone() && fatal.get() == null) {
                // watchdog: tidak ada satu byte pun masuk selama STALL_LIMIT -> swarm mati
                val cur = progress.get()
                if (cur != lastBytes) {
                    lastBytes = cur; lastProgressAt = System.currentTimeMillis()
                } else if (System.currentTimeMillis() - lastProgressAt > STALL_LIMIT_MS) {
                    throw RuntimeException(
                        tr("Unduhan torrent macet: tidak ada data masuk selama ${STALL_LIMIT_MS / 60000} menit — peer yang tersedia tidak punya piece yang dibutuhkan",
                            "Torrent download stalled: no data for ${STALL_LIMIT_MS / 60000} minutes — available peers lack the needed pieces")
                    )
                }
                // pasang koneksi baru selama di bawah batas dan masih ada peer
                if (active.get() < maxConn) {
                    synchronized(pool) {
                        while (active.get() < maxConn && pool.isNotEmpty() && !allDone() && !cancel.get()) {
                            val p = pool.removeFirst()
                            if ("${p.host}:${p.port}" in banned) continue
                            active.incrementAndGet()
                            // thread() langsung jalan (start=true default); jangan start() lagi
                            val t = thread(isDaemon = true, name = "kilat-torr") {
                                try { worker(p) } finally { active.decrementAndGet() }
                            }
                            workers.add(t)
                        }
                    }
                }
                // semua peer habis tanpa selesai -> announce ulang
                if (active.get() == 0 && pool.isEmpty() && !allDone()) {
                    val fresh = try { refillPeers() } catch (e: Exception) {
                        Log.w(TAG, "announce ulang gagal: ${e.message}")
                        emptyList<Peer>()
                    }.filter { "${it.host}:${it.port}" !in banned }
                    if (fresh.isEmpty()) {
                        emptyAnnounces++
                        if (emptyAnnounces >= 8) {
                            throw RuntimeException(
                                tr("Tidak ada peer/seed yang merespons torrent ini (seed kosong atau tracker mati)", "No peer or seed responded to this torrent (no seeds or trackers down)")
                            )
                        }
                        sleepCancel(3_000)
                    } else {
                        emptyAnnounces = 0
                        synchronized(pool) { fresh.forEach { if (!pool.contains(it)) pool.addLast(it) } }
                    }
                } else {
                    sleepCancel(300)
                }
            }
            fatal.get()?.let { throw it }
        } finally {
            // tutup semua socket supaya pekerja segera keluar
            sockets.forEach { runCatching { it.close() } }
            workers.forEach { runCatching { it.join(3_000) } }
            runCatching { raf.close() }
        }
    }

    private fun parseBitfield(pl: ByteArray): BooleanArray {
        val bf = BooleanArray(pl.size * 8)
        for (i in pl.indices) {
            val x = pl[i].toInt() and 0xFF
            for (j in 0 until 8) if ((x and (1 shl (7 - j))) != 0) bf[i * 8 + j] = true
        }
        return bf
    }

    private fun intAt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
}