// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

// Latar ekstensi KilatDown: bicara dengan aplikasi desktop di 127.0.0.1,
// menangkap unduhan browser, menu klik kanan, dan mencatat stream video per tab.

const PORTS = [47127, 47128, 47129, 47130, 47131];
const BAWAAN = {
  tangkap: true,
  tombolVideo: true,
  jenis: "zip rar 7z tar gz tgz bz2 xz iso img exe msi apk deb rpm appimage dmg pkg " +
         "mp4 mkv webm avi mov flv m4v wmv mp3 m4a flac wav aac ogg opus pdf epub bin"
};

async function setelan() {
  return { ...BAWAAN, ...(await chrome.storage.local.get(Object.keys(BAWAAN))) };
}

// ---------- jembatan ke aplikasi ----------

let portAktif = null;

async function panggil(port, jalur, isi) {
  const r = await fetch(`http://127.0.0.1:${port}${jalur}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(isi || {}),
    signal: AbortSignal.timeout(2000)
  });
  const j = await r.json();
  if (!r.ok) throw new Error(j && j.pesan || ("HTTP " + r.status));
  return j;
}

/** Cari aplikasi KilatDown yang sedang jalan. null = tidak ditemukan. */
async function ping() {
  const urutan = portAktif ? [portAktif, ...PORTS.filter(p => p !== portAktif)] : PORTS;
  for (const p of urutan) {
    try {
      const j = await panggil(p, "/ping");
      if (j && j.app === "KilatDown") { portAktif = p; return j; }
    } catch (e) { /* coba port berikutnya */ }
  }
  portAktif = null;
  return null;
}

async function cookieUntuk(url) {
  try {
    const list = await chrome.cookies.getAll({ url });
    return list.map(c => `${c.name}=${c.value}`).join("; ");
  } catch (e) { return ""; }
}

/** Kirim URL ke KilatDown. Hasil: {ok, pesan}. */
async function kirim(urls, { referer = "", nama = "", denganCookie = true, kualitas = "" } = {}) {
  const info = await ping();
  if (!info) return { ok: false, mati: true, pesan: "KilatDown belum dibuka. Buka aplikasinya lalu coba lagi." };
  const isi = { urls, referer, nama, kualitas, userAgent: navigator.userAgent };
  if (denganCookie && urls.length === 1) isi.cookie = await cookieUntuk(urls[0]);
  try {
    const j = await panggil(portAktif, "/tambah", isi);
    return { ok: j.ditambah > 0, pesan: j.pesan };
  } catch (e) {
    return { ok: false, pesan: "Gagal mengirim ke KilatDown: " + e.message };
  }
}

function kabari(judul, pesan) {
  chrome.notifications.create({
    type: "basic", iconUrl: "ikon/ikon-128.png", title: judul, message: pesan || ""
  }).catch(() => {});
}

// ---------- YouTube ----------

/** URL halaman YouTube yang bisa diolah KilatDown (watch/shorts/embed/youtu.be), atau null. */
function urlYouTube(u) {
  let x;
  try { x = new URL(u); } catch (e) { return null; }
  const h = x.hostname.replace(/^(www|m|music)\./, "");
  if (h === "youtu.be" && x.pathname.length > 1) return u;
  if (h !== "youtube.com" && h !== "youtube-nocookie.com") return null;
  if (x.pathname === "/watch" && x.searchParams.get("v")) return `https://www.youtube.com/watch?v=${x.searchParams.get("v")}`;
  const m = x.pathname.match(/^\/(shorts|embed|live)\/([A-Za-z0-9_-]{6,})/);
  if (m) return `https://www.youtube.com/watch?v=${m[2]}`;
  return null;
}

// ---------- tangkap unduhan browser ----------

const lewati = new Set(); // URL yang sengaja dikembalikan ke browser (KilatDown menolak/gagal)

function namaDari(item) {
  const f = (item.filename || "").split(/[\\/]/).pop();
  if (f && f.includes(".")) return f;
  try { return decodeURIComponent(new URL(item.finalUrl || item.url).pathname.split("/").pop() || ""); }
  catch (e) { return ""; }
}

function cocokJenis(nama, jenis) {
  const daftar = jenis.toLowerCase().split(/[\s,]+/).filter(Boolean);
  if (daftar.includes("*")) return true;
  const ext = nama.includes(".") ? nama.split(".").pop().toLowerCase() : "";
  return ext !== "" && daftar.includes(ext);
}

async function ambilAlih(item) {
  const url = item.finalUrl || item.url;
  if (!/^https?:/i.test(url) || item.incognito || item.byExtensionId) return;
  if (lewati.has(url)) { lewati.delete(url); return; }
  const s = await setelan();
  if (!s.tangkap) return;
  const nama = namaDari(item);
  if (!cocokJenis(nama, s.jenis)) return;
  if (!(await ping())) return; // aplikasi tidak jalan: biarkan browser yang mengunduh

  try { await chrome.downloads.cancel(item.id); } catch (e) {}
  chrome.downloads.erase({ id: item.id }).catch(() => {});
  const h = await kirim([url], { referer: item.referrer || "", nama });
  if (h.ok) { kabari("Diambil alih KilatDown", nama || url); return; }
  // Ditolak/gagal: kembalikan ke browser agar unduhan tidak hilang
  kabari("KilatDown", h.pesan);
  if (!/dilindungi/i.test(h.pesan || "")) {
    lewati.add(url);
    chrome.downloads.download({ url }).catch(() => {});
  }
}

const ditangani = new Set(); // id unduhan yang sudah diperiksa (jangan dua kali)

function proses(item) {
  if (ditangani.has(item.id)) return;
  ditangani.add(item.id);
  if (ditangani.size > 500) ditangani.delete(ditangani.values().next().value);
  ambilAlih(item);
}

if (chrome.downloads.onDeterminingFilename) {
  // Chrome/Edge/Brave: nama berkas sudah pasti (sesudah header server terbaca)
  chrome.downloads.onDeterminingFilename.addListener((item, saran) => {
    saran();
    proses(item);
  });
}
// Firefox (onCreated sudah membawa nama akhir), dan cadangan untuk Chrome bila
// onDeterminingFilename tidak terpanggil (mis. browser dikendalikan alat otomasi).
chrome.downloads.onCreated.addListener(item => {
  const tunda = chrome.downloads.onDeterminingFilename ? 400 : 0;
  setTimeout(async () => {
    if (ditangani.has(item.id)) return;
    const [kini] = await chrome.downloads.search({ id: item.id }).catch(() => []);
    if (kini && kini.state === "in_progress") proses(kini);
  }, tunda);
});

// ---------- deteksi stream/video per tab ----------

const POLA_HLS = /\.m3u8(\?|$)/i;
const POLA_VIDEO = /\.(mp4|webm|mkv|m4v|mov|flv)(\?|$)/i;
const MIME_HLS = /mpegurl/i;
const MIME_VIDEO = /^video\/(mp4|webm|x-matroska|quicktime|x-flv)/i;

async function mediaTab(tabId) {
  const k = "media_" + tabId;
  return (await chrome.storage.session.get(k))[k] || [];
}

async function catatMedia(tabId, entri) {
  const k = "media_" + tabId;
  const list = await mediaTab(tabId);
  if (list.some(m => m.url === entri.url)) return;
  list.push(entri);
  await chrome.storage.session.set({ [k]: list.slice(-20) });
}

chrome.webRequest.onHeadersReceived.addListener(d => {
  if (d.tabId < 0 || d.statusCode >= 400) return;
  if (/^https?:\/\/(127\.0\.0\.1|localhost)[:/]/.test(d.url)) return;
  if (/googlevideo\.com|\.youtube\.com/.test(d.url)) return; // YouTube lewat URL halaman
  const h = Object.fromEntries((d.responseHeaders || []).map(x => [x.name.toLowerCase(), x.value || ""]));
  const ct = h["content-type"] || "";
  let jenis = null;
  if (MIME_HLS.test(ct) || POLA_HLS.test(d.url)) jenis = "HLS";
  else if (MIME_VIDEO.test(ct) || (POLA_VIDEO.test(d.url) && d.type === "media")) jenis = "Video";
  if (!jenis) return;
  // ukuran total dari Content-Range ("bytes 0-1/12345") atau Content-Length
  const total = Number((h["content-range"] || "").split("/")[1]) || Number(h["content-length"]) || 0;
  if (jenis === "Video" && total > 0 && total < 300 * 1024) return; // potongan kecil / iklan
  catatMedia(d.tabId, { url: d.url, jenis, ukuran: total, halaman: d.initiator || "", waktu: Date.now() });
}, { urls: ["http://*/*", "https://*/*"], types: ["media", "xmlhttprequest", "other"] }, ["responseHeaders"]);

// Pindah halaman = daftar media lama dibuang
chrome.tabs.onUpdated.addListener((tabId, ubah) => {
  if (ubah.url) chrome.storage.session.remove("media_" + tabId);
});
chrome.tabs.onRemoved.addListener(tabId => chrome.storage.session.remove("media_" + tabId));

/** Kandidat video untuk tombol melayang: [{url, label}] */
async function kandidat(tabId, halaman, src) {
  const yt = urlYouTube(halaman);
  if (yt) return [{ url: yt, label: "Video YouTube ini", youtube: true }];
  const list = (await mediaTab(tabId)).slice();
  if (src && /^https?:/i.test(src) && !list.some(m => m.url === src)) list.push({ url: src, jenis: "Video", ukuran: 0 });
  // HLS dulu (master biasanya muncul pertama), lalu video terbesar
  list.sort((a, b) => (a.jenis === b.jenis ? (b.ukuran || 0) - (a.ukuran || 0) : a.jenis === "HLS" ? -1 : 1));
  return list.slice(0, 6).map(m => ({ url: m.url, label: labelMedia(m) }));
}

function labelMedia(m) {
  let nama = "";
  try { nama = decodeURIComponent(new URL(m.url).pathname.split("/").pop()); } catch (e) {}
  const uk = m.ukuran > 0 ? " · " + (m.ukuran >= 1 << 30 ? (m.ukuran / (1 << 30)).toFixed(1) + " GB" : (m.ukuran / (1 << 20)).toFixed(1) + " MB") : "";
  return `${m.jenis}${uk} · ${nama.slice(-40) || m.url.slice(0, 40)}`;
}

// ---------- pesan dari konten & popup ----------

chrome.runtime.onMessage.addListener((msg, sender, balas) => {
  (async () => {
    const tabId = sender.tab ? sender.tab.id : msg.tabId;
    const halamanAtas = sender.tab ? sender.tab.url : "";
    switch (msg.tipe) {
      case "videoDiklik": {
        // Halaman bingkai (embed) dulu, lalu halaman utama tab
        const list = await kandidat(tabId, urlYouTube(msg.halaman) ? msg.halaman : (halamanAtas || msg.halaman), msg.src);
        if (list.length === 0) return balas({ ok: false, pesan: "Video belum terdeteksi. Putar videonya sebentar, lalu klik lagi." });
        if (list.length === 1) return balas(await kirimKandidat(list[0], halamanAtas || msg.halaman, sender.tab && sender.tab.title));
        return balas({ pilihan: list });
      }
      case "kirimPilihan":
        return balas(await kirimKandidat({ url: msg.url, youtube: !!urlYouTube(msg.url) }, halamanAtas || msg.halaman,
          sender.tab && sender.tab.title));
      case "status":
        return balas({ app: await ping() });
      default:
        return balas({});
    }
  })();
  return true; // jawaban async
});

async function kirimKandidat(k, halaman, judul) {
  // YouTube: KilatDown mengekstrak sendiri (judul juga diambil sendiri), tanpa cookie/referer browser
  if (k.youtube) return kirim([k.url], { denganCookie: false });
  return kirim([k.url], { referer: halaman || "", nama: namaVideo(judul, k.url) });
}

/**
 * Nama berkas video dari judul tab, seperti IDM ("Judul Film.mp4"), bukan nama acak dari URL ("index.m3u8").
 * HLS dikirim tanpa ekstensi: KilatDown menambahkan .ts / .mp4 sesuai isi stream.
 */
function namaVideo(judul, url) {
  const j = (judul || "").replace(/[\\/:*?"<>|\u0000-\u001f]+/g, " ").replace(/\s+/g, " ").trim().slice(0, 150);
  if (!j || /^https?:/i.test(j)) return "";
  let ext = "";
  try { ext = (new URL(url).pathname.match(/\.(mp4|webm|mkv|m4v|mov|flv|mp3|m4a|ogg|opus|wav|flac)$/i) || [, ""])[1]; } catch (e) {}
  if (POLA_HLS.test(url)) return j;
  return ext ? `${j}.${ext.toLowerCase()}` : "";
}

// ---------- menu klik kanan ----------

function pasangMenu() {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({ id: "tautan", title: "Download dengan KilatDown", contexts: ["link", "video", "audio"] });
    chrome.contextMenus.create({ id: "halaman", title: "Download video ini dengan KilatDown", contexts: ["page"],
      documentUrlPatterns: ["*://*.youtube.com/*", "*://youtu.be/*"] });
  });
}
chrome.runtime.onInstalled.addListener(pasangMenu);
chrome.runtime.onStartup.addListener(pasangMenu);

chrome.contextMenus.onClicked.addListener(async (info, tab) => {
  let url = info.linkUrl || info.srcUrl || info.pageUrl;
  let opsi = { referer: info.pageUrl || "" };
  const yt = urlYouTube(url) || (info.menuItemId === "halaman" && urlYouTube(info.pageUrl));
  if (yt) { url = yt; opsi = { denganCookie: false }; }
  else if (!/^https?:/i.test(url)) {
    // blob:/data: (video MSE) -> pakai stream yang terdeteksi di tab ini
    const list = tab ? await kandidat(tab.id, info.pageUrl || "", "") : [];
    if (!list.length) return kabari("KilatDown", "Video belum terdeteksi. Putar videonya sebentar, lalu coba lagi.");
    url = list[0].url;
    opsi.nama = namaVideo(tab && tab.title, url);
  } else if (info.mediaType === "video" || info.mediaType === "audio") {
    opsi.nama = namaVideo(tab && tab.title, url); // klik kanan pada video/audio: nama dari judul halaman
  }
  const h = await kirim([url], opsi);
  kabari(h.ok ? "Ditambahkan ke KilatDown" : "KilatDown", h.ok ? url : h.pesan);
});
