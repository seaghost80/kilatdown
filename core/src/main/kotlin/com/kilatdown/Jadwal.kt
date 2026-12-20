// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.util.Calendar

/** Aturan unduhan berulang: "D HH:mm" harian, "W<d> HH:mm" mingguan (d ISO 1=Sen..7=Min, sesuai petunjuk di dialog). */
object Jadwal {
    fun computeNext(rule: String, from: Long): Long? {
        val m = Regex("^([DW])\\s*(\\d)?\\s+(\\d{1,2}):(\\d{2})$").find(rule.trim()) ?: return null
        val kind = m.groupValues[1]
        val dow = m.groupValues[2].toIntOrNull() ?: 0
        val hh = m.groupValues[3].toIntOrNull() ?: 0
        val mm = m.groupValues[4].toIntOrNull() ?: 0
        val cal = Calendar.getInstance().apply {
            timeInMillis = from
            set(Calendar.HOUR_OF_DAY, hh); set(Calendar.MINUTE, mm)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (kind == "W") {
            val calDow = Calendar.SUNDAY + (dow % 7) // 1=Sen -> MONDAY(2) .. 7=Min -> SUNDAY(1)
            var guard = 0
            while (cal.get(Calendar.DAY_OF_WEEK) != calDow || cal.timeInMillis <= from) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
                if (++guard > 8) break
            }
        } else if (cal.timeInMillis <= from) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }
}
