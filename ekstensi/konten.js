// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

// Tombol "Download video" yang melayang di pojok kanan atas setiap video yang cukup besar.
(() => {
  if (window.__kilatdown) return;
  window.__kilatdown = true;

  const MIN_W = 240, MIN_H = 135;
  let aktif = true;
  const tombol = new Map(); // video -> {host, root, tutup}

  chrome.storage.local.get("tombolVideo").then(s => { aktif = s.tombolVideo !== false; });
  chrome.storage.onChanged.addListener((u, area) => {
    if (area === "local" && u.tombolVideo) { aktif = u.tombolVideo.newValue !== false; if (!aktif) hapusSemua(); }
  });

  const CSS = `
    :host { all: initial; }
    .kd { position: fixed; z-index: 2147483647; display: flex; gap: 4px; align-items: flex-start;
          font: 600 13px/1 system-ui, -apple-system, "Segoe UI", Ubuntu, sans-serif; }
    .btn { display: flex; align-items: center; gap: 6px; padding: 8px 12px; border: 0; border-radius: 18px;
           background: #0B1220ee; color: #E8F5EE; cursor: pointer; box-shadow: 0 2px 10px #0008;
           border: 1px solid #2BE08A88; transition: transform .1s, background .1s; }
    .btn:hover { background: #10261Bf5; transform: translateY(-1px); }
    .btn svg { width: 14px; height: 14px; }
    .x { width: 22px; height: 22px; border-radius: 11px; border: 0; background: #0B1220cc; color: #9FB3A8;
         cursor: pointer; font: 700 13px/22px system-ui, sans-serif; padding: 0; }
    .menu { position: absolute; top: 38px; right: 26px; min-width: 260px; max-width: 420px; background: #0B1220f8;
            border: 1px solid #2BE08A66; border-radius: 10px; padding: 4px; box-shadow: 0 6px 20px #000a; }
    .menu button { display: block; width: 100%; text-align: left; padding: 8px 10px; border: 0; border-radius: 6px;
                   background: none; color: #E8F5EE; font: 500 12px/1.3 system-ui, sans-serif; cursor: pointer;
                   white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .menu button:hover { background: #2BE08A22; }
    .toast { position: absolute; top: 38px; right: 26px; width: max-content; max-width: 320px; padding: 8px 12px; border-radius: 8px;
             background: #0B1220f5; color: #E8F5EE; font: 500 12px/1.35 system-ui, sans-serif;
             box-shadow: 0 4px 14px #0009; }
    .toast.ok { border-left: 3px solid #2BE08A; } .toast.galat { border-left: 3px solid #FF6B6B; }
  `;

  function buat(video) {
    const host = document.createElement("kilatdown-tombol");
    const root = host.attachShadow({ mode: "closed" });
    const el = (tag, attr = {}, ...anak) => {
      const n = document.createElement(tag);
      Object.entries(attr).forEach(([k, v]) => n.setAttribute(k, v));
      anak.forEach(a => n.append(a));
      return n;
    };
    const NS = "http://www.w3.org/2000/svg";
    const svg = document.createElementNS(NS, "svg"); svg.setAttribute("viewBox", "0 0 24 24");
    const jalur = document.createElementNS(NS, "path");
    jalur.setAttribute("fill", "#2BE08A"); jalur.setAttribute("d", "M14 2 5 14h6l-2 8 10-13h-6l3-7z");
    svg.append(jalur);
    const wadah = el("div", { class: "kd" },
      el("button", { class: "btn", title: "Download dengan KilatDown" }, svg, el("span", {}, "Download video")),
      el("button", { class: "x", title: "Sembunyikan" }, "×"));
    root.append(el("style", {}, CSS), wadah);
    const data = { host, root, wadah, tutup: false };
    root.querySelector(".btn").addEventListener("click", e => { e.preventDefault(); e.stopPropagation(); klik(video, data); });
    root.querySelector(".x").addEventListener("click", e => { e.preventDefault(); e.stopPropagation(); data.tutup = true; host.remove(); });
    document.documentElement.appendChild(host);
    tombol.set(video, data);
    return data;
  }

  function bersihkanSisipan(data) {
    data.root.querySelectorAll(".menu,.toast").forEach(n => n.remove());
  }

  function toast(data, teks, jenis) {
    bersihkanSisipan(data);
    const t = document.createElement("div");
    t.className = "toast " + (jenis || "");
    t.textContent = teks;
    data.wadah.appendChild(t);
    setTimeout(() => t.remove(), 4000);
  }

  async function klik(video, data) {
    bersihkanSisipan(data);
    let h;
    try {
      h = await chrome.runtime.sendMessage({ tipe: "videoDiklik", halaman: location.href, src: video.currentSrc || video.src || "" });
    } catch (e) { return toast(data, "Ekstensi KilatDown baru diperbarui. Muat ulang halaman ini.", "galat"); }
    if (h && h.pilihan) return tampilkanPilihan(data, h.pilihan);
    toast(data, h ? (h.ok ? "✓ " + h.pesan : h.pesan) : "Tidak ada jawaban", h && h.ok ? "ok" : "galat");
  }

  function tampilkanPilihan(data, pilihan) {
    const m = document.createElement("div");
    m.className = "menu";
    pilihan.forEach(p => {
      const b = document.createElement("button");
      b.textContent = p.label; b.title = p.url;
      b.addEventListener("click", async e => {
        e.stopPropagation();
        const h = await chrome.runtime.sendMessage({ tipe: "kirimPilihan", url: p.url, halaman: location.href });
        toast(data, h ? (h.ok ? "✓ " + h.pesan : h.pesan) : "Tidak ada jawaban", h && h.ok ? "ok" : "galat");
      });
      m.appendChild(b);
    });
    data.wadah.appendChild(m);
  }

  function hapusSemua() { tombol.forEach(d => d.host.remove()); tombol.clear(); }

  function layakTampil(v) {
    if (!v.isConnected) return null;
    const r = v.getBoundingClientRect();
    if (r.width < MIN_W || r.height < MIN_H) return null;
    if (r.bottom < 0 || r.top > innerHeight || r.right < 0 || r.left > innerWidth) return null;
    const st = getComputedStyle(v);
    if (st.visibility === "hidden" || st.display === "none" || Number(st.opacity) === 0) return null;
    return r;
  }

  function perbarui() {
    if (!aktif || document.fullscreenElement) { tombol.forEach(d => { d.host.style.display = "none"; }); if (!aktif) return; }
    const videos = new Set(document.querySelectorAll("video"));
    tombol.forEach((d, v) => { if (!videos.has(v)) { d.host.remove(); tombol.delete(v); } });
    if (document.fullscreenElement) return;
    videos.forEach(v => {
      const r = layakTampil(v);
      let d = tombol.get(v);
      if (!r) { if (d) d.host.style.display = "none"; return; }
      if (d && d.tutup) return;
      if (!d) d = buat(v);
      d.host.style.display = "";
      const w = d.wadah;
      w.style.top = Math.max(4, r.top + 10) + "px";
      w.style.left = "";
      w.style.right = Math.max(4, innerWidth - r.right + 10) + "px";
    });
  }

  let jadwal = false;
  const minta = () => { if (!jadwal) { jadwal = true; requestAnimationFrame(() => { jadwal = false; perbarui(); }); } };
  addEventListener("scroll", minta, true);
  addEventListener("resize", minta);
  document.addEventListener("fullscreenchange", minta);
  setInterval(perbarui, 700);
  perbarui();
})();
