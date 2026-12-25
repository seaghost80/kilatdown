<div align="center">

<img src="docs/img/logo.svg" width="128" alt="KilatDown logo">

# KilatDown

**A fast download manager for Android, Windows & Linux, born from taking Internet Download Manager apart.**

*Seaghost Creative · Reverse Engineering Lab · Project #001*

![Version](https://img.shields.io/badge/version-0.7.1-2BE08A)
![Android](https://img.shields.io/badge/Android-13%2B%20(API%2033)-3ddc84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5-7f52ff?logo=kotlin&logoColor=white)
![License](https://img.shields.io/badge/license-GPL--3.0-blue)

**English** · [Bahasa Indonesia](README.id.md)

</div>

---

> The interface is in English by default and switches to Indonesian when the device language is Indonesian (from 0.7.1; 0.7.0 and older are Indonesian only).

## The story

Internet Download Manager (IDM) is famous for being fast on Windows. We wanted to know **why**, and then bring the same ideas to Android.

Two steps:

1. **Dissect.** The official IDM installer (`idman643build20.exe`) was examined as a *black box*: the installer container format, PE headers, import tables, C++ RTTI, strings, and the browser extensions it ships. The result is a feature map **backed by evidence from the binary itself**, not guesswork. Full write-up (Indonesian): [`docs/BEDAH-IDM-REA.md`](docs/BEDAH-IDM-REA.md).
2. **Rebuild.** Every KilatDown feature was written from scratch in Kotlin. Not a single line of IDM code was copied or decompiled. Only the *ideas* behind what makes IDM fast were taken.

## Key findings from the IDM dissection

| Finding | Evidence |
|---|---|
| The installer uses a custom container, not NSIS/Inno | A 12.2 MB overlay of `[header][zlib]` records ending with the marker `!--END FILE--!`; 188 members extracted |
| Core app is C++ MFC (VS2008), 32-bit | `mfcm90.dll`, MFC-style RTTI descriptors |
| Its own HTTP stack on top of WinSock + Schannel | No WinINet/WinHTTP in the static imports; WinSock error messages embedded |
| Queue, scheduler and site grabber are core classes | `CDownloadQueue`, `CSchedulerOfGrabberProject`, `UIDMGRABBER_PROJECTINFO` |
| Browser integration per browser family | A Chrome extension plus two XUL Firefox variants inside the installer |

The key is **dynamic segmentation**: a slow connection is never allowed to hold the download back; its remaining work is split and handed to healthy connections. KilatDown implements this idea with a *work-stealing* engine.

## Features

**Download engine**
- Parallel downloads over 1–16 connections with **dynamic chunks (work-stealing)**; a *watchdog* moves stalled chunks to other connections
- The file is split evenly per connection, with an IDM-style **progress bar split per connection** (0.7.1)
- Per-chunk resume with **ETag/Last-Modified validation** (stricter than IDM)
- *Retry* and pause continue from where they stopped, including half-finished YouTube videos (0.7.1)
- Final size check plus an **automatic SHA-256** once finished
- Global bandwidth limiter (token bucket), pause/resume all
- Survives force-stop and reboot: downloads resume on their own, deliberate pauses stay paused
- IPv4 pinned per socket to avoid IPv6 timeouts on mobile networks

**Video**
- **HLS/m3u8** downloader: picks the best variant, downloads segments in parallel, supports `BYTERANGE` and fMP4 (`EXT-X-MAP`), refuses DRM with a clear message
- **YouTube** via NewPipeExtractor, including whole playlists
- **Instagram** (public accounts): Reels, videos, photos and carousels; share straight from the Instagram app (0.7.1)
- **Optional Instagram login** (Android, 0.7.3) for posts Instagram refuses to show without an account, such as age-restricted ones. Public posts still download without it. Instagram may restrict accounts used with downloaders, so avoid your main account
- **Home-made MP4 merger** (`Mp4Merger.kt`): separate video and audio into one file, progressive and CMAF/fMP4, no ffmpeg needed
- Quality from 2160p down to 360p or audio only; **480p by default**, so nobody downloads a huge 4K file by accident (0.7.1)

**Torrent**
- `.torrent` files and `magnet:` links; downloaded in order from the start, can be paused and resumed, stops at 100% without seeding
- Engine written from scratch with no extra libraries: HTTP/UDP trackers, DHT, magnet metadata from peers, PEX, SHA-1 check of every piece, peers sending corrupt data are banned automatically
- Multi-file torrents are saved as a folder, subfolders included
- Use it only for legal or openly licensed content

**IDM-style interface**
- Toolbar with *Resume all* / *Pause all* and the total speed under the title
- Category filters (All · Running · Unfinished · Finished · Video · Audio · Archive · ...) with counts, replacing IDM's category tree
- Download rows with file-type icon, size, percentage, speed and time left
- Navy and neon-green theme matching the logo; dark by default, light theme in the menu
- Update banner: tells you when a new version is on GitHub, downloads it, and opens the Android installer (only when you tap Update)

**Privacy.** Once a day, together with the update check, KilatDown sends its version number and a random ID (created once at install) to `aplikasi.seaghostcreative.com`, so we know how many installs are active. No name, account, download addresses or file lists are sent. The full code is in `Updater.kt`.

If you choose to log in to Instagram, you do it on Instagram's own page inside the app. KilatDown does not read your password. The session stays in the app's storage on the phone, is excluded from backups, is only sent to Instagram, and is removed with ⋮ › Log out of Instagram.

**Everyday use**
- Automatic categories in `Download/KilatDown/{Video,Audio,Arsip,Aplikasi,Dokumen,Gambar,...}`
- One-off or repeating (daily/weekly) scheduled downloads
- Custom headers, cookies and User-Agent per download
- Add many URLs at once, receive links from the Share menu, automatic offer from the clipboard
- Automation intent for Tasker/adb:
  ```sh
  adb shell am start -a com.kilatdown.ADD_URL --es url "https://example.com/file.zip" --es quality 720
  ```

## Windows & Linux

The desktop version uses the same download engine (the `core` module). Download it from [**Releases**](../../releases) (releases tagged `desktop-v…`):

| OS | File |
|---|---|
| Windows 10/11 (64-bit) | `KilatDown-…-windows-x64.msi` (installs without admin rights) or `…-portable.zip` |
| Ubuntu/Debian (64-bit) | `kilatdown_…_amd64.deb` → `sudo apt install ./kilatdown_…_amd64.deb` |
| Other Linux | `KilatDown-…-linux-x64.tar.gz`, run `KilatDown/bin/KilatDown` |

Downloads go to `Downloads/KilatDown/<category>` (changeable in the menu). Install **ffmpeg** (optional) so high-resolution WebM YouTube videos can be merged into one file too; without ffmpeg KilatDown picks MP4 formats. Add a download from a terminal: `KilatDown "https://example.com/file.zip"`.

**Browser integration** (desktop 0.8.0+): install the KilatDown extension in Chrome/Edge/Brave/Firefox. Browser downloads are taken over by KilatDown, there is a right-click menu, and a floating **"Download video"** button over videos (YouTube & HLS). Setup (Indonesian): [`ekstensi/README.md`](ekstensi/README.md).

## Download (Android)

The APK is on the [**Releases**](../../releases) page, signed by Seaghost Creative. Requires Android 13 or newer.

Certificate fingerprint (SHA-256), to verify the APK is genuine:
```
3A:B9:27:15:59:40:C7:7C:1B:33:59:23:69:81:0E:23:3C:02:75:F3:81:B0:7A:61:D3:A4:62:1F:4A:B6:63:E5
```

> Tested on the Android 14 emulator and on a real Android phone.

## Build it yourself

You need JDK 17+, Android SDK 34 and Gradle 8.14 or newer.

```sh
git clone https://github.com/seaghost80/kilatdown.git
cd kilatdown
echo "sdk.dir=/path/to/android-sdk" > local.properties
gradle assembleDebug
# output: app/build/outputs/apk/debug/app-debug.apk (package com.seaghostcreative.kilatdown.debug)

# desktop (no Android SDK needed):
gradle -PhanyaDesktop :desktop:run              # run
gradle -PhanyaDesktop :desktop:packageDeb       # Linux .deb (packageMsi on Windows)
```

## Code layout

Three modules: `core/` (pure-JVM download engine, shared), `app/` (Android), `desktop/` (Windows & Linux, Compose Multiplatform). Code comments are in Indonesian.

| File | Contents |
|---|---|
| `Platform.kt` | Interface separating Android and desktop (storage, settings, merger) |
| `Engine.kt` | Download engine: dynamic chunks, HLS, bandwidth limiter, retries |
| `DownloadService.kt` | Foreground service, notifications, scheduler |
| `YouTubeBridge.kt` | Bridge to NewPipeExtractor |
| `InstagramBridge.kt` | Media fetcher for public Instagram accounts |
| `Torrent.kt` / `Dht.kt` | BitTorrent engine: peers, trackers, magnet, PEX, DHT |
| `Mp4Merger.kt` | Hand-written MP4/CMAF video+audio merger |
| `Mux.kt` | Merging through MediaMuxer + output validation |
| `SslV4.kt` | TLS sockets with pinned IPv4 |
| `Guard.kt` | Refusal of protected content |
| `Updater.kt` | Update checker using GitHub Releases |
| `Repo.kt` / `Model.kt` | Storage and the download task model |
| `MainActivity.kt` / `DownloadAdapter.kt` | Android interface |
| `desktop/…/Main.kt`, `Ui.kt`, `Antrian.kt` | Window, tray, interface and queue of the desktop version |

The history of every version and its test results is in [`docs/ROADMAP.md`](docs/ROADMAP.md) (Indonesian).

## Protected content

KilatDown refuses to download from **Layar Rumah**, Seaghost Creative's private media server, through any entry point: its domains, its stream address patterns, and its server's characteristic responses. The logic is in [`Guard.kt`](core/src/main/kotlin/com/kilatdown/Guard.kt).

## Legal notes

- The IDM dissection was done for **interoperability research and education**, on the official installer, without decompiling code and without touching its licensing mechanism. KilatDown contains no IDM code, assets or trademarks. *Internet Download Manager* is a trademark of Tonec Inc.; this project is not affiliated with it.
- Use KilatDown in line with the terms of service of the sites you download from and the copyright law that applies to you.

## License

Copyright © 2026 Seaghost Creative.

KilatDown is free software under [GPL-3.0-or-later](LICENSE), **with additional terms** under section 7 of GPL-3.0 (full text in [`NOTICE`](NOTICE)):

- **Attribution required.** Derived apps must keep showing *"Based on KilatDown by Seaghost Creative"* with a link to this repository on an About screen or equivalent place.
- **Mark modified versions.** Modified versions must not claim to be the original KilatDown or a Seaghost Creative product.
- **Name and logo are not licensed.** The name "KilatDown", the name "Seaghost Creative" and the Neon Arrow logo may not be used as the name or icon of a derived app. Distributed derived apps must use their own name and icon.

KilatDown uses [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0) without modification.

---

<div align="center">

**Seaghost Creative** · *Made in silence, loud in use.*

</div>
