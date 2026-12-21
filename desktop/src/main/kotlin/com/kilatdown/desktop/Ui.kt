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
        s < 60 -> "$s dtk"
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
    Status.QUEUED -> "Antre"; Status.RUNNING -> "Mengunduh"; Status.PAUSED -> "Dijeda"
    Status.DONE -> "Selesai"; Status.ERROR -> "Gagal"; Status.CANCELED -> "Dibatalkan"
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
            if (t.speedBps > 0 && t.totalSize > 0 && sisa > 0) append(" · sisa ${fmtEta(sisa / t.speedBps)}")
        }
        if (t.scheduleAt != null && t.status == Status.QUEUED)
            append(" · jadwal ${SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(t.scheduleAt!!))}")
        if (t.repeatRule != null) append(" · berulang")
        t.error?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
    }
    return Baris(
        t.id, namaTampil(t), kategoriTugas(t), t.status, ukuran, ket, t.progress(),
        t.status == Status.RUNNING || (t.status != Status.DONE && t.downloadedBytes > 0),
        t.totalSize <= 0 && t.status == Status.RUNNING, t.savedPath, t.url,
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
    F_ALL -> "Semua"; F_ACTIVE -> "Berjalan"; F_UNFINISHED -> "Belum selesai"; F_DONE -> "Selesai"
    "CitraDisk" -> "Citra disk"; else -> k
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
            .map { it.url }.toSet()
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
        if (!f.exists() || !f.isFile) return "Berkas tidak ditemukan"
        if (f.length() > 16L shl 20) return "Berkas .torrent terlalu besar (>16 MB)"
        return try {
            val dir = File(platform.workDir, "torrents").apply { mkdirs() }
            val target = File(dir, "t_${java.util.UUID.randomUUID()}.torrent")
            f.inputStream().use { ins -> target.outputStream().use { ins.copyTo(it) } }
            Repo.add(DownloadTask(url = target.absolutePath, fileName = ""))
            Antrian.kick()
            null
        } catch (e: Exception) {
            "Gagal menyalin berkas torrent: ${e.message}"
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
        if (f == null || !f.exists()) { k.pesan = "Berkas tidak ditemukan (dipindah atau dihapus?)"; return }
        // torrent multi-file: savedPath adalah folder pohon
        if (f.isDirectory) { Sistem.tampilkanDiFolder(f); return }
        if (!Sistem.buka(f)) k.pesan = "Tidak ada aplikasi untuk membuka berkas ini"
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
        Dialog.Koneksi -> DialogPilihan(k, "Jumlah koneksi per unduhan",
            listOf(1, 2, 4, 6, 8, 12, 16).map { it.toString() to it }, Repo.getMaxConn().coerceAtMost(16)) {
            Repo.setMaxConn(it); k.setelan++
        }
        Dialog.Kecepatan -> DialogPilihan(k, "Batas kecepatan",
            listOf("Tanpa batas" to 0, "256 KB/s" to 256, "512 KB/s" to 512, "1 MB/s" to 1024,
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
                    append("${jalan.size} mengunduh")
                    val total = synchronized(Repo) { Repo.tasks.filter { it.status == Status.RUNNING }.sumOf { it.speedBps } }
                    if (total > 0) append(" · ${fmtSpeed(total)}")
                    if (antre > 0) append(" · $antre antre")
                }
                antre > 0 -> "$antre antre"
                k.tugas.isNotEmpty() -> "${k.tugas.size} unduhan"
                else -> "Pengunduh cepat multi-koneksi"
            }
            Text(sub, color = Color(0xFF9FB3A8), fontSize = 12.sp)
        }
        Button(
            onClick = { k.dialog = Dialog.Tambah(Sistem.bacaPapanKlip()?.trim()?.takeIf { it.startsWith("http") && !Guard.isBlocked(it) } ?: "") },
            colors = ButtonDefaults.buttonColors(containerColor = Neon, contentColor = NeonGelapTeks)
        ) {
            IkonGaris(Ikon.TAMBAH, NeonGelapTeks, Modifier.size(14.dp))
            Spacer(Modifier.width(8.dp))
            Text("Tambah URL", fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(4.dp))
        Box {
            IconButton(onClick = { menu = true }) { IkonGaris(Ikon.MENU, Neon, Modifier.size(22.dp)) }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                MenuItem("Lanjutkan semua") { menu = false; Antrian.lanjutSemua() }
                MenuItem("Jeda semua") { menu = false; Antrian.jedaSemua() }
                HorizontalDivider()
                MenuItem("Batas kecepatan…") { menu = false; k.dialog = Dialog.Kecepatan }
                MenuItem("Jumlah koneksi…") { menu = false; k.dialog = Dialog.Koneksi }
                MenuItem("Folder unduhan…") { menu = false; pilihFolder(k) }
                MenuItem("Tambah berkas torrent…") { menu = false; pilihTorrentBerkas(k) }
                MenuItem("Integrasi browser…") { menu = false; k.dialog = Dialog.Browser }
                MenuItem("Buka folder unduhan") { menu = false; Sistem.tampilkanDiFolder(Aksi.platform.downloadRoot()) }
                DropdownMenuItem(
                    text = { Text("Tema terang") },
                    trailingIcon = { Checkbox(k.terang, onCheckedChange = null) },
                    onClick = { menu = false; k.terang = !k.terang; Repo.setLightTheme(k.terang) }
                )
                DropdownMenuItem(
                    text = { Text("Paksa IPv4") },
                    trailingIcon = { Checkbox(Repo.isIpv4Only(), onCheckedChange = null) },
                    onClick = {
                        menu = false; Repo.setIpv4Only(!Repo.isIpv4Only())
                        k.pesan = "Berlaku setelah KilatDown dibuka ulang"
                    }
                )
                HorizontalDivider()
                MenuItem("Bersihkan yang selesai") { menu = false; k.dialog = Dialog.Bersihkan }
                MenuItem("Tentang KilatDown") { menu = false; k.dialog = Dialog.Tentang }
            }
        }
    }
}

