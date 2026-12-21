// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

/** Baris unduhan ala daftar IDM: ikon jenis, nama, ukuran/persen, kecepatan, sisa waktu, status. */
class DownloadAdapter(
    private val onMain: (DownloadTask) -> Unit,
    private val onDelete: (DownloadTask) -> Unit,
    private val onSchedule: (DownloadTask) -> Unit,
    private val onDetails: (DownloadTask) -> Unit,
    private val onCopyUrl: (DownloadTask) -> Unit,
    private val onOpenFolder: (DownloadTask) -> Unit
) : RecyclerView.Adapter<DownloadAdapter.VH>() {

    private var items: List<DownloadTask> = emptyList()

    init { setHasStableIds(true) }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<DownloadTask>) {
        items = list
        notifyDataSetChanged()
    }

    override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val typeIcon: TextView = v.findViewById(R.id.typeIcon)
        val name: TextView = v.findViewById(R.id.name)
        val size: TextView = v.findViewById(R.id.size)
        val rate: TextView = v.findViewById(R.id.rate)
        val status: TextView = v.findViewById(R.id.status)
        val progress: LinearProgressIndicator = v.findViewById(R.id.progress)
        val lanes: LaneBar = v.findViewById(R.id.lanes)
        val btnMain: MaterialButton = v.findViewById(R.id.btnMain)
        val btnMore: MaterialButton = v.findViewById(R.id.btnMore)
        val btnFolder: MaterialButton = v.findViewById(R.id.btnFolder)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_download, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = items[position]
        val ctx = holder.itemView.context
        val name = displayName(t)
        holder.name.text = name

        // Ikon jenis berkas
        val cat = taskCategory(t)
        val ext = name.substringAfterLast('.', "").takeIf { it.length in 1..4 && it != name }
        holder.typeIcon.text = (ext ?: if (cat == "Video") "VID" else "URL").uppercase()
        holder.typeIcon.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(ctx, categoryColor(cat)))

        // Ukuran · persen
        holder.size.text = when {
            t.status == Status.DONE && t.totalSize > 0 -> fmtSize(t.totalSize)
            t.totalSize > 0 -> "${fmtSize(t.downloadedBytes)} / ${fmtSize(t.totalSize)} · ${(t.progress() * 100).toInt()}%"
            t.downloadedBytes > 0 -> fmtSize(t.downloadedBytes)
            else -> "—"
        }

        // Kecepatan · sisa waktu (hanya saat berjalan) ikut baris status yang selebar penuh,
        // supaya tak berebut tempat dengan ukuran di baris atas
        val phase = t.phase?.takeIf { t.status == Status.RUNNING }
        val rateText = if (t.status == Status.RUNNING && (phase == null || t.speedBps > 0)) buildString {
            append(fmtSpeed(t.speedBps).ifEmpty { "…" })
            val left = t.totalSize - t.downloadedBytes
            if (t.speedBps > 0 && t.totalSize > 0 && left > 0) append(tr(" · sisa ", " · ") + fmtEta(left / t.speedBps) + tr("", " left"))
        } else ""
        holder.rate.visibility = View.GONE

        // Progres: disembunyikan bila selesai; indeterminate bila ukuran belum diketahui
        val showProgress = t.status == Status.RUNNING ||
            (t.status != Status.DONE && t.downloadedBytes > 0)
        // Bilah per koneksi (ala IDM) bila unduhan dipecah; selain itu bilah biasa
        val laneProg = if (showProgress) t.laneProgress() else null
        holder.lanes.visibility = if (laneProg != null) View.VISIBLE else View.GONE
        if (laneProg != null) holder.lanes.set(laneProg,
            ContextCompat.getColor(ctx, R.color.lane_track),
            ContextCompat.getColor(ctx, if (t.status == Status.ERROR) R.color.st_error else R.color.progress))
        holder.progress.visibility = if (showProgress && laneProg == null) View.VISIBLE else View.GONE
        if (showProgress && laneProg == null) {
            val indet = t.totalSize <= 0 && t.status == Status.RUNNING
            if (holder.progress.isIndeterminate != indet) {
                // LinearProgressIndicator menolak ganti mode saat terlihat
                holder.progress.visibility = View.INVISIBLE
                holder.progress.isIndeterminate = indet
                holder.progress.visibility = View.VISIBLE
            }
            if (!indet) holder.progress.setProgressCompat((t.progress() * 1000).toInt(), false)
            holder.progress.setIndicatorColor(
                ContextCompat.getColor(ctx, if (t.status == Status.ERROR) R.color.st_error else R.color.progress)
            )
        }

        // Baris status berwarna
        holder.status.text = buildString {
            append(phase ?: statusLabel(ctx, t.status))
            if (rateText.isNotEmpty()) append(" · $rateText")
            if (t.scheduleAt != null && t.status == Status.QUEUED) {
                val f = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault())
                append(tr(" · jadwal ", " · scheduled ") + f.format(java.util.Date(t.scheduleAt!!)))
            }
            if (t.repeatRule != null) append(" · berulang")
            t.error?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        }
        holder.status.setTextColor(ContextCompat.getColor(ctx, statusColor(t.status)))

        // Tombol aksi utama
        val (icon, label) = when (t.status) {
            Status.RUNNING -> R.drawable.ic_pause to R.string.act_pause
            Status.DONE -> R.drawable.ic_open to R.string.act_open
            Status.ERROR, Status.CANCELED -> R.drawable.ic_retry to R.string.act_retry
            else -> R.drawable.ic_play to R.string.act_resume
        }
        holder.btnMain.setIconResource(icon)
        holder.btnMain.contentDescription = ctx.getString(label)
        holder.btnMain.setOnClickListener { onMain(t) }

        // Selesai: tombol folder di samping tombol Buka, langsung ke folder kategori berkasnya
        holder.btnFolder.visibility = if (t.status == Status.DONE) View.VISIBLE else View.GONE
        holder.btnFolder.setOnClickListener { onOpenFolder(t) }

        holder.btnMore.setOnClickListener { v ->
            PopupMenu(v.context, v).apply {
                inflate(R.menu.item)
                menu.findItem(R.id.item_schedule).isVisible = t.status != Status.DONE
                setOnMenuItemClickListener {
                    when (it.itemId) {
                        R.id.item_schedule -> onSchedule(t)
                        R.id.item_properties -> onDetails(t)
                        R.id.item_copy_url -> onCopyUrl(t)
                        R.id.item_delete -> onDelete(t)
                    }
                    true
                }
                show()
            }
        }

        // Ketuk baris: selesai = buka berkas, lainnya = properti (seperti klik ganda di IDM)
        holder.itemView.setOnClickListener { if (t.status == Status.DONE) onMain(t) else onDetails(t) }
        holder.itemView.setOnLongClickListener { onDetails(t); true }
    }

    companion object {
        fun displayName(t: DownloadTask): String = t.fileName.ifBlank {
            // fallback nama: buang query/fragment agar tidak jelek
            t.url.substringAfterLast('/').substringBefore('?').substringBefore('#')
                .ifBlank { t.url.take(40) }
        }

        /** Kategori tugas; link video (YouTube/HLS) yang belum bernama tetap dihitung Video. */
        fun taskCategory(t: DownloadTask): String {
            val c = categoryFor(displayName(t))
            if (c != "Lainnya" || t.fileName.contains('.')) return c
            val u = t.url.lowercase()
            return if ("youtube.com/" in u || "youtu.be/" in u || ".m3u8" in u) "Video" else c
        }

        fun categoryColor(cat: String) = when (cat) {
            "Video" -> R.color.cat_video
            "Audio" -> R.color.cat_audio
            "Arsip" -> R.color.cat_archive
            "Aplikasi" -> R.color.cat_app
            "Dokumen" -> R.color.cat_doc
            "Gambar" -> R.color.cat_image
            "CitraDisk" -> R.color.cat_disk
            else -> R.color.cat_other
        }

        fun statusLabel(ctx: Context, s: Status): String = when (s) {
            Status.QUEUED -> ctx.getString(R.string.st_queued)
            Status.RUNNING -> ctx.getString(R.string.st_running)
            Status.PAUSED -> ctx.getString(R.string.st_paused)
            Status.DONE -> ctx.getString(R.string.st_done)
            Status.ERROR -> ctx.getString(R.string.st_error)
            Status.CANCELED -> ctx.getString(R.string.st_cancelled)
        }

        private fun statusColor(s: Status) = when (s) {
            Status.RUNNING -> R.color.st_running
            Status.DONE -> R.color.st_done
            Status.ERROR -> R.color.st_error
            Status.PAUSED -> R.color.st_paused
            Status.QUEUED, Status.CANCELED -> R.color.st_idle
        }

        /** Sisa waktu ringkas: 45 dtk · 3:05 · 1:02:10 */
        fun fmtEta(seconds: Double): String {
            val s = seconds.toLong().coerceAtLeast(0)
            return when {
                s < 60 -> "$s " + tr("dtk", "s")
                s < 3600 -> "%d:%02d".format(s / 60, s % 60)
                s < 360_000 -> "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
                else -> tr("lama", "a long time")
            }
        }
    }
}
