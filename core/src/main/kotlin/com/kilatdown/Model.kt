// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class Status { QUEUED, RUNNING, PAUSED, DONE, ERROR, CANCELED }

/** Kualitas video bawaan (YouTube/HLS) bila pengguna tak memilih: 480p, supaya tak tanpa sadar
 *  mengunduh 4K berukuran raksasa. "best" = tertinggi yang tersedia (pilihan sadar pengguna). */
const val KUALITAS_BAWAAN = "480"
const val KUALITAS_TERBAIK = "best"

/** Batas sentinel untuk chunk/stream tanpa panjangknown. */
const val UNKNOWN_CHUNK_END = Long.MAX_VALUE / 2

// Unit kerja download: rentang offset absolut start..end (inclusive).
// Dinamis: pekerja mana pun boleh mengeksekusi chunk yang masih kurang lengkap.
class Chunk(
    val start: Long,
    val end: Long,
    var done: Long = 0,
    var requeues: Int = 0,  // berapa kali chunk ini di-serahkan karena stall
    var finished: Boolean = false  // transien: selesai sungguhan (bukan saat pause)
) {
    val length: Long get() = end - start + 1
    fun toJson() = JSONArray().put(start).put(end).put(done)
    companion object {
        fun fromJson(a: JSONArray) = Chunk(a.getLong(0), a.getLong(1), a.getLong(2))
    }
}

/** Legacy (simpanan versi lama) — dimigrasikan ke Chunk saat load. */
class Segment(val index: Int, val start: Long, val end: Long, var done: Long = 0) {
    val length: Long get() = end - start + 1
    companion object {
        fun fromJson(o: JSONObject) = Segment(o.getInt("i"), o.getLong("s"), o.getLong("e"), o.getLong("d"))
    }
}

/** Satu sub-unduh di bilah gabungan; [size] = perkiraan ukuran sebelum sub-nya berjalan. */
class LanePart(val size: Long) {
    @Volatile var sub: DownloadTask? = null
    @Volatile var complete = false
}

