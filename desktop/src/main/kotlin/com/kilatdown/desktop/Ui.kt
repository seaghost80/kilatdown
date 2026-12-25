// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilatdown.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- warna (sama dengan res/values*/colors.xml Android) ----------
private val Neon = Color(0xFF2BE08A)
private val NeonGelapTeks = Color(0xFF06291A)
private val Navy = Color(0xFF0E141C)

private val SkemaGelap = darkColorScheme(
    primary = Neon, onPrimary = NeonGelapTeks,
    primaryContainer = Color(0xFF12402B), onPrimaryContainer = Color(0xFFC9F7DD),
    secondaryContainer = Color(0xFF12402B), onSecondaryContainer = Color(0xFFC9F7DD),
    background = Color(0xFF05070B), onBackground = Color(0xFFE8EDF2),
    surface = Color(0xFF141C27), onSurface = Color(0xFFE8EDF2),
    surfaceVariant = Color(0xFF2E3946), onSurfaceVariant = Color(0xFFB8C1CC),
    surfaceContainer = Color(0xFF18212D), surfaceContainerHigh = Color(0xFF1D2733),
    surfaceContainerHighest = Color(0xFF232E3B), surfaceContainerLow = Color(0xFF141C27),
    outline = Color(0xFF87909C), outlineVariant = Color(0xFF36414E),
    error = Color(0xFFF28B82),
)

private val SkemaTerang = lightColorScheme(
    primary = Color(0xFF087A45), onPrimary = Color.White,
    primaryContainer = Color(0xFFD6F5E3), onPrimaryContainer = Color(0xFF053B22),
    secondaryContainer = Color(0xFFD6F5E3), onSecondaryContainer = Color(0xFF053B22),
    background = Color(0xFFE4E9EF), onBackground = Color(0xFF141A22),
    surface = Color.White, onSurface = Color(0xFF141A22),
    surfaceVariant = Color(0xFFDDE3EA), onSurfaceVariant = Color(0xFF434A54),
    surfaceContainer = Color(0xFFF2F5F8), surfaceContainerHigh = Color(0xFFECF0F4),
    surfaceContainerHighest = Color(0xFFE5EAF0), surfaceContainerLow = Color.White,
    outline = Color(0xFF727985), outlineVariant = Color(0xFFC2C9D3),
    error = Color(0xFFC62828),
)

private fun warnaStatus(s: Status, terang: Boolean): Color = if (terang) when (s) {
    Status.RUNNING -> Color(0xFF087A45); Status.DONE -> Color(0xFF2E7D32); Status.ERROR -> Color(0xFFC62828)
    Status.PAUSED -> Color(0xFF8A6D00); else -> Color(0xFF5F6368)
} else when (s) {
    Status.RUNNING -> Neon; Status.DONE -> Color(0xFF81C995); Status.ERROR -> Color(0xFFF28B82)
    Status.PAUSED -> Color(0xFFFDD663); else -> Color(0xFF9AA0A6)
}

private fun warnaKategori(cat: String) = when (cat) {
    "Video" -> Color(0xFFD93025); "Audio" -> Color(0xFF8E24AA); "Arsip" -> Color(0xFFE37400)
    "Aplikasi" -> Color(0xFF188038); "Dokumen" -> Color(0xFF1967D2); "Gambar" -> Color(0xFF00897B)
    "CitraDisk" -> Color(0xFF5E35B1); else -> Color(0xFF5F6368)
}

// ---------- model tampilan ----------
const val F_ALL = "@all"
const val F_ACTIVE = "@active"
const val F_UNFINISHED = "@unfinished"
const val F_DONE = "@done"
private val KUNCI_FILTER = listOf(F_ALL, F_ACTIVE, F_UNFINISHED, F_DONE,
    "Video", "Audio", "Arsip", "Dokumen", "Aplikasi", "Gambar", "CitraDisk", "Lainnya")

fun namaTampil(t: DownloadTask): String = t.fileName.ifBlank {
    t.url.substringAfterLast('/').substringBefore('?').substringBefore('#').ifBlank { t.url.take(40) }
}

fun kategoriTugas(t: DownloadTask): String {
    val c = categoryFor(namaTampil(t))
    if (c != "Lainnya" || t.fileName.contains('.')) return c
    val u = t.url.lowercase()
    return if ("youtube.com/" in u || "youtu.be/" in u || ".m3u8" in u) "Video" else c
}

fun fmtEta(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return when {
        s < 60 -> "$s " + tr("dtk", "s")
        s < 3600 -> "%d:%02d".format(s / 60, s % 60)
        s < 360_000 -> "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
        else -> "lama"
    }
}

/** Potret satu tugas untuk digambar (DownloadTask sendiri berubah di tempat, Compose tak melihatnya). */
data class Baris(
    val id: String, val nama: String, val kategori: String, val status: Status,
    val ukuran: String, val keterangan: String, val progres: Float, val tampilProgres: Boolean,
    val tanpaUkuran: Boolean, val savedPath: String?, val url: String,
    val jalur: List<Float>? = null, // progres per koneksi (bilah ala IDM); null = bilah biasa
)

