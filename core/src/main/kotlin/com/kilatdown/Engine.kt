// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Mesin download KilatDown v0.2 — dinamis ala IDM plus beberapa perbaikan:
 * - Grid CHUNK yang di-work-stealing: pekerja mana pun mengambil chunk belum selesai,
 *   jadi koneksi lambat tidak menahan yang lain (re-segmentasi dinamis).
 * - Watchdog stall: koneksi dengan laju < STALL_BPS selama > STALL_MS menyerahkan
 *   chunk-nya (offset tersimpan) ke koneksi sehat; chunk same-range idempotent.
 * - Bandwidth limiter global (token bucket per detik, soft sleep).
 * - Resume tervalidasi ETag/Last-Modified; verifikasi ukuran akhir wajib.
 */
object Engine {
    private val P get() = Kilat.platform

    private const val TAG = "KilatDown"
    const val DEFAULT_CONNECTIONS = 8
    private const val CONNECT_TIMEOUT = 15_000
    private const val READ_TIMEOUT = 30_000
    private const val BUFFER = 64 * 1024
    private val STALL_NOTE get() = tr("Progres macet 45 dtk — CDN/jaringan kemungkinan membatasi. Tekan Jeda lalu Lanjut.",
        "No progress for 45 s — the CDN/network may be throttling. Tap Pause, then Resume.")
    private const val RIP_CAP = 30

    /** Playlist yt bila path /playlist atau hanya bawa parameter list tanpa video target. */
    private fun looksLikePlaylist(u: String): Boolean {
        val lower = u.lowercase()
        if (lower.contains("/playlist")) return true
        val q = u.substringAfter('?', "")
        val hasList = Regex("(^|&)list=").containsMatchIn(q)
        val hasVideo = Regex("(^|&)v=").containsMatchIn(q) || lower.contains("/shorts/") || lower.contains("/watch")
        return hasList && !hasVideo
    }
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    // Watchdog re-segmentasi dinamis
    private const val STALL_BPS = 4L * 1024          // di bawah ini = stall
    private const val STALL_MS = 6_000               // sustain selama ini -> serahkan
    private const val MAX_REQUEUES = 3               // chunk diserahkan 3x -> gagal task