class DownloadTask(
    val id: String = UUID.randomUUID().toString(),
    var url: String,
    var fileName: String,
    var totalSize: Long = -1,       // -1 = unknown
    var status: Status = Status.QUEUED,
    var speedBps: Double = 0.0,     // transient
    var error: String? = null,
    var savedPath: String? = null,  // filled when DONE
    var etag: String? = null,       // server validators for safe resume
    var lastModified: String? = null,
    var userPaused: Boolean = false, // jeda eksplisit user (bukan karena proses mati)
    var subVInfo: String? = null,   // "panjang:total" sub-stream video (merge YouTube)
    var subAInfo: String? = null,   // idem sub-stream audio
    var subParts: String? = null,   // JSON progres sub-stream YANG BELUM LENGKAP {"ytv":{"t":total,"c":[[s,e,d]…]}}
    var quality: String? = null,    // token kualitas: "480", "audio", "best"; null = tertinggi (tugas lama)
    var scheduleAt: Long? = null,   // epoch ms mulai otomatis (scheduler); null = tanpa jadwal
    var headers: String? = null,    // baris "Nama: nilai" (cookie/auth) kustom per-task
    var userAgent: String? = null,  // UA kustom per-task (null = UA bawaan engine)
    var sha256: String? = null,     // hash file hasil (dihitung otomatis pasca-DONE)
    var repeatRule: String? = null, // "D HH:mm" harian / "W<d> HH:mm" mingguan (d ISO 1=Sen..7=Min)
    var nextRepeatAt: Long? = null, // epoch ms kejadian berulang berikutnya
    var torrentDone: String? = null, // base64 bitmap piece torrent yang sudah selesai (resume)
    var sourceUrl: String? = null,  // tautan halaman asli bila [url] sudah diganti alamat CDN sementara
    var sourceIndex: Int = -1,      // urutan berkas di carousel Instagram; -1 = belum dipilih
    val chunks: MutableList<Chunk> = mutableListOf(),
    val addedAt: Long = System.currentTimeMillis()
) {
    /** Tautan yang ditempel pengguna (halaman postingan/video), bukan alamat CDN sementara. */
    val asal: String get() = sourceUrl ?: url

    val downloadedBytes: Long
        get() = maxOf(chunks.sumOf { it.done }, transientDone)

    var transientDone: Long = 0 // progres transien untuk jalur non-chunk (HLS); tidak dipersisten

    /** Jumlah jalur koneksi (bagian bilah ala IDM); 0 = unduhan tak berpotongan. */
    var lanes: Int = 0

    /** Sub-unduh berurutan (YouTube: video lalu audio) yang digambar sebagai SATU bilah. */
    @Volatile var laneParts: List<LanePart>? = null

    /** Tahap yang sedang dikerjakan selain mengunduh (mis. menggabungkan); transien. */
    @Volatile var phase: String? = null

    /** Jalur tempat chunk berada: berkas dibagi rata jadi [n] bagian menurut offset. */
    fun laneOf(c: Chunk, n: Int = lanes): Int =
        if (n <= 1 || totalSize <= 0) 0 else ((c.start.toDouble() / totalSize) * n).toInt().coerceIn(0, n - 1)

    /** Progres 0..1 tiap jalur koneksi, atau null bila tak bisa dibagi (ukuran tak diketahui, satu koneksi). */
    fun laneProgress(): FloatArray? {
        laneParts?.let { return partsProgress(it) }
        val n = lanes
        if (n < 2 || totalSize <= 0) return null
        val done = LongArray(n); val len = LongArray(n)
        synchronized(chunks) {
            if (chunks.size < 2 || chunks.any { it.end >= UNKNOWN_CHUNK_END }) return null
            for (c in chunks) { val l = laneOf(c, n); done[l] += c.done.coerceAtMost(c.length); len[l] += c.length }
        }
        return FloatArray(n) { if (len[it] > 0) (done[it].toFloat() / len[it]).coerceIn(0f, 1f) else 1f }
    }

    fun progress(): Float =
        if (totalSize > 0) (downloadedBytes.toFloat() / totalSize).coerceIn(0f, 1f) else 0f

    /** Grid chunk untuk multi-koneksi: cukup banyak slice agar pekerja dinamis tetap sibuk. */
    fun planChunks(total: Long, maxConn: Int): Boolean {
        chunks.clear()
        if (total <= 0) return false
        val size = (total / (maxConn.coerceAtLeast(1) * 6)).coerceIn(1L shl 20, 8L shl 20)
        var pos = 0L
        while (pos < total) {
            val end = minOf(pos + size, total) - 1
            chunks.add(Chunk(pos, end))
            pos = end + 1
        }
        return true
    }

    /** Bilah gabungan: semua sub dijajarkan berurutan, lalu dibagi rata jadi n jalur. */
    private fun partsProgress(parts: List<LanePart>): FloatArray? {
        val n = parts.mapNotNull { it.sub?.lanes?.takeIf { l -> l >= 2 } }.maxOrNull() ?: return null
        val sizes = parts.map { p -> p.sub?.totalSize?.takeIf { it > 0 } ?: p.size }
        if (sizes.any { it <= 0 }) return null
        val total = sizes.sum().toDouble()
        val done = DoubleArray(n)
        // tambahkan rentang terisi [a, a+len) ke jalur-jalur yang dilintasinya
        fun isi(a: Long, len: Long) {
            if (len <= 0) return
            var s = a.toDouble(); val e = (a + len).toDouble()
            while (s < e) {
                val l = ((s / total) * n).toInt().coerceIn(0, n - 1)
                val batas = minOf(e, (l + 1) * total / n)
                done[l] += batas - s
                if (batas <= s) break
                s = batas
            }
        }
        var off = 0L
        parts.forEachIndexed { i, p ->
            val sub = p.sub
            when {
                p.complete -> isi(off, sizes[i])
                sub != null -> synchronized(sub.chunks) {
                    sub.chunks.forEach { c -> if (c.end < UNKNOWN_CHUNK_END) isi(off + c.start, c.done.coerceAtMost(c.length)) }
                }
            }
            off += sizes[i]
        }
        val laneLen = total / n
        return FloatArray(n) { (done[it] / laneLen).toFloat().coerceIn(0f, 1f) }
    }

    /** Simpan progres sub-unduh [sub] (yang berjalan untuk tugas ini) dengan kunci [prefix]. */
    fun saveSubProgress(prefix: String, sub: DownloadTask) {
        if (sub.totalSize <= 0) return
        val arr = JSONArray()
        synchronized(sub.chunks) { sub.chunks.forEach { arr.put(it.toJson()) } }
        synchronized(this) {
            val o = subParts?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
            o.put(prefix, JSONObject().put("t", sub.totalSize).put("c", arr))
            subParts = o.toString()
        }
    }

    /** Pulihkan progres sub-unduh tersimpan ke [sub]; false bila tak ada. */
    fun loadSubProgress(prefix: String, sub: DownloadTask): Boolean {
        val o = synchronized(this) { subParts?.let { runCatching { JSONObject(it) }.getOrNull() } }
            ?.optJSONObject(prefix) ?: return false
        val total = o.optLong("t", -1); val c = o.optJSONArray("c") ?: return false
        if (total <= 0 || c.length() == 0) return false
        sub.totalSize = total
        synchronized(sub.chunks) {
            sub.chunks.clear()
            for (i in 0 until c.length()) sub.chunks.add(Chunk.fromJson(c.getJSONArray(i)))
        }
        return true
    }

    fun partFile(): File =
        File(Kilat.platform.workDir, "part_$id.bin")

    fun toJson() = JSONObject().apply {
        put("id", id); put("url", url); put("fileName", fileName)
        put("totalSize", totalSize); put("status", status.name)
        put("error", error ?: JSONObject.NULL); put("savedPath", savedPath ?: JSONObject.NULL)
        put("etag", etag ?: JSONObject.NULL); put("lastModified", lastModified ?: JSONObject.NULL)
        put("userPaused", userPaused); put("addedAt", addedAt)
        put("subVInfo", subVInfo ?: JSONObject.NULL); put("subAInfo", subAInfo ?: JSONObject.NULL)
        put("subParts", subParts ?: JSONObject.NULL)
        put("quality", quality ?: JSONObject.NULL)
        put("scheduleAt", scheduleAt ?: JSONObject.NULL)
        put("headers", headers ?: JSONObject.NULL)
        put("userAgent", userAgent ?: JSONObject.NULL)
        put("sha256", sha256 ?: JSONObject.NULL)
        put("repeatRule", repeatRule ?: JSONObject.NULL)
        put("nextRepeatAt", nextRepeatAt ?: JSONObject.NULL)
        put("torrentDone", torrentDone ?: JSONObject.NULL)
        put("sourceUrl", sourceUrl ?: JSONObject.NULL)
        put("sourceIndex", sourceIndex)
        put("lanes", lanes)
        val arr = JSONArray(); chunks.forEach { arr.put(it.toJson()) }
        put("chunks", arr)
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadTask {
            val t = DownloadTask(
                id = o.getString("id"),
                url = o.getString("url"),
                fileName = o.getString("fileName"),
                totalSize = o.optLong("totalSize", -1),
                status = runCatching { Status.valueOf(o.optString("status", "QUEUED")) }.getOrDefault(Status.PAUSED),
                error = if (o.isNull("error")) null else o.optString("error", null),
                savedPath = if (o.isNull("savedPath")) null else o.optString("savedPath", null),
                etag = if (o.isNull("etag")) null else o.optString("etag", null),
                lastModified = if (o.isNull("lastModified")) null else o.optString("lastModified", null),
                userPaused = o.optBoolean("userPaused", false),
                subVInfo = if (o.isNull("subVInfo")) null else o.optString("subVInfo", null),
                subAInfo = if (o.isNull("subAInfo")) null else o.optString("subAInfo", null),
                subParts = if (o.isNull("subParts")) null else o.optString("subParts", null),
                quality = if (o.isNull("quality")) null else o.optString("quality", null),
                scheduleAt = if (o.isNull("scheduleAt")) null else o.optLong("scheduleAt", 0L).takeIf { it > 0 },
                headers = if (o.isNull("headers")) null else o.optString("headers", null),
                userAgent = if (o.isNull("userAgent")) null else o.optString("userAgent", null),
                sha256 = if (o.isNull("sha256")) null else o.optString("sha256", null),
                repeatRule = if (o.isNull("repeatRule")) null else o.optString("repeatRule", null),
                nextRepeatAt = o.optLong("nextRepeatAt", 0L).takeIf { it > 0 },
                torrentDone = if (o.isNull("torrentDone")) null else o.optString("torrentDone", null),
                sourceUrl = if (o.isNull("sourceUrl")) null else o.optString("sourceUrl", null),
                sourceIndex = o.optInt("sourceIndex", -1)
            )
            t.lanes = o.optInt("lanes", 0)
            val carr = o.optJSONArray("chunks")
            if (carr != null) {
                for (i in 0 until carr.length()) t.chunks.add(Chunk.fromJson(carr.getJSONArray(i)))
            } else {
                // Migrasi simpanan lama: segmen -> chunk 1:1 (offset done tetap valid)
                val sarr = o.optJSONArray("segments")
                if (sarr != null) for (i in 0 until sarr.length()) {
                    val s = Segment.fromJson(sarr.getJSONObject(i))
                    t.chunks.add(Chunk(s.start, s.end, s.done))
                }
            }
            return t
        }
    }
}

