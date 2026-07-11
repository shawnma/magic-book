package com.magicbook.epd

import android.os.Build
import android.util.Log
import android.view.View

/**
 * 墨水屏刷新控制抽象。
 * 通用实现是 no-op(交给系统);检测到厂商 SDK 时可换成增强实现。
 */
interface EpdRefresher {
    /** 进入书写/动画阶段:请求快速局部刷新模式。 */
    fun requestFastMode(view: View)

    /** 阶段切换点:请求一次全刷,清除残影。 */
    fun requestFullRefresh(view: View)

    /** 回到普通显示模式。 */
    fun requestNormalMode(view: View)
}

class NoOpEpdRefresher : EpdRefresher {
    override fun requestFastMode(view: View) = Unit
    override fun requestFullRefresh(view: View) {
        // 多数墨水屏系统会自行决定刷新;这里仅触发一次完整重绘
        view.invalidate()
    }
    override fun requestNormalMode(view: View) = Unit
}

object EpdRefresherFactory {
    private const val TAG = "EpdRefresher"

    fun create(): EpdRefresher {
        val brand = "${Build.MANUFACTURER} ${Build.BRAND}".uppercase()
        return when {
            brand.contains("ONYX") -> {
                // TODO(M4): 引入 onyxsdk-device 增强 module 后替换为 EpdController 实现
                Log.i(TAG, "Onyx device detected; enhanced refresher not bundled yet, using no-op")
                NoOpEpdRefresher()
            }
            else -> {
                Log.i(TAG, "Generic device ($brand); using no-op refresher")
                NoOpEpdRefresher()
            }
        }
    }
}