    private class Job(val cancel: AtomicBoolean, val paused: AtomicBoolean)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "kilat-dl").apply { priority = Thread.MAX_PRIORITY }
    }

    /**
     * Limiter bandwidth global; kbps <= 0 berarti tanpa batas.
     * Ember token berbasis jadwal: tiap potongan memesan jatah waktunya sendiri, sehingga
     * jumlah koneksi berapa pun tetap rata-rata di batas. (Versi lama mereset jendela tiap
     * detik dan membatasi tidur 400 ms, sehingga 8 koneksi bisa ~3,5x melewati batas.)
     */
    object Limiter {
        @Volatile var kbps: Int = 0
            set(v) { if (v != field) synchronized(this) { next = 0L }; field = v }
        private var next = 0L // waktu (ms) saat byte berikutnya boleh lewat
        private const val BURST_MS = 250L
        fun acquire(bytes: Long) {
            val cap = kbps * 1024L
            if (cap <= 0) return
            val waitMs = synchronized(this) {
                val now = System.currentTimeMillis()
                val start = maxOf(next, now - BURST_MS) // izinkan semburan kecil, tak menumpuk kredit
                next = start + bytes * 1000L / cap
                next - now
            }
            if (waitMs > 0) try { Thread.sleep(waitMs) } catch (_: InterruptedException) {}
        }
    }

    data class ProbeResult(
        val size: Long,
        val rangesSupported: Boolean,
        val fileName: String?,
        val etag: String? = null,
        val lastModified: String? = null
    )

    /** Discover size, range support and filename via a ranged GET. */
    /** Probe dengan retry koneksi (gagal v6/DC sering hanya percobaan pertama). */
    fun probe(url: String, task: DownloadTask? = null): ProbeResult {
        var last: Exception? = null
        repeat(3) { i ->
            try {
                return probeOnce(url, task)
            } catch (e: java.io.IOException) {
                last = e
                if (i < 2) Thread.sleep(400L * (i + 1))
            }
        }
        throw last ?: RuntimeException("probe gagal")
    }

    /** Parse teks multi-baris "Nama: nilai" menjadi map header. */
    fun parseHeaders(raw: String?): Map<String, String> {
        val m = mutableMapOf<String, String>()
        raw?.lines()?.forEach { ln ->
            val i = ln.indexOf(':')
            if (i > 0) m[ln.substring(0, i).trim()] = ln.substring(i + 1).trim()
        }
        return m
    }

    private fun applyConnHeaders(conn: HttpURLConnection, task: DownloadTask) {
        val m = parseHeaders(task.headers)
        m.forEach { (k, v) -> conn.addRequestProperty(k, v) }
        task.userAgent?.takeIf { it.isNotBlank() }?.let { conn.setRequestProperty("User-Agent", it) }
    }

    /** Hitung sha256 file lokal (sinkron di thread engine); null bila gagal. */
    private fun computeSha(local: File): String? {
        if (!local.exists()) return null
        return try {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            local.inputStream().use { ins ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) { null }
    }

    private fun probeOnce(url: String, task: DownloadTask? = null): ProbeResult {
        Guard.check(url)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                SslV4.applyIfEnabled(this, Repo.isIpv4Only())
                task?.let { t -> applyConnHeaders(this, t) }
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                setRequestProperty("User-Agent", task?.userAgent?.takeIf { it.isNotBlank() } ?: USER_AGENT)
                setRequestProperty("Range", "bytes=0-0")
            }
            val code = conn.responseCode
            Guard.check(conn.url.toString()) // URL akhir sesudah redirect
            if (code == 401 || code == 403) {
                val body = runCatching {
                    conn.errorStream?.use { String(it.readNBytes(512)) }
                }.getOrNull()
                if (Guard.isBlockedResponseBody(body)) throw Guard.BlockedException()
            }
            val contentRange = conn.getHeaderField("Content-Range") // "bytes 0-0/12345"
            var size = -1L
            if (contentRange != null) {
                val slash = contentRange.lastIndexOf('/')
                if (slash >= 0) size = contentRange.substring(slash + 1).trim().toLongOrNull() ?: -1
            }
            if (size <= 0 && code == 200) size = conn.contentLengthLong
            val ranges = (code == 206 || contentRange != null) && size > 0
            ProbeResult(
                size = if (size > 0) size else -1,
                rangesSupported = ranges,
                fileName = parseFileName(conn),
                etag = conn.getHeaderField("ETag"),
                lastModified = conn.getHeaderField("Last-Modified")
            )
        } catch (e: Guard.BlockedException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "probe failed", e)
            ProbeResult(-1, false, null)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun parseFileName(conn: HttpURLConnection): String? {
        val cd = conn.getHeaderField("Content-Disposition")
        if (cd != null) {
            val m = Regex("filename\\*?=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)
            if (m != null) return m.groupValues[1].trim()
        }
        return conn.url.path.substringAfterLast('/').ifBlank { null }
    }

    /** Start (or resume) a task on the thread pool. Returns immediately. */
    fun start(task: DownloadTask, maxConnections: Int, onChanged: (DownloadTask) -> Unit) {
        if (activeJobs.containsKey(task.id)) return
        val job = Job(AtomicBoolean(false), AtomicBoolean(false))
        activeJobs[task.id] = job
        Limiter.kbps = Repo.getSpeedLimitKbps()
        task.status = Status.RUNNING
        task.error = null
        onChanged(task)

        pool.execute {
            try {
                runTask(task, maxConnections.coerceIn(1, 16), job, onChanged)
            } catch (e: Exception) {
                // Ke catch hanya lewat jalur gagal/validasi -> selalu ERROR dengan pesan
                task.status = Status.ERROR
                task.error = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "task ${task.id} gagal", e)
                onChanged(task)
            } finally {
                activeJobs.remove(task.id)
            }
        }
    }

    /** Stop a running task. paused=true marks it resumable (PAUSED), otherwise CANCELED. */
    fun stop(taskId: String, paused: Boolean) {
        activeJobs[taskId]?.let {
            it.paused.set(paused)
            it.cancel.set(true)
        }
    }

    fun isActive(taskId: String) = activeJobs.containsKey(taskId)
    fun cancel(taskId: String) = stop(taskId, false)

    /** Pause semua task yang jalan (dipakai menu "Jeda semua"). */
    fun pauseAllRunning(pausedByUser: Boolean = true) {
        activeJobs.forEach { (id, job) ->
            job.paused.set(pausedByUser)
            job.cancel.set(true)
        }
    }

    /**
     * Alamat CDN Instagram/YouTube hanya berlaku beberapa jam/hari. Bila sudah lewat waktunya atau
     * ditolak server, kembali ke tautan halaman supaya alamat baru diambil; potongan yang sudah
     * terunduh tetap dipakai selama ukuran & penanda berkasnya sama.
     */
    private fun segarkanTautan(task: DownloadTask) {
        if (task.sourceUrl == null) {
            // tugas dari versi <= 0.7.1 tak menyimpan tautan asli: baca dari nama berkasnya
            val (src, i) = InstagramBridge.asalDariNama(task.url, task.fileName) ?: return
            task.sourceUrl = src; task.sourceIndex = i
        }
        val src = task.sourceUrl ?: return
        if (src == task.url) return
        if (!tautanKedaluwarsa(task.url) && probe(task.url, task).size > 0) return
        Log.i(TAG, "alamat sementara tak berlaku, ambil ulang dari $src")
        task.url = src
    }

    private val OE_RE = Regex("[?&]oe=([0-9A-Fa-f]{8})(?:&|$)")
    private val EXPIRE_RE = Regex("[?&/]expire[=/](\\d{9,11})")

    /** Baca waktu kedaluwarsa di URL CDN: `oe=` (heksadesimal, Instagram) atau `expire=` (YouTube). */
    internal fun tautanKedaluwarsa(url: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val detik = OE_RE.find(url)?.groupValues?.get(1)?.toLongOrNull(16)
            ?: EXPIRE_RE.find(url)?.groupValues?.get(1)?.toLongOrNull() ?: return false
        return nowMs / 1000 > detik - 60
    }

    private fun runTask(
        task: DownloadTask,
        maxConn: Int,
        job: Job,
        onChange: (DownloadTask) -> Unit,
        finalize: Boolean = true
    ) {
        Guard.check(task.url)
        segarkanTautan(task)
        // === mode torrent: berkas .torrent (satu berkas per torrent; magnet ditolak jujur) ===
        if (isTorrentSource(task.url)) {
            runTorrentTask(task, maxConn, job, onChange)
            return
        }
        // === Instagram (akun publik): ganti tautan halaman dengan URL CDN media, lalu unduh biasa ===
        if (InstagramBridge.isInstagramUrl(task.url)) {
            val items = InstagramBridge.extract(task.url)
            if (items.size > 1 && task.sourceIndex < 0) {
                // Carousel: satu tugas per isi, seperti rip playlist
                items.forEachIndexed { i, it ->
                    Repo.add(DownloadTask(url = it.url, fileName = it.fileName, quality = task.quality,
                        headers = task.headers, userAgent = task.userAgent,
                        sourceUrl = task.url, sourceIndex = i))
                }
                task.status = Status.DONE
                task.error = tr("Carousel Instagram: ${items.size} berkas masuk antrian", "Instagram carousel: ${items.size} files added to the queue")
                onChange(task)
                P.onQueueChanged()
                return
            }
            val i = task.sourceIndex.coerceAtLeast(0)
            val item = items.getOrNull(i)
                ?: throw RuntimeException(tr("Berkas ini sudah tidak ada di carousel", "This file is no longer in the carousel"))
            task.sourceUrl = task.url; task.sourceIndex = i
            task.url = item.url
            task.fileName = item.fileName
            onChange(task)
            // lanjut ke pipeline chunk biasa (MP4 progresif berisi video+audio / JPG)
        }
        // === v0.3 mode video: YouTube (NewPipeExtractor) & HLS/m3u8 ===
        if (isYouTubeUrl(task.url)) {
            // Rip playlist: pecah jadi task per-video dengan setting auth/kualitas yang sama
            if (looksLikePlaylist(task.url)) {
                val items = YouTubeBridge.ripList(task.url, RIP_CAP)
                if (items.isEmpty()) throw RuntimeException(tr("Playlist kosong atau tidak terbaca", "Playlist is empty or unreadable"))
                items.forEach { (t, u) ->
                    val nm = t.take(120).replace(Regex("[\\\\/:*?\"<>|\r\n\t]"), "_")
                    Repo.add(DownloadTask(
                        url = u, fileName = nm.ifBlank { "item" },
                        quality = task.quality, headers = task.headers, userAgent = task.userAgent
                    ))
                }
                task.status = Status.DONE
                task.error = tr("Rip playlist: ${items.size} unduhan masuk antrian", "Playlist: ${items.size} downloads added to the queue")
                onChange(task)
                P.onQueueChanged()
                return
            }
            val q = task.quality
            val qNum = q?.toIntOrNull()
            val audioOnly = q == "audio"
            val cap = qNum ?: Int.MAX_VALUE
            val pkg = YouTubeBridge.extract(task.url, cap)
            val safeName = pkg.title?.take(120)?.replace(Regex("[\\\\/:*?\"<>|\r\n\t]"), "_")
            val hasVideo = pkg.muxedUrl != null || pkg.hlsUrl != null || pkg.videoUrl != null
            // Mode audio-only: dipilih user ATAU otomatis bila video ini hanya menyajikan audio
            val doAudio = audioOnly || (!hasVideo && pkg.audioUrl != null)
            val tag = when {
                doAudio -> " [audio]"
                qNum != null -> " [$qNum p]"
                else -> ""
            }
            if (!safeName.isNullOrBlank()) task.fileName = safeName + tag
            onChange(task)
            if (doAudio) {
                val aUrl = pkg.audioUrl ?: throw RuntimeException(tr("Audio tidak tersedia untuk video ini", "No audio available for this video"))
                // task.url tetap halaman videonya: saat dilanjutkan alamat audio diambil baru, progres ada di subParts
                // null = dijeda/dihentikan: JANGAN simpan berkas setengah jadi sebagai selesai
                val f = downloadSub(aUrl, maxConn, job, task, onChange, "yta")
                    ?: run { stopClean(task, job, onChange, emptyList()); return }
                val famWebm = P.mimeOf(f, false)?.let { it.startsWith("audio/webm") || it.contains("opus") || it.contains("vorbis") }
                val base = (safeName ?: "audio") + tag
                task.fileName = base + if (famWebm == true) ".webm" else ".m4a"
                task.totalSize = f.length()
                task.savedPath = saveNamed(task.fileName, f, task)
                task.status = Status.DONE
                task.speedBps = 0.0
                onChange(task)
                return
            }
            when {
                pkg.muxedUrl != null -> {
                    task.sourceUrl = task.url
                    task.url = pkg.muxedUrl
                    if (!safeName.isNullOrBlank()) task.fileName = safeName + tag
                    onChange(task)
                    // lanjut ke pipeline chunk biasa dengan URL stream langsung
                }
                pkg.hlsUrl != null -> {
                    task.sourceUrl = task.url
                    task.url = pkg.hlsUrl
                    if (!safeName.isNullOrBlank()) task.fileName = safeName + tag
                    onChange(task)
                    runHlsTask(task, maxConn, job, onChange, qNum)
                    return
                }
                pkg.videoUrl != null && pkg.audioUrl != null -> {
                    runYtMerge(task, pkg, safeName + tag, maxConn, job, onChange)
                    return
                }
                else -> throw RuntimeException(
                    tr("Video ini tidak menyajikan stream yang bisa diunduh (DRM/video privat)", "This video offers no downloadable stream (DRM or private video)")
                )
            }
        } else if (looksLikeHls(task.url, task)) {
            runHlsTask(task, maxConn, job, onChange, task.quality?.toIntOrNull())
            return
        }

        // 1. Probe & plan chunks bila perlu; saat RESUME validasi file server dulu.
        val resuming = task.chunks.isNotEmpty() && task.downloadedBytes > 0
        if (task.totalSize <= 0 || task.chunks.isEmpty()) {
            val p = probe(task.url, task)
            if (p.size > 0) task.totalSize = p.size
            if (!p.fileName.isNullOrBlank() && task.fileName.isBlank()) task.fileName = p.fileName
            task.etag = p.etag ?: task.etag
            task.lastModified = p.lastModified ?: task.lastModified
            if (!task.planFromProbe(p, maxConn)) {
                task.chunks.add(Chunk(0, UNKNOWN_CHUNK_END))
            }
            onChange(task)
        } else if (resuming) {
            // File di server mungkin berubah sejak jeda — validasi sebelum lanjut.
            val p = probe(task.url, task)
            val changed = (p.size > 0 && p.size != task.totalSize) ||
                (!p.etag.isNullOrBlank() && task.etag != null && p.etag != task.etag) ||
                (!p.lastModified.isNullOrBlank() && task.lastModified != null && p.lastModified != task.lastModified)
            if (changed) {
                // Mulai ulang dari nol agar tidak mencampur dua versi file
                task.chunks.clear()
                task.totalSize = if (p.size > 0) p.size else -1
                if (!task.planFromProbe(p, maxConn)) {
                    task.chunks.add(Chunk(0, UNKNOWN_CHUNK_END))
                }
                task.etag = p.etag; task.lastModified = p.lastModified
                task.partFile().delete(); task.partFile().createNewFile()
            }
        }

        // 2. Normalisasi part file ke totalSizeknown (truncate sisa basi / extend).
        val part = task.partFile()
        if (task.totalSize > 0 && task.downloadedBytes > 0 && part.length() != task.totalSize) {
            synchronized(task.chunks) { task.chunks.forEach { it.done = 0 } }
        }
        if (!part.exists()) part.createNewFile()
        if (task.totalSize > 0) {
            RandomAccessFile(part, "rw").use { it.setLength(task.totalSize) }
        }
        // Chunk yang sudah lengkap dari run sebelumnya tidak masuk antrean ulang;
        // tandai finished supaya pekerja tahu tidak ada kerja tersisa.
        synchronized(task.chunks) {
            task.chunks.forEach {
                if (it.end < UNKNOWN_CHUNK_END && it.done >= it.length) it.finished = true
            }
        }

        // 3. Scheduler chunk dinamis (work-stealing + watchdog stall).
        val unknownStream = task.totalSize <= 0 && task.chunks.any { it.end >= UNKNOWN_CHUNK_END }
        val queue = LinkedBlockingQueue<Int>()
        synchronized(task.chunks) {
            // Ala IDM: berkas dibagi rata per koneksi; antrean diselang-seling antarjalur
            // (jalur0 chunk ke-1, jalur1 chunk ke-1, …) supaya tiap bagian terisi bersamaan.
            task.lanes = if (!unknownStream && task.totalSize > 0 && task.chunks.size > 1)
                minOf(maxConn, task.chunks.size) else 0
            val perLane = HashMap<Int, Int>()
            val key = task.chunks.indices.map { i ->
                val l = task.laneOf(task.chunks[i])
                (perLane.merge(l, 1, Int::plus)!! - 1) to l // (urutan di jalurnya, jalur)
            }
            val order = task.chunks.indices.sortedWith(compareBy({ key[it].first }, { key[it].second }))
            order.forEach { i ->
                val c = task.chunks[i]
                val unfinished = if (unknownStream) c.end >= UNKNOWN_CHUNK_END else c.done < c.length
                if (unfinished && !job.cancel.get()) queue.add(i)
            }
        }

        val speed = SpeedWindow()
        val fatal = AtomicReference<Exception?>(null)
        val inFlight = AtomicInteger(0)

        if (queue.isNotEmpty() && !job.cancel.get()) {
            val workers = minOf(maxConn, queue.size.coerceAtLeast(1))
            val latch = CountDownLatch(workers)
            repeat(workers) {
                pool.execute {
                    try { workerLoop(task, part, job, queue, inFlight, speed, fatal) }
                    finally { latch.countDown() }
                }
            }
            val ticker = Thread {
                var lastBytes = task.downloadedBytes
                var lastChange = System.currentTimeMillis()
                while (!job.cancel.get()) {
                    task.speedBps = speed.rate()
                    Limiter.kbps = Repo.getSpeedLimitKbps() // perubahan setting berlaku live
                    val now = System.currentTimeMillis()
                    val cur = task.downloadedBytes
                    if (cur != lastBytes) {
                        lastBytes = cur; lastChange = now
                        if (task.error?.startsWith(STALL_NOTE) == true) task.error = null
                    } else if (now - lastChange > 45_000 && task.status == Status.RUNNING) {
                        task.error = STALL_NOTE
                    }
                    onChange(task)
                    try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
                }
            }.apply { isDaemon = true; start() }

            latch.await()
            ticker.interrupt()
            task.speedBps = speed.rate()
        }

        if (job.cancel.get()) {
            val f = fatal.get()
            // Kegagalan sungguhan yang disguise jadi cancel -> lempar agar pesannya tersimpan
            if (f != null && !job.paused.get()) throw f
            task.status = if (job.paused.get()) Status.PAUSED else Status.CANCELED
            task.speedBps = 0.0
            onChange(task)
            return
        }
        fatal.get()?.let { throw it }

        // 4. Verify & finalize
        if (task.totalSize > 0 && task.downloadedBytes < task.totalSize) {
            throw IllegalStateException(tr("Belum lengkap: ", "Incomplete: ") + "${task.downloadedBytes}/${task.totalSize}")
        }
        if (!finalize) {
            // sub-unduh (mis. bagian YouTube pra-mux): part file dibiarkan utuh untuk pemanggil
            task.status = Status.DONE
            task.speedBps = 0.0
            onChange(task)
            return
        }
        val saved = saveToDownloads(task, part)
        task.savedPath = saved
        task.status = Status.DONE
        task.speedBps = 0.0
        onChange(task)
    }

    /** Susun grid chunk dari hasil probe; false = stream tanpa panjangknown. */
    private fun DownloadTask.planFromProbe(p: ProbeResult, maxConn: Int): Boolean {
        if (p.rangesSupported && p.size > 0) return planChunks(p.size, maxConn)
        chunks.clear()
        if (p.size > 0) chunks.add(Chunk(0, p.size - 1))
        return p.size > 0
    }

    private sealed class ChunkResult {
        object Done : ChunkResult()
        object Stalled : ChunkResult()          // serahkan ke pekerja lain
        object Cancelled : ChunkResult()        // berhenti karena stop/pause
        data class Failed(val e: Exception) : ChunkResult()
    }

    private fun workerLoop(
        task: DownloadTask, part: File, job: Job,
        queue: LinkedBlockingQueue<Int>, inFlight: AtomicInteger,
        speed: SpeedWindow, fatal: AtomicReference<Exception?>
    ) {
        while (!job.cancel.get()) {
            val polled: Int? = queue.poll(200, TimeUnit.MILLISECONDS)
            if (polled == null) {
                // Keluar hanya jika benar-benar tidak ada kerja tersisa (anti race hand-off)
                val nothingLeft = queue.isEmpty() && task.chunks.none { !it.finished }
                if (nothingLeft) break
                continue
            }
            val chunkIdx: Int = polled
            val chunk = synchronized(task.chunks) { task.chunks.getOrNull(chunkIdx) }
            if (chunk == null) continue
            inFlight.incrementAndGet()
            val result = try {
                downloadChunk(task, chunk, part, job, speed, queue.size + inFlight.get() > 1)
            } catch (e: Exception) {
                ChunkResult.Failed(e)
            } finally {
                inFlight.decrementAndGet()
            }
            when (result) {
                is ChunkResult.Done -> { /* chunk selesai; worker ambil berikutnya */ }
                is ChunkResult.Cancelled -> { /* stop/pause: biarkan loop keluar via kondisi cancel */ }
                is ChunkResult.Stalled -> {
                    val n = synchronized(chunk) { chunk.requeues++; chunk.requeues }
                    if (n > MAX_REQUEUES && !job.cancel.get()) {
                        fatal.set(RuntimeException(tr("Koneksi terlalu sering macet pada potongan ", "Connection stalled too often on chunk ") + "${chunk.start}-${chunk.end}"))
                        job.cancel.set(true)
                    } else if (!job.cancel.get()) {
                        queue.add(chunkIdx) // serahkan ke koneksi lain, melanjutkan dari offset tersimpan
                    }
                }
                is ChunkResult.Failed -> {
                    if (!job.cancel.get()) { fatal.set(result.e); job.cancel.set(true) }
                }
            }
        }
    }

    private fun downloadChunk(
        task: DownloadTask, chunk: Chunk, part: File, job: Job,
        speed: SpeedWindow, othersBusy: Boolean
    ): ChunkResult {
        var raf: RandomAccessFile? = null
        var conn: HttpURLConnection? = null
        val unknownChunk = chunk.end >= UNKNOWN_CHUNK_END
        val useRange = !unknownChunk && task.chunks.size > 1
        var lastDeclared = -1L
        // Guard: chunk sudah lengkap dari run sebelumnya -> tandai selesai tanpa request
        if (!unknownChunk && chunk.done >= chunk.length) {
            synchronized(chunk) { chunk.finished = true }
            return ChunkResult.Done
        }
        try {
            var attempts = 0
            while (!job.cancel.get() && attempts < 3) {
                attempts++
                val chunkStartMs = System.currentTimeMillis()
                var bytesThisStretch = 0L
                var stalled = false
                try {
                    // Stream tanpa Range tidak bisa di-resume di tengah -> mulai dari awal
                    if (unknownChunk) synchronized(chunk) { chunk.done = 0 }
                    raf = RandomAccessFile(part, "rw")
                    val pos = chunk.start + chunk.done
                    raf.seek(pos)
                    conn = (URL(task.url).openConnection() as HttpURLConnection).apply {
                        SslV4.applyIfEnabled(this, Repo.isIpv4Only())
                        applyConnHeaders(this, task)
                        instanceFollowRedirects = true
                        connectTimeout = CONNECT_TIMEOUT
                        readTimeout = READ_TIMEOUT
                        setRequestProperty("User-Agent", task?.userAgent?.takeIf { it.isNotBlank() } ?: USER_AGENT)
                        if (useRange) setRequestProperty("Range", "bytes=$pos-${chunk.end}")
                    }
                    val code = conn.responseCode
                    if (code !in 200..299) throw RuntimeException("HTTP $code")
                    if (useRange && code != 206)
                        throw RuntimeException(tr("Server mengabaikan Range", "Server ignored the Range request") + " (HTTP $code)")
                    lastDeclared = conn.contentLengthLong
                    conn.inputStream.use { input ->
                        val buf = ByteArray(BUFFER)
                        while (!job.cancel.get()) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            // guard: jangan menulis melewati akhir chunk (overlap handoff)
                            val room = chunk.length - chunk.done
                            if (room <= 0) break
                            val w = minOf(n.toLong(), room).toInt()
                            raf.write(buf, 0, w)
                            synchronized(chunk) { chunk.done += w.toLong() }
                            speed.tick(w.toLong())
                            Limiter.acquire(w.toLong())
                            bytesThisStretch += w
                            // Watchdog stall: kalau koneksi ini melambat sementara koneksi
                            // lain tersedia, serahkan chunk (data sudah tertulis persisten).
                            if (!stalled && othersBusy) {
                                val elapsed = System.currentTimeMillis() - chunkStartMs
                                if (elapsed > STALL_MS) {
                                    val rate = bytesThisStretch * 1000L / elapsed
                                    if (rate < STALL_BPS) { stalled = true }
                                }
                            }
                            if (stalled) break
                        }
                    }
                    if (stalled) return ChunkResult.Stalled
                    val targetLen = when {
                        !unknownChunk -> chunk.length
                        lastDeclared > 0 -> lastDeclared
                        else -> chunk.done // EOF tanpa panjang deklarasi: anggap selesai
                    }
                    if (chunk.done >= targetLen) {
                        synchronized(chunk) { chunk.finished = true }
                        return ChunkResult.Done
                    }
                    // else: stream putus lebih awal -> coba lagi attempt berikut
                } catch (e: Exception) {
                    if (job.cancel.get()) return ChunkResult.Cancelled // berhenti karena stop/pause
                    if (attempts >= 3) return ChunkResult.Failed(e)
                    Thread.sleep(800L * attempts)
                }
            }
            val incomplete = (!unknownChunk && chunk.done < chunk.length) ||
                (unknownChunk && lastDeclared > 0 && chunk.done < lastDeclared)
            return when {
                job.cancel.get() -> ChunkResult.Cancelled
                incomplete -> ChunkResult.Failed(
                    RuntimeException(tr("Potongan tidak lengkap", "Chunk incomplete") + " ${chunk.start}-${chunk.end} (${chunk.done}/${chunk.length})")
                )
                else -> {
                    synchronized(chunk) { chunk.finished = true }
                    ChunkResult.Done
                }
            }
        } finally {
            runCatching { conn?.disconnect() }
            runCatching { raf?.close() }
        }
    }

    /** Simpan satu file bernama ke folder kategori Downloads; return uri/path tersimpan. */
    fun saveNamed(displayName: String, source: File, task: DownloadTask? = null): String {
        val target = buildDisplayNamePub(displayName)
        task?.let {
            it.sha256 = computeSha(source) ?: it.sha256
            if (it.fileName == displayName) it.fileName = target // tampilkan nama sebenarnya, mis. "x (1).zip"
        }
        val saved = P.store(target, categoryFor(target), guessMime(target), source)
        if (task != null && task.fileName == target) runCatching { P.storedName(saved) }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { task.fileName = it }
        return saved
    }

    /** Pindahkan part file ke Downloads publik + folder kategori otomatis. */
    private fun saveToDownloads(task: DownloadTask, part: File): String {
        // Bila nama tanpa ekstensi (atau blank), tebak dari byte awal konten agar dikenali
        // sistem file/galeri sebagai video/audio yang sebenarnya
        var name = task.fileName
        if (name.isBlank() || name.substringAfterLast('.', "").isBlank()) {
            val sn = sniffExt(part) ?: ""
            name = if (name.isBlank()) "download_${System.currentTimeMillis()}$sn" else name + sn
            task.fileName = name
        }
        return saveNamed(name, part, task)
    }

    /** Ekstensi dari sniffing konten: ISO-BMFF (ftyp) -> mp4, EBML (Matroska/WebM) -> webm, MPEG-TS -> ts. */
    private fun sniffExt(f: File): String? {
        return try {
            val head = ByteArray(192)
            val n = f.inputStream().use { it.read(head) }
            when {
                n >= 12 && String(head, 4, 4) == "ftyp" -> ".mp4"
                n >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
                    head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> ".webm"
                n >= 189 && head[0] == 0x47.toByte() && head[188] == 0x47.toByte() -> ".ts"
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun buildDisplayNamePub(name: String): String {
        val base = name.ifBlank { "download_${System.currentTimeMillis()}" }
        fun exists(n: String): Boolean = P.exists(n)
        if (!exists(base)) return base
        val dot = base.lastIndexOf('.')
        var i = 1
        while (true) {
            val candidate = if (dot > 0) "${base.substring(0, dot)} ($i)${base.substring(dot)}" else "$base ($i)"
            if (!exists(candidate)) return candidate
            i++
        }
    }

    /** Unduh video-only + audio-only lalu mux jadi satu file (MediaMuxer Android, tanpa ffmpeg). */
    private fun runYtMerge(
        task: DownloadTask, pkg: YouTubeBridge.Package, name: String?,
        maxConn: Int, job: Job, onChange: (DownloadTask) -> Unit
    ) {
        val temps = mutableListOf<File>()
        var selesai = false // berkas sementara dihapus HANYA bila berhasil; gagal/jeda = dipakai ulang
        // Akumulator progres anak -> induk agar progress bar determinate selama merge
        var vAcc = 0L; var vTot = -1L; var aAcc = 0L; var aTot = -1L
        val refreshParent = {
            task.transientDone = vAcc + aAcc
            task.totalSize = if (vTot > 0 && aTot > 0) vTot + aTot else -1
        }
        try {
            // Ketahui ukuran kedua stream di awal (probe paralel murah) supaya
            // progress bar induk determinate sejak detik pertama, bukan baru setelah mux.
            val vt = java.util.concurrent.atomic.AtomicLong(-1)
            val at = java.util.concurrent.atomic.AtomicLong(-1)
            val p1 = Thread { vt.set(probe(pkg.videoUrl!!).size) }
            val p2 = Thread { at.set(probe(pkg.audioUrl!!).size) }
            p1.start(); p2.start(); p1.join(20_000); p2.join(20_000)
            if (vt.get() > 0) vTot = vt.get()
            if (at.get() > 0) aTot = at.get()
            refreshParent()
            // satu bilah untuk video+audio (tak kembali ke nol saat audio mulai)
            val bagV = LanePart(vTot); val bagA = LanePart(aTot)
            task.laneParts = listOf(bagV, bagA)

            // Pakai ulang sub-stream yang sudah lengkap dari run sebelumnya (resume hemat kuota)
            val rV = reuseTemp(task.id, "ytv", task.subVInfo)
            if (rV != null) {
                temps.add(rV); vAcc = rV.length(); vTot = vAcc; refreshParent(); bagV.complete = true
            } else {
                task.phase = tr("Mengunduh video", "Downloading video")
                temps.add(downloadSub(pkg.videoUrl!!, maxConn, job, task, onChange, "ytv",
                    onProgress = { acc, tot -> vAcc = acc; vTot = tot; refreshParent() }, lanePart = bagV)
                    ?: run { stopClean(task, job, onChange, temps); return }) // dijeda: progres tersimpan di subParts
                vAcc = temps.last().length(); vTot = vAcc; refreshParent()
                task.subVInfo = "$vAcc:$vTot"
                Repo.touch(force = true)
            }
            if (job.cancel.get()) { stopClean(task, job, onChange, temps); return }
            val rA = reuseTemp(task.id, "yta", task.subAInfo)
            if (rA != null) {
                temps.add(rA); aAcc = rA.length(); aTot = aAcc; refreshParent(); bagA.complete = true
            } else {
                task.phase = tr("Mengunduh audio", "Downloading audio")
                temps.add(downloadSub(pkg.audioUrl!!, maxConn, job, task, onChange, "yta",
                    onProgress = { acc, tot -> aAcc = acc; aTot = tot; refreshParent() }, lanePart = bagA)
                    ?: run { stopClean(task, job, onChange, temps); return })
                aAcc = temps.last().length(); aTot = aAcc; refreshParent()
                task.subAInfo = "$aAcc:$aTot"
                Repo.touch(force = true)
            }
            if (job.cancel.get()) { stopClean(task, job, onChange, temps); return }

            val base = name?.ifBlank { null } ?: "youtube_video"
            task.phase = tr("Menggabungkan video & audio…", "Merging video & audio…")
            task.speedBps = 0.0
            onChange(task)
            // v0.3c: merger MP4 manual (tanpa MediaMuxer) untuk pasangan mp4 progressif
            val tmpMerged = File(P.workDir, "$base._merged.mp4")
            val mergerRan = runCatching { Mp4Merger.mergeToMp4(temps[0], temps[1], tmpMerged) }
                .getOrDefault(false)
            val sumSrc = temps.sumOf { it.length() }
            val sizeOk = tmpMerged.exists() &&
                tmpMerged.length() >= sumSrc * 0.75 &&
                tmpMerged.length() <= sumSrc + 8L * 1024 * 1024 // batas overhead moov; cegah salinan liar
            val trackOk = mergerRan && sizeOk && validDualTrack(tmpMerged)
            if (!mergerRan || !trackOk) {
                Log.i("KilatDown", "merger ditolak: ran=$mergerRan trackOk=$trackOk len=${tmpMerged.length()}")
                // simpan salinan untuk diagnosis struktural (sementara)
                if (mergerRan) runCatching {
                    val dbg = File(P.debugDir ?: return@runCatching, "reject_${System.currentTimeMillis()}.mp4")
                    tmpMerged.copyTo(dbg, overwrite = true)
                    Log.i("KilatDown", "reject copy: ${dbg.absolutePath}")
                }
            }
            val mergedOk = mergerRan && trackOk
            if (mergedOk) {
                task.fileName = base + ".mp4"
                task.totalSize = tmpMerged.length()
                task.error = null
                task.savedPath = saveNamed(task.fileName, tmpMerged, task)
                task.status = Status.DONE
                task.speedBps = 0.0
                onChange(task)
                return
            }
            runCatching { tmpMerged.delete() }
            val res = try {
                P.mux(temps[0], temps[1], P.workDir, base)
            } catch (muxErr: Exception) {
                // Fallback jujur: simpan video & audio terpisah agar user tetap dapat media
                val vMime = P.mimeOf(temps[0], true)
                val aMime = P.mimeOf(temps[1], false)
                val vWebm = vMime != null && (vMime.startsWith("video/webm") || vMime.contains("vp8") ||
                    vMime.contains("vp9") || vMime.contains("av01") || vMime.contains("av1"))
                val vExt = if (vWebm) ".webm" else ".mp4"
                val aExt = if (aMime != null && (aMime.contains("webm") || aMime.contains("opus") || aMime.contains("vorbis"))) ".webm"
                    else if (aMime != null && (aMime.contains("mp4") || aMime.contains("aac"))) ".m4a" else ".bin"
                Log.w(TAG, "mux YouTube gagal -> simpan terpisah", muxErr)
                // tombol Buka harus membuka VIDEO-nya, bukan audio (dulu savedPath = berkas audio)
                saveNamed("$base (audio)$aExt", temps[1], task)
                task.savedPath = saveNamed("$base (video)$vExt", temps[0], task)
                task.error = tr("Penggabungan gagal (${muxErr.message}); video & audio disimpan terpisah", "Merging failed (${muxErr.message}); video & audio saved separately")
                task.status = Status.DONE
                task.speedBps = 0.0
                onChange(task)
                return
            }
            val ext = res.container
            if (task.fileName.isBlank() || task.fileName.substringAfterLast('.', "").isBlank()) {
                task.fileName = (if (task.fileName.isBlank()) base else task.fileName) + ".$ext"
            }
            task.totalSize = res.outFile.length()
            val saved = saveToDownloads(task, res.outFile)
            task.savedPath = saved
            task.status = Status.DONE
            task.speedBps = 0.0
            onChange(task)
        } catch (e: Exception) {
            throw e
        } finally {
            task.phase = null
            task.laneParts = null
            if (task.status == Status.DONE) selesai = true
            if (selesai) {
                temps.forEach { runCatching { it.delete() } }
                task.subParts = null; task.subVInfo = null; task.subAInfo = null
            }
        }
    }

    /** Kembalikan file sub-stream yang sudah lengkap dari run sebelumnya; null bila tak valid. */
    private fun reuseTemp(taskId: String, prefix: String, info: String?): File? {
        if (info == null) return null
        val len = info.substringBefore(':').toLongOrNull() ?: return null
        if (len <= 0) return null
        val f = File(P.workDir, "part_$prefix-$taskId.bin")
        return if (f.exists() && f.length() == len) f else null
    }

    /** Hasil mux/merger dianggap sehat bila punya trak video & audio (durasi trak fMP4 bisa -1
     *  sebelum fragmen diparse, jadi jangan disyaratkan). */
    private fun validDualTrack(f: File): Boolean = runCatching { P.hasVideoAndAudio(f) }.getOrDefault(false)

    private fun stopClean(
        task: DownloadTask, job: Job, onChange: (DownloadTask) -> Unit, temps: List<File>
    ) {
        // Jeda: simpan berkas yang sudah lengkap untuk dilanjutkan; batal: buang
        if (!job.paused.get()) temps.forEach { runCatching { it.delete() } }
        task.status = if (job.paused.get()) Status.PAUSED else Status.CANCELED
        task.speedBps = 0.0
        onChange(task)
    }

    /** Sub-unduh sementara (tak dipersisten) memakai mesin chunk yang sama; return file hasilnya.
     *  Nama part file deterministik (prefix-parentId) supaya bisa dipakai ulang saat resume. */
    private fun downloadSub(
        url: String, maxConn: Int, job: Job,
        parent: DownloadTask, onChange: (DownloadTask) -> Unit,
        prefix: String,
        onProgress: ((Long, Long) -> Unit)? = null,
        lanePart: LanePart? = null
    ): File? {
        val sub = DownloadTask(id = "$prefix-${parent.id}", url = url, fileName = "",
            headers = parent.headers, userAgent = parent.userAgent)
        val bagian = lanePart ?: LanePart(-1).also { parent.laneParts = listOf(it) }
        bagian.sub = sub
        // Lanjutkan dari progres tersimpan (gagal/jeda/app ditutup) bila part file-nya masih ada;
        // runTask memvalidasi ukuran di server & mengulang dari nol bila berkasnya berubah.
        if (sub.partFile().exists() && parent.loadSubProgress(prefix, sub))
            Log.i(TAG, "sub-unduh $prefix lanjut dari ${sub.downloadedBytes}/${sub.totalSize}")
        var lastSave = 0L
        try { runTask(sub, maxConn, job, { s ->
            val now = System.currentTimeMillis()
            if (now - lastSave > 2000 || s.status != Status.RUNNING) {
                lastSave = now
                parent.saveSubProgress(prefix, s)
            }
            parent.speedBps = s.speedBps   // kecepatan live ke UI induk
            // byte yang SUDAH diunduh; panjang part file tak bisa dipakai (dipesan penuh sejak awal)
            onProgress?.invoke(s.downloadedBytes, s.totalSize) // progres live induk
            onChange(parent)
        }, finalize = false) } finally {
            parent.saveSubProgress(prefix, sub) // keadaan akhir (gagal/jeda) untuk dilanjutkan
        }
        // Dijeda/dihentikan di tengah: part file berukuran penuh (dipesan di awal) tapi BELUM lengkap
        if (sub.status != Status.DONE) return null
        val f = sub.partFile()
        if (!f.exists() || f.length() <= 0) throw RuntimeException(tr("Sub-unduh gagal untuk ", "Partial download failed for ") + url)
        bagian.complete = true
        Log.i("KilatDown", "sub-unduh selesai: ${f.length()} B <- ${url.take(60)}")
        return f
    }

    fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "zip" -> "application/zip"; "mp4" -> "video/mp4"; "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"; "pdf" -> "application/pdf"; "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"; "apk" -> "application/vnd.android.package-archive"
        "iso" -> "application/x-iso9660-image"; "txt" -> "text/plain"
        "ts" -> "video/mp2t"; "m4s" -> "video/mp4"; "webm" -> "video/webm"
        "m3u8" -> "application/x-mpegurl"; "flv" -> "video/x-flv"; "3gp" -> "video/3gpp"
        else -> "application/octet-stream"
    }

    // ================= v0.3 mode video =================

    private fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { URL(url).host.lowercase() }.getOrDefault("")
        return host == "youtu.be" || host.endsWith("youtube.com") || host.endsWith("youtube-nocookie.com")
    }

    private fun openHttp(urlStr: String, task: DownloadTask? = null): HttpURLConnection =
        (URL(urlStr.also { Guard.check(it) }).openConnection() as HttpURLConnection).apply {
            SslV4.applyIfEnabled(this, Repo.isIpv4Only())
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            setRequestProperty("User-Agent", task?.userAgent?.takeIf { it.isNotBlank() } ?: USER_AGENT)
            // Header task (Referer/Cookie kiriman browser) ikut ke playlist & segmen HLS: banyak situs video menolak
            // permintaan tanpa Referer. Cookie hanya ke host yang sama dengan URL task (jangan bocor ke CDN lain).
            if (task != null) {
                val samaHost = runCatching { URL(task.url).host.equals(URL(urlStr).host, true) }.getOrDefault(false)
                parseHeaders(task.headers).forEach { (k, v) ->
                    if (samaHost || !k.equals("Cookie", true)) setRequestProperty(k, v)
                }
            }
            if (urlStr.contains("youtube.com")) {
                // lewati halaman consent UE agar playerResponse langsung terkirim
                setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI")
            }
        }

    private fun httpGetText(urlStr: String, capBytes: Int = 4 * 1024 * 1024, task: DownloadTask? = null): String? {
        return try {
            val c = openHttp(urlStr, task)
            if (c.responseCode !in 200..299) { c.disconnect(); return null }
            c.inputStream.use { ins ->
                val buf = ByteArray(BUFFER)
                val out = java.io.ByteArrayOutputStream()
                while (out.size() < capBytes) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }.also { runCatching { c.disconnect() } }
        } catch (e: Exception) {
            Log.w(TAG, "httpGetText $urlStr", e); null
        }
    }

    private fun looksLikeHls(url: String, task: DownloadTask? = null): Boolean {
        if (url.substringBefore('?').endsWith(".m3u8", true)) return true
        return try {
            val c = openHttp(url, task)
            c.requestMethod = "HEAD"
            val ct = c.contentType ?: ""
            c.responseCode in 200..299 &&
                (ct.contains("mpegurl", true) || ct.contains("x-mpegURL", true) || ct.contains("mp2t", true))
                .also { runCatching { c.disconnect() } }
        } catch (e: Exception) { false }
    }

    private fun resolve(base: String, ref: String): String =
        runCatching { URL(URL(base), ref).toString() }.getOrDefault(ref)

    /** Satu unit HLS: url, header Range opsional, panjang tetap dari playlist (-1 = perlu HEAD). */
    private class HlsItem(val url: String, val range: String?, val fixedLen: Long)

    /** Downloader HLS/m3u8 generik: master->varian terbaik, segmen paralel, EXT-X-MAP (fMP4) didukung. */
    private fun runHlsTask(
        task: DownloadTask, maxConn: Int,
        job: Job, onChange: (DownloadTask) -> Unit, capHeight: Int? = null
    ) {
        val master = httpGetText(task.url, task = task) ?: throw RuntimeException(tr("Gagal memuat playlist HLS", "Could not load the HLS playlist"))
        var mediaUrl = task.url
        var body = master
        if (body.contains("#EXT-X-STREAM-INF")) {
            val lines = body.lines()
            var bestBw = -1L; var bestUri: String? = null
            var bestBwLow = -1L; var bestUriLow: String? = null
            for (i in lines.indices) {
                val t = lines[i].trim()
                if (t.startsWith("#EXT-X-STREAM-INF")) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(t)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                    val res = Regex("RESOLUTION=(\\d+)x(\\d+)").find(t)
                    val h = res?.groupValues?.get(2)?.toIntOrNull() ?: 0
                    val uri = lines.getOrNull(i + 1)?.trim().orEmpty()
                    if (uri.isNotEmpty() && !uri.startsWith("#")) {
                        if (bw >= bestBw) { bestBw = bw; bestUri = uri }
                        if (capHeight != null && h <= capHeight && bw >= bestBwLow) { bestBwLow = bw; bestUriLow = uri }
                    }
                }
            }
            val chosen = bestUriLow ?: bestUri ?: throw RuntimeException(tr("Varian HLS tidak ditemukan", "No HLS variant found"))
            mediaUrl = resolve(task.url, chosen)
            body = httpGetText(mediaUrl, task = task) ?: throw RuntimeException(tr("Gagal memuat varian HLS", "Could not load the HLS variant"))
        }
        if (!body.contains("#EXTM3U")) throw RuntimeException(tr("Bukan playlist HLS valid", "Not a valid HLS playlist"))
        if (Regex("""#EXT-X-KEY:[^\n]*METHOD=(?!NONE)""").containsMatchIn(body)) {
            throw RuntimeException(tr("HLS terenkripsi (DRM) belum didukung", "Encrypted HLS (DRM) is not supported"))
        }
        var mapUrl: String? = null
        val items = mutableListOf<HlsItem>()
        var pendLen = -1L
        var pendOff = -1L
        val lastEndByUrl = HashMap<String, Long>()
        body.lineSequence().forEach { raw ->
            val t = raw.trim()
            when {
                t.startsWith("#EXT-X-MAP:") ->
                    Regex("URI=\"([^\"]+)\"").find(t)?.groupValues?.get(1)?.let { mapUrl = resolve(mediaUrl, it) }
                t.startsWith("#EXT-X-BYTERANGE:") -> {
                    val parts = t.substringAfter(':').split('@')
                    pendLen = parts.getOrNull(0)?.trim()?.toLongOrNull() ?: -1
                    pendOff = if (parts.size > 1) parts[1].trim().toLongOrNull() ?: -1 else -1
                }
                t.startsWith("#") || t.isBlank() -> {}
                else -> {
                    val u = resolve(mediaUrl, t)
                    if (pendLen > 0) {
                        // BYTERANGE: satu file dipecah per rentang byte; tanpa @offset = lanjut dari akhir sebelumnya
                        val off = if (pendOff >= 0) pendOff else (lastEndByUrl[u] ?: 0L)
                        items.add(HlsItem(u, "bytes=$off-${off + pendLen - 1}", pendLen))
                        lastEndByUrl[u] = off + pendLen
                    } else {
                        items.add(HlsItem(u, null, -1))
                    }
                    pendLen = -1; pendOff = -1
                }
            }
        }
        val mu = mapUrl
        val hadMap = mu != null
        if (mu != null) items.add(0, HlsItem(mu, null, -1))
        if (items.isEmpty()) throw RuntimeException(tr("Playlist tanpa segmen", "Playlist has no segments"))
        task.totalSize = 0 // akan diisi dari ukuran segmen

        // Panjang segmen: dari playlist bila fixed, sisanya HEAD paralel -> offset penulisan
        val lens = LongArray(items.size) { i -> items[i].fixedLen }
        val headIdx = items.indices.filter { lens[it] < 0 }
        val headLatch = CountDownLatch(minOf(maxConn, maxOf(headIdx.size, 1)))
        val headPool = minOf(maxConn, maxOf(headIdx.size, 1))
        repeat(headPool) { w ->
            pool.execute {
                try {
                    var j = w
                    while (j < headIdx.size) {
                        if (job.cancel.get()) break
                        val k = headIdx[j]
                        try {
                            val c = openHttp(items[k].url, task)
                            lens[k] = c.contentLengthLong
                            runCatching { c.disconnect() }
                        } catch (e: Exception) { lens[k] = -1 }
                        j += headPool
                    }
                } finally { headLatch.countDown() }
            }
        }
        headLatch.await()
        if (lens.any { it <= 0 }) throw RuntimeException(tr("Gagal membaca ukuran segmen HLS", "Could not read HLS segment sizes"))
        val total = lens.sum()
        val offsets = LongArray(items.size)
        var acc = 0L
        for (i in items.indices) { offsets[i] = acc; acc += lens[i] }

        val part = task.partFile()
        part.delete(); part.createNewFile()
        RandomAccessFile(part, "rw").use { it.setLength(total) }
        task.totalSize = total
        onChange(task)

        // Unduh segmen paralel ke offset masing-masing
        val speed = SpeedWindow()
        val fatal = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
        val written = java.util.concurrent.atomic.AtomicInteger(0)
        val workers = minOf(maxConn, items.size)
        val latch = CountDownLatch(workers)
        repeat(workers) { w ->
            pool.execute {
                try {
                    var k = w
                    while (k < items.size) {
                        if (job.cancel.get()) break
                        var attempt = 0
                        while (attempt < 3 && !job.cancel.get()) {
                            attempt++
                            try {
                                val c = openHttp(items[k].url, task)
                                items[k].range?.let { c.setRequestProperty("Range", it) }
                                if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode} segmen $k")
                                c.inputStream.use { input ->
                                    RandomAccessFile(part, "rw").use { raf ->
                                        raf.seek(offsets[k])
                                        val buf = ByteArray(BUFFER)
                                        var got = 0L
                                        while (got < lens[k]) {
                                            val n = input.read(buf, 0, minOf(BUFFER, (lens[k] - got).toInt()))
                                            if (n <= 0) break
                                            raf.write(buf, 0, n)
                                            got += n
                                            speed.tick(n.toLong())
                                            Limiter.acquire(n.toLong())
                                        }
                                        if (got < lens[k]) throw RuntimeException("Segmen $k pendek ($got/${lens[k]})")
                                    }
                                }
                                runCatching { c.disconnect() }
                                synchronized(task) { task.transientDone += lens[k] }
                                break // segmen utuh
                            } catch (e: Exception) {
                                if (job.cancel.get()) break
                                if (attempt >= 3) { fatal.set(e); job.cancel.set(true); break }
                                Thread.sleep(700L * attempt)
                            }
                        }
                        if (job.cancel.get()) break
                        written.incrementAndGet()
                        task.speedBps = speed.rate()
                        k += workers
                    }
                } finally { latch.countDown() }
            }
        }
        val ticker = Thread {
            while (!job.cancel.get()) {
                task.speedBps = speed.rate()
                onChange(task)
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
            }
        }.apply { isDaemon = true; start() }
        latch.await()
        ticker.interrupt()

        if (job.cancel.get()) {
            part.delete()
            task.status = if (job.paused.get()) Status.PAUSED else Status.CANCELED
            task.speedBps = 0.0
            onChange(task)
            return
        }
        fatal.get()?.let { throw it }
        if (written.get() < items.size) throw RuntimeException(tr("Tidak semua segmen HLS terunduh", "Not all HLS segments were downloaded") + " (${written.get()}/${items.size})")
        if (part.length() != total) throw RuntimeException(tr("Ukuran akhir HLS salah", "Wrong final HLS size") + " (${part.length()}/$total)")

        // Nama file & finalisasi
        val base = mediaUrl.substringBefore('?').substringAfterLast('/').substringBefore('.')
        val ext = if (hadMap) ".mp4" else ".ts"
        if (task.fileName.isBlank()) task.fileName = (base.ifBlank { "hls_video" } + ext)
        // Nama dari judul halaman (ekstensi browser) bisa mengandung titik ("Episode 5. Akhir"): tambah ekstensi
        // kecuali sudah berakhiran ekstensi video.
        else if (task.fileName.substringAfterLast('.', "").lowercase() !in setOf("ts", "mp4", "m4v", "mkv"))
            task.fileName += ext
        val saved = saveToDownloads(task, part)
        task.savedPath = saved
        task.status = Status.DONE
        task.speedBps = 0.0
        onChange(task)
    }

    // ================= v0.4 mode torrent =================

    /** Sumber torrent: berkas .torrent (path lokal / file:// / http) atau magnet (belum didukung). */
    private fun isTorrentSource(url: String): Boolean {
        val u = url.trim()
        if (u.startsWith("magnet:", true)) return true
        return u.substringBefore('?').substringBefore('#').lowercase().endsWith(".torrent")
    }

    private fun runTorrentTask(
        task: DownloadTask, maxConn: Int,
        job: Job, onChange: (DownloadTask) -> Unit
    ) {
        val url = task.url.trim()
        val peerId = Tracker.newPeerId()
        val info: TorrentInfo
        val announceUrls: List<String>
        if (url.startsWith("magnet:", true)) {
            // === jalur magnet (BEP 9): announce ke tracker tr=, lalu ambil dict info
            // dari peer lewat metadata exchange — tanpa berkas .torrent. ===
            val m = Magnet.parse(url)
            // tanpa tr= -> DHT (BEP 5) satu-satunya sumber peer; dengan tr= -> DHT fallback
            val peers0 = collectPeers(m.trackers, null, m.infoHash, peerId, job.cancel, "started")
            info = TorrentClient.fetchMetadata(peers0, m.infoHash, peerId, job.cancel) {
                collectPeers(m.trackers, null, m.infoHash, peerId, job.cancel, "")
            }
            announceUrls = m.trackers
        } else {
            val META_CAP = 16L shl 20 // 16 MB: metainfo .torrent wajar jauh lebih kecil
            // Ambil metainfo .torrent. Path http masuk openHttp (Guard otomatis dijaga);
            // koneksi peer adalah TCP mentah ke IP:port, bukan URL, jadi Guard tidak berlaku padanya.
            val metaBytes = when {
                url.startsWith("file://", true) -> {
                    val f = File(URI(url))
                    if (!f.exists()) throw RuntimeException(tr("Berkas .torrent tidak ditemukan: ", ".torrent file not found: ") + url)
                    if (f.length() > META_CAP) throw RuntimeException(tr("Berkas .torrent terlalu besar", ".torrent file too large") + " (>$META_CAP B)")
                    f.readBytes()
                }
                url.startsWith("http://", true) || url.startsWith("https://", true) -> {
                    val c = openHttp(url)
                    try {
                        if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}: " + tr("gagal mengambil .torrent", "could not fetch the .torrent"))
                        val len = c.contentLengthLong
                        if (len in 1..META_CAP) {
                            c.inputStream.use { it.readBytes() }
                        } else {
                            // panjang tidak deklarasi / declare besar: baca bertahap dengan batas
                            val out = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(64 * 1024)
                            c.inputStream.use { ins ->
                                while (true) {
                                    val n = ins.read(buf)
                                    if (n <= 0) break
                                    if (out.size() + n > META_CAP) throw RuntimeException(tr("Berkas .torrent terlalu besar", ".torrent file too large") + " (>$META_CAP B)")
                                    out.write(buf, 0, n)
                                }
                            }
                            out.toByteArray()
                        }
                    } finally { runCatching { c.disconnect() } }
                }
                else -> {
                    val f = File(url)
                    if (!f.exists()) throw RuntimeException(tr("Berkas .torrent tidak ditemukan: ", ".torrent file not found: ") + url)
                    if (f.length() > META_CAP) throw RuntimeException(tr("Berkas .torrent terlalu besar", ".torrent file too large") + " (>$META_CAP B)")
                    f.readBytes()
                }
            }
            val parsed = TorrentInfo.parse(metaBytes)
            info = parsed
            announceUrls = parsed.announceUrls
        }
        if (task.fileName.isBlank()) {
            task.fileName = potongNama(info.name.replace(Regex("[\\\\/:*?\"<>|\r\n\t]"), "_"))
        }
        task.totalSize = info.totalLength
        onChange(task)

        // 2. Berkas part + bitmap resume. Part yang ukurannya cocok dipertahankan supaya
        //    jeda/lanjut benar-benar lanjut, bukan mulai ulang.
        val part = task.partFile()
        if (!part.exists() || part.length() != info.totalLength) {
            part.delete(); part.createNewFile()
            task.torrentDone = null
        }
        RandomAccessFile(part, "rw").use { it.setLength(info.totalLength) }
        val done = BooleanArray(info.nPieces)
        var doneBytes = 0L
        TorrentClient.decodeDone(task.torrentDone, info.nPieces)?.let { raw ->
            for (i in 0 until info.nPieces) {
                if ((raw[i / 8].toInt() and (1 shl (i % 8))) != 0) {
                    done[i] = true
                    doneBytes += info.pieceLenAt(i)
                }
            }
        }
        task.transientDone = doneBytes
        onChange(task)

        // 3. Unduh: piece diambil berurutan dari depan (rasa unduhan biasa), satu peer
        //    memegang satu piece; peer habis -> announce ulang ke tracker.
        val speed = SpeedWindow()
        val progress = AtomicLong(doneBytes)
        val ticker = Thread {
            while (!job.cancel.get()) {
                task.speedBps = speed.rate()
                task.transientDone = progress.get()
                onChange(task)
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
            }
        }.apply { isDaemon = true; start() }
        try {
            TorrentClient.download(
                info = info,
                peers = collectPeers(announceUrls, info, info.infoHash, peerId, job.cancel, "started"),
                part = part,
                done = done,
                // setelan "koneksi" (1–16) untuk segmen HTTP; swarm publik butuh jauh lebih
                // banyak peer (banyak yang lambat/choke) — uji nyata 21 Des: 4 peer = ±120 KB/s
                maxConn = (maxConn * 4).coerceIn(16, 48),
                cancel = job.cancel,
                speed = speed,
                peerId = peerId,
                progress = progress,
                refillPeers = { collectPeers(announceUrls, info, info.infoHash, peerId, job.cancel, "") },
                onPieceDone = { task.torrentDone = TorrentClient.encodeDone(it) }
            )
        } finally {
            ticker.interrupt()
        }
        if (job.cancel.get()) {
            // jeda/batal: simpan bitmap piece supaya bisa resume; laporkan berhenti ke tracker
            task.torrentDone = TorrentClient.encodeDone(done)
            task.speedBps = 0.0
            task.status = if (job.paused.get()) Status.PAUSED else Status.CANCELED
            onChange(task)
            runCatching { announcePeers(announceUrls, info.infoHash, peerId, progress.get(), info.totalLength - progress.get(), "stopped") }
            return
        }
        if (part.length() != info.totalLength) {
            throw RuntimeException(tr("Ukuran akhir torrent salah", "Wrong final torrent size") + " (${part.length()}/${info.totalLength})")
        }
        runCatching { announcePeers(announceUrls, info.infoHash, peerId, info.totalLength, 0L, "completed") }
        task.transientDone = info.totalLength
        task.torrentDone = null
        val saved = if (info.singleFile) saveToDownloads(task, part)
        else saveTreeToDownloads(task, part, info)
        task.savedPath = saved
        task.status = Status.DONE
        task.speedBps = 0.0
        onChange(task)
    }

    /** Torrent multi-file: potong part file kontigu ke pohon folder lewat platform
     *  (desktop: folder di downloadRoot; Android: MediaStore per-file subfolder). */
    private fun saveTreeToDownloads(task: DownloadTask, part: File, info: TorrentInfo): String {
        val folder = potongNama(task.fileName.ifBlank { info.name }
            .replace(Regex("[\\\\/:*?\"<>|\r\n\t]"), "_"), 120)
        if (info.fileEntries.isEmpty()) throw RuntimeException(tr("Torrent multi-berkas tanpa daftar berkas", "Multi-file torrent without a file list"))
        val entries = info.fileEntries.map { it.copy(mime = guessMime(it.relPath)) }
        return P.storeTree(folder, categoryFor(folder), entries, part)
    }

    /** Peer dari SEMUA tracker (paralel) + DHT (BEP 5) bila hasilnya sedikit/kosong
     *  atau magnet tanpa tr=. Seed DHT: bootstrap publik + kunci `nodes` torrent.
     *  Uji nyata 21 Des: swarm publik penuh peer basi — berhenti di tracker pertama
     *  (4 peer) membuat magnet gagal; kumpulkan sebanyak mungkin lalu dedup. */
    private fun collectPeers(
        urls: List<String>, info: TorrentInfo?, infoHash: ByteArray, peerId: ByteArray,
        cancel: AtomicBoolean, event: String
    ): List<Peer> {
        val all = LinkedHashMap<String, Peer>()
        val errs = mutableListOf<String>()
        if (urls.isNotEmpty()) {
            runCatching { announcePeers(urls, infoHash, peerId, 0L, 0L, event) }
                .onFailure { errs += it.message ?: tr("tracker gagal", "tracker failed") }
                .getOrNull()?.forEach { all.putIfAbsent("${it.host}:${it.port}", it) }
        }
        if (all.size < ENOUGH_PEERS && !cancel.get()) {
            runCatching { Dht.getPeers(infoHash, peerId, cancel, seedNodes = info?.seedNodes ?: emptyList()) }
                .onFailure { errs += it.message ?: tr("DHT gagal", "DHT failed") }
                .getOrNull()?.forEach { all.putIfAbsent("${it.host}:${it.port}", it) }
        }
        Log.i(TAG, "torrent: ${all.size} peer terkumpul (tracker ${urls.size}, event='$event')")
        if (all.isEmpty()) throw RuntimeException(errs.joinToString("; ").ifBlank { tr("Tidak ada peer", "No peers") })
        return all.values.toList()
    }

    private const val ENOUGH_PEERS = 30

    /** Announce ke semua tracker sekaligus (tiap tracker utas sendiri, batas 25 dtk);
     *  gabungkan peer semua tracker. Lempar bila semuanya gagal/kosong.
     *  URL eksplisit: dari announce metainfo (.torrent) atau dari tr= magnet. */
    private fun announcePeers(
        urls: List<String>, infoHash: ByteArray, peerId: ByteArray,
        downloaded: Long, left: Long, event: String
    ): List<Peer> {
        val all = java.util.Collections.synchronizedList(mutableListOf<Peer>())
        val lastErr = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val threads = urls.distinct().take(20).map { u ->
            Thread {
                try {
                    val peers = if (u.startsWith("udp://", true)) {
                        Tracker.announceUdp(
                            u, infoHash, peerId, downloaded, left,
                            when (event) { "started" -> 2; "completed" -> 1; "stopped" -> 3; else -> 0 }
                        )
                    } else {
                        Tracker.announceHttp(u, infoHash, peerId, downloaded, left, event)
                    }
                    all += peers
                    Log.i(TAG, "tracker $u: ${peers.size} peer")
                } catch (e: Exception) {
                    lastErr.set(e.message)
                    Log.w(TAG, "tracker $u gagal: ${e.message}")
                }
            }.apply { isDaemon = true; start() }
        }
        val deadline = System.currentTimeMillis() + 25_000
        for (t in threads) t.join(maxOf(1L, deadline - System.currentTimeMillis()))
        val snapshot = synchronized(all) { all.toList() }
        if (snapshot.isEmpty()) {
            throw RuntimeException(tr("Tracker tidak memberi peer", "Trackers returned no peers") + (lastErr.get()?.let { ": $it" } ?: ""))
        }
        return snapshot
    }

    internal class SpeedWindow {
        private val samples = ArrayDeque<Pair<Long, Long>>() // waktu, byte kumulatif
        private var cumulative = 0L
        private val lock = Any()
        fun tick(bytes: Long) = synchronized(lock) {
            cumulative += bytes
            samples.addLast(System.currentTimeMillis() to cumulative)
            val cutoff = System.currentTimeMillis() - 5000
            while (samples.isNotEmpty() && samples.first().first < cutoff) samples.removeFirst()
        }
        fun rate(): Double = synchronized(lock) {
            if (samples.size < 2) return 0.0
            val first = samples.first(); val last = samples.last()
            val dt = (last.first - first.first) / 1000.0
            if (dt <= 0) 0.0 else (last.second - first.second) / dt
        }
    }
}