/** Simple JSON persistence of the task list. */
object TaskStore {
    private const val PREFS = "kilatdown_tasks"
    private const val STORE_FIELD = "tasks"

    fun load(): MutableList<DownloadTask> {
        val raw = Kilat.platform.prefs(PREFS).getString(STORE_FIELD, "[]") ?: "[]"
        val out = mutableListOf<DownloadTask>()
        val arr = JSONArray(raw)
        for (i in 0 until arr.length()) {
            out.add(runCatching { DownloadTask.fromJson(arr.getJSONObject(i)) }.getOrNull() ?: continue)
        }
        // A task left RUNNING means the process died — mark resumable.
        out.forEach { if (it.status == Status.RUNNING) it.status = Status.PAUSED }
        return out
    }

    fun save(tasks: List<DownloadTask>) {
        val arr = JSONArray()
        tasks.forEach { arr.put(it.toJson()) }
        Kilat.platform.prefs(PREFS).putString(STORE_FIELD, arr.toString())
    }
}

/** Kategori folder otomatis (ala IDM categories) berdasarkan ekstensi. */
/** Label kategori untuk layar (nama FOLDER tetap bahasa Indonesia agar berkas lama tak terpecah). */
fun categoryLabel(cat: String): String = if (I18n.indonesian) (if (cat == "CitraDisk") "Citra disk" else cat) else when (cat) {
    "Arsip" -> "Archives"; "Dokumen" -> "Documents"; "Aplikasi" -> "Apps"; "Gambar" -> "Images"
    "CitraDisk" -> "Disk images"; "Lainnya" -> "Other"; else -> cat
}

fun categoryFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "mp4", "mkv", "avi", "mov", "webm", "flv", "3gp", "m4v", "ts", "wmv" -> "Video"
    "mp3", "m4a", "aac", "flac", "ogg", "wav", "opus" -> "Audio"
    "zip", "rar", "7z", "tar", "gz", "xz", "bz2", "tgz" -> "Arsip"
    "apk", "xapk", "apks" -> "Aplikasi"
    "pdf", "epub", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv" -> "Dokumen"
    "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "svg" -> "Gambar"
    "iso", "img", "dmg" -> "CitraDisk"
    else -> "Lainnya"
}

fun fmtSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble(); var u = 0
    while (v >= 1024 && u < units.size - 1) { v /= 1024; u++ }
    return String.format("%.1f %s", v, units[u])
}

fun fmtSpeed(bps: Double): String = if (bps <= 0) "" else "${fmtSize(bps.toLong())}/s"
