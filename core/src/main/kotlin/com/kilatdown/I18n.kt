// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import java.util.Locale

/**
 * Bahasa tampilan. Bawaan bahasa Inggris; bahasa Indonesia bila bahasa sistem Indonesia
 * (kode "id", atau "in" warisan Java/Android lama). Log teknis tetap berbahasa Indonesia.
 */
object I18n {
    @Volatile var indonesian: Boolean = isIndonesian(Locale.getDefault())

    fun isIndonesian(l: Locale): Boolean = l.language == "id" || l.language == "in"
}

/** Bagian catatan rilis sesuai bahasa: bagian "### English" (di bawah) untuk bahasa Inggris,
 *  bagian di atasnya untuk bahasa Indonesia. Catatan tanpa bagian English dipakai utuh. */
fun releaseNotesFor(body: String): String {
    val i = body.indexOf("### English")
    if (i < 0) return body
    return if (I18n.indonesian) body.substring(0, i) else body.substring(i + "### English".length)
}

/** Teks untuk pengguna: [id] bila bahasa Indonesia, selain itu [en]. */
fun tr(id: String, en: String): String = if (I18n.indonesian) id else en