private fun pilihFolder(k: Keadaan) {
    val fc = javax.swing.JFileChooser(Aksi.platform.downloadRoot()).apply {
        fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
        dialogTitle = "Pilih folder unduhan KilatDown"
    }
    if (fc.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
        Aksi.platform.setDownloadRoot(fc.selectedFile)
        k.folder = fc.selectedFile.absolutePath
        k.pesan = "Unduhan berikutnya disimpan di ${fc.selectedFile.absolutePath}"
    }
}

private fun pilihTorrentBerkas(k: Keadaan) {
    val fc = javax.swing.JFileChooser().apply {
        dialogTitle = "Pilih berkas .torrent untuk KilatDown"
        fileFilter = javax.swing.filechooser.FileNameExtensionFilter("Berkas torrent (*.torrent)", "torrent")
    }
    if (fc.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
        val err = Aksi.tambahBerkasTorrent(fc.selectedFile)
        k.pesan = err ?: "Torrent ditambahkan — mulai mengunduh"
    }
}

@Composable
private fun BannerPembaruan(k: Keadaan, info: Pembaruan.Info) {
    Row(
        Modifier.fillMaxWidth().background(if (k.terang) Navy else Color(0xFF10261B)).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("KilatDown ${info.versi} tersedia", color = Color(0xFFE8F5EE), fontWeight = FontWeight.SemiBold)
            if (info.catatan.isNotBlank()) Text(info.catatan, color = Color(0xFFB8C1CC), fontSize = 12.sp)
        }
        TextButton(onClick = { Pembaruan.abaikan(info.versi); k.pembaruan = null }) { Text("Nanti", color = Color(0xFFB8C1CC)) }
        Button(onClick = { Sistem.bukaTautan(info.unduhUrl); k.pesan = "Pasang berkas yang terunduh untuk memperbarui" },
            colors = ButtonDefaults.buttonColors(containerColor = Neon, contentColor = NeonGelapTeks)) { Text("Unduh") }
    }
}

