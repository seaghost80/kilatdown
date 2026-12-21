// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import com.kilatdown.tr
import com.kilatdown.MediaSniff
import com.kilatdown.MuxResult
import com.kilatdown.Platform
import com.kilatdown.Prefs
import com.kilatdown.TreeEntry
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/** Letak berkas KilatDown di Windows (%APPDATA%, %LOCALAPPDATA%) dan Linux (XDG). */
object Folder {
    val isWindows = System.getProperty("os.name").lowercase().contains("win")
    private val home = File(System.getProperty("user.home"))

    val config: File by lazy {
        val base = if (isWindows) System.getenv("APPDATA")?.let(::File) ?: File(home, "AppData/Roaming")
        else System.getenv("XDG_CONFIG_HOME")?.let(::File) ?: File(home, ".config")
        File(base, "KilatDown").apply { mkdirs() }
    }

    val data: File by lazy {
        val base = if (isWindows) System.getenv("LOCALAPPDATA")?.let(::File) ?: File(home, "AppData/Local")
        else System.getenv("XDG_DATA_HOME")?.let(::File) ?: File(home, ".local/share")
        File(base, "KilatDown").apply { mkdirs() }
    }

    /** Folder Unduhan sistem (Linux: xdg-user-dir DOWNLOAD bila ada). */
    val systemDownloads: File by lazy {
        if (!isWindows) {
            runCatching {
                val p = ProcessBuilder("xdg-user-dir", "DOWNLOAD").redirectErrorStream(true).start()
                val out = p.inputStream.bufferedReader().readText().trim()
                p.waitFor()
                out.takeIf { it.isNotBlank() && it != home.path }?.let(::File)
            }.getOrNull()?.let { return@lazy it }
        }
        File(home, "Downloads")
    }
}

/** Satu berkas .properties per nama (setara satu SharedPreferences di Android). */
private class FilePrefs(private val file: File) : Prefs {
    private val p = Properties().apply { if (file.exists()) file.inputStream().use { load(it) } }

    @Synchronized private fun save() {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { p.store(it, "KilatDown") }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    override fun getInt(key: String, def: Int) = p.getProperty(key)?.toIntOrNull() ?: def
    override fun putInt(key: String, value: Int) { p.setProperty(key, value.toString()); save() }
    override fun getBoolean(key: String, def: Boolean) = p.getProperty(key)?.toBooleanStrictOrNull() ?: def
    override fun putBoolean(key: String, value: Boolean) { p.setProperty(key, value.toString()); save() }
    override fun getString(key: String, def: String?): String? = p.getProperty(key) ?: def
    override fun putString(key: String, value: String?) {
        if (value == null) p.remove(key) else p.setProperty(key, value)
        save()
    }
}

class DesktopPlatform(private val onQueue: () -> Unit) : Platform {
    override val workDir: File = File(Folder.data, "sementara").apply { mkdirs() }
    override val debugDir: File? = null

    private val prefsCache = ConcurrentHashMap<String, Prefs>()
    override fun prefs(name: String): Prefs = prefsCache.getOrPut(name) { FilePrefs(File(Folder.config, "$name.properties")) }

    private val logFile = File(Folder.data, "kilatdown.log")
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss")

    @Synchronized override fun log(level: Char, msg: String, t: Throwable?) {
        val line = "${fmt.format(Date())} $level $msg" + (t?.let { "\n  " + it.stackTraceToString().take(2000) } ?: "")
        System.err.println(line)
        runCatching {
            if (logFile.length() > 2_000_000) logFile.renameTo(File(Folder.data, "kilatdown.log.1"))
            logFile.appendText(line + "\n")
        }
    }

    /** Folder akhir: setelan pengguna, bawaan <Unduhan>/KilatDown. */
    fun downloadRoot(): File =
        prefs(SETELAN).getString("folder_unduhan", null)?.let(::File)
            ?: File(Folder.systemDownloads, "KilatDown")

    fun setDownloadRoot(dir: File?) = prefs(SETELAN).putString("folder_unduhan", dir?.absolutePath)

    override fun exists(displayName: String): Boolean {
        val root = downloadRoot()
        return File(root, "${com.kilatdown.categoryFor(displayName)}/$displayName").exists()
    }

    override fun store(displayName: String, category: String, mime: String, source: File): String {
        val dir = File(downloadRoot(), category).apply { mkdirs() }
        val dest = File(dir, displayName)
        try {
            Files.move(source.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            // beda drive/partisi: salin lalu hapus
            source.copyTo(dest, overwrite = true)
            source.delete()
        }
        return dest.absolutePath
    }

    override fun storeTree(folderName: String, category: String, entries: List<TreeEntry>, source: File): String {
        val base = File(downloadRoot(), category).resolve(folderName).apply { mkdirs() }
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

    override fun mux(video: File, audio: File, outDir: File, baseName: String): MuxResult {
        val ff = Ffmpeg.path ?: throw RuntimeException(tr("ffmpeg tidak terpasang", "ffmpeg is not installed"))
        val vWebm = mimeOf(video, true)?.contains("webm") == true
        val ext = if (vWebm) "webm" else "mkv"
        val out = File(outDir, "$baseName._mux.$ext")
        out.delete()
        val p = ProcessBuilder(ff, "-nostdin", "-y", "-loglevel", "error",
            "-i", video.absolutePath, "-i", audio.absolutePath,
            "-map", "0:v:0", "-map", "1:a:0", "-c", "copy", out.absolutePath)
            .redirectErrorStream(true).start()
        val msg = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0 || !out.exists() || out.length() == 0L) {
            out.delete()
            throw RuntimeException(tr("ffmpeg gagal: ", "ffmpeg failed: ") + msg.take(200))
        }
        return MuxResult(out, ext)
    }

    override fun mimeOf(f: File, videoKind: Boolean): String? = MediaSniff.mimeOf(f, videoKind)

    override fun hasVideoAndAudio(f: File): Boolean = MediaSniff.hasVideoAndAudio(f)

    override fun onQueueChanged() = onQueue()

    companion object { const val SETELAN = "kilatdown_settings" }
}

/** ffmpeg opsional (PATH); kalau ada, pasangan WebM/VP9 YouTube ikut bisa digabung. */
object Ffmpeg {
    val path: String? by lazy {
        val names = if (Folder.isWindows) listOf("ffmpeg.exe") else listOf("ffmpeg")
        System.getenv("PATH").orEmpty().split(File.pathSeparator).asSequence()
            .flatMap { d -> names.asSequence().map { File(d, it) } }
            .firstOrNull { it.isFile && it.canExecute() }?.absolutePath
    }
}
