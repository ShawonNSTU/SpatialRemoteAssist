package com.spatialremoteassist.app.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/** One AR label as laid out on the technician's screen, in view pixels. */
data class PaintLabel(
    val text: String,
    val colorArgb: Int,
    val strong: Boolean,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val anchorX: Float,
    val anchorY: Float,
)

/**
 * The labels currently on the technician's AR screen, painted into each streamed video frame so the
 * expert sees exactly the same labels in exactly the same places (and only those: none of the
 * technician's panels and buttons).
 */
class StreamLabels(private val density: Float) {
    @Volatile var labels: List<PaintLabel> = emptyList()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }

    /** Paints onto a frame [scale] times the view's size. Called on the capture thread. */
    fun paint(canvas: Canvas, scale: Float) {
        val list = labels
        if (list.isEmpty()) return
        val d = density * scale
        for (l in list) {
            val ax = l.anchorX * scale; val ay = l.anchorY * scale
            val box = RectF(l.x * scale, l.y * scale, (l.x + l.width) * scale, (l.y + l.height) * scale)
            // Leader line and anchor dot.
            stroke.color = (l.colorArgb and 0x00FFFFFF) or (0xCC shl 24)
            stroke.strokeWidth = 1.5f * d
            canvas.drawLine(ax, ay, box.centerX(), box.centerY(), stroke)
            fill.color = l.colorArgb
            canvas.drawCircle(ax, ay, 5f * d, fill)
            stroke.color = 0xFFFFFFFF.toInt(); stroke.strokeWidth = 1.5f * d
            canvas.drawCircle(ax, ay, 5f * d, stroke)
            // Chip.
            val r = 14f * d
            fill.color = if (l.strong) l.colorArgb else 0xD914161A.toInt()
            canvas.drawRoundRect(box, r, r, fill)
            stroke.color = if (l.strong) 0x40FFFFFF else (l.colorArgb and 0x00FFFFFF) or (0x80 shl 24)
            stroke.strokeWidth = 1f * d
            canvas.drawRoundRect(box, r, r, stroke)
            text.textSize = 13f * d
            text.color = if (l.strong) 0xFF14080A.toInt() else 0xFFF2F4F7.toInt()
            var left = box.left + 11f * d
            if (!l.strong) {
                fill.color = l.colorArgb
                canvas.drawCircle(left + 3f * d, box.centerY(), 3f * d, fill)
                left += 12f * d
            }
            val maxW = box.right - 11f * d - left
            val shown = ellipsize(l.text, maxW)
            val baseline = box.centerY() - (text.descent() + text.ascent()) / 2
            canvas.drawText(shown, left, baseline, text)
        }
    }

    private fun ellipsize(s: String, maxW: Float): String {
        if (text.measureText(s) <= maxW) return s
        var end = s.length
        while (end > 1 && text.measureText(s, 0, end) + text.measureText("…") > maxW) end--
        return s.substring(0, end) + "…"
    }
}
