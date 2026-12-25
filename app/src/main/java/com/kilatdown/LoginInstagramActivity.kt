// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar

/**
 * Sesi Instagram milik pengguna (opsional). Kuki hanya hidup di penyimpanan WebView milik app
 * (dikecualikan dari cadangan Google, lihat xml/aturan_cadangan*) dan hanya dikirim ke www.instagram.com.
 */
object SesiInstagram {
    private const val ALAMAT = "https://www.instagram.com/"
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("instagram", Context.MODE_PRIVATE)

    fun masuk(ctx: Context) = prefs(ctx).getBoolean("masuk", false)

    fun adaSesi(): Boolean = kuki()?.let { Regex("(?:^|; )sessionid=[^;]+").containsMatchIn(it) } == true

    private fun kuki(): String? = runCatching { CookieManager.getInstance().getCookie(ALAMAT) }.getOrNull()

    /** Dibaca mesin unduh; null = belum masuk (WebView tak disentuh sama sekali). */
    fun baca(ctx: Context): InstagramBridge.Sesi? {
        if (!masuk(ctx) || !adaSesi()) return null
        val ua = prefs(ctx).getString("ua", null) ?: return null
        return kuki()?.let { InstagramBridge.Sesi(it, ua) }
    }

    fun simpan(ctx: Context) {
        CookieManager.getInstance().flush()
        prefs(ctx).edit().putBoolean("masuk", true).putString("ua", WebSettings.getDefaultUserAgent(ctx)).apply()
    }

    fun keluar(ctx: Context) {
        prefs(ctx).edit().clear().apply()
        runCatching {
            CookieManager.getInstance().apply { removeAllCookies(null); flush() } // WebView hanya dipakai layar ini
            WebStorage.getInstance().deleteAllData()
        }
    }
}

/** Halaman masuk Instagram yang asli di WebView; sandi diketik di halaman Instagram, tak dibaca app. */
class LoginInstagramActivity : AppCompatActivity() {
    private var web: WebView? = null
    private var selesai = false

    @SuppressLint("SetJavaScriptEnabled") // halaman masuk Instagram butuh JavaScript
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val w = try { WebView(this) } catch (e: Exception) { // WebView sistem dimatikan/sedang diperbarui
            android.util.Log.w("KilatDown", "WebView tak tersedia", e); setResult(RESULT_CANCELED); finish(); return
        }
        web = w
        val bilah = MaterialToolbar(this).apply {
            title = tr("Masuk Instagram", "Instagram login")
            subtitle = "www.instagram.com"
            val fg = ContextCompat.getColor(context, R.color.toolbar_fg)
            setBackgroundColor(ContextCompat.getColor(context, R.color.toolbar_bg))
            setTitleTextColor(fg); setSubtitleTextColor(fg)
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bilah, LinearLayout.LayoutParams(-1, -2))
            addView(w, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.allowFileAccess = false
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val h = request.url.host.orEmpty().lowercase()
                val boleh = request.url.scheme == "https" && listOf("instagram.com", "facebook.com").any { h == it || h.endsWith(".$it") }
                return !boleh // tautan keluar & skema app lain diabaikan
            }
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                bilah.subtitle = android.net.Uri.parse(url).host
                cek()
            }
            override fun onPageFinished(view: WebView, url: String) = cek()
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = cek()
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (w.canGoBack()) w.goBack() else finish() }
        })
        w.loadUrl("https://www.instagram.com/accounts/login/")
    }

    /** Kuki sessionid baru ada sesudah login (termasuk kode dua langkah) benar-benar selesai. */
    private fun cek() {
        if (selesai || !SesiInstagram.adaSesi()) return
        selesai = true
        SesiInstagram.simpan(this)
        setResult(RESULT_OK)
        finish()
    }

    override fun onDestroy() { web?.destroy(); web = null; super.onDestroy() }
}
