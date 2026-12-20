// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Bangunkan service setelah reboot agar jadwal & resume berjalan lagi. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val a = intent?.action ?: return
        if (a == Intent.ACTION_BOOT_COMPLETED ||
            a == "android.intent.action.LOCKED_BOOT_COMPLETED" ||
            a == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            DownloadService.start(context)
        }
    }
}
