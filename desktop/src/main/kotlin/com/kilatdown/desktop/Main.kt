// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.kilatdown.*
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

fun main(args: Array<String>) {
    // HttpURLConnection JDK diam-diam membuang header "Sec-…"; Instagram butuh Sec-Fetch-Mode
    // untuk menyajikan data postingan. Harus dipasang sebelum koneksi HTTP pertama.
    System.setProperty("sun.net.http.allowRestrictedHeaders", "true")
    val platform = DesktopPlatform { Antrian.kick() }
    Kilat.platform = platform
    Aksi.platform = platform
    // Desktop: IPv4 diatur lewat properti JVM sebelum jaringan dipakai (SslV4 khusus Android)
    SslV4.supported = false
    if (Repo.isIpv4Only()) System.setProperty("java.net.preferIPv4Stack", "true")
    // Tanpa ffmpeg, utamakan pasangan MP4 YouTube supaya penggabung bawaan bisa dipakai
    YouTubeBridge.preferMp4 = Ffmpeg.path == null
    runCatching { javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName()) }
    platform.log('I', "KilatDown desktop ${Pembaruan.versiSaatIni} mulai; ffmpeg=${Ffmpeg.path}")

    val k = Keadaan()
    Repo.ensureLoaded()
    val segarkan: (List<DownloadTask>) -> Unit = { list ->
        val baris = list.map(::keBaris)
        SwingUtilities.invokeLater { k.tugas = baris }
    }
    Repo.addListener(segarkan)
    segarkan(synchronized(Repo) { Repo.tasks.toList() })
    Antrian.mulai()
    Jembatan.mulai() // ekstensi browser -> KilatDown (127.0.0.1)
    // `KilatDown <url> [url…]`: tambahkan langsung (dipakai pintasan "Buka dengan" / skrip)
    args.filter { it.startsWith("http://") || it.startsWith("https://") }.takeIf { it.isNotEmpty() }?.let {
        val n = Aksi.tambah(it.joinToString("\n"), null)
        if (Aksi.lastBlocked > 0) k.pesan = Guard.MESSAGE else if (n > 0) k.pesan = tr("$n unduhan ditambahkan", "$n downloads added")
    }
    Runtime.getRuntime().addShutdownHook(Thread { runCatching { Jembatan.henti(); Antrian.tutup() } })

    thread(isDaemon = true, name = "kilat-pembaruan") {
        // Sekali sehari, juga bila app dibiarkan menyala berhari-hari (cek pembaruan + hitungan pemakai)
        while (true) {
            runCatching { if (Pembaruan.perluCek()) Pembaruan.cek()?.let { SwingUtilities.invokeLater { k.pembaruan = it } } }
                .onFailure { platform.log('W', "cek pembaruan gagal", it) }
            Thread.sleep(3 * 3600_000L)
        }
    }

    val ditawarkan = mutableSetOf<String>()
    synchronized(Repo) { Repo.tasks.forEach { ditawarkan.add(it.asal) } }

    application {
        var tampil by remember { mutableStateOf(true) }
        val trayState = rememberTrayState()
        val adaTray = remember { isTraySupported }
        val ikon = painterResource("ikon.png")

        fun keluar() { Jembatan.henti(); Antrian.tutup(); exitApplication() }

        // Notifikasi selesai/gagal lewat tray (bila ada)
        DisposableEffect(Unit) {
            Antrian.onFinished = { t ->
                if (adaTray) trayState.sendNotification(
                    if (t.status == Status.DONE) Notification(tr("Unduhan selesai", "Download finished"), namaTampil(t), Notification.Type.Info)
                    else Notification(tr("Unduhan gagal", "Download failed"), namaTampil(t) + (t.error?.let { "\n$it" } ?: ""), Notification.Type.Warning)
                )
            }
            onDispose { Antrian.onFinished = null }
        }

        // Unduhan kiriman ekstensi browser: kabari lewat tray + pesan di jendela
        DisposableEffect(Unit) {
            Jembatan.onDitambah = { n, nama ->
                SwingUtilities.invokeLater { k.pesan = if (n == 1) tr("Dari browser: ", "From the browser: ") + nama else tr("$n unduhan dari browser", "$n downloads from the browser") }
                if (adaTray) trayState.sendNotification(Notification(tr("Unduhan dari browser", "Downloads from the browser"),
                    if (n == 1) nama else tr("$n unduhan ditambahkan", "$n downloads added"), Notification.Type.Info))
            }
            onDispose { Jembatan.onDitambah = null }
        }

        if (adaTray) Tray(
            icon = painterResource("ikon-tray.png"),
            state = trayState,
            tooltip = "KilatDown",
            onAction = { tampil = true },
            menu = {
                Item(tr("Tampilkan KilatDown", "Show KilatDown"), onClick = { tampil = true })
                Item(tr("Tambah URL dari papan klip", "Add URL from the clipboard"), onClick = {
                    tampil = true
                    k.dialog = Dialog.Tambah(Sistem.bacaPapanKlip()?.trim()?.takeIf { it.startsWith("http") } ?: "")
                })
                Separator()
                Item(tr("Lanjutkan semua", "Resume all"), onClick = { Antrian.lanjutSemua() })
                Item(tr("Jeda semua", "Pause all"), onClick = { Antrian.jedaSemua() })
                Separator()
                Item("Keluar", onClick = { keluar() })
            }
        )

        val winState = rememberWindowState(size = DpSize(980.dp, 680.dp), position = WindowPosition(Alignment.Center))
        Window(
            onCloseRequest = {
                // Unduhan masih jalan dan ada tray: sembunyikan saja, unduhan tetap berlanjut
                if (adaTray && Antrian.adaYangJalan()) {
                    tampil = false
                    trayState.sendNotification(Notification(tr("KilatDown tetap berjalan", "KilatDown keeps running"),
                        tr("Unduhan berlanjut di latar. Klik ikon tray untuk membuka.", "Downloads continue in the background. Click the tray icon to open."), Notification.Type.None))
                } else keluar()
            },
            visible = tampil,
            state = winState,
            title = "KilatDown",
            icon = ikon,
        ) {
            window.minimumSize = java.awt.Dimension(640, 420)
            // Tawarkan tautan di papan klip saat jendela kembali difokus (seperti versi Android)
            DisposableEffect(Unit) {
                val l = object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent?) {
                        if (k.dialog != null) return
                        val txt = Sistem.bacaPapanKlip()?.trim() ?: return
                        if (!(txt.startsWith("http://") || txt.startsWith("https://")) || txt.contains('\n')) return
                        if (txt in ditawarkan || Guard.isBlocked(txt)) return
                        ditawarkan.add(txt)
                        k.tawaranKlip = txt
                    }
                }
                window.addWindowFocusListener(l)
                onDispose { window.removeWindowFocusListener(l) }
            }
            TemaKilat(k.terang) { LayarUtama(k) }
        }
    }
}