/** Bilah progres ala IDM: satu bagian per koneksi, tiap bagian terisi sendiri-sendiri. */
@Composable
private fun BilahJalur(jalur: List<Float>, warna: Color, jejak: Color) {
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(6.dp)) {
        val n = jalur.size
        val celah = (if (n > 24) 1.dp else 2.dp).toPx()
        val w = (size.width - celah * (n - 1)) / n
        val sudut = androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx())
        jalur.forEachIndexed { i, f ->
            val x = i * (w + celah)
            drawRoundRect(jejak, androidx.compose.ui.geometry.Offset(x, 0f),
                androidx.compose.ui.geometry.Size(w, size.height), sudut)
            if (f > 0f) drawRoundRect(warna, androidx.compose.ui.geometry.Offset(x, 0f),
                androidx.compose.ui.geometry.Size(w * f, size.height), sudut)
        }
    }
}

private fun labelStatus(s: Status) = when (s) {
    Status.QUEUED -> tr("Antre", "Queued"); Status.RUNNING -> tr("Mengunduh", "Downloading"); Status.PAUSED -> tr("Dijeda", "Paused")
    Status.DONE -> tr("Selesai", "Finished"); Status.ERROR -> tr("Gagal", "Failed"); Status.CANCELED -> tr("Dibatalkan", "Cancelled")
}

fun keBaris(t: DownloadTask): Baris {
    val ukuran = when {
        t.status == Status.DONE && t.totalSize > 0 -> fmtSize(t.totalSize)
        t.totalSize > 0 -> "${fmtSize(t.downloadedBytes)} / ${fmtSize(t.totalSize)} · ${(t.progress() * 100).toInt()}%"
        t.downloadedBytes > 0 -> fmtSize(t.downloadedBytes)
        else -> "—"
    }
    val ket = buildString {
        val tahap = t.phase?.takeIf { t.status == Status.RUNNING }
        append(tahap ?: labelStatus(t.status))
        if (t.status == Status.RUNNING && (tahap == null || t.speedBps > 0)) {
            append(" · ").append(fmtSpeed(t.speedBps).ifEmpty { "…" })
            val sisa = t.totalSize - t.downloadedBytes
            if (t.speedBps > 0 && t.totalSize > 0 && sisa > 0) append(tr(" · sisa ", " · ") + fmtEta(sisa / t.speedBps) + tr("", " left"))
        }
        if (t.scheduleAt != null && t.status == Status.QUEUED)
            append(tr(" · jadwal ", " · scheduled ") + "${SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(t.scheduleAt!!))}")
        if (t.repeatRule != null) append(tr(" · berulang", " · repeating"))
        t.error?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
    }
    return Baris(
        t.id, namaTampil(t), kategoriTugas(t), t.status, ukuran, ket, t.progress(),
        t.status == Status.RUNNING || (t.status != Status.DONE && t.downloadedBytes > 0),
        t.totalSize <= 0 && t.status == Status.RUNNING, t.savedPath, t.asal,
        t.laneProgress()?.toList(),
    )
}

sealed class Dialog {
    data class Tambah(val awal: String) : Dialog()
    data class Hapus(val id: String) : Dialog()
    data class Properti(val id: String) : Dialog()
    object Koneksi : Dialog()
    object Kecepatan : Dialog()
    object Tentang : Dialog()
    object Browser : Dialog()
    object Bersihkan : Dialog()
}

class Keadaan {
    var tugas by mutableStateOf<List<Baris>>(emptyList())
    var filter by mutableStateOf(F_ALL)
    var dialog by mutableStateOf<Dialog?>(null)
    var pembaruan by mutableStateOf<Pembaruan.Info?>(null)
    var tawaranKlip by mutableStateOf<String?>(null)
    var pesan by mutableStateOf<String?>(null)
    var terang by mutableStateOf(Repo.isLightTheme())
    var folder by mutableStateOf("")
    /** Dinaikkan tiap setelan berubah agar bilah status ikut digambar ulang. */
    var setelan by mutableStateOf(0)
}

private fun cocok(b: Baris, key: String) = when (key) {
    F_ALL -> true
    F_ACTIVE -> b.status == Status.RUNNING || b.status == Status.QUEUED
    F_UNFINISHED -> b.status != Status.DONE
    F_DONE -> b.status == Status.DONE
    else -> b.kategori == key
}

private fun labelFilter(k: String) = when (k) {
    F_ALL -> tr("Semua", "All"); F_ACTIVE -> tr("Berjalan", "Running"); F_UNFINISHED -> tr("Belum selesai", "Unfinished")
    F_DONE -> tr("Selesai", "Finished"); else -> categoryLabel(k)
}

// ---------- aksi ----------
object Aksi {
    lateinit var platform: DesktopPlatform
    var lastBlocked = 0

