package com.magicbook.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.min
import kotlin.random.Random

/**
 * 程序化生成"破旧羊皮纸"背景(里德尔日记质感),无需图片资源。
 * 固定种子,每次生成的纹理一致。
 */
object Parchment {

    const val BASE_COLOR = 0xFFF0E4C8.toInt()
    const val INK_COLOR = 0xFF31200C.toInt()   // 老墨水:深褐
    const val HINT_COLOR = 0xFFA08D68.toInt()

    fun render(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rnd = Random(20260711)
        val shortEdge = min(w, h).toFloat()

        c.drawColor(BASE_COLOR)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // 1. 大尺度斑驳:暖色深浅云斑
        repeat(46) {
            val cx = rnd.nextFloat() * w
            val cy = rnd.nextFloat() * h
            val r = shortEdge * (0.08f + rnd.nextFloat() * 0.22f)
            val darker = rnd.nextBoolean()
            val color = if (darker) Color.argb(rnd.nextInt(6, 18), 120, 90, 40)
            else Color.argb(rnd.nextInt(6, 16), 255, 250, 235)
            paint.shader = RadialGradient(cx, cy, r, color, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r, paint)
        }
        paint.shader = null

        // 2. 陈年污渍:小而深的茶色渍
        repeat(14) {
            val cx = rnd.nextFloat() * w
            val cy = rnd.nextFloat() * h
            val r = shortEdge * (0.015f + rnd.nextFloat() * 0.05f)
            paint.shader = RadialGradient(
                cx, cy, r,
                Color.argb(rnd.nextInt(14, 34), 105, 75, 30), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, r, paint)
        }
        paint.shader = null

        // 3. 边缘做旧:四边向内的焦褐渐变
        val edge = shortEdge * 0.14f
        val edgeColor = Color.argb(46, 96, 66, 22)
        val edgePaint = Paint()
        edgePaint.shader = android.graphics.LinearGradient(0f, 0f, edge, 0f, edgeColor, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, edge, h.toFloat(), edgePaint)
        edgePaint.shader = android.graphics.LinearGradient(w.toFloat(), 0f, w - edge, 0f, edgeColor, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(w - edge, 0f, w.toFloat(), h.toFloat(), edgePaint)
        edgePaint.shader = android.graphics.LinearGradient(0f, 0f, 0f, edge, edgeColor, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), edge, edgePaint)
        edgePaint.shader = android.graphics.LinearGradient(0f, h.toFloat(), 0f, h - edge, edgeColor, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, h - edge, w.toFloat(), h.toFloat(), edgePaint)

        // 4. 纤维噪点
        val speckPaint = Paint()
        val speckCount = (w.toLong() * h / 900L).toInt()
        repeat(speckCount) {
            val x = rnd.nextFloat() * w
            val y = rnd.nextFloat() * h
            speckPaint.color = if (rnd.nextInt(4) == 0)
                Color.argb(rnd.nextInt(8, 22), 110, 85, 40)
            else
                Color.argb(rnd.nextInt(6, 14), 90, 70, 35)
            c.drawCircle(x, y, if (rnd.nextInt(6) == 0) 1.6f else 1f, speckPaint)
        }

        return bmp
    }
}
