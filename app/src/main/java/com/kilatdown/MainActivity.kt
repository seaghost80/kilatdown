// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class MainActivity : AppCompatActivity() {

    private lateinit var list: androidx.recyclerview.widget.RecyclerView
    private lateinit var empty: android.view.View
    private lateinit var adapter: DownloadAdapter
    private lateinit var toolbar: com.google.android.material.appbar.MaterialToolbar
    private lateinit var filterGroup: com.google.android.material.chip.ChipGroup

    /** Filter daftar, ala pohon kategori IDM. Kunci status diawali "@", sisanya nama kategori. */
    private var filterKey = F_ALL
    private var lastTasks: List<DownloadTask> = emptyList()
    private val filterChips = linkedMapOf<String, com.google.android.material.chip.Chip>()

    private val notifPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* lanjut saja */ }

    /** Pemilih berkas .torrent (SAF). Hasil disalin ke workDir/torrents — URI content
     *  kehilangan izin setelah restart, salinan membuat jeda/lanjut aman. */
    private val pilihTorrentLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { terimaBerkasTorrent(it) }
        }

    private val refreshListener: (List<DownloadTask>) -> Unit = { tasks ->
        runOnUiThread { render(tasks) }
    }

    private fun matches(t: DownloadTask, key: String): Boolean = when (key) {
        F_ALL -> true
        F_ACTIVE -> t.status == Status.RUNNING || t.status == Status.QUEUED
        F_UNFINISHED -> t.status != Status.DONE
        F_DONE -> t.status == Status.DONE
        else -> DownloadAdapter.taskCategory(t) == key
    }

    private fun render(tasks: List<DownloadTask>) {
        lastTasks = tasks
        // Jumlah per filter; chip kategori hanya tampil bila ada isinya (atau sedang dipilih)
        filterChips.forEach { (key, chip) ->
            val n = tasks.count { matches(it, key) }
            chip.text = "${filterLabel(key)}  $n"
            if (!key.startsWith("@")) {
                chip.visibility = if (n > 0 || key == filterKey) android.view.View.VISIBLE else android.view.View.GONE
            }
        }
        val shown = tasks.filter { matches(it, filterKey) }
        adapter.submit(shown)
        empty.visibility = if (shown.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        findViewById<android.widget.TextView>(R.id.emptyTitle).setText(
            if (tasks.isEmpty()) R.string.empty_title else R.string.empty_filter_title)
        findViewById<android.widget.TextView>(R.id.emptyHint).setText(
            if (tasks.isEmpty()) R.string.empty_hint else R.string.empty_filter_hint)

        // Ringkasan di bawah judul, seperti bilah status IDM
        val running = tasks.filter { it.status == Status.RUNNING }
        val queued = tasks.count { it.status == Status.QUEUED }
        toolbar.subtitle = when {
            running.isNotEmpty() -> buildString {
                append(tr("${running.size} mengunduh", "${running.size} downloading"))
                val total = running.sumOf { it.speedBps }
                if (total > 0) append(" · ${fmtSpeed(total)}")
                if (queued > 0) append(tr(" · $queued antre", " · $queued queued"))
            }
            queued > 0 -> tr("$queued antre", "$queued queued")
            tasks.isNotEmpty() -> tr("${tasks.size} unduhan", "${tasks.size} downloads")
            else -> null
        }
    }

    private fun filterLabel(key: String) = when (key) {
        F_ALL -> getString(R.string.f_all)
        F_ACTIVE -> getString(R.string.f_active)
        F_UNFINISHED -> getString(R.string.f_unfinished)
        F_DONE -> getString(R.string.f_done)
        else -> categoryLabel(key)
    }

    private fun buildFilters() {
        val keys = listOf(F_ALL, F_ACTIVE, F_UNFINISHED, F_DONE,
            "Video", "Audio", "Arsip", "Dokumen", "Aplikasi", "Gambar", "CitraDisk", "Lainnya")
        keys.forEach { key ->
            val chip = (layoutInflater.inflate(R.layout.chip_filter, filterGroup, false)
                as com.google.android.material.chip.Chip).apply {
                id = android.view.View.generateViewId()
                text = filterLabel(key)
                isChecked = key == filterKey
                setOnCheckedChangeListener { _, checked ->
                    if (checked) { filterKey = key; render(lastTasks); list.scrollToPosition(0) }
                }
            }
            filterChips[key] = chip
            filterGroup.addView(chip)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        filterGroup = findViewById(R.id.filters)
        savedInstanceState?.getString("filter")?.let { filterKey = it }
        buildFilters()

        Repo.ensureLoaded()

        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        adapter = DownloadAdapter(::onItemMain, ::confirmDelete, ::showScheduleDialog, ::showTaskSettingsDialog, ::copyUrl, ::openFolder)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null // daftar disegarkan tiap detik; animasi bikin berkedip
        setupUpdateBanner()

        findViewById<com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton>(R.id.fabAdd)
            .setOnClickListener { showAddDialog(null) }

        handleShareIntent(intent)

        if (Build.VERSION.SDK_INT >= 33) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handleAddUrlIntent(intent)
    }

    // singleTop: intent berikutnya (Tasker/adb/Bagikan) sampai ke sini, bukan ditelan diam-diam
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) setIntent(intent)
        handleShareIntent(intent)
        handleAddUrlIntent(intent)
    }

    /** Share intent: link dibagikan dari browser/aplikasi lain. */
    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let { url ->
            if (url.startsWith("http")) showAddDialog(url)
        }
    }

    /** Intent API: "com.kilatdown.ADD_URL" + extra "url" (bisa multi-baris).
     *  Berguna untuk otomasi (Tasker/adb) tanpa membuka UI — ala command-line IDM. */
    private fun handleAddUrlIntent(intent: Intent?) {
        if (intent?.action != ACTION_ADD_URL) return
        val raw = intent.getStringExtra("url") ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        // Extra opsional "quality": token numerik ("720"), "audio" atau "best"; selain itu = 480p bawaan
        val qExtra = intent.getStringExtra("quality")
            ?.takeIf { it == "audio" || it == KUALITAS_TERBAIK || it.toIntOrNull() != null }
        val schedMs = intent.getStringExtra("schedule_ms")?.toLongOrNull()?.takeIf { it > 0 }
        val added = addUrlsFromText(raw, qExtra, schedMs)
        if (lastBlocked == 0 || added > 0)
            Toast.makeText(this, getString(R.string.toast_added, added), Toast.LENGTH_SHORT).show()
        if (added > 0) DownloadService.start(this)
    }

    /** Jumlah URL yang ditolak penjaga pada pemanggilan addUrlsFromText terakhir. */
    private var lastBlocked = 0

    /** Parse teks multi-baris menjadi task; return jumlah yang ditambahkan. */
    private fun addUrlsFromText(text: String, quality: String? = null, scheduleAt: Long? = null): Int {
        val all = text.lines().map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("magnet:") }
            .distinct()
        // Konten yang dilindungi (Layar Rumah) ditolak sejak awal
        val (blocked, lines) = all.partition { Guard.isBlocked(it) }
        lastBlocked = blocked.size
        if (blocked.isNotEmpty()) Toast.makeText(this, Guard.MESSAGE, Toast.LENGTH_LONG).show()
        if (lines.isEmpty()) return 0
        val activeUrls = synchronized(Repo) { Repo.tasks.toList() }
            .filter { it.status == Status.QUEUED || it.status == Status.RUNNING || it.status == Status.PAUSED }
            .map { it.asal }.toSet()
        var added = 0
        lines.forEach { u ->
            if (u !in activeUrls) {
                Repo.add(DownloadTask(url = u, fileName = "", quality = quality ?: KUALITAS_BAWAAN, scheduleAt = scheduleAt))
                added++
            }
        }
        return added
    }

    companion object {
        const val ACTION_ADD_URL = "com.kilatdown.ADD_URL"
        private const val F_ALL = "@all"
        private const val F_ACTIVE = "@active"
        private const val F_UNFINISHED = "@unfinished"
        private const val F_DONE = "@done"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("filter", filterKey)
    }

    override fun onResume() {
        super.onResume()
        Repo.ensureLoaded()
        Repo.sweepOrphanParts() // bersihkan part yatim tiap kali aplikasi dibuka
        offerClipboardLink()
        refreshUpdateBanner()
        Repo.addListener(refreshListener)
        refreshListener(synchronized(Repo) { Repo.tasks.toList() })
        // Lanjutkan yang tertinggal kalau service mati
        DownloadService.start(this)
    }

    override fun onPause() {
        super.onPause()
        Repo.removeListener(refreshListener)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_ipv4)?.isChecked = Repo.isIpv4Only()
        menu.findItem(R.id.action_light_theme)?.isChecked = Repo.isLightTheme()
        menu.findItem(R.id.action_instagram)?.setTitle(
            if (SesiInstagram.masuk(this)) R.string.menu_instagram_keluar else R.string.menu_instagram_masuk)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_connections -> showConnectionsDialog()
            R.id.action_speed -> showSpeedLimitDialog()
            R.id.action_pause_all -> DownloadService.pauseAll(this)
            R.id.action_resume_all -> DownloadService.resumeAll(this)
            R.id.action_clear_done -> clearDone()
            R.id.action_about -> showAbout()
            R.id.action_instagram -> tanyaInstagram()
            R.id.action_light_theme -> run { Repo.setLightTheme(!Repo.isLightTheme()); Tema.apply() } // layar dibuat ulang otomatis
            R.id.action_ipv4 -> {
                val now = !Repo.isIpv4Only()
                Repo.setIpv4Only(now)
                item.isChecked = now
                Toast.makeText(
                    this,
                    if (now) tr("IPv4 dipaksa — restart app agar berlaku", "IPv4 forced — restart the app to apply")
                    else tr("IPv4 dipaksa dimatikan — restart app", "Forced IPv4 off — restart the app"),
                    Toast.LENGTH_LONG
                ).show()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // ================= Banner pembaruan (versi GitHub) =================

    private lateinit var updateBanner: android.view.View
    private lateinit var updateTitle: android.widget.TextView
    private lateinit var updateNotes: android.widget.TextView
    private lateinit var updateProgress: com.google.android.material.progressindicator.LinearProgressIndicator
    private lateinit var updateNow: com.google.android.material.button.MaterialButton
    private lateinit var updateLater: com.google.android.material.button.MaterialButton
    private var updateOffer: Updater.Info? = null
    private var updateApk: java.io.File? = null
    @Volatile private var updateBusy = false
    /** Penginstal dibuka tanpa izin "sumber tak dikenal": lanjutkan begitu izin diberikan. */
    private var awaitingInstallPermission = false

    private fun launchInstall(apk: java.io.File) {
        awaitingInstallPermission = !packageManager.canRequestPackageInstalls()
        Updater.install(this, apk)
    }

    private fun setupUpdateBanner() {
        updateBanner = findViewById(R.id.updateBanner)
        updateTitle = findViewById(R.id.updateTitle)
        updateNotes = findViewById(R.id.updateNotes)
        updateProgress = findViewById(R.id.updateProgress)
        updateNow = findViewById(R.id.updateNow)
        updateLater = findViewById(R.id.updateLater)
        updateLater.setOnClickListener {
            updateOffer?.let { Updater.dismiss(this, it.version) }
            updateBanner.visibility = android.view.View.GONE
        }
        updateNow.setOnClickListener { onUpdateNow() }
    }

    /** Tampilkan tawaran yang tersimpan, lalu cek GitHub (paling sering sekali sehari). */
    private fun refreshUpdateBanner() {
        if (!BuildConfig.UPDATE_CHECK) return
        if (awaitingInstallPermission && packageManager.canRequestPackageInstalls()) {
            awaitingInstallPermission = false
            updateApk?.takeIf { it.exists() }?.let { Updater.install(this, it) }
        }
        showUpdateOffer(Updater.pendingOffer(this))
        if (!Updater.shouldCheck(this)) return
        Thread {
            runCatching { Updater.check(this) }
            runOnUiThread { if (!isFinishing) showUpdateOffer(Updater.pendingOffer(this)) }
        }.start()
    }

    private fun showUpdateOffer(info: Updater.Info?) {
        if (updateBusy) return
        updateOffer = info
        if (info == null) { updateBanner.visibility = android.view.View.GONE; return }
        updateTitle.text = getString(R.string.update_title, info.version)
        updateNotes.text = info.notes
        updateNotes.visibility = if (info.notes.isBlank()) android.view.View.GONE else android.view.View.VISIBLE
        updateProgress.visibility = android.view.View.GONE
        updateNow.isEnabled = true
        updateNow.setText(if (updateApk != null) R.string.update_ready else R.string.update_now)
        updateLater.visibility = android.view.View.VISIBLE
        updateBanner.visibility = android.view.View.VISIBLE
    }

    private fun onUpdateNow() {
        val info = updateOffer ?: return
        updateApk?.takeIf { it.exists() }?.let { launchInstall(it); return }
        updateBusy = true
        updateNow.isEnabled = false
        updateLater.visibility = android.view.View.GONE
        updateProgress.visibility = android.view.View.VISIBLE
        updateProgress.setProgressCompat(0, false)
        updateNow.text = getString(R.string.update_downloading, 0)
        Thread {
            var lastPct = -1
            val result = runCatching {
                Updater.download(this, info) { done, total ->
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    if (pct != lastPct) {
                        lastPct = pct
                        runOnUiThread {
                            updateProgress.setProgressCompat(pct * 10, true)
                            updateNow.text = getString(R.string.update_downloading, pct)
                        }
                    }
                }
            }
            runOnUiThread {
                updateBusy = false
                updateNow.isEnabled = true
                updateLater.visibility = android.view.View.VISIBLE
                result.onSuccess { apk ->
                    updateApk = apk
                    updateProgress.visibility = android.view.View.GONE
                    updateNow.setText(R.string.update_ready)
                    launchInstall(apk)
                }.onFailure { e ->
                    updateProgress.visibility = android.view.View.GONE
                    updateNow.setText(R.string.update_retry)
                    Toast.makeText(this, tr("Gagal mengunduh pembaruan: ", "Could not download the update: ") + e.message, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun clearDone() {
        val done = synchronized(Repo) { Repo.tasks.filter { it.status == Status.DONE } }
        if (done.isEmpty()) {
            Toast.makeText(this, tr("Belum ada unduhan yang selesai", "No finished downloads yet"), Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(tr("Bersihkan ${done.size} unduhan selesai?", "Clear ${done.size} finished downloads?"))
            .setMessage(R.string.del_msg_done)
            .setPositiveButton("Bersihkan") { _, _ -> done.forEach { Repo.remove(it.id) } }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showAbout() {
        val ver = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        MaterialAlertDialogBuilder(this)
            .setTitle("KilatDown $ver")
            .setMessage(
                tr("Pengunduh cepat untuk Android, lahir dari membedah Internet Download Manager.\n\n",
                    "A fast download manager for Android, born from taking Internet Download Manager apart.\n\n") +
                "Seaghost Creative · Reverse Engineering Lab #001\n" +
                "Made in silence, loud in use.\n\n" +
                "© 2026 Seaghost Creative\n" +
                tr("Perangkat lunak bebas, GPL-3.0-or-later dengan syarat tambahan (lihat NOTICE).\n" +
                    "Memakai NewPipeExtractor (GPL-3.0).\n\n",
                    "Free software, GPL-3.0-or-later with additional terms (see NOTICE).\n" +
                    "Uses NewPipeExtractor (GPL-3.0).\n\n") +
                "github.com/seaghost80/kilatdown"
            )
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun confirmDelete(t: DownloadTask) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.del_title)
            .setMessage(
                DownloadAdapter.displayName(t) + "\n\n" +
                getString(if (t.status == Status.DONE) R.string.del_msg_done else R.string.del_msg_partial)
            )
            .setPositiveButton(R.string.act_delete) { _, _ -> onItemDelete(t) }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private val loginInstagram = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { hasil ->
        if (hasil.resultCode != RESULT_OK) return@registerForActivityResult
        Toast.makeText(this, tr("Instagram sudah masuk", "Logged in to Instagram"), Toast.LENGTH_SHORT).show()
        // unduhan Instagram yang tadi ditolak langsung dicoba lagi dengan sesi baru
        val ulang = synchronized(Repo) { Repo.tasks.toList() }
            .filter { it.status == Status.ERROR && InstagramBridge.isInstagramUrl(it.asal) }
        ulang.forEach { it.status = Status.QUEUED; it.userPaused = false; it.error = null }
        if (ulang.isNotEmpty()) { Repo.touch(force = true); DownloadService.start(this) }
    }

    private fun tanyaInstagram() {
        val sudah = SesiInstagram.masuk(this)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(if (sudah) R.string.menu_instagram_keluar else R.string.menu_instagram_masuk)
            .setMessage(if (sudah) tr("Sesi Instagram dihapus dari KilatDown.", "The Instagram session is removed from KilatDown.")
                else tr("Untuk postingan yang hanya terbuka sesudah login, misalnya yang dibatasi usia.\n\n" +
                    "Kamu login di halaman Instagram asli. KilatDown tidak membaca sandimu; sesinya hanya disimpan di HP ini.\n\n" +
                    "Risiko: Instagram bisa membatasi akun yang dipakai untuk mengunduh. Sebaiknya jangan pakai akun utama.",
                    "For posts that only open after logging in, such as age-limited ones.\n\n" +
                    "You log in on Instagram's own page. KilatDown does not read your password; the session stays on this phone.\n\n" +
                    "Risk: Instagram may restrict accounts used for downloading. Better not use your main account."))
            .setPositiveButton(if (sudah) tr("Keluar", "Log out") else tr("Lanjut", "Continue")) { _, _ ->
                if (sudah) SesiInstagram.keluar(this)
                else loginInstagram.launch(Intent(this, LoginInstagramActivity::class.java))
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun copyUrl(t: DownloadTask) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("url", t.asal))
        offeredClipboardUrls.add(t.asal) // jangan ditawarkan balik saat app dibuka lagi
        Toast.makeText(this, tr("URL disalin", "URL copied"), Toast.LENGTH_SHORT).show()
    }

    private fun showAddDialog(prefillUrl: String?) {
        val view = layoutInflater.inflate(R.layout.dialog_add, null)
        val editUrl = view.findViewById<EditText>(R.id.editUrl)
        if (prefillUrl != null) editUrl.setText(prefillUrl)
        val spinQ = view.findViewById<Spinner>(R.id.spinQuality)
        val qLabels = arrayOf(
            tr("Terbaik (bisa 4K, berkas besar)", "Best (may be 4K, large file)"), "2160p", "1440p", "1080p", "720p", "480p", "360p",
            tr("Audio saja", "Audio only")
        )
        spinQ.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, qLabels
        )
        spinQ.setSelection(5) // bawaan 480p
        // Tombol "Tambah URL" di bawah disembunyikan selama dialog terbuka: dulu terlihat aktif
        // di bawah dialog, salah pencet = dialog tertutup & URL yang ditempel hilang
        val fab = findViewById<com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton>(R.id.fabAdd)
        fab.hide()
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.add_title)
            .setView(view)
            .setOnDismissListener { fab.show() }
            .setPositiveButton(R.string.btn_add) { _, _ ->
                // Batch: satu URL per baris; lewati yang duplikat masih aktif
                val qTok = when (spinQ.selectedItemPosition) {
                    1 -> "2160"; 2 -> "1440"; 3 -> "1080"; 4 -> "720"
                    5 -> "480"; 6 -> "360"; 7 -> "audio"; else -> KUALITAS_TERBAIK
                }
                val added = addUrlsFromText(editUrl.text.toString(), qTok)
                if (added == 0) {
                    if (lastBlocked == 0) Toast.makeText(this, R.string.err_bad_url, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, getString(R.string.toast_added, added), Toast.LENGTH_SHORT).show()
                DownloadService.start(this)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .create()
        dlg.setCanceledOnTouchOutside(false) // ketuk di luar tak membuang URL yang sudah ditempel
        view.findViewById<android.view.View>(R.id.btnTorrent).setOnClickListener {
            dlg.dismiss()
            pilihTorrentLauncher.launch(arrayOf("*/*"))
        }
        dlg.show()
    }

    /** Salin berkas .torrent hasil SAF ke workDir/torrents lalu jadikan task unduhan.
     *  Engine membaca path lokal; verifikasi metainfo terjadi di mesin (pesan jujur
     *  bila berkas bukan .torrent sahih). */
    private fun terimaBerkasTorrent(uri: Uri) {
        try {
            val dir = java.io.File(filesDir, "torrents").apply { mkdirs() }
            val target = java.io.File(dir, "t_${java.util.UUID.randomUUID()}.torrent")
            val input = contentResolver.openInputStream(uri)
                ?: throw RuntimeException(tr("berkas tidak bisa dibaca", "file cannot be read"))
            input.use { ins ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > 16 * 1024 * 1024) throw RuntimeException("berkas terlalu besar (>16 MB)")
                        out.write(buf, 0, n)
                    }
                }
            }
            Repo.add(DownloadTask(url = target.absolutePath, fileName = ""))
            Toast.makeText(this, tr("Torrent ditambahkan — mulai mengunduh", "Torrent added — starting download"), Toast.LENGTH_SHORT).show()
            DownloadService.start(this)
        } catch (e: Exception) {
            Toast.makeText(this, tr("Gagal menyalin berkas torrent: ", "Could not copy the torrent file: ") + e.message, Toast.LENGTH_LONG).show()
        }
    }

    /** Dialog jadwal per-task: tanggal+waktu mulai otomatis; netral = hapus jadwal. */
    private fun showScheduleDialog(t: DownloadTask) {
        val fmtD = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault())
        val fmtT = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        val base = t.scheduleAt?.let { java.util.Date(it) } ?: java.util.Date(System.currentTimeMillis() + 3_600_000)
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 24, 40, 8)
        }
        val lbl = android.widget.TextView(this).apply { text = "Mulai unduh otomatis pada:" }
        val edDate = android.widget.EditText(this).apply {
            hint = tr("Tanggal dd/MM/yyyy", "Date dd/MM/yyyy"); setText(fmtD.format(base))
            inputType = android.text.InputType.TYPE_CLASS_DATETIME or
                android.text.InputType.TYPE_DATETIME_VARIATION_DATE
        }
        val edTime = android.widget.EditText(this).apply {
            hint = tr("Waktu HH:mm", "Time HH:mm"); setText(fmtT.format(base))
            inputType = android.text.InputType.TYPE_CLASS_DATETIME or
                android.text.InputType.TYPE_DATETIME_VARIATION_TIME
        }
        box.addView(lbl); box.addView(edDate); box.addView(edTime)
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(tr("Jadwal", "Schedule") + " • ${t.fileName.ifBlank { t.url.take(40) }}")
            .setView(box)
            .setNeutralButton(tr("Hapus jadwal", "Remove schedule")) { _, _ ->
                t.scheduleAt = null
                Repo.touch(force = true)
                DownloadService.start(this)
                Toast.makeText(this, tr("Jadwal dihapus", "Schedule removed"), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val d = runCatching { fmtD.parse(edDate.text.toString()) }.getOrNull()
                val tm = runCatching { fmtT.parse(edTime.text.toString()) }.getOrNull()
                if (d == null || tm == null) {
                    Toast.makeText(this, tr("Format tanggal/waktu tidak valid", "Invalid date/time format"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val cal = java.util.Calendar.getInstance()
                cal.time = d
                cal.set(java.util.Calendar.HOUR_OF_DAY, tm.hours)
                cal.set(java.util.Calendar.MINUTE, tm.minutes)
                cal.set(java.util.Calendar.SECOND, 0)
                val ms = cal.timeInMillis
                t.scheduleAt = if (ms > System.currentTimeMillis()) ms else null
                if (t.scheduleAt != null) {
                    t.status = Status.QUEUED
                    t.userPaused = false
                }
                Repo.touch(force = true)
                DownloadService.start(this)
                Toast.makeText(
                    this,
                    if (t.scheduleAt != null) tr("Terjadwal", "Scheduled") else tr("Waktu sudah lewat — tanpa jadwal", "That time has passed — not scheduled"),
                    Toast.LENGTH_SHORT
                ).show()
                dlg.dismiss()
            }
        }
        // Tombol positif perlu teks dulu agar muncul
        dlg.setButton(android.content.DialogInterface.BUTTON_POSITIVE, "Jadwalkan") { _, _ -> }
        dlg.show()
    }

    /** Dialog detail task: sha256 + header/UA kustom + aturan berulang (long-press item). */
    private fun showTaskSettingsDialog(t: DownloadTask) {
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 24, 40, 8)
        }
        fun label(s: String) = android.widget.TextView(this).apply { text = s; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        box.addView(label(tr("SHA256 hasil", "Result SHA256")))
        box.addView(android.widget.TextView(this).apply {
            text = t.sha256 ?: tr("(belum tersedia — dihitung setelah selesai)", "(not available yet — computed when finished)")
            setTextIsSelectable(true)
        })
        val edHeaders = android.widget.EditText(this).apply {
            hint = "Header opsional, satu per baris. Contoh:\nCookie: sesi=abc123\nReferer: https://contoh.com/"
            minLines = 3; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(t.headers ?: "")
        }
        val edUa = android.widget.EditText(this).apply {
            hint = tr("User-Agent kustom (kosong = bawaan engine)", "Custom User-Agent (empty = engine default)"); setText(t.userAgent ?: "")
        }
        val edRepeat = android.widget.EditText(this).apply {
            hint = tr("Ulang: \"D 07:30\" harian atau \"W1 07:30\" mingguan (1=Sen..7=Min); kosong = tanpa ulang",
                "Repeat: \"D 07:30\" daily or \"W1 07:30\" weekly (1=Mon..7=Sun); empty = no repeat")
            setText(t.repeatRule ?: "")
        }
        box.addView(label("Header / Cookie")); box.addView(edHeaders)
        box.addView(label("User-Agent")); box.addView(edUa)
        box.addView(label(tr("Pengulangan otomatis", "Automatic repeat"))); box.addView(edRepeat)
        MaterialAlertDialogBuilder(this)
            .setTitle(tr("Detail", "Details") + " • ${t.fileName.ifBlank { t.url.take(40) }}")
            .setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                t.headers = edHeaders.text.toString().ifBlank { null }
                t.userAgent = edUa.text.toString().ifBlank { null }
                val ruleIn = edRepeat.text.toString().trim()
                val ok = ruleIn.isEmpty() ||
                    Regex("^([DW])\\s*(\\d)?\\s+\\d{1,2}:\\d{2}$").matches(ruleIn)
                if (!ok) {
                    Toast.makeText(this, tr("Format ulang tidak valid", "Invalid repeat format"), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                t.repeatRule = ruleIn.ifBlank { null }
                if (ruleIn.isBlank()) t.nextRepeatAt = null
                Repo.touch(force = true)
                if (ruleIn.isNotBlank()) DownloadService.start(this) // hitung & pasang alarm berikutnya
                Toast.makeText(this, "Tersimpan", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton(tr("Salin SHA256", "Copy SHA256")) { _, _ ->
                val h = t.sha256
                if (h.isNullOrBlank()) {
                    Toast.makeText(this, tr("Belum ada hash untuk disalin", "No hash to copy yet"), Toast.LENGTH_SHORT).show()
                } else {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("sha256", h))
                    Toast.makeText(this, "SHA256 disalin", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    /** Tawarkan link dari clipboard saat app dibuka (sekali per URL per sesi proses). */
    private val offeredClipboardUrls = mutableSetOf<String>()

    private fun offerClipboardLink() {
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = cm.primaryClip ?: return
            if (clip.itemCount <= 0) return
            val txt = clip.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: return
            if (!Regex("^https?://\\S+$").matches(txt)) return
            if (Guard.isBlocked(txt)) return // jangan tawarkan konten yang dilindungi
            if (txt in offeredClipboardUrls) return
            offeredClipboardUrls.add(txt)
            MaterialAlertDialogBuilder(this)
                .setTitle(tr("Tambah link dari clipboard?", "Add the link from the clipboard?"))
                .setMessage(txt.take(140))
                .setPositiveButton(R.string.btn_add) { _, _ ->
                    val n = addUrlsFromText(txt, null)
                    if (n > 0) DownloadService.start(this)
                }
                .setNegativeButton(R.string.btn_cancel, null)
                .show()
        } catch (_: Exception) { /* clipboard read gagal = diabaikan diam-diam */ }
    }

    private fun showSpeedLimitDialog() {
        val labels = arrayOf("Bebas", "512 KB/s", "1 MB/s", "2 MB/s", "5 MB/s")
        val values = intArrayOf(0, 512, 1024, 2048, 5120)
        val current = Repo.getSpeedLimitKbps()
        var sel = values.indexOf(current).let { if (it >= 0) it else 0 }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_speed)
            .setSingleChoiceItems(labels, sel) { _, which -> sel = which }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                Repo.setSpeedLimitKbps(values[sel])
                Toast.makeText(this, R.string.toast_limit_applied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showConnectionsDialog() {
        val opts = arrayOf("1", "2", "4", "8", "16")
        val current = Repo.getMaxConn().coerceAtMost(16)
        var sel = opts.indexOfLast { it.toInt() <= current }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_connections)
            .setSingleChoiceItems(opts, sel) { _, which -> sel = which }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                Repo.setMaxConn(opts[sel].toInt())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun onItemMain(t: DownloadTask) {
        when (t.status) {
            Status.RUNNING -> {
                t.userPaused = true                  // jeda eksplisit: jangan auto-resume nanti
                Engine.stop(t.id, paused = true)
                Repo.touch(force = true)
            }
            Status.DONE -> openSaved(t)
            else -> {                              // QUEUED / PAUSED / ERROR / CANCELED -> mulai/resume
                t.status = Status.QUEUED
                t.userPaused = false
                Repo.touch(force = true)
                DownloadService.start(this)
            }
        }
    }

    private fun onItemDelete(t: DownloadTask) {
        Engine.cancel(t.id)
        t.partFile().delete()
        Repo.remove(t.id)
    }

    /** Buka folder kategori berkas (Download/KilatDown/<kategori>) di app File; cadangan: daftar Unduhan sistem. */
    private fun openFolder(t: DownloadTask) {
        val cat = categoryFor(t.fileName)
        val uri = android.provider.DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:Download/KilatDown/$cat")
        val coba = listOf(
            // tanpa FLAG_GRANT_READ_URI_PERMISSION: URI milik penyedia penyimpanan, bukan app ini (SecurityException)
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, android.provider.DocumentsContract.Document.MIME_TYPE_DIR),
            Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
        )
        for (i in coba) {
            try { startActivity(i); return } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
        }
        Toast.makeText(this, tr("Buka app File: ", "Open the Files app: ") + "Download/KilatDown/$cat", Toast.LENGTH_LONG).show()
    }

    @Suppress("DEPRECATION")
    private fun openSaved(t: DownloadTask) {
        val path = t.savedPath ?: return
        // torrent multi-file: savedPath = jalur relatif folder MediaStore (bukan satu berkas)
        if (!path.startsWith("content://") && !java.io.File(path).exists()) {
            Toast.makeText(this, tr("Tersimpan di folder ", "Saved in the folder ") + path, Toast.LENGTH_LONG).show()
            return
        }
        val asli = if (path.startsWith("content://")) Uri.parse(path)
        else Uri.fromFile(java.io.File(path))
        // jenis yang benar-benar tercatat di MediaStore lebih dipercaya daripada tebakan dari nama
        val mime = runCatching { contentResolver.getType(asli) }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: Engine.guessMime(t.fileName)
        // Laporan pengguna 21 Des (HP OPPO): pemutar terbuka tapi GAGAL memutar video YouTube, padahal dari folder bisa.
        // Sebagian pemutar bawaan tak sanggup membaca URI koleksi Unduhan (content://media/…/downloads/ID);
        // ID yang sama berlaku di koleksi Video/Audio/Gambar MediaStore -> coba URI itu dulu, lalu URI asli.
        val calon = listOfNotNull(mediaUri(asli, mime), asli).distinct()
        for (uri in calon) {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            } catch (_: android.os.FileUriExposedException) {
            }
        }
        Toast.makeText(this, tr("Tidak ada aplikasi untuk membuka file ini", "No app can open this file"), Toast.LENGTH_SHORT).show()
    }

    /** URI koleksi media (Video/Audio/Gambar) untuk entri koleksi Unduhan MediaStore; null bila tak berlaku. */
    private fun mediaUri(uri: Uri, mime: String): Uri? {
        if (uri.scheme != "content" || uri.authority != android.provider.MediaStore.AUTHORITY) return null
        if (!uri.pathSegments.contains("downloads")) return null
        val id = runCatching { android.content.ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0 } ?: return null
        val koleksi = when {
            mime.startsWith("video/") -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("audio/") -> android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("image/") -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else -> return null
        }
        val u = android.content.ContentUris.withAppendedId(koleksi, id)
        // pastikan entri itu memang terlihat di koleksi tsb (media_type cocok)
        val ada = runCatching { contentResolver.query(u, arrayOf(android.provider.BaseColumns._ID), null, null, null)?.use { it.count > 0 } }
            .getOrNull() == true
        return if (ada) u else null
    }
}
