# Bedah Internet Download Manager (IDM) — Analisis REA
Tanggal: 2026-12-20 · Target: `idman643build20.exe` (resmi, internetdownloadmanager.com)

## 1. Metodologi & identitas artefak
| Artefak | SHA-256 | Ukuran | Format |
|---|---|---|---|
| Installer `idman643build20.exe` | `7ae9a65a10d26633eda1a4215ef11cb5dcefdca6af6b6ac5cd99831edd34e3bd` | 12.334.264 B | PE x86 + overlay |
| `IDMan.exe` (app utama, dari overlay) | `8c7dd0642c2b8d5f3e12e762b718842ed54d26ae1567ad60a02c1b4fe7e8e099` | 6.737.264 B | PE x86 32-bit |

Alat: MCP **REA v7.0.0** (`open_binary`, `inspect_binary_hardening`, evidence id `ev_fd0fe03e…` utk stub, `ev_8b1ce86f…` utk IDMan.exe) + objdump/strings/parser kontainer kustom.
Batasan: provider decompile (Ghidra/Hopper/IDA/Kuna) belum terkonfigurasi di mesin ini → temuan level kode (pseudo-code per fungsi) belum digali; semua kesimpulan di bawah berbasis header PE, tabel impor, RTTI/string, dan isi kontainer. Dekompilasi target-specific bisa tahap lanjut (pasang Ghidra 12.x ≥12.2 + `GHIDRA_INSTALL_DIR`).

## 2. Struktur installer (bukan NSIS/Inno — kontainer khusus Tonec)
- Stub PE x86 32-bit (image base 0x400000), impor statis cuma 7 DLL UI/sistem → bootstrap murni.
- **Overlay 12.239.032 byte** setelah section PE berakhir: rekaman `[header u32][stream zlib]` berganda, diakhiri marker ASCII `!--END FILE--!` di offset 0xBC0AFE.
- Parser kcustom sukses menarik **188 anggota**: 45 biner PE (x86 + x64 + beberapa ARM64 valid), 3 ZIP (ekstensi browser), sisanya resource/DLL pendukung.
- Authenticode stub: ada (rantai DigiCert terlihat di string); REA mencatat presence, bukan validity.

## 3. Stack IDMan.exe (fakta dari biner)
- **Bahasa/runtime**: C++ Microsoft (MSVC) dengan **MFC** — bukti: `mfcm90.dll` (MFC 9.0 / VS2008) di string, RTTI descriptor berprefiks `U`/`C` ala ATL/MFC (`.?AV?$CArray@PAVCDownloadQueue@@…`).
- **Arsitektur**: app utama **x86 32-bit** (walau namanya "idman64"); komponen x64 AND ARM64 ikut dibundel (machine 0x8664 & 0xAA64 terverifikasi PE-valid).
- **Jaringan**: tidak ada WinINet/WinHTTP/WS2_32 di impor statis → pemuatan dinamis/tersirat; string `wininet.dll`, `schannelsll`(schannel), banyak pesan error WinSock ("WinSock DLL runs over", dead host/network) → stack HTTP sendiri di atas Winsock/WinINet + TLS via Schannel.
- **Hardening (REA)**: ASLR/DynamicBase ✓, NX ✓, Authenticode ✓, debug record ✓; CFG/guard_cf: tidak(diadakan linker), force-integrity ✗ — cukup standar untuk aplikasi legacy.
- **Komplemen utama** (dari string/nama file di dalam biner):
  - `IDMShellExt.dll` — integrasi shell (context menu)
  - `IDMIECC64.dll` — ActiveX/IE control
  - `NPIDMan1.dll` / `NPIDMan2.dll` — plugin NPAPI lama (jejak historis browser integration)
  - `idmcchandler2.dll` / `idmcchandler2_64.dll` — handler Chromium/Chrome ("components2/…")
  - `idmmzcc.dll/.jar` — integrasi Mozilla/Firefox
  - `sidmvs.dll` (video downloader?), `sidmindex.dll` (site indexer/grabber), `sidmmkb.dll`, `sidmvmprs.dll`
  - `sdownlWithIDM64.dll`, `IDMGetAll64.dll` ("download semua link")
  - `idmftype.dll` — asosiasi tipe file
  - `IDManTypeInfo.tlb` — **type library COM** (cocok dengan dokumentasi publik COM API `ICIDMLinkTransmitter2`)
  - `idman.chm` — help file
