package com.example.test1

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

class OverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    @Volatile private var detections: List<Detection> = emptyList()
    @Volatile private var imgW = 1
    @Volatile private var imgH = 1

    private val boxPaint = Paint().apply {
        color = Color.RED; style = Paint.Style.STROKE; strokeWidth = 6f
    }
    private val bgPaint = Paint().apply { color = Color.RED; style = Paint.Style.FILL }
    private val textPaint = Paint().apply {
        color = Color.WHITE; textSize = 40f; isAntiAlias = true
    }

    fun setResults(list: List<Detection>, w: Int, h: Int) {
        detections = list; imgW = w; imgH = h
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = max(width / imgW.toFloat(), height / imgH.toFloat())
        val dx = (width - imgW * scale) / 2f
        val dy = (height - imgH * scale) / 2f

        for (d in detections) {
            val l = d.box.left * imgW * scale + dx
            val t = d.box.top * imgH * scale + dy
            val r = d.box.right * imgW * scale + dx
            val b = d.box.bottom * imgH * scale + dy
            canvas.drawRect(l, t, r, b, boxPaint)

            val text = "${d.label} ${(d.score * 100).toInt()}%"
            val tw = textPaint.measureText(text)
            canvas.drawRect(l, t - 50f, l + tw + 16f, t, bgPaint)
            canvas.drawText(text, l + 8f, t - 12f, textPaint)
        }
    }
} 