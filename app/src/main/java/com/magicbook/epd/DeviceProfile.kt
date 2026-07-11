package com.magicbook.epd

import android.os.Build

/** 屏幕类型判定:墨水屏用保守刷新策略,普通屏(LCD/OLED)解锁平滑动画。 */
object DeviceProfile {

    private val EINK_MARKERS = listOf(
        "onyx", "boox", "moaan", "dasung", "bigme", "hanvon", "eink", "epd",
        "ireader", "meebook", "supernote", "remarkable", "xteink",
    )

    val isEink: Boolean by lazy {
        val fingerprint = listOf(
            Build.MANUFACTURER, Build.BRAND, Build.PRODUCT, Build.DEVICE, Build.MODEL
        ).joinToString(" ").lowercase()
        EINK_MARKERS.any { fingerprint.contains(it) }
    }
}
