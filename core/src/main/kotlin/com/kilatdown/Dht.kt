// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Klien DHT ringan (BEP 5 / KRPC) untuk leecher download-saja: bootstrap node
 * + get_peers iteratif. Tanpa tabel routing penuh — compact node info dari
 * respons hanya membawa node ID + port TANPA alamat IP, jadi menjelajah lebih
 * jauh dari bootstrap butuh routing table yang tumbuh lewat PE exchange (pekerjaan
 * lanjutan). Peer dikumpulkan dari bootstrap + kunci `nodes` torrent tanpa
 * tracker; announce_peer dilewati (kita tidak seeding).
 *
 * Catatan: KRPC adalah UDP mentah ke IP:port (bukan URL), jadi Guard tidak
 * berlaku di sini — kategori sama dengan koneksi peer TCP di TorrentClient.
 * Node bootstrap adalah router DHT publik, bukan alamat pribadi.
 */
object Dht {
    private const val TAG = "KilatDown"
    private const val TIMEOUT_MS = 4_000
    private const val RETRIES = 2

    /** Router DHT publik (standar di klien BitTorrent; internal supaya uji bisa mengganti). */
    internal var bootstrapHosts: List<String> = listOf(
        "dht.libtorrent.org:2501",
        "dht.transmissionbt.com:6881",
        "router.bittorrent.com:6881"
    )

    /**
     * get_peers ke node seed sampai peer cukup atau anggaran habis.
     * @param seedNodes node tambahan ber-IP known (kunci `nodes` torrent tanpa tracker).
     * @return daftar peer unik; lempar dengan pesan jujur bila tidak ada yang ditemukan.
     */
    fun getPeers(
        infoHash: ByteArray,
        nodeId: ByteArray,
        cancel: AtomicBoolean,
        seedNodes: List<Peer> = emptyList(),
        maxPeers: Int = 40,
        maxQueries: Int = 6
    ): List<Peer> {
        require(infoHash.size == 20 && nodeId.size == 20) { "info_hash/node_id harus 20 byte" }
        val seeds = LinkedHashMap<String, Peer>()
        fun add(p: Peer) { seeds.putIfAbsent("${p.host}:${p.port}", p) }
        bootstrapHosts.mapNotNull { parseHostPort(it) }.forEach { add(it) }
        seedNodes.forEach { add(it) }
        if (seeds.isEmpty()) throw RuntimeException("Tidak ada node bootstrap DHT")
        val peers = LinkedHashMap<String, Peer>()
        var queries = 0
        for (node in seeds.values) {
            if (cancel.get() || peers.size >= maxPeers || queries >= maxQueries) break
            queries++
            val resp = runCatching {
                query(node, "get_peers", mapOf("id" to nodeId, "info_hash" to infoHash))
            }.getOrNull() ?: continue
            // peer: "values" (daftar compact 6 byte per peer) atau "peers" (compact tunggal)
            @Suppress("UNCHECKED_CAST")
            val values = resp["values"] as? List<ByteArray>
            val compact = values?.let { l -> if (l.isEmpty()) null else l.fold(ByteArray(0)) { acc, b -> acc + b } }
                ?: resp["peers"] as? ByteArray
            if (compact != null) {
                Tracker.parsePeers(compact).forEach { p -> peers.putIfAbsent("${p.host}:${p.port}", p) }
            }
        }
        if (peers.isEmpty()) {
            throw RuntimeException("DHT tidak menemukan peer untuk torrent ini (bootstrap tak terjangkau / swarm kosong)")
        }
        return peers.values.take(maxPeers).toList()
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
}