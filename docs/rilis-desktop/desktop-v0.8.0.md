Integrasi browser untuk KilatDown Windows & Linux.

- **Ekstensi browser** (Chrome, Edge, Brave, Firefox): unduhan dari browser otomatis diambil alih KilatDown, menu klik kanan "Download dengan KilatDown", dan tombol **"Download video"** yang melayang di atas video (YouTube dan stream HLS)
- Cookie dan Referer dari browser ikut terbawa, jadi tautan yang butuh login dan video HLS yang dijaga Referer tetap bisa diunduh
- Video yang diambil dari halaman diberi nama sesuai judul halaman, bukan nama acak seperti `index.m3u8`
- Menu ⋮ → *Integrasi browser…* untuk menyalakan/mematikan. Aplikasi hanya menerima kiriman dari ekstensi di komputer yang sama (127.0.0.1)

Ekstensi sudah ada di dalam aplikasi: menu ⋮ → *Integrasi browser…* → *Buka folder*, lalu pasang lewat *Load unpacked* di `chrome://extensions` (langkah lengkap di dialog itu dan di `ekstensi/README.md`).

**Berkas**
- Windows 10/11: `KilatDown-0.8.0-windows-x64.msi` (tanpa hak admin, pasang di atas versi lama) atau `…-portable.zip`
- Ubuntu/Debian: `kilatdown_0.8.0_amd64.deb` → `sudo apt install ./kilatdown_0.8.0_amd64.deb`
- Linux lain: `KilatDown-0.8.0-linux-x64.tar.gz`, jalankan `KilatDown/bin/KilatDown`
- Ekstensi browser: `KilatDown-ekstensi-0.8.0.zip`

Cocokkan hash berkas dengan `SHA256SUMS-*.txt`.

© 2026 Seaghost Creative · GPL-3.0-or-later dengan syarat tambahan (lihat NOTICE).