@Composable
private fun BannerKlip(k: Keadaan, url: String) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Tautan di papan klip: ", color = MaterialTheme.colorScheme.onPrimaryContainer, fontSize = 13.sp)
        Text(url, Modifier.weight(1f), color = MaterialTheme.colorScheme.onPrimaryContainer, fontSize = 13.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = { k.tawaranKlip = null }) { Text("Abaikan") }
        TextButton(onClick = { k.tawaranKlip = null; k.dialog = Dialog.Tambah(url) }) { Text("Unduh", fontWeight = FontWeight.SemiBold) }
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
        Text(if (semuaKosong) "Belum ada unduhan" else "Kosong", fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground)
        Text(
            if (semuaKosong) "Tekan Tambah URL, atau salin tautan lalu kembali ke jendela ini." else "Tidak ada unduhan di kategori ini.",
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
                Status.RUNNING -> Ikon.JEDA to "Jeda"
                Status.DONE -> Ikon.BUKA to "Buka"
                Status.ERROR, Status.CANCELED -> Ikon.ULANG to "Coba lagi"
                else -> Ikon.MAIN to "Lanjut"
            }
            TombolIkon(ik, tip, cs.primary) { Aksi.utama(b.id, k) }
            if (b.status == Status.DONE) TombolIkon(Ikon.FOLDER, "Tampilkan di folder", cs.onSurfaceVariant) {
                Repo.find(b.id)?.let(Aksi::folderHasil)
            }
            Box {
                TombolIkon(Ikon.LAIN, "Opsi lain", cs.onSurfaceVariant) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Properti…") }, onClick = { menu = false; k.dialog = Dialog.Properti(b.id) })
                    DropdownMenuItem(text = { Text("Salin URL") }, onClick = { menu = false; Sistem.salin(b.url); k.pesan = "URL disalin" })
                    DropdownMenuItem(text = { Text("Tampilkan di folder") }, onClick = { menu = false; Repo.find(b.id)?.let(Aksi::folderHasil) })
                    DropdownMenuItem(text = { Text("Hapus", color = cs.error) }, onClick = { menu = false; k.dialog = Dialog.Hapus(b.id) })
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
        Text("Folder: $folder", Modifier.weight(1f).clickable { Sistem.tampilkanDiFolder(File(folder)) },
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        k.setelan // dibaca supaya bilah ini digambar ulang saat setelan berubah
        val lim = Repo.getSpeedLimitKbps()
        Text("${Repo.getMaxConn()} koneksi" + (if (lim > 0) " · batas ${fmtSize(lim * 1024L)}/s" else "") +
            (if (Ffmpeg.path != null) " · ffmpeg" else ""),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------- dialog ----------
private val KUALITAS = listOf("Terbaik (bisa 4K, berkas besar)" to KUALITAS_TERBAIK, "2160p" to "2160", "1440p" to "1440", "1080p" to "1080",
    "720p" to "720", "480p" to "480", "360p" to "360", "Audio saja" to "audio")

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
        title = { Text("Tambah unduhan") },
        text = {
            Column(Modifier.width(520.dp)) {
                OutlinedTextField(teks, { teks = it; galat = null },
                    Modifier.fillMaxWidth().heightIn(min = 110.dp).focusRequester(fokus),
                    label = { Text("URL (satu per baris)") }, placeholder = { Text("https://…") })
                Spacer(Modifier.height(12.dp))
                Text("Kualitas video (YouTube/HLS)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    n > 0 -> { k.dialog = null; k.pesan = "$n unduhan ditambahkan" }
                    Aksi.lastBlocked > 0 -> galat = Guard.MESSAGE
                    else -> galat = "Tidak ada URL baru yang valid (harus diawali http:// atau https://)"
                }
            }) { Text("Unduh") }
        },
        dismissButton = { TextButton(onClick = { k.dialog = null }) { Text("Batal") } }
    )
}

