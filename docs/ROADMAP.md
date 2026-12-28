# Roadmap KilatDown — status per 2026-12-20

## v0.1 (terrilis, teruji emulator)
Segmentasi paralel 1–16 koneksi · resume per segmen + validasi ETag/Last-Modified · verifikasi ukuran akhir wajib · retry backoff · foreground service dataSync + wake lock · notifikasi progres · share-intent · persisten antar-restart · paksa IPv4.

## v0.2 (build ini) — SEMUA TERUJI di emulator Android 34
1. **Mesin chunk dinamis (work-stealing)** menggantikan segmen statis: grid chunk ±(total/(koneksi×6)), pekerja mana pun mengambil kerja; watchdog stall serahkan chunk ke koneksi sehat (max 3 requeue); overlap write idempotent.
2. **Bandwidth limiter** global (token bucket, preset Bebas/512KB/1/2/5 MB/s, berlaku live).
3. **Jeda semua / Lanjutkan semua** (menu + dialog kendali).
4. **Kategori otomatis**: folder `Download/KilatDown/{Video,Audio,Arsip,Aplikasi,Dokumen,Gambar,CitraDisk,Lainnya}` via MediaStore RELATIVE_PATH.
5. **Batch import**: satu URL per baris di dialog tambah + intent API `com.kilatdown.ADD_URL` extra `url` (otomasi/Tasker/adb, ala `/d` IDM).
6. **Perbaikan bug kritis**: kontrak startForeground (app dulu force-close saat dibuka tanpa task); race hand-off worker (chunk selesai tak ditandai finished → finalize macet); ticker spin pasca-interrupt; jeda eksplisit dihormati lintas restart (`userPaused` persisten) sementara crash/reboot auto-resume.

### Matriks uji v0.2 (emulator API 34, headless)
| Uji | Hasil |
|---|---|
| Launch tanpa task & dengan task | ✔ tanpa FATAL |
| Unduh 10 MB (OVH) & 200 MB (server lokal ber-Range) | ✔ DONE, SHA-256 identik sumber |
| Jeda via tombol → restart proses | ✔ tetap PAUSED, progres beku |
| Lanjut setelah jeda | ✔ lanjut dari offset, selesai utuh |
| Force-stop saat unduh → buka app | ✔ auto-resume → DONE |
| Kategori folder | ✔ `Download/KilatDown/Lainnya/` |
| Intent ADD_URL multi-baris | ✔ |
| Popup overflow & dialog list di emulator headless | ⚠ node ada tapi tak ter-render (artefak GPU software); pakai komponen Material standar — perlu konfirmasi perangkat asli |

## v0.3a "Mode Video" (build ini) — teruji emulator API 34
- **Downloader HLS/m3u8 generik**: master→varian BANDWIDTH tertinggi, segmen paralel ke offset kumulatif, dukung `#EXT-X-BYTERANGE` (termasuk tanpa @offset) & `#EXT-X-MAP` (fMP4), toleran `#EXT-X-MEDIA`/subtitle, tolak DRM (`EXT-X-KEY != NONE`) dengan pesan jelas.
  - Uji: BipBop gear4 → 410.529.020 B DONE ~80 dtk; sync 0x47 di awal, akhir, dan batas internal (~100 MB) terhitung dari playlist → perakitan utuh.
  - Batas jujur: pause/resume HLS = mulai ulang (URL segmen berrotasi); belum remux (keluar .ts/.mp4 mentah, playable di VLC dsb.).
- **YouTube ekstraksi ringan**: parse `ytInitialPlayerResponse` (brace-scan aman) → pilih progresif MP4 tertinggi + judul video sebagai nama file; cookie consent UE.
  - Hasil uji nyata: video modern menyajikan adaptive bertanda tangan → app memberi pesan jujur & task ERROR terdokumentasi (bukan crash/diam). Progresif tanpa tanda tangan (jarang, video lama tertentu) akan langsung jalan via mesin chunk.
- **Regresi**: jalur chunk biasa tetap hijau (MP4 991 KB → folder Video).
- Bug perbaikan siklus ini: parser BYTERANGE (dulu total ngaco 74 GB & macet), smart-cast mapUrl, sisa referensi allUrls, deteksi short-read segmen, progres transien HLS terlihat di UI.

## v0.3b "YouTube penuh" (build ini) — teruji emulator API 34
- **NewPipeExtractor v0.27.2** (artifact JitPack, **GPL-3.0-or-later**, tanpa modifikasi; kewajiban: bila APK dibagikan ke orang lain, sertakan sumber — pemakaian pribadi aman) via `YouTubeBridge.kt` (Downloader HttpURLConnection custom; init sekali via `NewPipe.init`).
- Alur task YouTube: stream muxed langsung → manifest HLS (masuk mesin HLS v0.3a) → video-only+audio-only terpisah di-mux (`Mux.kt`, MediaMuxer MP4→fallback WebM, tanpa ffmpeg).
- **Pairing kontainer data-driven**: keluarga mime NewPipe (`format.mimeType`) memaksa audio sederasi video (mp4↔mp4, webm↔webm) — cross-container (avc+opus) ditolak MediaMuxer.
- **Validasi hasil mux**: rasio ukuran output vs jumlah byte sampel masuk (<0.75 = tracks kosong/csd hilang → gagal). Fallback jujur: **simpan video & audio terpisah** (+catatan di field error task) supaya user selalu dapat media yang playable, bukan file rusak.
- Batas perangkat saat ini: pada stack emulator API34, mux avc+aac menghasilkan trak video tanpa entri sampel (csd tidak terbawa MediaExtractor→MediaMuxer); fallback menyelamatkan UX. Perbaikan single-file: suntikkan csd manual ke format sebelum addTrack, atau transcode MediaCodec (berumur lebih lama).
- Toolchain consequence: KGP 2.5 ⇒ Gradle ≥8.14 & AGP ≥8.8.2 (`~/tools/gradle-8.14`); minSdk 26→33 (syarat README NewPipeExtractor tanpa desugar_jdk_libs_nio).
- Regresi tetap hijau: chunk biasa, HLS, jeda/lanjut, kategori.