- **Kelas internal teridentifikasi (RTTI)**: `CDownloadQueue`, `CList<UIDMSTRUCT_QUEUEITEM>`, `CSchedulerOfGrabberProject`, array `UIDMGRABBER_PROJECTINFO`, `UIDMGRABBER_CUSTOMTEMPLATE`, `UIDM_BROWSERINTINFO`/`UIDMSTRUCT_BROWSERINT`, `USUsedProxyFromBrowser`, `AccessibleProxy`.

## 4. Ekstensi browser yang tertanam (isi 3 ZIP)
1. **Chrome** (manifest.json, background.js, content.js, document.js, welcome.html, captured.html, debug.js) — arsitektur MV dengan halaman background + content script.
2. **Firefox XUL #1** (install.rdf, chrome.manifest, chrome/idmmzcc.jar, components/idmhelper5.js, idmmzcc.dll, META-INF/zigbert.rsa).
3. **Firefox XUL #2** (varian idmhelper8/11.js, META-INF/mozilla.rsa).

## 5. Peta fitur — dengan buktinya
| Fitur | Bukti di biner |
|---|---|
| Akselerasi download (segmentation) | marker `#ANVATO-SEGMENT-INFO:`; meta tag tertanam "increases download speed with built-in download logic accelerator" |
| Resume/lanjutkan | string panduan resume saat server bermasalah; pesan "Try to resume this download at a later time" |
| Queue & retry otomatis | `CDownloadQueue`; teks "You can leave this file alone in the queue… IDM will retry to download the file from the beginning until it downloads successfully" |
| Scheduler & auto-resume terjadwal | `CSchedulerOfGrabberProject`; "All stopped downloads will be resumed automatically at %02d:%02d…" |
| Download limits / kuota | rujukan "change settings in Download Limits" |
| Site Grabber + template kustom | `UIDMGRABBER_PROJECTINFO`, `UIDMGRABBER_CUSTOMTEMPLATE`; filter "All Video files of the web site" |
| Integrasi browser multi-browser | modul per-browser (§4); dukungan incognito Chrome; deteksi konflik driver **Kaspersky TDI**; pasang ekstensi Edge dari Microsoft Store |
| Proxy dari browser | `USUsedProxyFromBrowser`, `AccessibleProxy` |
| Scan antivirus pasca-download | pesan exception antivirus + "set up antivirus scan on this dialog" |
| Automation/COM | `IDManTypeInfo.tlb` + API publik SendLinkToIDM2 |
| Lisensi/registrasi | string "Internet Download Manager Registration"; ADVAPI32 (registry) |

## 6. Implikasi untuk KilatDown (Android) — Roadmap "lebih powerfull"
**Sudah dimiliki KilatDown v0.1** (teruji di emulator): segmentasi paralel 1–16 koneksi, resume per segmen + **validasi ETag/Last-Modified saat resume (melampaui IDM)**, verifikasi ukuran akhir, retry backoff 4x, FGS dataSync + wake lock, notifikasi progres, share-intent, persisten antar-restart, opsi paksa IPv4 (build terbaru).

**Gap vs IDM → rencana v0.2 (prioritas):**
1. **Dynamic re-segmentation** (jantung kecepatan IDM): pantau throughput per koneksi; kalau satu koneksi melambat/mati, belah segmen terbesar yang belum selesai ke koneksi sehat — IDM doing exactly this; kita masih statis.
2. **Bandwidth limiter** (token bucket MB/s) + **pause semua/lanjut semua** — IDM punya Download Limits, kita belum.
3. **Scheduler sederhana**: jadwalkan mulai tugas (alarm exact + Doze-safe), auto-pause siang hari.
4. **Kategori/organisasi otomatis** per ekstensi ke subfolder Download.
5. **Batch import**: banyak URL dari clipboard/share/text file.

**Diferensiator v0.3 (tidak ada padanan obvious di IDM Android):**
6. **m3u8/HLS downloader**: deteksi playlist → unduh segmen paralel → rangkai (pemburu video mobile).
7. **Site grabber lite**: tempel URL situs → scrap daftar media/file → choose & batch add.
8. **Cookie/auth header per-task** untuk situs terlindungi.

Catatan legal: analisis ini untuk riset interoperability/edukasi (sesuai guidelines REA); fitur HLS/grabber harus tetap patuh ToS situs target.

## 7. Tahap lanjutan (opsional)
Dekompile fungsi spesifik (algoritme segmentation, persistensi queue) dengan memasang Ghidra 12.x + JDK ≥21 lalu set `GHIDRA_INSTALL_DIR` untuk provider REA — butuh persetujuan karena unduhan ~400 MB + ubah konfigurasi server MCP.