@Composable
private fun DialogHapus(k: Keadaan, id: String) {
    val t = Repo.find(id) ?: run { k.dialog = null; return }
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        title = { Text("Hapus dari daftar?") },
        text = {
            Text(namaTampil(t) + "\n\n" + if (t.status == Status.DONE)
                "Berkas yang sudah tersimpan tidak ikut dihapus." else "Bagian yang sudah terunduh akan dibuang.")
        },
        confirmButton = { Button(onClick = { Aksi.hapus(id); k.dialog = null },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Hapus") } },
        dismissButton = { TextButton(onClick = { k.dialog = null }) { Text("Batal") } }
    )
}

@Composable
private fun DialogBersihkan(k: Keadaan) {
    val selesai = k.tugas.filter { it.status == Status.DONE }
    AlertDialog(
        onDismissRequest = { k.dialog = null },
        title = { Text("Bersihkan yang selesai") },
        text = { Text(if (selesai.isEmpty()) "Tidak ada unduhan yang selesai." else
            "${selesai.size} unduhan selesai akan dihapus dari daftar. Berkasnya tetap ada di folder.") },
        confirmButton = {
            Button(onClick = { selesai.forEach { Repo.remove(it.id) }; k.dialog = null }, enabled = selesai.isNotEmpty()) { Text("Bersihkan") }
        },
        dismissButton = { TextButton(onClick = { k.dialog = null }) { Text("Batal") } }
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
        confirmButton = { TextButton(onClick = { k.dialog = null }) { Text("Tutup") } }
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
        title = { Text("Properti", maxLines = 1) },
        text = {
            Column(Modifier.width(560.dp)) {
                SelectionContainer {
                    Column {
                        Info("Nama", namaTampil(t))
                        Info("URL", t.url)
                        t.savedPath?.let { Info("Tersimpan", it) }
                        if (t.totalSize > 0) Info("Ukuran", fmtSize(t.totalSize))
                        t.sha256?.let { Info("SHA-256", it) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(jadwal, { jadwal = it; galat = null }, Modifier.fillMaxWidth(), enabled = bisaUbah, singleLine = true,
                    label = { Text("Mulai otomatis (dd/MM/yyyy HH:mm), kosong = segera") })
                OutlinedTextField(ulang, { ulang = it; galat = null }, Modifier.fillMaxWidth(), enabled = bisaUbah, singleLine = true,
                    label = { Text("Ulang: \"D 07:30\" harian / \"W1 07:30\" mingguan (1=Sen..7=Min)") })
                OutlinedTextField(header, { header = it }, Modifier.fillMaxWidth(), enabled = bisaUbah,
                    label = { Text("Header tambahan (Nama: nilai, satu per baris)") })
                OutlinedTextField(ua, { ua = it }, Modifier.fillMaxWidth(), enabled = bisaUbah, singleLine = true,
                    label = { Text("User-Agent (kosong = bawaan)") })
                if (!bisaUbah) Text("Jeda unduhan dulu untuk mengubah setelan.", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                galat?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            Button(enabled = bisaUbah, onClick = {
                val waktu = jadwal.trim().takeIf { it.isNotEmpty() }?.let { runCatching { fmt.parse(it).time }.getOrNull() ?: -1L }
                if (waktu == -1L) { galat = "Format waktu salah, contoh 21/12/2026 07:30"; return@Button }
                val rule = ulang.trim().ifBlank { null }
                if (rule != null && Jadwal.computeNext(rule, System.currentTimeMillis()) == null) {
                    galat = "Aturan ulang tidak dikenali"; return@Button
                }
                t.scheduleAt = waktu
                if (waktu != null && t.status != Status.DONE) t.status = Status.QUEUED
                t.repeatRule = rule; if (rule == null) t.nextRepeatAt = null
                t.headers = header.trim().ifBlank { null }
                t.userAgent = ua.trim().ifBlank { null }
                Repo.touch(force = true)
                k.dialog = null
            }) { Text("Simpan") }
        },
        dismissButton = { TextButton(onClick = { k.dialog = null }) { Text("Tutup") } }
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
        title = { Text("Integrasi browser") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Dengan ekstensi KilatDown di Chrome, Edge, Brave, atau Firefox:\n" +
                    "• unduhan dari browser otomatis diambil alih KilatDown,\n" +
                    "• klik kanan tautan → \"Download dengan KilatDown\",\n" +
                    "• tombol \"Download video\" melayang di atas video (YouTube & stream HLS)."
                )
                Text("Cara pasang (Chrome/Edge/Brave)", fontWeight = FontWeight.SemiBold)
                Text(
                    "1. Buka chrome://extensions (Edge: edge://extensions)\n" +
                    "2. Nyalakan \"Mode pengembang\" / \"Developer mode\"\n" +
                    "3. Klik \"Muat yang belum dikemas\" / \"Load unpacked\", pilih folder ekstensi di bawah\n" +
                    "Firefox: about:debugging → Firefox ini → Muat Pengaya Sementara → pilih manifest.json di folder itu."
                )
                if (folderEkstensi != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(folderEkstensi.absolutePath, Modifier.weight(1f), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { Sistem.salin(folderEkstensi.absolutePath); k.pesan = "Jalur folder disalin" }) { Text("Salin") }
                    TextButton(onClick = { Sistem.buka(folderEkstensi) }) { Text("Buka folder") }
                } else Text("Folder ekstensi tidak tersedia di build ini.", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error)
                Text("Folder ini tetap sama setelah KilatDown diperbarui; ekstensi ikut versi baru saat browser dibuka ulang.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(aktif, onCheckedChange = {
                        aktif = it; Jembatan.aktif = it; status = Jembatan.ringkasan()
                    })
                    Text("Terima unduhan dari browser")
                }
                Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { Sistem.salin("chrome://extensions"); k.pesan = "chrome://extensions disalin, tempel di bilah alamat" }) {
                    Text("Salin chrome://extensions")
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
                "Pengunduh cepat untuk Windows dan Linux, lahir dari membedah Internet Download Manager.\n\n" +
                "Seaghost Creative · Reverse Engineering Lab #001\n" +
                "Made in silence, loud in use.\n\n" +
                "© 2026 Seaghost Creative\n" +
                "Perangkat lunak bebas, GPL-3.0-or-later dengan syarat tambahan (lihat NOTICE).\n" +
                "Memakai NewPipeExtractor (GPL-3.0).\n\n" +
                "github.com/seaghost80/kilatdown"
            )
        },
        confirmButton = {
            Row {
                TextButton(onClick = { Sistem.bukaTautan("https://github.com/seaghost80/kilatdown") }) { Text("Buka GitHub") }
                Button(onClick = { k.dialog = null }) { Text("OK") }
            }
        }
    )
}