## v0.4 "Kualitas & rapianama" — teruji emulator API 34
- **Pilihan kualitas** saat tambah task: spinner Otomatis/2160p/…/360p/**Audio saja**; token tersimpan per-task (`quality`) & bisa lewat intent extra `--es quality`. Menerap ke seleksi stream YouTube (cap resolusi; fallback terendah bila tak ada yang memenuhi), varian master HLS (RESOLUTION<=cap), dan mode audio-only (single stream, ekstensi .m4a/.webm dari mime nyata). Bukti e2e: quality=240 → nama "Me at the zoo [240 p]" + totalSize berubah sesuai stream terpilih, DONE.
- **Tag kualitas di nama file** ("[720p]", "[audio]") sekaligus mengurangi tumbukan duplikat antarkualitas.
- Regresi: chunk biasa, HLS cap-null, merge-fallback terpisah, sweep yatim, stall-note semuanya hijau.

## v0.5 "Scheduler & diagnostik mux" — teruji emulator API 34
- **Scheduler per-task**: tombol "Jadwal" di item + dialog tanggal/waktu (preset now+1j) atau intent extra `--es schedule_ms`; task stay QUEUED sampai waktu tiba lalu service tick (15 dtk) mengeksekusi otomatis; `BootReceiver` (BOOT_COMPLETED/QUICKBOOT) membangunkan service pasca-reboot; meta item menampilkan "• jadwal dd/MM HH:mm"; "Hapus jadwal" via netral dialog. Bukti e2e: jadual +45 dtk → tetap QUEUED sebelum waktu → jalan sendiri → DONE + file tersimpan.
- **Diagnostik merge YouTube** (fakta untuk v0.3c): format sumber punya csd-0 lengkap (avcC/esds), semua sampel terbaca & tertulis, namun moov output HANYA berisi trak audio — stagefright MediaMuxer stack ini menghilangkan trak video; urutan pump tidak berpengaruh. Fallback terpisah tetap aktif & jujur.
- Regresi hijau: kualitas, audio-only, chunk biasa, HLS cap, pause/resume, sweep yatim, stall-note.

## v0.3c "Merge satu file utuh" — teruji emulator API 34
- **Mp4Merger manual** (tanpa MediaMuxer/media Codec): mode progresif (offset stco/co64 digeser per mdat) & **mode CMAF/fMP4** (pasangan moof+mdat disalin apa adanya; `tfhd.track_ID` dipetakan ke id baru 1/2; trex & tkhd ditengah; ukuran box moov dikoreksi = payload+8). Validasi pasca-gabung: MediaExtractor harus melihat trak video & audio + rasio ukuran ≥0.75; gagal → fallback terpisah yang jujur seperti sebelumnya.
- Bukti e2e: task YouTube → DONE dengan SATU file "…mp4" 631 KB tanpa error; bongkar box menunjukkan ftyp+moov gabungan+5 pasangan fragmen benar.
- Bug ikut beres: dedup tidak memblokir ulang task ERROR; retry koneksi (extractor & probe) 3× menghadapi reject IPv6/DC; default preferensi IPv4-first toggleable.

## v0.6 "Lengkap sehari-hari" — teruji emulator API 34
- **Header/Cookie & User-Agent kustom per-task** (dialog detail long-press): terbukti end-to-end via server echo (Cookie/X-Test/UA kustom sampai ke request chunk & probe).
- **SHA256 hasil otomatis** pasca-DONE, tampil+button salin di dialog detail; tersimpan persisten.
- **Rip playlist YouTube**: URL playlist dipecah jadi task per-video (judul ternodamasi, kualitas/header diwarisi); bukti e2e "Rip playlist: 3 task masuk antrian". Channel/handle: belum (API tab extractor dalam — backlog).
- **Jadwal berulang** harian/mingguan ("D 07:30" / "W1 07:30"): alarm inexact + boot receiver; task penerus lahir otomatis & diantrekan; bukti e2e penerus DONE & next maju +24 jam.
- **IPv4-pin per-soket** (SSLSocketFactory + refleksi setPeerHost utk SNI/sertifikat): fixing timeout IPv6 yang bikin task ERROR acak di jaringan DC/seluler; preferensi sistem terlalu lambat di Android (stack Inet terinisialisasi pre-fork).
- **Clipboard auto-offer** saat app dibuka (sekali per URL per sesi) — code-review only (dialog tak terlihat di headless).
- Guard ukuran merge dua arah (0.75×–sumber+8MB) cegah salinan liar lolos validasi.
- Bug ikut beres: ConcurrentModificationException (modifikasi Repo.tasks saat forEach → kumpulkan dulu lalu insert); start() repeat-only pakai plain startService tanpa notif ongoing.

## v0.6.1 "Tampilan ala IDM" — teruji emulator API 34
- **Antarmuka disusun ulang**: toolbar berwarna merek dengan tombol Lanjutkan/Jeda semua + menu ⋮ (Batas kecepatan, Jumlah koneksi, Paksa IPv4 bercentang, Bersihkan yang selesai, Tentang); ringkasan "n mengunduh · kecepatan total" di subjudul.
- **Filter kategori** berupa chip dengan jumlah (Semua/Berjalan/Belum selesai/Selesai + kategori yang berisi); link YouTube/HLS tanpa nama ikut kategori Video.
- **Baris unduhan** datar ala daftar IDM: ikon ekstensi berwarna per kategori, ukuran · persen, kecepatan · sisa waktu, bilah progres tipis, status berwarna; satu tombol aksi + menu ⋮ per item (Jadwalkan, Properti, Salin URL, Hapus dengan konfirmasi). Ketuk baris: selesai = buka berkas, lainnya = properti.
- **Logo baru "Panah Neon"** (ikon adaptif + monokrom + ikon notifikasi).
- **Penjaga konten** (`Guard.kt`): Layar Rumah ditolak lewat domain, pola alamat stream, dan sidik jari jawaban 401 "perlu PIN"; dicek saat tambah, saat mulai, dan pada URL akhir sesudah redirect. Bukti e2e: domain & pola alamat ditolak saat tambah, sidik jari 401 dari server asli → task ERROR dengan pesan pelindung, URL kontrol tetap DONE.
- Bug ikut beres: **judul menu kosong** (atribut `title`/`showAsAction` tanpa namespace — inilah sebab "popup overflow tak ter-render" di v0.2, bukan artefak GPU); **intent ADD_URL beruntun hilang diam-diam** (Android menganggap intent sama → hanya bawa task ke depan) dan layar bertumpuk → `launchMode="singleTop"` + `onNewIntent` menangani ADD_URL & Bagikan.

- **Rilis bertanda tangan**: keystore Seaghost Creative (RSA 4096, s/d 2054; kunci yang sama akan dipakai untuk Play), nama paket `com.seaghostcreative.kilatdown` (debug: `.debug`, bisa berdampingan). R8 + shrink resources: APK 16 MB → 4,3 MB; aturan keep NewPipe/Rhino terbukti: ekstraksi YouTube di build rilis tetap jalan.
- **Lisensi**: GPL-3.0-or-later + syarat tambahan pasal 7 di `NOTICE` (kredit wajib di layar Tentang, tandai versi ubahan, nama/logo tidak dilisensikan); kepala SPDX + hak cipta di tiap berkas kode.

## v0.6.2 "Banner pembaruan & tema logo" — teruji emulator API 34
- **Banner pembaruan** (`Updater.kt`): cek GitHub Releases paling sering sekali sehari (daftar rilis, karena `releases/latest` melewatkan pre-release), banner "KilatDown X tersedia" + ringkasan 3 butir catatan rilis, tombol Nanti (versi itu tak ditawarkan lagi) / Perbarui (unduh ke cache, cek ukuran, serahkan ke penginstal via FileProvider). Bila izin "sumber tak dikenal" baru diberikan, pemasangan dilanjutkan otomatis saat kembali ke app. Saklar `BuildConfig.UPDATE_CHECK` (versi Play wajib false). Bukti e2e: build uji 0.6.0 → banner menawarkan 0.6.1 dari GitHub → unduh → izin → Update → terpasang versionCode 7.
- **Tema mengikuti logo**: navy + hijau neon; rona ungu bawaan Material 3 dibuang dari permukaan, menu, dan dialog. Kontras diukur WCAG (teks hijau di baris putih 5,4:1; tombol 10,7:1 terang / 9,1:1 gelap). Latar daftar abu, baris berupa lembaran terpisah.
- Petunjuk kolom header di dialog Properti tidak lagi tampil "***".

## v0.6.3 "Tema gelap bawaan" — teruji emulator API 34
- Tema gelap jadi bawaan, tidak lagi mengikuti sistem; "Tema terang" bercentang di menu ⋮, tersimpan (`Repo.isLightTheme`). Bukti: sistem mode terang → app tetap gelap; centang → terang; lepas → gelap.

## v0.6.4 "Hitungan pemakai"
- Hitungan pemakai anonim: sekali sehari (ikut jadwal cek pembaruan) `GET aplikasi.seaghostcreative.com/unduh/kilatdown-versi.json?v=<versionCode>&id=<32 heksa acak per pemasangan>`. Tanpa data pribadi; ikut saklar `UPDATE_CHECK`. Dibaca di halaman admin pusat aplikasi (tabel `pakai`, app `kilatdown`).
- Tersedia juga di aplikasi.seaghostcreative.com.
- Perbaikan: ukuran unduhan ("20.6 MB / 336.0 MB") terpotong oleh teks kecepatan saat berjalan; kecepatan dan sisa waktu kini di baris status ("Mengunduh · 1.3 MB/s · sisa 3:10"), ukuran selalu utuh.

## Desktop 0.7.0 "Windows & Linux" (20 Des 2026)
- **Mesin dipecah jadi modul `core`** (JVM murni): `Engine`, HLS, `YouTubeBridge`, `Mp4Merger`, `Guard`, `Model`, `Repo` kini dipakai Android (`:app`) dan desktop (`:desktop`). Bagian yang beda per OS lewat antarmuka `Platform` (`AndroidPlatform`: MediaStore/SharedPreferences/MediaMuxer; `DesktopPlatform`: folder Unduhan/berkas .properties/ffmpeg opsional).
- **Aplikasi desktop** (Compose Multiplatform): tampilan navy+neon ala Android (chip filter, baris berikon, progres, kecepatan · sisa waktu), dialog Tambah (multi-URL + kualitas, papan klip otomatis terisi), tawaran tautan papan klip saat jendela difokus, Properti (jadwal, ulang harian/mingguan, header, User-Agent), menu (lanjut/jeda semua, batas kecepatan, koneksi, folder unduhan, tema terang, IPv4, bersihkan, Tentang), ikon tray + notifikasi selesai/gagal, tutup jendela saat mengunduh = tetap jalan di tray. `KilatDown <url>` dari baris perintah menambah unduhan. Banner pembaruan dari rilis GitHub bertag `desktop-v…` (membuka unduhan di peramban; tanpa hitungan pemakai).
- YouTube di desktop: tanpa ffmpeg memilih pasangan MP4 (H.264+AAC) agar `Mp4Merger` bisa menggabung; dengan ffmpeg di PATH, pasangan WebM ikut digabung (`-c copy`).
- **Tayang** 20 Des: rilis GitHub `desktop-v0.7.0` dan aplikasi.seaghostcreative.com/kilatdown/ (tombol Windows & Linux).
- **Paket**: `.msi` + zip portabel (Windows), `.deb` + tar.gz (Linux), runtime Java ikut dibundel (±58 MB). Dibangun GitHub Actions (`.github/workflows/desktop.yml`) saat tag `desktop-vX.Y.Z` didorong; .deb dibangun di Ubuntu 22.04 supaya dependensinya juga cocok untuk 24.04.
- **Perbaikan di core (ikut Android)**: pembatas kecepatan bocor ±3,5x dengan 8 koneksi (jendela direset tiap detik + tidur dibatasi 400 ms) → ember token terjadwal, kini tepat di batas; nama tersimpan "x (1).zip" kini tampil di daftar (dulu tetap "x.zip"); aturan ulang mingguan "W1" jatuh di hari Minggu padahal dialog bilang Senin → `Jadwal.computeNext` bersama (1=Sen..7=Min).

### Matriks uji desktop 0.7.0 (Linux di layar virtual Xvfb; Windows di mesin GitHub Actions)
| Uji | Hasil |
|---|---|
| `:core:test` (pembatas 8 koneksi, jadwal W1/W7, penjaga Layar Rumah) | ✔ 3/3 |
| Unduh 30 MB server lokal ber-Range, 8 koneksi | ✔ SHA-256 identik |
| URL Layar Rumah lewat baris perintah | ✔ ditolak, tak masuk daftar |
| YouTube "Me at the zoo" (dengan & tanpa ffmpeg, juga biner terpaket) | ✔ satu MP4 H.264+AAC 19 dtk |
| Tambah lewat dialog (klik robot), batas 512 KB/s | ✔ laju terukur 512 KB/s |
| Jeda → Lanjut → app dimatikan saat mengunduh → dibuka lagi | ✔ lanjut otomatis, hash utuh, folder sementara bersih |
| Paket .deb + folder portabel (jpackage) | ✔ terbangun, biner jalan |
| Android sesudah refactor (emulator API 34): unduh 30 MB via ADD_URL | ✔ tersimpan MediaStore, hash identik |
| Windows .msi (GitHub Actions, Windows Server 2025, `uji-windows.yml`) | ✔ terpasang tanpa admin + pintasan menu Start; unduh APK 4 MB hash identik; Layar Rumah ditolak; tampilan benar (screenshot) |
| Windows di laptop sungguhan | ⏳ belum (laptop offline) |

## Desktop 0.7.1 + Android 0.6.5 (20 Des 2026)
- Desktop: hitungan pemakai anonim sekali sehari ke `aplikasi.seaghostcreative.com/unduh/kilatdown-{windows|linux}-versi.json?v=<0.7.1→701>&id=<32 heksa>` → D1 `pakai` app `kilatdown-windows`/`kilatdown-linux`. Terbukti: ping dari app tercatat (baris uji lalu dihapus). Cek pembaruan diulang tiap 3 jam (berlaku bila sudah >20 jam).
- Android: tombol **Buka folder** (ikon map) di samping Buka pada unduhan selesai → app File langsung di `Download/KilatDown/<kategori>`; cadangan daftar Unduhan sistem. Teruji emulator (DocumentsUI FilesActivity "Arsip"). Jebakan: jangan beri FLAG_GRANT_READ_URI_PERMISSION untuk URI penyedia penyimpanan (SecurityException → diam-diam jatuh ke cadangan).
- Android 0.6.5 juga membawa perbaikan core dari desktop 0.7.0 (pembatas kecepatan, nama "(1)", W1=Senin).

## Desktop 0.8.0 "Integrasi browser" (20 Des 2026)

- **Uji ulang di minipc (Claude, 20 Des malam)** dengan app hasil jpackage + Chrome for Testing 151 + ekstensi, klik mouse sungguhan: ambil alih zip 30 MB (hash cocok, cookie/Referer/UA browser terbawa), berkas wajib-cookie, tombol video MP4, HLS wajib-Referer, YouTube "Me at the zoo" (gabung MP4), klik kanan, Layar Rumah ditolak lewat klik kanan, app mati → unduhan tetap di browser.
- **Diperbaiki saat uji:** playlist & segmen HLS dan cek HEAD HLS dulu dikirim TANPA Referer/Cookie/UA task → "Gagal memuat playlist HLS" di situs yang menjaga Referer (terbukti di build lama). Kini `openHttp(url, task)` membawa header task; Cookie hanya ke host yang sama dengan URL task. Nama video dari judul tab (`namaVideo` di latar.js); HLS tanpa ekstensi → mesin menambah .ts/.mp4 (juga bila judul mengandung titik).
- Catatan uji: ekstensi mengabaikan media dari 127.0.0.1/localhost, jadi server uji harus di alamat lain. Chrome bisa menahan service worker lama dari profil → muat ulang ekstensi sesudah memperbarui berkasnya.

- **Ekstensi browser** `ekstensi/` (MV3, Chrome/Edge/Brave + Firefox 121+): ambil alih unduhan browser (daftar jenis berkas bisa diatur, `*` = semua; incognito dilewati; bila app mati unduhan tetap di browser; bila KilatDown menolak/gagal unduhan dikembalikan ke browser), menu klik kanan tautan/video/audio, tombol **"Download video"** melayang di atas `<video>` ≥240×135 (YouTube → URL halaman watch/shorts/embed; situs lain → HLS/video yang terekam `webRequest` per tab di `storage.session`, pilihan bila lebih dari satu). Cookie + Referer + User-Agent browser ikut dikirim (kecuali YouTube).
- **Jembatan** `desktop/…/Jembatan.kt`: `com.sun.net.httpserver` di 127.0.0.1:47127–47131 (modul `jdk.httpserver` ditambahkan ke jpackage). Wajib Host loopback + Origin `chrome-extension://`/`moz-extension://` + POST JSON; nilai header dibuang CR/LF-nya, nama berkas dibersihkan dari folder/karakter terlarang; URL lewat `Aksi.tambah` → `Guard`. Menu ⋮ → *Integrasi browser…* (nyala/mati, langkah pasang, tombol Buka/Salin folder ekstensi). Ekstensi dibundel di app (`bundelEkstensi` → resource zip) dan diekstrak `Ekstensi.siapkan()` ke `<data>/ekstensi-browser` yang jalurnya tetap; isi diganti hanya bila versi app berubah, entri zip-slip ditolak. Notifikasi tray saat unduhan dari browser masuk.
- **Uji** (sesi cloud, tanpa build Gradle penuh karena dl.google.com/jitpack tak terjangkau): `Jembatan.kt` + `Guard.kt` dikompilasi kotlinc 2.5.0 dengan stub `Aksi`; curl: ping dari ekstensi Chrome/Firefox 200; tanpa Origin / Origin situs web / Host rebinding 403; GET 405; text/plain 415; header CR/LF dinetralkan; `../../etc/pass?wd.zip` → `pass_wd.zip`; Layar Rumah ditolak Guard. Chromium 158 + ekstensi terpasang: tombol melayang muncul, klik → URL video + Referer + UA terkirim; unduhan `arsip.zip` diambil alih (unduhan browser dibatalkan & dihapus); app mati → unduhan tetap di browser. `web-ext lint`: 0 galat. GitHub Actions: build .msi/.deb/.tar.gz sukses; `uji-windows.yml` dengan artifact run (Windows Server di Actions): pasang .msi tanpa admin, unduhan + hash cocok, jembatan menjawab Origin ekstensi, tanpa Origin / Origin web 403, Layar Rumah ditolak lewat jembatan, unduhan kiriman ekstensi tersimpan — LULUS. **Belum**: uji manual di laptop (browser sungguhan) dan Firefox.

## Torrent — prototipe mesin di `core/` (belum rilis, 20 Des 2026)

Permintaan: unduh dari berkas torrent dengan rasa unduhan biasa (progres satu baris, jeda/lanjut, berhenti di 100% tanpa seeding).

- **`Torrent.kt` (core, JVM murni — tanpa pustaka baru)**: decoder bencode + parser metainfo `.torrent` (satu berkas maupun pohon multi-file; segmen path disanitasi), info-hash SHA-1 dari dict `info` apa adanya, tracker HTTP (compact) **dan** UDP BEP 15 (magic `0x41727101980`, connect+announce), client peer BEP 3 (handshake, bitfield/have, request/piece, choke/unchoke, keep-alive), verifikasi SHA-1 per piece (gagal 3x = fatal, jujur), penulisan ke part file per offset piece.
- **"Seperti MP4 biasa"**: piece diklaim berurutan dari depan (0,1,2,…) — satu peer memegang satu piece; Berkas terisi maju, progress bar/speed/ETA pakai mekanisme task yang sama (`transientDone` + ticker 1 dtk), limiter kecepatan global berlaku, jeda/batal = `Engine.stop` biasa.
- **Resume nyata**: bitmap piece di-persist (`DownloadTask.torrentDone`, base64, JSON task) setiap piece selesai + saat jeda/batal; part file dengan ukuran cocok dipertahankan → lanjut, bukan mulai ulang. Proses mati saat mengunduh pun bisa resume.
- **Watchdog**: tidak ada byte masuk 10 menit → ERROR jujur (swarm mati), bukan macet diam-diam. Peer habis → announce ulang (maks 8x kosong → ERROR).
- **Guard tetap dijaga**: URL `.torrent` http(s) dan announce tracker HTTP lewat `Guard.check`/`openHttp`; koneksi peer TCP mentah ke IP:port bukan URL (dicatat di kode). Magnet ditolak jujur ("belum didukung — gunakan berkas .torrent") — BEP 9/DHT rencana lanjutan.
- **Matriks uji core (semua localhost, tanpa internet; 15/15 LULUS, `gradle -PhanyaDesktop :core:test`)**:
  | Uji | Hasil |
  |---|---|
  | Bencode decode (int/string/list/dict/nested + rusak) | ✔ |
  | Parse torrent satu berkas: nama/ukuran/piece length/jumlah piece/info-hash/piece-terakhir | ✔ |
  | Tracker HTTP compact → daftar peer | ✔ |
  | Tracker UDP BEP 15: magic, connect, announce, info-hash terkirim | ✔ |
  | Guard menolak tracker Layar Rumah | ✔ |
  | Magnet dengan `tr=` → metadata BEP 9 dari peer, DONE | ✔ |
  | Multi-file → pohon folder, isi identik per berkas | ✔ |
  | End-to-end lewat `Engine.start` (tracker+seeder palsu): DONE, hash file identik, **urutan piece sekuensial** | ✔ |
  | Piece rusak (klien) → diminta ulang → benar | ✔ |
  | Resume: piece done tidak diminta ulang, hasil utuh | ✔ |
  | Peer sebagian punya: semua piece tetap selesai | ✔ |
  | Bitmap resume round-trip + rusak → null | ✔ |
- **Jebakan yang ketemu saat uji** (terdokumentasi biar tidak terulang): (1) handshake two-way harus *kirim dulu baru baca* — dua-duanya baca dulu = deadlock sampai soTimeout; (2) `kotlin.concurrent.thread{}` sudah langsung jalan, jangan `.start()` lagi; (3) `java.net.URL` tidak mengenal `udp://` — urai manual; (4) scanner bencode wajib maju (`pos++`) kalau tidak = infinite loop/OOM; (5) retry piece harus reset tracking per-blok, bukan hitung byte (duplikat bikin hash "lolos" prematur).
- **Belum (rilis berikutnya)**: PEX, tabel routing penuh / PE exchange (walking DHT), enkripsi/utp, seeding opsional. Uji nyata torrent publik (butuh jaringan + izin) belum dilakukan.

## Torrent — UI pilih berkas (20 Des 2026, belum rilis)

- **Android**: tombol netral **"Berkas .torrent…"** di dialog Tambah → SAF `OpenDocument` → salin ke `filesDir/torrents/t_<uuid>.torrent` (URI content kehilangan izin setelah restart; salinan membuat jeda/lanjut aman; batas 16 MB) → task dibuat dengan url path lokal → `DownloadService.start`.
- **Desktop**: menu ⋮ → **"Tambah berkas torrent…"** → `JFileChooser` (filter `*.torrent`) → salin ke `workDir/torrents/` → task → `Antrian.kick()`.
- **Kedua platform**: salinan `.torrent` ikut terhapus saat task dihapus (`Repo.remove` membersihkan `workDir/torrents/`); berkas di luar folder itu tidak disentuh.
- **Uji desktop end-to-end terverifikasi** (Xvfb :91 + robot klik + harness tracker/seeder palsu localhost, tanpa internet): menu terbuka → chooser terbuka dengan filter torrent → path diketik → Open → task berjalan → 16/16 piece terlayani sekuensial → `~/Downloads/KilatDown/Lainnya/tes.bin` 4.194.304 byte dengan SHA-256 identik sumber; UI menampilkan "tes.bin — Selesai — 4.0 MB".
- **APK Android debug ter-build** berisi UI torrent. **E2E perangkat tertunda**: minipc tanpa izin KVM (`/dev/kvm` milik root:kvm, user di luar grup; emulator menolak TCG) dan sudo interaktif. Opsi: `sudo gpasswd -a jhony kvm` lalu logout/login, atau pasang APK di OPPO Reno10 langsung.
- **Jebakan harness yang ketemu** (terdokument biar tidak terulang): peer_id handshake **wajib 20 byte** — 16 byte menggeser baca handshake klien sehingga framing pesan berikutnya hancur ("panjang pesan aneh"); clipboard X mati bersama JVM yang men-set-nya (tanpa clipmanager) → ketik karakter mentah via `Robot`.

## Magnet (BEP 9/10) — dict info dari peer (20 Des 2026, belum rilis)

- **Jalur magnet**: link `magnet:?xt=urn:btih:<hex40|base32-32>&dn=..&tr=..` diterima dialog tambah kedua platform; engine announce ke tracker `tr=` (HTTP/UDP), lalu ambil dict `info` dari peer lewat ekstensi `ut_metadata` (BEP 10: bit `reserved[5]&0x10`, pesan id 20; request `msg_type 0`, data `msg_type 1` + ekor mentah), **verifikasi SHA-1 metadata == info_hash magnet** sebelum dipercaya; unduhan lalu persis torrent biasa (sekuensial, resume, jeda/lanjut).
- **Penolakan jujur**: magnet v2 (`btmh`) dan magnet tanpa `tr=` (butuh DHT) → ERROR pesan jelas. DHT = pekerjaan lanjutan.
- **Encoder bencode kanonik** masuk `Bencode` (sebelumnya decoder saja) untuk extended handshake/request; `dictSpan()` memisah dict + ekor mentah pesan data BEP 9.
- **Uji core 19/19**: parse magnet (hex/base32/dn/tr ganda; v2, hash pendek, tanpa xt ditolak), round-trip encode, E2E magnet lewat Engine (bit ekstensi BEP 10 terpasang di handshake klien; metadata dilayani seeder palsu; file hasil identik sumber).
- **Jebakan baru**: `Cursor.dict()` sudah mengonsumsi `'d'` pembuka — helper span yang expect dua kali gagal "offset 1 diharapkan 'd'"; filter tracker magnet wajib menerima `udp://` selain `http://`.

## DHT (BEP 5) — sumber peer tanpa tracker (20 Des 2026, belum rilis)

- **`Dht.kt`** (core, JVM murni, tanpa pustaka baru): KRPC atas UDP (bencode sudah ada), `get_peers` ke node bootstrap + kunci `nodes` torrent tanpa tracker; peer dikumpulkan dari `values`/`peers` respons; transaction id diverifikasi; timeout 2×4 dtk per node; pesan jujur bila swarm kosong.
- **Engine**: `collectPeers` = tracker dulu, DHT fallback saat tracker kosong/mati atau magnet tanpa `tr=`; refill saat unduhan juga jatuh ke DHT. `TorrentInfo.seedNodes` mem-parse kunci `nodes` ([host, port]) sebagai seed DHT.
- **Walking + tabel routing sederhana**: compact node info BEP 5 = 26 byte: node ID (20) + IP:port (6) — IP tersedia di ekor, jadi node hasil respons bisa langsung ditanya. `getPeers` iteratif: bootstrap/seed dulu, lalu node tabel diurut jarak XOR terdekat info-hash; tabel dedup node ID + cap usia (tanpa bucket Kademlia penuh/maintenance ping — pekerjaan lanjutan). `announce_peer` dilewati (download-only, tanpa seeding).
- **PE exchange (BEP 11, `ut_pex`)**: worker peer mengiklankan `ut_pex` di extended handshake; pesan `added` (peer baru) masuk pool unduhan, `nodes` masuk tabel routing DHT — seed/peer leveraj bertambah secara alami.
- **Uji core 21/21**: node KRPC palsu (get_peers → peer tetap), magnet tanpa `tr=` end-to-end lewat DHT (DONE + file identik + bit BEP 10), ERROR jujur bila bootstrap DHT mati.
- **Bootstrap publik**: dht.libtorrent.org:2501, dht.transmissionbt.com:6881, router.bittorrent.com:6881 (data, bisa diganti untuk uji offline). Uji jaringan nyata belum dilakukan (lingkungan offline).

## Torrent — multi-file pohon folder (20 Des 2026, belum rilis)

- **Parse**: kunci `files` torrent (list `{length, path[]}`) → `TorrentInfo.fileEntries` dengan offset kumulatif dalam aliran piece kontigu; segmen path disanitasi (`..`/karakter terlarang dibuang/batasi) — path jahat dari torrent tidak bisa kabur dari folder unduhan.
- **Simpan**: part file tetap satu berkas kontigu (resume + sekuens tak berubah); saat 100%, `Engine.saveTreeToDownloads` memotong part per entri lewat metode Platform baru `storeTree`: desktop = folder `Download/<kategori>/<nama torrent>/<path>`; Android = MediaStore per-file di `Download/KilatDown/<kategori>/<nama>/<path>`. UI: tombol Buka pada task multi-file membuka folder (desktop) / menampilkan jalur folder (Android).
- **Uji core 21/21**: E2E dua berkas (satu di subfolder) lintas piece → DONE, `a.bin` + `sub/b.bin` identik byte-per-byte dengan sumber, part file dihapus.
- **Jebakan**: `TreeEntry` lives di package core — platform desktop butuh import eksplisit (compose desktop beda package).

## Torrent — PE exchange (BEP 11) + walking DHT (20 Des 2026, belum rilis)

- **Koreksi spek**: compact node info BEP 5 membawa IP (node ID 20 + IP:port 6 di ekor) — walking dan tabel routing menjadi mungkin; klaim lama "tanpa IP" salah dan sudah dibetulkan di kode + skill.
- **Dht.getPeers iteratif**: seed bootstrap/`nodes` torrent dulu, lalu node tabel routing urut jarak XOR ke info-hash; tiap node sekali tanya; node respons masuk tabel (dedup ID, cap 128 usia).
- **PE exchange**: extended handshake klien iklankan `ut_pex`; pesan pex peer: `added` → pool peer unduh, `nodes` → tabel DHT. Worker membaca pesan ext id peer setelah belajar id-nya dari extended handshake peer.
- **Uji core 23/23**: node KRPC palsu dua tingkat (A kenali B → walking), E2E magnet tanpa tracker lewat DHT, E2E pex (peer kedua di-connect klien), ERROR jujur bootstrap mati.
- **Jebakan baru**: (1) `metadata_size` extended handshake BEP 9 = kunci TOP-LEVEL, bukan di dalam `m` — klien yang membacanya di tempat salah menunggu tanpa batas; (2) bit ekstensi BEP 10 = `reserved[5]` = byte ke-5 dari reserved (index 19+5 dalam handshake yang dibaca setelah psl), bukan 19+8+5; (3) `Engine.start` menyetel ulang `Limiter` dari preferensi — uji yang butuh throttle harus set setelah start; (4) filter "sudah ditanya" harus pakai kunci host:port, bukan hex node ID.

## Torrent — uji jaringan NYATA (21 Des 2026, belum rilis)

Uji pertama di internet sungguhan: film terbuka Blender **Big Buck Bunny** lewat magnet (multi-file, 276 MB, 1055 piece × 256 KB). Uji opsional `TorrentNyataTest` — tidak jalan di `:core:test` biasa kecuali `KILAT_UJI_NYATA=<magnet|.torrent>` + `KILAT_UJI_DIR=<folder>` diisi; log di `<folder>/nyata.log`.

- **Percobaan 1 GAGAL dalam 23 detik**: `announcePeers` berhenti di tracker pertama (4 peer), DHT tak dipakai karena tracker "berhasil", `fetchMetadata` mencoba 4 peer berurutan — semuanya basi/tertutup.
- **Perbaikan**: (1) semua tracker di-announce paralel (batas 25 dtk) dan peer digabung + dedup; DHT ikut bila < 30 peer; pesan galat tracker/DHT asli dibawa. (2) metadata BEP 9 dari 12 peer sekaligus, isi ulang peer (≤6×) selama ≤4 menit.
- **Percobaan 2 SELESAI**: 312 peer dari 5 tracker (1 tracker mati), metadata ±2 dtk, 276 MB dalam ±14 menit (rata-rata ±330 KB/s, puncak ±590 KB/s), semua piece lolos SHA-1, pohon folder benar (mp4 + poster + srt), mp4 terbaca ffprobe (634,6 dtk).
- **Perbaikan kecepatan**: koneksi peer torrent kini `(setelan koneksi × 4).coerceIn(16, 48)` — setelan 1–16 itu untuk segmen HTTP; swarm publik butuh banyak peer. Peer yang men-choke > 45 dtk (`CHOKE_LIMIT_MS`) dilepas dan dikembalikan ke ekor pool.
- **Percobaan 3 (16–48 peer) GAGAL di 97 MB**: kecepatan naik ke ±1 MB/s, tapi satu peer mengirim piece 124 rusak 3x dalam 2 dtk → mesin minta ulang ke peer YANG SAMA lalu menyerahkan seluruh unduhan ("gagal verifikasi 3x"). Perbaikan: peer diberi 2 kesempatan (`PEER_STRIKES`) lalu diblokir (host:port, juga dari isi ulang tracker & PEX) dan piece dilepas ke peer lain; unduhan baru gagal setelah 8 kegagalan total satu piece (`BAD_PIECE_LIMIT`). Uji baru `peerJahatDiblokirPieceDiambilPeerLain`.
- **Percobaan 4 SELESAI**: 276 MB dalam ±3,6 menit (dulu ±14 menit; rata-rata ±1,3 MB/s, puncak ±2,2 MB/s), mp4 terdekode penuh oleh ffmpeg tanpa galat.
- **Uji core tetap luring**: `TorrentTest` mematikan bootstrap DHT publik di `@BeforeTest` (DHT kini dipanggil lebih sering — tanpa itu uji bertanya ke internet dan berjalan bermenit-menit).

## Android 0.7.1 + Desktop 0.9.1 (21 Des 2026)
- Bilah per koneksi (`lanes`/`laneParts`, antrean potongan diselang per jalur), Instagram publik (`InstagramBridge`),
  lanjut sesudah gagal (part tak disapu, `subParts` YouTube), kualitas bawaan 480p, label tahap YouTube,
  dua bahasa (`tr(id, en)`, Inggris bawaan), dialog Tambah tanpa tombol ganda.
- Catatan rilis: docs/rilis-android/v0.7.1.md, docs/rilis-desktop/desktop-v0.9.1.md.

## Android 0.7.2 (25 Des 2026, uji — belum rilis)
- **Alasan penolakan Instagram**: halaman postingan yang ditolak hanya berisi halaman galat umum; sebabnya kini dibaca dari
  oEmbed publik (`InstagramBridge.alasan`): batas usia, batasan pemilik akun, tidak ditemukan/privat, atau dibatasi.
- **Tautan asli disimpan** (`sourceUrl`, `sourceIndex`): alamat CDN Instagram/YouTube yang kedaluwarsa (`oe=`/`expire=`) atau
  ditolak server diambil ulang dari halaman aslinya. Tugas Instagram versi lama dipulihkan dari `[KODE]` di nama berkas.
- "Salin URL", cek duplikat, dan unduhan berulang memakai tautan asli.
- Uji nyata: `KILAT_UJI_IG=1 KILAT_UJI_DIR=<folder>` → `TorrentNyataTest.instagramNyata`. Belum dicoba di HP.

## Android 0.7.3 + Desktop 0.9.2 (26 Des 2026)
- Desktop 0.9.2 = perbaikan mesin 0.7.2 (alasan penolakan Instagram, tautan kedaluwarsa diambil ulang), tanpa login.
- **Masuk Instagram (opsional)**: menu ⋮ › Masuk Instagram membuka halaman login asli di WebView (`LoginInstagramActivity`).
  Tanpa login tetap dicoba dulu; sesi (`InstagramBridge.sesi`) hanya dipakai bila ditolak, lewat `/api/v1/media/<id>/info/`.
- Kuki hanya di penyimpanan WebView app, tidak ikut cadangan (`xml/aturan_cadangan*`), hanya dikirim ke www.instagram.com tanpa
  mengikuti pengalihan, tidak dicatat di log. Jangan ubah sifat-sifat ini.
- Sesudah masuk, unduhan Instagram yang gagal dicoba ulang otomatis. Desktop belum punya layar login.
- BELUM diuji dengan akun sungguhan maupun di HP.

## Android 0.7.4 (29 Des 2026, uji — belum rilis)
- **Nama berkas torrent tetap berekstensi**: tiap nama dulu dipotong 80 huruf dari belakang, jadi rilisan bernama panjang
  kehilangan `.mp4`/`.srt`. Kini batasnya 200 byte dan yang dipendekkan bagian sebelum ekstensi (`potongNama`).
- Jalur > 240 huruf tidak lagi membuat seluruh torrent ditolak; berkas yang namanya jadi kembar diberi ` (2)`.
- Berlaku juga untuk desktop (mesin yang sama), menunggu rilis desktop berikutnya. Berkas lama tidak diganti namanya.
- Uji: `:core:test` 44/44 (3 uji baru gagal di kode lama). Belum dicoba di HP.

## Berikutnya (v0.7)
- Rip channel/handle (tab videos via ChannelExtractor), konversi audio mp3 (butuh encoder lib), skema penamaan anti-duplikat penuh, verifikasi perangkat nyata lintas-reboot OPPO + pemutar sistem untuk merge satu-file.
