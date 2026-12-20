// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Pin koneksi TLS ke endpoint IPv4 bila tersedia (jaringan seluler/DC sering reject atau
 * timeout pada IPv6), sambil mempertahankan nama host asli untuk SNI & validasi sertifikat.
 * Preferensi sistem java.net.preferIPv4Stack terlalu lambat di Android (stack Inet sudah
 * terinisialisasi sebelum Application.onCreate), maka pemilihan alamat dilakukan per-soket.
 * Bila refleksi setPeerHost gagal (platform tak mendukung), jatuh ke perilaku default aman.
 */
object SslV4 {
    private const val TAG = "KilatDown"

    /** Desktop mematikan ini: JVM desktop memakai java.net.preferIPv4Stack sejak awal, dan
     *  soket berlapis JDK akan kehilangan SNI bila host diganti IP. */
    @Volatile var supported = true

    fun applyIfEnabled(conn: Any, enabled: Boolean) {
        if (!enabled || !supported) return
        if (conn is HttpsURLConnection) conn.sslSocketFactory = V4Factory()
    }

    private fun pickV4(host: String): String? {
        return try {
            InetAddress.getAllByName(host).firstOrNull { it is java.net.Inet4Address }?.hostAddress
        } catch (e: Exception) {
            Log.w(TAG, "resolve gagal $host: " + e.message); null
        }
    }

    private class V4Factory : SSLSocketFactory() {
        private val base: SSLSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory()

        override fun createSocket(host: String?, port: Int): Socket = make(host, port)

        override fun createSocket(host: String?, port: Int, localAddr: InetAddress?, localPort: Int): Socket =
            make(host, port)

        override fun createSocket(addr: InetAddress?, port: Int): Socket =
            base.createSocket(addr, port)

        override fun createSocket(addr: InetAddress?, port: Int, localAddr: InetAddress?, localPort: Int): Socket =
            base.createSocket(addr, port, localAddr, localPort)

        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            base.createSocket(s, host?.let { pickV4(it) } ?: host, port, autoClose)

        override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites

        private fun make(host: String?, port: Int): Socket {
            val ip = host?.let { pickV4(it) } ?: return base.createSocket(host, port)
            return try {
                val s = base.createSocket() // belum terhubung
                s.connect(InetSocketAddress(ip, port), 15_000)
                if (host != null && s is SSLSocket) {
                    try {
                        val p = s.sslParameters
                        val m = p.javaClass.getMethod("setPeerHost", String::class.java)
                        m.invoke(p, host)
                        s.sslParameters = p
                        Log.i(TAG, "v4-pinned $host -> $ip (SNI dipertahankan)")
                    } catch (_: Throwable) { /* platform tanpa setPeerHost: biarkan default */ }
                }
                s
            } catch (e: Exception) {
                Log.w(TAG, "v4-pin gagal untuk $host: ${'$'}{e.message}", e)
                base.createSocket(host, port)
            }
        }
    }
}
