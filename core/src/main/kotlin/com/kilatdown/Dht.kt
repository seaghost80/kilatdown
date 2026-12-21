// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Klien DHT ringan (BEP 5 / KRPC) untuk leecher download-saja: bootstrap node +
 * get_peers iteratif (walking ke node terdekat info-hash lewat jarak XOR), plus
 * tabel routing sederhana yang tumbuh dari node respons — compact node info BEP 5
 * adalah 26 byte: node ID (20) + IP:port (6), jadi node yang dipelajari bisa
 * langsung ditanya. Bucket Kademlia penuh + maintenance ping + pesan PORT adalah
 * pekerjaan lanjutan; announce_peer dilewati (kita tidak seeding).
 *
 * Catatan: KRPC adalah UDP mentah ke IP:port (bukan URL), jadi Guard tidak
 * berlaku di sini — kategori sama dengan koneksi peer TCP di TorrentClient.
 * Node bootstrap adalah router DHT publik, bukan alamat pribadi.
 */
object Dht {
    private const val TIMEOUT_MS = 4_000
    private const val RETRIES = 2
    private const val TABLE_CAP = 128

    /** Router DHT publik (standar di klien BitTorrent; internal supaya uji bisa mengganti). */
    internal var bootstrapHosts: List<String> = listOf(
        "dht.libtorrent.org:2501",
        "dht.transmissionbt.com:6881",
        "router.bittorrent.com:6881"
    )

    /** Kontak node yang dipelajari dari respons/PEX: ID + IP + port (compact node info BEP 5). */
    internal class DhtNode(val id: ByteArray, val host: String, val port: Int, val lastSeen: Long)

    /** Tabel routing sederhana (tanpa bucket): dedup node ID, cap berdasarkan usia. */
    internal val table = LinkedHashMap<String, DhtNode>()

    /** Tambah node DHT dari pesan peer-exchange / respons (compact node info 26 byte:
     *  node ID 20 + IP:port 6 — BEP 5). Best-effort; dedup node ID. */
    fun addNodes(compact: ByteArray) {
        var i = 0
        synchronized(table) {
            while (i + 26 <= compact.size) {
                val id = compact.copyOfRange(i, i + 20)
                val host = ipv4(compact, i + 20)
                val port = ((compact[i + 24].toInt() and 0xFF) shl 8) or (compact[i + 25].toInt() and 0xFF)
                if (port in 1..65535) table[hex(id)] = DhtNode(id, host, port, System.currentTimeMillis())
                i += 26
            }
            trimTable()
        }
    }

    /**
     * get_peers iteratif: bootstrap/seed dulu (urut tetap), lalu node tabel routing
     * terdekat info-hash (jarak XOR, BEP 5); tiap node ditanya maksimal sekali;
     * node respons (ber-IP) masuk tabel untuk ronde berikutnya.
     * @param seedNodes node tambahan ber-IP known (kunci `nodes` torrent tanpa tracker).
     * @return daftar peer unik; lempar dengan pesan jujur bila tidak ada yang ditemukan.
     */
    fun getPeers(
        infoHash: ByteArray,
        nodeId: ByteArray,
        cancel: AtomicBoolean,
        seedNodes: List<Peer> = emptyList(),
        maxPeers: Int = 40,
        maxQueries: Int = 12
    ): List<Peer> {
        require(infoHash.size == 20 && nodeId.size == 20) { "info_hash/node_id harus 20 byte" }
        val seeds = ArrayList<Peer>()
        bootstrapHosts.mapNotNull { parseHostPort(it) }.forEach { seeds.add(it) }
        seeds.addAll(seedNodes)
        val queried = HashSet<String>()
        val peers = LinkedHashMap<String, Peer>()
        var queries = 0
        while (!cancel.get() && peers.size < maxPeers && queries < maxQueries) {
            val node = nextCandidate(seeds, queried, infoHash) ?: break
            queries++
            queried += key(node)
            val resp = runCatching {
                query(node, "get_peers", mapOf("id" to nodeId, "info_hash" to infoHash))
            }.getOrNull() ?: continue
            // peer: "values" (daftar compact 6 byte per peer) atau "peers" (compact tunggal)
            @Suppress("UNCHECKED_CAST")
            val values = resp["values"] as? List<ByteArray>
            val compact = values?.let { l -> if (l.isEmpty()) null else l.fold(ByteArray(0)) { acc, b -> acc + b } }
                ?: resp["peers"] as? ByteArray
            if (compact != null) {
                Tracker.parsePeers(compact).forEach { p -> peers.putIfAbsent(key(p), p) }
            }
            // node respons (compact node info ber-IP, BEP 5) -> tabel routing
            (resp["nodes"] as? ByteArray)?.let { addNodes(it) }
        }
        if (peers.isEmpty()) {
            throw RuntimeException(tr("DHT tidak menemukan peer untuk torrent ini (bootstrap tak terjangkau / swarm kosong)", "DHT found no peers for this torrent (bootstrap unreachable or empty swarm)"))
        }
        return peers.values.take(maxPeers).toList()
    }

