package com.magicbook.ink

import android.graphics.Path

class StrokePoint(val x: Float, val y: Float, val pressure: Float, val timeMs: Long)

/** 一笔:按时间序的点 + 增量构建的平滑路径(写字时零重建开销)。 */
class Stroke {
    val points = mutableListOf<StrokePoint>()
    private val incrementalPath = Path()

    /** 增量扩展:中点二次贝塞尔平滑,避免折线感。 */
    fun add(x: Float, y: Float, pressure: Float, timeMs: Long) {
        val prev = points.lastOrNull()
        points.add(StrokePoint(x, y, pressure, timeMs))
        if (prev == null) {
            incrementalPath.moveTo(x, y)
            // 单点也可见
            incrementalPath.lineTo(x + 0.1f, y + 0.1f)
        } else {
            incrementalPath.quadTo(prev.x, prev.y, (prev.x + x) / 2f, (prev.y + y) / 2f)
        }
    }

    val startTime: Long get() = points.firstOrNull()?.timeMs ?: 0L

    fun path(): Path = incrementalPath

    /** 平均压力,用于笔画粗细(无压感设备返回 1.0)。 */
    fun avgPressure(): Float {
        if (points.isEmpty()) return 1f
        var sum = 0f
        for (pt in points) sum += pt.pressure
        val avg = sum / points.size
        return if (avg <= 0f) 1f else avg
    }
}
