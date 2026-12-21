// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Seaghost Creative. Lihat berkas NOTICE untuk syarat tambahan (kredit & nama/logo).

package com.kilatdown

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Bilah progres ala IDM: satu bagian per koneksi, tiap bagian terisi sendiri-sendiri. */
class LaneBar @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val dp = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var lanes: FloatArray = FloatArray(0)

    fun set(progress: FloatArray, trackColor: Int, fillColor: Int) {
        lanes = progress; track.color = trackColor; fill.color = fillColor
        contentDescription = tr("${progress.size} koneksi", "${progress.size} connections")
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (6 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val n = lanes.size
        if (n == 0) return
        val gap = if (n > 24) 1 * dp else 2 * dp
        val w = (width - gap * (n - 1)) / n
        val h = height.toFloat()
        val rad = 1.5f * dp
        for (i in 0 until n) {
            val x = i * (w + gap)
            r.set(x, 0f, x + w, h); canvas.drawRoundRect(r, rad, rad, track)
            val f = lanes[i]
            if (f > 0f) { r.set(x, 0f, x + w * f, h); canvas.drawRoundRect(r, rad, rad, fill) }
        }
    }
}
