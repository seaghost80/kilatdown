# Ekstensi browser KilatDown

Menyambungkan browser ke **KilatDown untuk Windows & Linux** (versi desktop 0.8.0 ke atas), mirip integrasi browser IDM:

- **Ambil alih unduhan**: unduhan dari browser (zip, exe, iso, mp4, … bisa diatur) langsung dialihkan ke KilatDown. Cookie dan Referer ikut dikirim, jadi tautan yang perlu login tetap bisa diunduh.
- **Menu klik kanan**: tautan, video, atau audio → *Download dengan KilatDown*.
- **Tombol "Download video" melayang** di pojok kanan atas setiap video:
  - YouTube (watch, Shorts, embed): alamat videonya dikirim, KilatDown memilih kualitas dan menggabung video+audio.
  - Situs lain: stream HLS (`.m3u8`) atau berkas video yang terdeteksi saat diputar. Bila ada beberapa, muncul daftar untuk dipilih.

Bila aplikasi KilatDown sedang tidak berjalan, ekstensi tidak mengambil alih apa pun: unduhan tetap berjalan di browser seperti biasa. Unduhan di jendela penyamaran (incognito) tidak diambil alih.

## Pasang

Ekstensi sudah **ikut di dalam aplikasi KilatDown desktop** (0.8.0+). Di aplikasi, buka menu ⋮ → **Integrasi browser…** → **Buka folder** (atau **Salin** jalurnya).
Folder itu tetap sama setelah aplikasi diperbarui, jadi ekstensi ikut versi baru saat browser dibuka ulang.

**Chrome / Edge / Brave / Opera**
1. Buka `chrome://extensions` (Edge: `edge://extensions`).
2. Nyalakan **Mode pengembang** (*Developer mode*).
3. Klik **Muat yang belum dikemas** (*Load unpacked*), pilih folder ekstensi tadi.

**Firefox** (121 ke atas)
1. Buka `about:debugging#/runtime/this-firefox` → **Muat Pengaya Sementara**, pilih `manifest.json` di folder ekstensi.
   (Pengaya sementara hilang saat Firefox ditutup. Pemasangan permanen menunggu versi bertanda tangan dari addons.mozilla.org.)
2. Klik ikon KilatDown di bilah alat → **Izinkan akses situs** (Firefox meminta izin ini secara terpisah).

Tanpa aplikasinya, zip yang sama juga tersedia sebagai `KilatDown-ekstensi-….zip` di halaman [Releases](https://github.com/seaghost80/kilatdown/releases).

Klik ikon KilatDown untuk melihat status sambungan dan mengatur jenis berkas yang diambil alih (`*` = semua).

## Cara kerjanya & keamanan

Aplikasi desktop membuka server kecil **hanya di 127.0.0.1** (port 47127–47131; bisa dimatikan lewat menu ⋮ → *Integrasi browser…*). Server menolak permintaan yang:
- bukan berasal dari ekstensi (`Origin` harus `chrome-extension://` atau `moz-extension://`), jadi halaman web biasa tidak bisa menyuntik unduhan;
- memakai `Host` selain `127.0.0.1`/`localhost` (melindungi dari DNS rebinding);
- bukan `POST` berisi JSON.

Setiap URL tetap melewati `Guard` di aplikasi. Ekstensi tidak mengirim data ke mana pun selain ke KilatDown di komputer kamu sendiri.

© 2026 Seaghost Creative · GPL-3.0-or-later dengan syarat tambahan (lihat `NOTICE`).