    fun tambah(teks: String, kualitas: String?, headers: String? = null, userAgent: String? = null, nama: String? = null): Int {
        val semua = teks.lines().map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("magnet:") }.distinct()
        val (ditolak, baris) = semua.partition { Guard.isBlocked(it) }
        lastBlocked = ditolak.size
        val aktif = synchronized(Repo) { Repo.tasks.toList() }
            .filter { it.status == Status.QUEUED || it.status == Status.RUNNING || it.status == Status.PAUSED }
            .map { it.asal }.toSet()
        var n = 0
        baris.forEach { u ->
            if (u !in aktif) {
                Repo.add(DownloadTask(url = u, fileName = nama ?: "", quality = kualitas ?: KUALITAS_BAWAAN, headers = headers, userAgent = userAgent))
                n++
            }
        }
        if (n > 0) Antrian.kick()
        return n
    }

    /** Tambah unduhan dari berkas .torrent lokal: disalin ke workDir/torrents supaya
     *  jeda/lanjut tetap aman bila berkas asli dipindah/dihapus. Return pesan galat
     *  atau null bila sukses. */
    fun tambahBerkasTorrent(f: File): String? {
        if (!f.exists() || !f.isFile) return tr("Berkas tidak ditemukan", "File not found")
        if (f.length() > 16L shl 20) return tr("Berkas .torrent terlalu besar (>16 MB)", ".torrent file too large (>16 MB)")
        return try {
            val dir = File(platform.workDir, "torrents").apply { mkdirs() }
            val target = File(dir, "t_${java.util.UUID.randomUUID()}.torrent")
            f.inputStream().use { ins -> target.outputStream().use { ins.copyTo(it) } }
            Repo.add(DownloadTask(url = target.absolutePath, fileName = ""))
            Antrian.kick()
            null
        } catch (e: Exception) {
            tr("Gagal menyalin berkas torrent: ", "Could not copy the torrent file: ") + e.message
        }
    }

    fun utama(id: String, k: Keadaan) {
        val t = Repo.find(id) ?: return
        when (t.status) {
            Status.RUNNING -> { t.userPaused = true; Engine.stop(t.id, paused = true); Repo.touch(force = true) }
            Status.DONE -> bukaHasil(t, k)
            else -> { t.status = Status.QUEUED; t.userPaused = false; t.error = null; Repo.touch(force = true); Antrian.kick() }
        }
    }

    fun bukaHasil(t: DownloadTask, k: Keadaan) {
        val f = t.savedPath?.let(::File)
        if (f == null || !f.exists()) { k.pesan = tr("Berkas tidak ditemukan (dipindah atau dihapus?)", "File not found (moved or deleted?)"); return }
        // torrent multi-file: savedPath adalah folder pohon
        if (f.isDirectory) { Sistem.tampilkanDiFolder(f); return }
        if (!Sistem.buka(f)) k.pesan = tr("Tidak ada aplikasi untuk membuka berkas ini", "No app can open this file")
    }

    fun folderHasil(t: DownloadTask) {
        val f = t.savedPath?.let(::File)
        if (f != null && f.exists()) Sistem.tampilkanDiFolder(f)
        else Sistem.tampilkanDiFolder(File(platform.downloadRoot(), kategoriTugas(t)).apply { mkdirs() })
    }

    fun hapus(id: String) {
        Engine.cancel(id)
        Repo.find(id)?.partFile()?.delete()
        Repo.remove(id)
    }
}

// ---------- layar utama ----------
@Composable
fun TemaKilat(terang: Boolean, isi: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (terang) SkemaTerang else SkemaGelap, content = isi)

@Composable
fun LayarUtama(k: Keadaan) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(cs.background)) {
        BilahAtas(k)
        k.pembaruan?.let { BannerPembaruan(k, it) }
        k.tawaranKlip?.let { BannerKlip(k, it) }
        BarisFilter(k)
        val tampil = k.tugas.filter { cocok(it, k.filter) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tampil.isEmpty()) Kosong(k.tugas.isEmpty())
            else LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(tampil, key = { it.id }) { BarisUnduhan(it, k) }
            }
        }
        BilahStatus(k)
    }
    k.pesan?.let { p ->
        LaunchedEffect(p) { kotlinx.coroutines.delay(3500); if (k.pesan == p) k.pesan = null }
        Box(Modifier.fillMaxSize().padding(bottom = 40.dp), contentAlignment = Alignment.BottomCenter) {
            Surface(shape = RoundedCornerShape(8.dp), color = cs.inverseSurface, shadowElevation = 4.dp) {
                Text(p, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = cs.inverseOnSurface)
            }
        }
    }
    when (val d = k.dialog) {
        is Dialog.Tambah -> DialogTambah(k, d.awal)
        is Dialog.Hapus -> DialogHapus(k, d.id)
        is Dialog.Properti -> DialogProperti(k, d.id)
        Dialog.Koneksi -> DialogPilihan(k, tr("Jumlah koneksi per unduhan", "Connections per download"),
            listOf(1, 2, 4, 6, 8, 12, 16).map { it.toString() to it }, Repo.getMaxConn().coerceAtMost(16)) {
            Repo.setMaxConn(it); k.setelan++
        }
        Dialog.Kecepatan -> DialogPilihan(k, tr("Batas kecepatan", "Speed limit"),
            listOf(tr("Tanpa batas", "Unlimited") to 0, "256 KB/s" to 256, "512 KB/s" to 512, "1 MB/s" to 1024,
                "2 MB/s" to 2048, "5 MB/s" to 5120, "10 MB/s" to 10240), Repo.getSpeedLimitKbps()) {
            Repo.setSpeedLimitKbps(it); Engine.Limiter.kbps = it; k.setelan++
        }
        Dialog.Tentang -> DialogTentang(k)
        Dialog.Browser -> DialogBrowser(k)
        Dialog.Bersihkan -> DialogBersihkan(k)
        null -> {}
    }
}

