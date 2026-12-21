// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.RandomAccessFile

/** Isi antarmuka Platform modul core untuk Android (MediaStore, SharedPreferences, MediaMuxer). */
class AndroidPlatform(private val ctx: Context) : Platform {
    override val workDir: File get() = ctx.filesDir
    override val debugDir: File? get() = ctx.getExternalFilesDir(null)

    override fun prefs(name: String): Prefs = object : Prefs {
        private val sp = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
        override fun getInt(key: String, def: Int) = sp.getInt(key, def)
        override fun putInt(key: String, value: Int) = sp.edit().putInt(key, value).apply()
        override fun getBoolean(key: String, def: Boolean) = sp.getBoolean(key, def)
        override fun putBoolean(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()
        override fun getString(key: String, def: String?) = sp.getString(key, def)
        override fun putString(key: String, value: String?) = sp.edit().putString(key, value).apply()
    }

    override fun log(level: Char, msg: String, t: Throwable?) {
        if (level == 'W') android.util.Log.w("KilatDown", msg, t) else android.util.Log.i("KilatDown", msg, t)
    }

    override fun exists(displayName: String): Boolean {
        ctx.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(displayName), null
        )?.use { return it.count > 0 }
        return false
    }

    override fun store(displayName: String, category: String, mime: String, source: File): String {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/KilatDown/$category")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw RuntimeException(tr("Gagal membuat entri MediaStore", "Could not create the MediaStore entry"))
        ctx.contentResolver.openOutputStream(uri)?.use { out ->
            source.inputStream().use { it.copyTo(out, 128 * 1024) }
        } ?: throw RuntimeException(tr("Gagal menulis file", "Could not write the file"))
        source.delete()
        return uri.toString()
    }

    override fun storeTree(folderName: String, category: String, entries: List<TreeEntry>, source: File): String {
        val baseRel = "${Environment.DIRECTORY_DOWNLOADS}/KilatDown/$category/$folderName"
        RandomAccessFile(source, "r").use { raf ->
            for (e in entries) {
                val name = e.relPath.substringAfterLast('/')
                val dirRel = e.relPath.substringBeforeLast('/', "")
                val rel = if (dirRel.isEmpty()) baseRel else "$baseRel/$dirRel"
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, e.mime.ifBlank { "application/octet-stream" })
                    put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw RuntimeException(tr("Gagal membuat entri MediaStore", "Could not create the MediaStore entry"))
                ctx.contentResolver.openOutputStream(uri)?.use { os ->
                    raf.seek(e.offset)
                    val buf = ByteArray(1 shl 20)
                    var left = e.length
                    while (left > 0) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n <= 0) break
                        os.write(buf, 0, n)
                        left -= n
                    }
                } ?: throw RuntimeException(tr("Gagal menulis file", "Could not write the file"))
            }
        }
        source.delete()
        return baseRel
    }

    override fun storedName(saved: String): String? =
        ctx.contentResolver.query(android.net.Uri.parse(saved), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    override fun mux(video: File, audio: File, outDir: File, baseName: String): MuxResult =
        Mux.merge(video, audio, outDir, baseName).let { MuxResult(it.outFile, it.container) }

    override fun mimeOf(f: File, videoKind: Boolean): String? = Mux.mimeOf(f, videoKind)

    override fun hasVideoAndAudio(f: File): Boolean {
        val ex = android.media.MediaExtractor()
        return try {
            ex.setDataSource(f.absolutePath)
            var v = 0; var a = 0
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) v++
                if (mime.startsWith("audio/")) a++
            }
            v >= 1 && a >= 1
        } catch (e: Exception) {
            false
        } finally {
            runCatching { ex.release() }
        }
    }

    override fun onQueueChanged() = DownloadService.start(ctx)
}