    /** Kandidat query berikutnya: bootstrap/seed belum-ditanya dulu (urut tetap),
     *  lalu node tabel diurut jarak XOR terdekat ke info-hash. */
    private fun nextCandidate(seeds: List<Peer>, queried: Set<String>, infoHash: ByteArray): Peer? {
        for (s in seeds) if (key(s) !in queried) return s
        val cand = synchronized(table) {
            table.values.filter { key(Peer(it.host, it.port)) !in queried }
        }
            .sortedWith(Comparator { a, b -> cmpUbytes(xor(a.id, infoHash), xor(b.id, infoHash)) })
        return cand.firstOrNull()?.let { Peer(it.host, it.port) }
    }

    /** Satu query KRPC (y="q"): kirim, tunggu y="r" dengan transaksi cocok; ulangi RETRIES x TIMEOUT_MS. */
    private fun query(node: Peer, method: String, args: Map<String, Any?>): Map<String, Any?> {
        val sock = DatagramSocket()
        try {
            sock.soTimeout = TIMEOUT_MS
            var last: Exception? = null
            repeat(RETRIES) {
                try {
                    val txn = ByteArray(2).also { SecureRandom().nextBytes(it) }
                    val req = Bencode.encode(mapOf("t" to txn, "y" to "q", "q" to method, "a" to args))
                    sock.send(DatagramPacket(req, req.size, InetAddress.getByName(node.host), node.port))
                    val buf = ByteArray(8192)
                    val resp = DatagramPacket(buf, buf.size)
                    sock.receive(resp)
                    val d = Bencode.decode(resp.data.copyOf(resp.length)) as? Map<*, *>
                        ?: throw RuntimeException("respons KRPC bukan bencode")
                    if ((d["y"] as? ByteArray)?.toString(Charsets.ISO_8859_1) != "r") {
                        throw RuntimeException("KRPC: bukan respons")
                    }
                    val rt = d["t"] as? ByteArray
                    if (rt == null || !rt.contentEquals(txn)) throw RuntimeException("KRPC: transaksi tidak cocok")
                    @Suppress("UNCHECKED_CAST")
                    return d["r"] as? Map<String, Any?> ?: emptyMap()
                } catch (e: Exception) {
                    last = e
                }
            }
            throw RuntimeException("Node ${node.host}:${node.port} tidak merespons (${last?.message ?: "timeout"})")
        } finally {
            sock.close()
        }
    }

    /** "host:port" (boleh berprefiks skema) -> Peer; null bila tidak masuk akal. */
    private fun parseHostPort(s: String): Peer? {
        val hp = s.substringAfter("://", s).substringBefore('/')
        val host = hp.substringBefore(':')
        val port = hp.substringAfter(':', "6881").toIntOrNull() ?: return null
        if (host.isBlank()) return null
        return Peer(host, port)
    }

    private fun xor(a: ByteArray, target: ByteArray) = ByteArray(a.size) { (a[it].toInt() xor target[it].toInt()).toByte() }

    /** Urut byte tanpa-tanda naik (jarak XOR ascending = terdekat dulu). */
    private fun cmpUbytes(x: ByteArray, y: ByteArray): Int {
        for (i in x.indices) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return 0
    }

    private fun key(p: Peer) = "${p.host}:${p.port}"
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun ipv4(b: ByteArray, i: Int) =
        "${b[i].toInt() and 0xFF}.${b[i + 1].toInt() and 0xFF}.${b[i + 2].toInt() and 0xFF}.${b[i + 3].toInt() and 0xFF}"

    private fun trimTable() {
        while (table.size > TABLE_CAP) {
            val oldest = table.values.minByOrNull { it.lastSeen } ?: break
            table.remove(hex(oldest.id))
        }
    }
}