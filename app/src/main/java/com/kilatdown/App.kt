// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.app.Application

/** Tema gelap/terang AppCompat dari setelan core. */
object Tema {
    fun apply() = androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
        if (Repo.isLightTheme()) androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
        else androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
    )
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Kilat.platform = AndroidPlatform(this)
        InstagramBridge.sesi = { SesiInstagram.baca(this) }
        Tema.apply() // bawaan gelap; terang hanya bila dipilih di menu
        // Preferensi IPv4 harus di-set SEBELUM kelas InetAddress termuat (init statis),
        // jadi tempatnya di sini: sangat awal dalam siklus hidup proses.
        val ipv4Only = Repo.isIpv4Only()
        android.util.Log.i("KilatDown", "App.onCreate ipv4Only=$ipv4Only propsBefore=" +
            System.getProperty("java.net.preferIPv4Stack"))
        if (ipv4Only) System.setProperty("java.net.preferIPv4Stack", "true")
    }
}