@Composable
private fun MenuItem(label: String, onClick: () -> Unit) =
    DropdownMenuItem(text = { Text(label) }, onClick = onClick)

@Composable
private fun BilahAtas(k: Keadaan) {
    var menu by remember { mutableStateOf(false) }
    val jalan = k.tugas.filter { it.status == Status.RUNNING }
    val antre = k.tugas.count { it.status == Status.QUEUED }
    Row(
        Modifier.fillMaxWidth().background(if (k.terang) Navy else Color(0xFF0A0F16)).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(painterResource("ikon-64.png"), null, Modifier.size(36.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("KilatDown", color = Color(0xFFE8F5EE), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            val sub = when {
                jalan.isNotEmpty() -> buildString {
                    append(tr("${jalan.size} mengunduh", "${jalan.size} downloading"))
                    val total = synchronized(Repo) { Repo.tasks.filter { it.status == Status.RUNNING }.sumOf { it.speedBps } }
                    if (total > 0) append(" · ${fmtSpeed(total)}")
                    if (antre > 0) append(tr(" · $antre antre", " · $antre queued"))
                }
                antre > 0 -> tr("$antre antre", "$antre queued")
                k.tugas.isNotEmpty() -> tr("${k.tugas.size} unduhan", "${k.tugas.size} downloads")
                else -> tr("Pengunduh cepat multi-koneksi", "Fast multi-connection downloader")
            }
            Text(sub, color = Color(0xFF9FB3A8), fontSize = 12.sp)
        }
        Button(
            onClick = { k.dialog = Dialog.Tambah(Sistem.bacaPapanKlip()?.trim()?.takeIf { it.startsWith("http") && !Guard.isBlocked(it) } ?: "") },
            colors = ButtonDefaults.buttonColors(containerColor = Neon, contentColor = NeonGelapTeks)
        ) {
            IkonGaris(Ikon.TAMBAH, NeonGelapTeks, Modifier.size(14.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("Tambah URL", "Add URL"), fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(4.dp))
        Box {
            IconButton(onClick = { menu = true }) { IkonGaris(Ikon.MENU, Neon, Modifier.size(22.dp)) }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                MenuItem(tr("Lanjutkan semua", "Resume all")) { menu = false; Antrian.lanjutSemua() }
                MenuItem(tr("Jeda semua", "Pause all")) { menu = false; Antrian.jedaSemua() }
                HorizontalDivider()
                MenuItem(tr("Batas kecepatan…", "Speed limit…")) { menu = false; k.dialog = Dialog.Kecepatan }
                MenuItem(tr("Jumlah koneksi…", "Connections…")) { menu = false; k.dialog = Dialog.Koneksi }
                MenuItem(tr("Folder unduhan…", "Download folder…")) { menu = false; pilihFolder(k) }
                MenuItem(tr("Tambah berkas torrent…", "Add torrent file…")) { menu = false; pilihTorrentBerkas(k) }
                MenuItem(tr("Integrasi browser…", "Browser integration…")) { menu = false; k.dialog = Dialog.Browser }
                MenuItem(tr("Buka folder unduhan", "Open download folder")) { menu = false; Sistem.tampilkanDiFolder(Aksi.platform.downloadRoot()) }
                DropdownMenuItem(
                    text = { Text(tr("Tema terang", "Light theme")) },
                    trailingIcon = { Checkbox(k.terang, onCheckedChange = null) },
                    onClick = { menu = false; k.terang = !k.terang; Repo.setLightTheme(k.terang) }
                )
                DropdownMenuItem(
                    text = { Text(tr("Paksa IPv4", "Force IPv4")) },
                    trailingIcon = { Checkbox(Repo.isIpv4Only(), onCheckedChange = null) },
                    onClick = {
                        menu = false; Repo.setIpv4Only(!Repo.isIpv4Only())
                        k.pesan = tr("Berlaku setelah KilatDown dibuka ulang", "Takes effect after restarting KilatDown")
                    }
                )
                HorizontalDivider()
                MenuItem(tr("Bersihkan yang selesai", "Clear finished")) { menu = false; k.dialog = Dialog.Bersihkan }
                MenuItem(tr("Tentang KilatDown", "About KilatDown")) { menu = false; k.dialog = Dialog.Tentang }
            }
        }
    }
}

private fun pilihFolder(k: Keadaan) {
    val fc = javax.swing.JFileChooser(Aksi.platform.downloadRoot()).apply {
        fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
        dialogTitle = tr("Pilih folder unduhan KilatDown", "Choose the KilatDown download folder")
    }
    if (fc.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
        Aksi.platform.setDownloadRoot(fc.selectedFile)
        k.folder = fc.selectedFile.absolutePath
        k.pesan = tr("Unduhan berikutnya disimpan di ", "Next downloads are saved in ") + fc.selectedFile.absolutePath
    }
}

private fun pilihTorrentBerkas(k: Keadaan) {
    val fc = javax.swing.JFileChooser().apply {
        dialogTitle = tr("Pilih berkas .torrent untuk KilatDown", "Choose a .torrent file for KilatDown")
        fileFilter = javax.swing.filechooser.FileNameExtensionFilter(tr("Berkas torrent (*.torrent)", "Torrent files (*.torrent)"), "torrent")
    }
    if (fc.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
        val err = Aksi.tambahBerkasTorrent(fc.selectedFile)
        k.pesan = err ?: tr("Torrent ditambahkan — mulai mengunduh", "Torrent added — starting download")
    }
}

@Composable
private fun BannerPembaruan(k: Keadaan, info: Pembaruan.Info) {
    Row(
        Modifier.fillMaxWidth().background(if (k.terang) Navy else Color(0xFF10261B)).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr("KilatDown ${info.versi} tersedia", "KilatDown ${info.versi} is available"), color = Color(0xFFE8F5EE), fontWeight = FontWeight.SemiBold)
            if (info.catatan.isNotBlank()) Text(info.catatan, color = Color(0xFFB8C1CC), fontSize = 12.sp)
        }
        TextButton(onClick = { Pembaruan.abaikan(info.versi); k.pembaruan = null }) { Text(tr("Nanti", "Later"), color = Color(0xFFB8C1CC)) }
        Button(onClick = { Sistem.bukaTautan(info.unduhUrl); k.pesan = tr("Pasang berkas yang terunduh untuk memperbarui", "Install the downloaded file to update") },
            colors = ButtonDefaults.buttonColors(containerColor = Neon, contentColor = NeonGelapTeks)) { Text("Unduh") }
    }
}

@Composable
private fun BannerKlip(k: Keadaan, url: String) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(tr("Tautan di papan klip: ", "Link on the clipboard: "), color = MaterialTheme.colorScheme.onPrimaryContainer, fontSize = 13.sp)
        Text(url, Modifier.weight(1f), color = MaterialTheme.colorScheme.onPrimaryContainer, fontSize = 13.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = { k.tawaranKlip = null }) { Text(tr("Abaikan", "Dismiss")) }
        TextButton(onClick = { k.tawaranKlip = null; k.dialog = Dialog.Tambah(url) }) { Text(tr("Unduh", "Download"), fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun BarisFilter(k: Keadaan) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        KUNCI_FILTER.forEach { key ->
            val n = k.tugas.count { cocok(it, key) }
            if (key.startsWith("@") || n > 0 || key == k.filter) {
                FilterChip(
                    selected = k.filter == key,
                    onClick = { k.filter = key },
                    label = { Text("${labelFilter(key)}  $n") }
                )
            }
        }
    }
}

@Composable
private fun Kosong(semuaKosong: Boolean) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource("ikon.png"), null, Modifier.size(96.dp))
        Spacer(Modifier.height(16.dp))
        Text(if (semuaKosong) tr("Belum ada unduhan", "No downloads yet") else tr("Kosong", "Empty"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground)
        Text(
            if (semuaKosong) tr("Tekan Tambah URL, atau salin tautan lalu kembali ke jendela ini.", "Click Add URL, or copy a link and come back to this window.")
            else tr("Tidak ada unduhan di kategori ini.", "No downloads in this category."),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun BarisUnduhan(b: Baris, k: Keadaan) {
    val cs = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(10.dp), color = cs.surface, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val ext = b.nama.substringAfterLast('.', "").takeIf { it.length in 1..4 && it != b.nama }
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(8.dp)).background(warnaKategori(b.kategori)), contentAlignment = Alignment.Center) {
                Text((ext ?: if (b.kategori == "Video") "VID" else "URL").uppercase(), color = Color.White,
                    fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(b.nama, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Medium, color = cs.onSurface)
                    Spacer(Modifier.width(12.dp))
                    Text(b.ukuran, fontSize = 12.sp, color = cs.onSurfaceVariant)
                }
                if (b.tampilProgres) {
                    Spacer(Modifier.height(6.dp))
                    val warna = if (b.status == Status.ERROR) cs.error else if (k.terang) Color(0xFF1FC97A) else Neon
                    if (b.jalur != null) BilahJalur(b.jalur, warna, cs.surfaceVariant)
                    else if (b.tanpaUkuran) LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp), color = warna, trackColor = cs.surfaceVariant)
                    else LinearProgressIndicator({ b.progres }, Modifier.fillMaxWidth().height(4.dp), color = warna,
                        trackColor = cs.surfaceVariant, drawStopIndicator = {}, gapSize = 0.dp)
                }
                Spacer(Modifier.height(4.dp))
                Text(b.keterangan, fontSize = 12.sp, color = warnaStatus(b.status, k.terang), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            val (ik, tip) = when (b.status) {
                Status.RUNNING -> Ikon.JEDA to tr("Jeda", "Pause")
                Status.DONE -> Ikon.BUKA to tr("Buka", "Open")
                Status.ERROR, Status.CANCELED -> Ikon.ULANG to tr("Coba lagi", "Retry")
                else -> Ikon.MAIN to tr("Lanjut", "Resume")
            }
            TombolIkon(ik, tip, cs.primary) { Aksi.utama(b.id, k) }
            if (b.status == Status.DONE) TombolIkon(Ikon.FOLDER, tr("Tampilkan di folder", "Show in folder"), cs.onSurfaceVariant) {
                Repo.find(b.id)?.let(Aksi::folderHasil)
            }
            Box {
                TombolIkon(Ikon.LAIN, tr("Opsi lain", "More options"), cs.onSurfaceVariant) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(tr("Properti…", "Properties…")) }, onClick = { menu = false; k.dialog = Dialog.Properti(b.id) })
                    DropdownMenuItem(text = { Text(tr("Salin URL", "Copy URL")) }, onClick = { menu = false; Sistem.salin(b.url); k.pesan = tr("URL disalin", "URL copied") })
                    DropdownMenuItem(text = { Text(tr("Tampilkan di folder", "Show in folder")) }, onClick = { menu = false; Repo.find(b.id)?.let(Aksi::folderHasil) })
                    DropdownMenuItem(text = { Text(tr("Hapus", "Delete"), color = cs.error) }, onClick = { menu = false; k.dialog = Dialog.Hapus(b.id) })
                }
            }
        }
    }
}

