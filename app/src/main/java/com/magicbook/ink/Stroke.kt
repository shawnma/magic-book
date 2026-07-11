package com.magicbook.ink

import android.graphics.Path

class StrokePoint(val x: Float, val y: Float, val pressure: Float, val timeMs: Long)

/** 一笔:按时间序的点 + 懒构建的平滑路径。 */
class Stroke {
    val points = mutableListOf<StrokePoint>()
    private var cachedPath: Path? = null

    fun add(x: Float, y: Float, pressure: Float, timeMs: Long) {
        points.add(StrokePoint(x, y, pressure, timeMs))
        cachedPath = null
    }

    val startTime: Long get() = points.firstOrNull()?.timeMs ?: 0L

    /** 中点二次贝塞尔平滑,避免折线感。 */
    fun path(): Path {
        cachedPath?.let { return it }
        val p = Path()
        if (points.isEmpty()) return p
        p.moveTo(points[0].x, points[0].y)
        if (points.size == 1) {
            // 单点:画一个极短的线段,保证落点可见
            p.lineTo(points[0].x + 0.1f, points[0].y + 0.1f)
        } else {
            for (i in 1 until points.size) {
                val prev = points[i - 1]
                val cur = points[i]
                val midX = (prev.x + cur.x) / 2f
                val midY = (prev.y + cur.y) / 2f
                p.quadTo(prev.x, prev.y, midX, midY)
            }
            val last = points.last()
            p.lineTo(last.x, last.y)
        }
        cachedPath = p
        return p
    }

    /** 平均压力,用于笔画粗细(无压感设备返回 1.0)。 */
    fun avgPressure(): Float {
        if (points.isEmpty()) return 1f
        var sum = 0f
        for (pt in points) sum += pt.pressure
        val avg = sum / points.size
        return if (avg <= 0f) 1f else avg
    }
}
