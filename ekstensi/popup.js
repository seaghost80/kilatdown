// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

const BAWAAN = {
  tangkap: true,
  tombolVideo: true,
  jenis: "zip rar 7z tar gz tgz bz2 xz iso img exe msi apk deb rpm appimage dmg pkg " +
         "mp4 mkv webm avi mov flv m4v wmv mp3 m4a flac wav aac ogg opus pdf epub bin"
};
const $ = id => document.getElementById(id);

(async () => {
  const s = { ...BAWAAN, ...(await chrome.storage.local.get(Object.keys(BAWAAN))) };
  $("tangkap").checked = s.tangkap;
  $("tombolVideo").checked = s.tombolVideo;
  $("jenis").value = s.jenis;
  $("tangkap").onchange = e => chrome.storage.local.set({ tangkap: e.target.checked });
  $("tombolVideo").onchange = e => chrome.storage.local.set({ tombolVideo: e.target.checked });
  $("jenis").oninput = e => chrome.storage.local.set({ jenis: e.target.value });

  // Firefox MV3: izin situs harus diberikan pengguna
  const semua = { origins: ["<all_urls>"] };
  if (!(await chrome.permissions.contains(semua))) {
    $("izin").style.display = "block";
    $("izin").onclick = async () => { if (await chrome.permissions.request(semua)) $("izin").style.display = "none"; };
  }

  const st = $("status");
  const h = await chrome.runtime.sendMessage({ tipe: "status" }).catch(() => null);
  if (h && h.app) { st.textContent = `Terhubung ke KilatDown ${h.app.versi}`; st.className = "ok"; }
  else { st.textContent = "KilatDown belum dibuka (atau integrasi browser dimatikan di menu aplikasi)"; st.className = "mati"; }
})();
