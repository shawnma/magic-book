package com.magicbook.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import kotlin.math.max

/** 把笔迹渲染成发给 LLM 的白底 PNG。 */
object InkRasterizer {

    private const val MAX_LONG_EDGE = 1280f

    fun toPngBytes(strokes: List<Stroke>, viewWidth: Int, viewHeight: Int, baseStrokeWidth: Float): ByteArray {
        val scale = (MAX_LONG_EDGE / max(viewWidth, viewHeight)).coerceAtMost(1f)
        val w = max(1, (viewWidth * scale).toInt())
        val h = max(1, (viewHeight * scale).toInt())

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.scale(scale, scale)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        for (stroke in strokes) {
            paint.strokeWidth = baseStrokeWidth * (0.6f + 0.8f * stroke.avgPressure())
            canvas.drawPath(stroke.path(), paint)
        }

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