@Composable
private fun TombolIkon(ikon: Ikon, tip: String, warna: Color, onClick: () -> Unit) {
    TooltipArea(tip) {
        Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            IkonGaris(ikon, warna)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TooltipArea(tip: String, isi: @Composable () -> Unit) {
    androidx.compose.foundation.TooltipArea(
        tooltip = {
            Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.inverseSurface) {
                Text(tip, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.inverseOnSurface)
            }
        },
        delayMillis = 500
    ) { isi() }
}

@Composable
private fun BilahStatus(k: Keadaan) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val folder = k.folder.ifBlank { Aksi.platform.downloadRoot().absolutePath }
        Text(tr("Folder: ", "Folder: ") + folder, Modifier.weight(1f).clickable { Sistem.tampilkanDiFolder(File(folder)) },
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        k.setelan // dibaca supaya bilah ini digambar ulang saat setelan berubah
        val lim = Repo.getSpeedLimitKbps()
        Text(tr("${Repo.getMaxConn()} koneksi", "${Repo.getMaxConn()} connections") + (if (lim > 0) tr(" · batas ", " · limit ") + "${fmtSize(lim * 1024L)}/s" else "") +
            (if (Ffmpeg.path != null) " · ffmpeg" else ""),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------- dialog ----------
private val KUALITAS get() = listOf(tr("Terbaik (bisa 4K, berkas besar)", "Best (may be 4K, large file)") to KUALITAS_TERBAIK, "2160p" to "2160", "1440p" to "1440", "1080p" to "1080",
    "720p" to "720", "480p" to "480", "360p" to "360", tr("Audio saja", "Audio only") to "audio")

@Composable
private fun DialogTambah(k: Keadaan, awal: String) {
    var teks by remember { mutableStateOf(awal) }
    var q by remember { mutableStateOf(KUALITAS.indexOfFirst { it.second == KUALITAS_BAWAAN }) }
    var buka by remember { mutableStateOf(false) }
    var galat by remember { mutableStateOf<String?>(null) }
    val fokus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(50); runCatching { fokus.requestFocus() } }
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        title = { Text(tr("Tambah unduhan", "Add download")) },
        text = {
            Column(Modifier.width(520.dp)) {
                OutlinedTextField(teks, { teks = it; galat = null },
                    Modifier.fillMaxWidth().heightIn(min = 110.dp).focusRequester(fokus),
                    label = { Text(tr("URL (satu per baris)", "URL (one per line)")) }, placeholder = { Text("https://…") })
                Spacer(Modifier.height(12.dp))
                Text(tr("Kualitas video (YouTube/HLS)", "Video quality (YouTube/HLS)"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box {
                    OutlinedButton(onClick = { buka = true }) { Text(KUALITAS[q].first) }
                    DropdownMenu(buka, { buka = false }) {
                        KUALITAS.forEachIndexed { i, (l, _) -> DropdownMenuItem(text = { Text(l) }, onClick = { q = i; buka = false }) }
                    }
                }
                galat?.let { Spacer(Modifier.height(8.dp)); Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val n = Aksi.tambah(teks, KUALITAS[q].second)
                when {
                    n > 0 -> { k.dialog = null; k.pesan = tr("$n unduhan ditambahkan", "$n downloads added") }
                    Aksi.lastBlocked > 0 -> galat = Guard.MESSAGE
                    else -> galat = tr("Tidak ada URL baru yang valid (harus diawali http:// atau https://)", "No new valid URL (must start with http:// or https://)")
                }
            }) { Text(tr("Unduh", "Download")) }
        },
        dismissButton = { TextButton(onClick = { k.dialog = null }) { Text(tr("Batal", "Cancel")) } }
    )
}

@Composable
private fun DialogHapus(k: Keadaan, id: String) {
    val t = Repo.find(id) ?: run { k.dialog = null; return }
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        title = { Text(tr("Hapus dari daftar?", "Remove from the list?")) },
        text = {
            Text(namaTampil(t) + "\n\n" + if (t.status == Status.DONE)
                tr("Berkas yang sudah tersimpan tidak ikut dihapus.", "The saved file is not deleted.") else tr("Bagian yang sudah terunduh akan dibuang.", "The downloaded parts will be discarded."))
        },
        confirmButton = { Button(onClick = { Aksi.hapus(id); k.dialog = null },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text(tr("Hapus", "Delete")) } },
        dismissButton = { TextButton(onClick = { k.dialog = null }) { Text(tr("Batal", "Cancel")) } }
    )
}

@Composable
private fun DialogBersihkan(k: Keadaan) {
    val selesai = k.tugas.filter { it.status == Status.DONE }
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        title = { Text(tr("Bersihkan yang selesai", "Clear finished")) },
        text = { Text(if (selesai.isEmpty()) tr("Tidak ada unduhan yang selesai.", "No finished downloads.") else
            tr("${selesai.size} unduhan selesai akan dihapus dari daftar. Berkasnya tetap ada di folder.",
                "${selesai.size} finished downloads will be removed from the list. The files stay in the folder.")) },
        confirmButton = {
            Button(onClick = { selesai.forEach { Repo.remove(it.id) }; k.dialog = null }, enabled = selesai.isNotEmpty()) { Text(tr("Bersihkan", "Clear")) }
        },
        dismissButton = { TextButton(onClick = { k.dialog = null }) { Text(tr("Batal", "Cancel")) } }
    )
}

@Composable
private fun DialogPilihan(k: Keadaan, judul: String, opsi: List<Pair<String, Int>>, kini: Int, simpan: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        title = { Text(judul) },
        text = {
            Column {
                opsi.forEach { (l, v) ->
                    Row(Modifier.fillMaxWidth().clickable { simpan(v); k.dialog = null }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(v == kini, onClick = { simpan(v); k.dialog = null })
                        Text(l)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { k.dialog = null }) { Text(tr("Tutup", "Close")) } }
    )
}

@Composable
private fun DialogProperti(k: Keadaan, id: String) {
    val t = Repo.find(id) ?: run { k.dialog = null; return }
    val fmt = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }
    var jadwal by remember { mutableStateOf(t.scheduleAt?.let { fmt.format(Date(it)) } ?: "") }
    var ulang by remember { mutableStateOf(t.repeatRule ?: "") }
    var header by remember { mutableStateOf(t.headers ?: "") }
    var ua by remember { mutableStateOf(t.userAgent ?: "") }
    var galat by remember { mutableStateOf<String?>(null) }
    val bisaUbah = t.status != Status.RUNNING
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        title = { Text(tr("Properti", "Properties"), maxLines = 1) },
        text = {
            Column(Modifier.width(560.dp)) {
                SelectionContainer {
                    Column {
                        Info(tr("Nama", "Name"), namaTampil(t))
                        Info("URL", t.asal)
                        t.savedPath?.let { Info(tr("Tersimpan", "Saved"), it) }
                        if (t.totalSize > 0) Info(tr("Ukuran", "Size"), fmtSize(t.totalSize))
                        t.sha256?.let { Info("SHA-256", it) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(jadwal, { jadwal = it; galat = null }, Modifier.fillMaxWidth(), enabled = bisaUbah, singleLine = true,
                    label = { Text(tr("Mulai otomatis (dd/MM/yyyy HH:mm), kosong = segera", "Auto start (dd/MM/yyyy HH:mm), empty = now")) })
                OutlinedTextField(ulang, { ulang = it; galat = null }, Modifier.fillMaxWidth(), enabled = bisaUbah, singleLine = true,
                    label = { Text(tr("Ulang: \"D 07:30\" harian / \"W1 07:30\" mingguan (1=Sen..7=Min)", "Repeat: \"D 07:30\" daily / \"W1 07:30\" weekly (1=Mon..7=Sun)")) })
                OutlinedTextField(header, { header = it }, Modifier.fillMaxWidth(), enabled = bisaUbah,
                    label = { Text(tr("Header tambahan (Nama: nilai, satu per baris)", "Extra headers (Name: value, one per line)")) })
                OutlinedTextField(ua, { ua = it }, Modifier.fillMaxWidth(), enabled = bisaUbah, singleLine = true,
                    label = { Text(tr("User-Agent (kosong = bawaan)", "User-Agent (empty = default)")) })
                if (!bisaUbah) Text(tr("Jeda unduhan dulu untuk mengubah setelan.", "Pause the download first to change settings."), fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                galat?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            Button(enabled = bisaUbah, onClick = {
                val waktu = jadwal.trim().takeIf { it.isNotEmpty() }?.let { runCatching { fmt.parse(it).time }.getOrNull() ?: -1L }
                if (waktu == -1L) { galat = tr("Format waktu salah, contoh 21/12/2026 07:30", "Wrong time format, e.g. 21/12/2026 07:30"); return@Button }
                val rule = ulang.trim().ifBlank { null }
                if (rule != null && Jadwal.computeNext(rule, System.currentTimeMillis()) == null) {
                    galat = tr("Aturan ulang tidak dikenali", "Repeat rule not recognised"); return@Button
                }
                t.scheduleAt = waktu
                if (waktu != null && t.status != Status.DONE) t.status = Status.QUEUED
                t.repeatRule = rule; if (rule == null) t.nextRepeatAt = null
                t.headers = header.trim().ifBlank { null }
                t.userAgent = ua.trim().ifBlank { null }
                Repo.touch(force = true)
                k.dialog = null
            }) { Text(tr("Simpan", "Save")) }
        },
        dismissButton = { TextButton(onClick = { k.dialog = null }) { Text(tr("Tutup", "Close")) } }
    )
}

@Composable
private fun Info(label: String, nilai: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        Text(label, Modifier.width(90.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(nilai, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DialogBrowser(k: Keadaan) {
    var aktif by remember { mutableStateOf(Jembatan.aktif) }
    var status by remember { mutableStateOf(Jembatan.ringkasan()) }
    val folderEkstensi = remember { runCatching { Ekstensi.siapkan(Pembaruan.versiSaatIni) }.getOrNull() }
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        title = { Text(tr("Integrasi browser", "Browser integration")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr(
                    "Dengan ekstensi KilatDown di Chrome, Edge, Brave, atau Firefox:\n" +
                    "• unduhan dari browser otomatis diambil alih KilatDown,\n" +
                    "• klik kanan tautan → \"Download dengan KilatDown\",\n" +
                    "• tombol \"Download video\" melayang di atas video (YouTube & stream HLS).",
                    "With the KilatDown extension in Chrome, Edge, Brave or Firefox:\n" +
                    "• browser downloads are taken over by KilatDown automatically,\n" +
                    "• right-click a link → \"Download dengan KilatDown\",\n" +
                    "• a floating \"Download video\" button over videos (YouTube & HLS streams)."
                ))
                Text(tr("Cara pasang (Chrome/Edge/Brave)", "How to install (Chrome/Edge/Brave)"), fontWeight = FontWeight.SemiBold)
                Text(tr(
                    "1. Buka chrome://extensions (Edge: edge://extensions)\n" +
                    "2. Nyalakan \"Mode pengembang\" / \"Developer mode\"\n" +
                    "3. Klik \"Muat yang belum dikemas\" / \"Load unpacked\", pilih folder ekstensi di bawah\n" +
                    "Firefox: about:debugging → Firefox ini → Muat Pengaya Sementara → pilih manifest.json di folder itu.",
                    "1. Open chrome://extensions (Edge: edge://extensions)\n" +
                    "2. Turn on \"Developer mode\"\n" +
                    "3. Click \"Load unpacked\" and choose the extension folder below\n" +
                    "Firefox: about:debugging → This Firefox → Load Temporary Add-on → choose manifest.json in that folder."
                ))
                if (folderEkstensi != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(folderEkstensi.absolutePath, Modifier.weight(1f), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { Sistem.salin(folderEkstensi.absolutePath); k.pesan = tr("Jalur folder disalin", "Folder path copied") }) { Text(tr("Salin", "Copy")) }
                    TextButton(onClick = { Sistem.buka(folderEkstensi) }) { Text(tr("Buka folder", "Open folder")) }
                } else Text(tr("Folder ekstensi tidak tersedia di build ini.", "The extension folder is not available in this build."), fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error)
                Text(tr("Folder ini tetap sama setelah KilatDown diperbarui; ekstensi ikut versi baru saat browser dibuka ulang.", "This folder stays the same after KilatDown updates; the extension picks up the new version when the browser restarts."),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(aktif, onCheckedChange = {
                        aktif = it; Jembatan.aktif = it; status = Jembatan.ringkasan()
                    })
                    Text(tr("Terima unduhan dari browser", "Accept downloads from the browser"))
                }
                Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { Sistem.salin("chrome://extensions"); k.pesan = tr("chrome://extensions disalin, tempel di bilah alamat", "chrome://extensions copied, paste it in the address bar") }) {
                    Text(tr("Salin chrome://extensions", "Copy chrome://extensions"))
                }
                Button(onClick = { k.dialog = null }) { Text("OK") }
            }
        }
    )
}

@Composable
private fun DialogTentang(k: Keadaan) {
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        icon = { Image(painterResource("ikon-64.png"), null, Modifier.size(56.dp)) },
        title = { Text("KilatDown ${Pembaruan.versiSaatIni}") },
        text = {
            Text(
                tr("Pengunduh cepat untuk Windows dan Linux, lahir dari membedah Internet Download Manager.\n\n",
                    "A fast download manager for Windows and Linux, born from taking Internet Download Manager apart.\n\n") +
                "Seaghost Creative · Reverse Engineering Lab #001\n" +
                "Made in silence, loud in use.\n\n" +
                "© 2026 Seaghost Creative\n" +
                tr("Perangkat lunak bebas, GPL-3.0-or-later dengan syarat tambahan (lihat NOTICE).\n" +
                    "Memakai NewPipeExtractor (GPL-3.0).\n\n",
                    "Free software, GPL-3.0-or-later with additional terms (see NOTICE).\n" +
                    "Uses NewPipeExtractor (GPL-3.0).\n\n") +
                "github.com/seaghost80/kilatdown"
            )
        },
        confirmButton = {
            Row {
                TextButton(onClick = { Sistem.bukaTautan("https://github.com/seaghost80/kilatdown") }) { Text(tr("Buka GitHub", "Open GitHub")) }
                Button(onClick = { k.dialog = null }) { Text("OK") }
            }
        }
    )
}
