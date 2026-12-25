<div align="center">

<img src="docs/img/logo.svg" width="128" alt="Logo KilatDown">

# KilatDown

**Pengunduh cepat untuk Android, Windows & Linux, lahir dari membedah Internet Download Manager.**

*Seaghost Creative · Reverse Engineering Lab · Proyek #001*

![Versi](https://img.shields.io/badge/versi-0.7.1-2BE08A)
![Android](https://img.shields.io/badge/Android-13%2B%20(API%2033)-3ddc84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5-7f52ff?logo=kotlin&logoColor=white)
![Lisensi](https://img.shields.io/badge/lisensi-GPL--3.0-blue)

[English](README.md) · **Bahasa Indonesia**

</div>

---

## Ceritanya

Internet Download Manager (IDM) terkenal cepat di Windows. Kami ingin tahu **kenapa**, lalu membawa caranya ke Android.

Langkahnya dua:

1. **Bedah.** Installer IDM resmi (`idman643build20.exe`) dibongkar secara *black-box*: struktur kontainer installer, header PE, tabel impor, RTTI C++, string, dan ekstensi browser yang dibawanya. Hasilnya peta fitur yang **bersandar pada bukti dari biner itu sendiri**, bukan tebakan. Baca lengkapnya di [`docs/BEDAH-IDM-REA.md`](docs/BEDAH-IDM-REA.md).
2. **Bangun ulang.** Semua fitur KilatDown ditulis dari nol dalam Kotlin. Tidak ada satu baris pun kode IDM yang disalin atau didekompilasi. Yang diambil dari IDM hanyalah *gagasan* tentang fitur yang membuatnya cepat.

## Temuan utama dari bedah IDM

| Temuan | Bukti |
|---|---|
| Installer memakai kontainer buatan sendiri, bukan NSIS/Inno | Overlay 12,2 MB berisi rekaman `[header][zlib]`, diakhiri penanda `!--END FILE--!`; 188 anggota berhasil diekstrak |
| Aplikasi inti C++ MFC (VS2008), 32-bit | `mfcm90.dll`, deskriptor RTTI ala MFC |
| Tumpukan HTTP sendiri di atas WinSock + Schannel | Tidak ada WinINet/WinHTTP di impor statis; pesan galat WinSock tertanam |
| Antrean, penjadwal, dan grabber situs adalah kelas inti | `CDownloadQueue`, `CSchedulerOfGrabberProject`, `UIDMGRABBER_PROJECTINFO` |
| Integrasi browser per keluarga browser | Ekstensi Chrome (MV) + dua varian XUL Firefox di dalam installer |

Kuncinya ada di **segmentasi dinamis**: koneksi yang lambat tidak dibiarkan menahan unduhan, sisa pekerjaannya dibelah dan diserahkan ke koneksi yang sehat. KilatDown menerapkan gagasan ini dengan mesin *work-stealing*.

## Fitur KilatDown

**Mesin unduh**
- Unduhan paralel 1–16 koneksi dengan **chunk dinamis (work-stealing)**; *watchdog* memindahkan chunk yang macet ke koneksi lain
- Berkas dibagi rata per koneksi dan **bilah progres terbagi per koneksi** seperti IDM (0.7.1)
- *Coba lagi* dan jeda melanjutkan dari posisi terakhir, termasuk video YouTube yang setengah jalan (0.7.1)
- Lanjut unduh per chunk dengan **validasi ETag/Last-Modified** (lebih ketat dari IDM)
- Verifikasi ukuran akhir + **SHA-256 otomatis** setelah selesai
- Pembatas bandwidth global (token bucket), jeda/lanjutkan semua
- Tahan *force-stop* dan reboot: unduhan lanjut sendiri, jeda yang disengaja tetap dihormati
- IPv4 dipatok per soket, menghindari *timeout* IPv6 di jaringan seluler

**Video**
- Pengunduh **HLS/m3u8**: pilih varian terbaik, unduh segmen paralel, dukung `BYTERANGE` dan fMP4 (`EXT-X-MAP`), tolak DRM dengan pesan jelas
- **YouTube** lewat NewPipeExtractor, termasuk rip playlist
- **Penggabung MP4 buatan sendiri** (`Mp4Merger.kt`): video dan audio terpisah jadi satu berkas, mode progresif maupun CMAF/fMP4, tanpa ffmpeg
- **Instagram** (akun publik): Reels, video, foto, dan carousel; bagikan langsung dari app Instagram (0.7.1)
- **Masuk Instagram, opsional** (Android, 0.7.3) untuk postingan yang tidak ditampilkan Instagram tanpa akun, misalnya yang dibatasi usia. Postingan publik tetap diunduh tanpa login. Instagram bisa membatasi akun yang dipakai mengunduh, jadi hindari akun utama
- Pilihan kualitas 2160p…360p atau audio saja; bawaan **480p** supaya tak tanpa sadar mengunduh 4K berukuran raksasa (0.7.1)

**Torrent**
- Berkas `.torrent` dan link `magnet:`; diunduh berurutan dari depan, bisa dijeda dan dilanjutkan, berhenti di 100% tanpa *seeding*
- Mesin ditulis dari nol tanpa pustaka tambahan: tracker HTTP/UDP, DHT, metadata magnet dari peer, PEX, verifikasi SHA-1 tiap potongan, peer pengirim data rusak otomatis diblokir
- Torrent berisi banyak berkas disimpan sebagai folder lengkap dengan subfoldernya
- Gunakan hanya untuk konten yang legal/berlisensi terbuka

**Tampilan ala IDM**
- Bilah alat dengan *Lanjutkan semua* / *Jeda semua*, ringkasan kecepatan total di bawah judul
- Filter kategori (Semua · Berjalan · Belum selesai · Selesai · Video · Audio · Arsip · ...) dengan jumlah, pengganti pohon kategori IDM
- Baris unduhan dengan ikon jenis berkas, ukuran, persen, kecepatan, dan sisa waktu
- Tema navy dan hijau neon mengikuti logo; gelap sebagai bawaan, tema terang bisa dipilih di menu
- Banner pembaruan: memberi tahu bila ada versi baru di GitHub, mengunduh, dan membuka penginstal Android (hanya bila kamu menekan Perbarui)

**Privasi.** Sekali sehari, bersamaan dengan cek pembaruan, KilatDown mengirim nomor versinya dan sebuah ID acak (dibuat sekali saat dipasang) ke `aplikasi.seaghostcreative.com`, supaya kami tahu berapa pemasangan yang aktif. Tidak ada nama, akun, alamat yang diunduh, atau daftar file yang dikirim. Kode lengkapnya ada di `Updater.kt`.

Kalau kamu memilih masuk Instagram, login dilakukan di halaman Instagram sendiri di dalam app. KilatDown tidak membaca sandimu. Sesinya tersimpan di penyimpanan app di HP, tidak ikut cadangan, hanya dikirim ke Instagram, dan dihapus lewat ⋮ › Keluar dari Instagram.

**Sehari-hari**
- Kategori otomatis ke `Download/KilatDown/{Video,Audio,Arsip,Aplikasi,Dokumen,Gambar,...}`
- Jadwal unduh sekali jalan atau berulang (harian/mingguan)
- Header, cookie, dan User-Agent kustom per unduhan
- Tambah banyak URL sekaligus, terima dari menu Bagikan, tawaran otomatis dari clipboard
- Intent otomatisasi untuk Tasker/adb:
  ```sh
  adb shell am start -a com.kilatdown.ADD_URL --es url "https://contoh.com/berkas.zip" --es quality 720
  ```

## Windows & Linux

Versi desktop memakai mesin unduh yang sama (modul `core`). Unduh dari [**Releases**](../../releases) (rilis bertag `desktop-v…`):

| OS | Berkas |
|---|---|
| Windows 10/11 (64-bit) | `KilatDown-…-windows-x64.msi` (pasang tanpa hak admin) atau `…-portable.zip` |
| Ubuntu/Debian (64-bit) | `kilatdown_…_amd64.deb` → `sudo apt install ./kilatdown_…_amd64.deb` |
| Linux lain | `KilatDown-…-linux-x64.tar.gz`, jalankan `KilatDown/bin/KilatDown` |

Hasil unduhan masuk ke `Unduhan/KilatDown/<kategori>` (bisa diganti di menu). Pasang **ffmpeg** (opsional) agar video YouTube resolusi tinggi berformat WebM ikut tergabung jadi satu berkas; tanpa ffmpeg KilatDown memilih format MP4. Tambah unduhan dari terminal: `KilatDown "https://contoh.com/berkas.zip"`.

**Integrasi browser** (desktop 0.8.0+): pasang ekstensi KilatDown di Chrome/Edge/Brave/Firefox. Unduhan dari browser diambil alih KilatDown, ada menu klik kanan, dan tombol **"Download video"** melayang di atas video (YouTube & HLS). Cara pasang: [`ekstensi/README.md`](ekstensi/README.md).

## Unduh (Android)

APK ada di halaman [**Releases**](../../releases), bertanda tangan resmi Seaghost Creative. Butuh Android 13 ke atas.

Sidik jari sertifikat (SHA-256), untuk memastikan APK asli:
```
3A:B9:27:15:59:40:C7:7C:1B:33:59:23:69:81:0E:23:3C:02:75:F3:81:B0:7A:61:D3:A4:62:1F:4A:B6:63:E5
```

> Diuji di emulator Android 14 dan di HP Android sungguhan.

## Build sendiri

Butuh JDK 17+, Android SDK 34, dan Gradle 8.14 atau lebih baru.

```sh
git clone https://github.com/seaghost80/kilatdown.git
cd kilatdown
echo "sdk.dir=/path/ke/android-sdk" > local.properties
gradle assembleDebug
# hasil: app/build/outputs/apk/debug/app-debug.apk (paket com.seaghostcreative.kilatdown.debug)

# desktop (tanpa Android SDK):
gradle -PhanyaDesktop :desktop:run              # jalankan
gradle -PhanyaDesktop :desktop:packageDeb       # Linux .deb (packageMsi di Windows)
```

## Struktur kode

Tiga modul: `core/` (mesin unduh JVM murni, dipakai bersama), `app/` (Android), `desktop/` (Windows & Linux, Compose Multiplatform).

| Berkas | Isi |
|---|---|
| `Platform.kt` | Antarmuka pembeda Android/desktop (tempat simpan, setelan, penggabung) |
| `Engine.kt` | Mesin unduh: chunk dinamis, HLS, pembatas bandwidth, retry |
| `DownloadService.kt` | Foreground service, notifikasi, penjadwal |
| `YouTubeBridge.kt` | Jembatan ke NewPipeExtractor |
| `InstagramBridge.kt` | Pengambil media Instagram akun publik |
| `Torrent.kt` / `Dht.kt` | Mesin BitTorrent: peer, tracker, magnet, PEX, DHT |
| `Mp4Merger.kt` | Penggabung video+audio MP4/CMAF manual |
| `Mux.kt` | Jalur gabung lewat MediaMuxer + validasi hasil |
| `SslV4.kt` | Soket TLS dengan IPv4 terpatok |
| `Guard.kt` | Penolakan konten yang dilindungi |
| `Updater.kt` | Pemeriksa pembaruan dari GitHub Releases |
| `Repo.kt` / `Model.kt` | Penyimpanan dan model tugas unduh |
| `MainActivity.kt` / `DownloadAdapter.kt` | Antarmuka Android |
| `desktop/…/Main.kt`, `Ui.kt`, `Antrian.kt` | Jendela, tray, antarmuka, dan antrian versi desktop |

Perjalanan tiap versi dan hasil ujinya tercatat di [`docs/ROADMAP.md`](docs/ROADMAP.md).

## Konten yang dilindungi

KilatDown menolak mengunduh dari **Layar Rumah**, server media pribadi Seaghost Creative, lewat jalan masuk mana pun: domainnya, pola alamat stream-nya, dan jawaban khas servernya. Logikanya ada di [`Guard.kt`](core/src/main/kotlin/com/kilatdown/Guard.kt).

## Catatan hukum

- Bedah IDM dilakukan untuk **riset interoperabilitas dan edukasi**, terhadap installer resmi, tanpa dekompilasi kode dan tanpa menyentuh mekanisme lisensinya. KilatDown tidak memuat kode, aset, atau merek IDM. *Internet Download Manager* adalah merek dagang milik Tonec Inc.; proyek ini tidak berafiliasi dengannya.
- Gunakan KilatDown sesuai syarat layanan situs yang kamu unduh dan hukum hak cipta yang berlaku.

## Lisensi

Copyright © 2026 Seaghost Creative.

KilatDown adalah perangkat lunak bebas di bawah [GPL-3.0-or-later](LICENSE), **dengan syarat tambahan** sesuai pasal 7 GPL-3.0 (lengkapnya di [`NOTICE`](NOTICE)):

- **Kredit wajib.** App turunan harus tetap menampilkan *"Based on KilatDown by Seaghost Creative"* beserta tautan repo ini di layar Tentang atau tempat yang setara.
- **Tandai versi ubahan.** Versi yang diubah tidak boleh mengaku sebagai KilatDown asli atau produk Seaghost Creative.
- **Nama dan logo tidak ikut dilisensikan.** Nama "KilatDown", nama "Seaghost Creative", dan logo Panah Neon tidak boleh dipakai sebagai nama atau ikon app turunan. App turunan yang dibagikan wajib memakai nama dan ikon sendiri.

KilatDown memakai [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0) tanpa modifikasi.

---

<div align="center">

**Seaghost Creative** · *Made in silence, loud in use.*

</div>
