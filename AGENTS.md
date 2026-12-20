# Panduan untuk agen AI (Hermes, Claude, dan lainnya)

Berkas ini dibaca otomatis oleh agen yang bekerja di repo ini. Ikuti aturannya.
Repo ini **PUBLIK** di GitHub (`seaghost80/kilatdown`): semua yang di-commit bisa dibaca siapa saja.

## Keadaan proyek

- KilatDown adalah proyek reverse engineering #001 Seaghost Creative. Versi terakhir dan catatan uji ada di `docs/ROADMAP.md`.
- Folder ini **repo git** yang tersambung ke GitHub. Commit setiap perubahan yang selesai dengan pesan yang jelas. Jangan push tanpa izin pemilik.
- Nama paket:
  - release: `com.seaghostcreative.kilatdown`
  - debug: `com.seaghostcreative.kilatdown.debug` (bisa terpasang berdampingan dengan release)
  - Paket kode Kotlin tetap `com.kilatdown`. Aksi intent (`com.kilatdown.ADD_URL` dst.) **jangan diganti**, karena dipakai otomasi pengguna.
- Untuk memeriksa data app di emulator, pakai build debug: `adb shell run-as com.seaghostcreative.kilatdown.debug ...`. Build release sengaja tidak bisa di-`run-as`.

## Aturan yang WAJIB dijaga

1. **`Guard.kt` jangan dihapus, dilemahkan, atau dilewati.** Pemilik mensyaratkan KilatDown tidak bisa mengunduh dari Layar Rumah (server media pribadi). Kalau rute stream Layar Rumah berubah, perbarui polanya di `Guard.kt`. Fitur baru yang membuka koneksi HTTP harus melewati `Guard.check()` atau `openHttp()`/`probe()` yang sudah memanggilnya.
2. **Jangan menulis data pribadi ke repo**: alamat IP (LAN/Tailscale), nama host pribadi, email, nomor telepon, token, atau sandi. Data uji pakai `10.0.2.2` (host dari emulator) atau domain contoh.
3. **Hak cipta dan lisensi**:
   - Setiap berkas kode baru diawali dengan:
     ```
     // SPDX-License-Identifier: GPL-3.0-or-later
     // Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).
     ```
   - `LICENSE` tetap teks GPL-3.0 murni (jangan diubah). Syarat tambahan ada di `NOTICE`.
   - Kredit "© Seaghost Creative" dan tautan repo di layar Tentang tidak boleh dihapus.
4. **Rilis = APK bertanda tangan, bukan APK debug.** Jangan membagikan APK debug sebagai rilis.

## Build

```sh
export JAVA_HOME=~/tools/jdk-17.0.21.1+2
~/tools/gradle-8.14/bin/gradle assembleDebug --offline   # uji harian
~/tools/gradle-8.14/bin/gradle assembleRelease           # rilis (perlu online untuk lint)
~/tools/gradle-8.14/bin/gradle --stop                    # bebaskan CPU sesudah build
```

- Build release ditandatangani otomatis dengan keystore Seaghost; sandinya dibaca dari berkas di luar repo (`~/kunci/kilatdown.keystore.txt`). **Keystore dan sandinya tidak boleh di-commit atau disalin ke mana pun.** Kunci yang sama akan dipakai untuk versi Google Play.
- Rilis memakai R8. Kalau menambah pustaka yang memakai refleksi, tambahkan aturan keep di `app/proguard-rules.pro` lalu uji fitur itu di build release, bukan hanya debug.

## Versi desktop (Windows & Linux)

- Modul: `core/` (mesin, JVM murni: tanpa `android.*`), `app/` (Android), `desktop/` (Compose Multiplatform). Kode di `core` hanya boleh bicara ke OS lewat `Platform` (`Kilat.platform`). `Guard` ada di `core`, jadi berlaku untuk keduanya.
- Jalankan/bangun tanpa Android SDK: `gradle -PhanyaDesktop :desktop:run` / `:desktop:packageDeb`. Uji core: `gradle -PhanyaDesktop :core:test`.
- Versi desktop di `desktop/build.gradle.kts` (`versiDesktop`), terpisah dari versionName Android. `upgradeUuid` Windows **jangan diganti** (dipakai untuk memperbarui versi lama).
- Rilis desktop: tulis `docs/rilis-desktop/desktop-vX.Y.Z.md`, commit, lalu (dengan izin pemilik) dorong tag `desktop-vX.Y.Z`; GitHub Actions membangun .msi/.zip/.deb/.tar.gz dan melampirkannya. Tag `vX.Y.Z` tanpa awalan tetap milik Android (pemeriksa pembaruan Android mencari aset .apk, desktop mencari tag `desktop-v`).

## Langkah rilis

1. Naikkan `versionCode` dan `versionName` di `app/build.gradle.kts`.
2. Catat perubahan dan hasil uji di `docs/ROADMAP.md`.
3. `assembleRelease`, lalu periksa tanda tangan:
   `apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk`.
   SHA-256 sertifikat harus `3A:B9:27:15:…:4A:B6:63:E5` (lengkapnya di README).
4. Uji APK release di emulator: unduhan biasa, penolakan Layar Rumah, dan ekstraksi YouTube.
5. Dengan izin pemilik: commit, push, lalu `gh release create vX.Y.Z` dengan lampiran `KilatDown-vX.Y.Z.apk`.

## Catatan emulator (AVD `test34`, headless)

- Menu ⋮ dan dialog **tampil normal**. Kalau ada yang tidak tampil, itu bug app, bukan artefak emulator (dulu judul menu kosong karena atribut tanpa awalan `android:`).
- Build Gradle bersamaan dengan emulator bisa memicu dialog ANR *sistem* ("Process system isn't responding"). Pilih Wait, lalu jalankan `gradle --stop`.
- Saat app sudah terbuka, intent `ADD_URL` berikutnya masuk lewat `onNewIntent` (MainActivity `singleTop`).
