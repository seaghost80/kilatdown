// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** Ikon garis sederhana digambar sendiri (tanpa bergantung pada fon simbol yang beda tiap OS). */
enum class Ikon { JEDA, MAIN, ULANG, BUKA, FOLDER, LAIN, TAMBAH, TUTUP, MENU }

@Composable
fun IkonGaris(ikon: Ikon, warna: Color, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier) { gambar(ikon, warna) }
}

private fun DrawScope.gambar(ikon: Ikon, c: Color) {
    val w = size.width; val h = size.height
    val st = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (ikon) {
        Ikon.JEDA -> {
            val bw = w * 0.2f
            drawRoundRect(c, Offset(w * 0.24f, h * 0.18f), Size(bw, h * 0.64f), CornerRadius(bw / 3))
            drawRoundRect(c, Offset(w * 0.56f, h * 0.18f), Size(bw, h * 0.64f), CornerRadius(bw / 3))
        }
        Ikon.MAIN -> drawPath(Path().apply {
            moveTo(w * 0.28f, h * 0.16f); lineTo(w * 0.84f, h * 0.5f); lineTo(w * 0.28f, h * 0.84f); close()
        }, c)
        Ikon.ULANG -> {
            drawArc(c, -60f, 290f, false, Offset(w * 0.18f, h * 0.18f), Size(w * 0.64f, h * 0.64f), style = st)
            drawPath(Path().apply {
                moveTo(w * 0.62f, h * 0.06f); lineTo(w * 0.84f, h * 0.22f); lineTo(w * 0.6f, h * 0.36f)
            }, c, style = st)
        }
        Ikon.BUKA -> {
            drawRoundRect(c, Offset(w * 0.16f, h * 0.22f), Size(w * 0.62f, h * 0.62f), CornerRadius(w * 0.08f), style = st)
            drawLine(c, Offset(w * 0.46f, h * 0.52f), Offset(w * 0.86f, h * 0.12f), st.width, StrokeCap.Round)
            drawPath(Path().apply {
                moveTo(w * 0.58f, h * 0.12f); lineTo(w * 0.86f, h * 0.12f); lineTo(w * 0.86f, h * 0.4f)
            }, c, style = st)
        }
        Ikon.FOLDER -> drawPath(Path().apply {
            moveTo(w * 0.1f, h * 0.26f); lineTo(w * 0.4f, h * 0.26f); lineTo(w * 0.5f, h * 0.36f)
            lineTo(w * 0.9f, h * 0.36f); lineTo(w * 0.9f, h * 0.8f); lineTo(w * 0.1f, h * 0.8f); close()
        }, c, style = st)
        Ikon.LAIN -> for (i in 0..2) drawCircle(c, w * 0.08f, Offset(w * 0.5f, h * (0.22f + i * 0.28f)))
        Ikon.MENU -> for (i in 0..2) drawLine(c, Offset(w * 0.18f, h * (0.26f + i * 0.24f)),
            Offset(w * 0.82f, h * (0.26f + i * 0.24f)), st.width, StrokeCap.Round)
        Ikon.TAMBAH -> {
            drawLine(c, Offset(w * 0.5f, h * 0.18f), Offset(w * 0.5f, h * 0.82f), st.width * 1.2f, StrokeCap.Round)
            drawLine(c, Offset(w * 0.18f, h * 0.5f), Offset(w * 0.82f, h * 0.5f), st.width * 1.2f, StrokeCap.Round)
        }
        Ikon.TUTUP -> {
            drawLine(c, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), st.width, StrokeCap.Round)
            drawLine(c, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), st.width, StrokeCap.Round)
        }
    }
}
