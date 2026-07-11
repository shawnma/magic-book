package com.magicbook.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.magicbook.epd.DeviceProfile
import com.magicbook.ink.Stroke

/**
 * 整本"魔法书"的页面:
 *  - WRITING: 采集并绘制手写笔迹,停笔 2s 回调 onInkIdle
 *  - FADING:  笔迹灰度阶梯渐隐("墨水被纸吸走")
 *  - ANSWERING: 答案以手写体逐字浮现
 */
class MagicBookView(context: Context) : View(context) {

    interface Listener {
        /** 停笔 2 秒,strokes 为当前页面上的全部笔迹。 */
        fun onInkIdle(strokes: List<Stroke>)

        /** 用户在答案页上落笔,开始追问(答案已被清除,本次落笔已作为新笔迹处理)。 */
        fun onNewQuestion()

        /** 双指点击:开启全新会话。 */
        fun onConversationReset()

        /** 答案全部浮现完毕(流结束且逐字显示追上)。 */
        fun onAnswerRevealed()
    }

    enum class Mode { WRITING, FADING, ANSWERING }

    var listener: Listener? = null
    var mode = Mode.WRITING
        private set

    // ---- 可调参数(便于真机调优) ----
    var idleTimeoutMs = 2000L
    var fadeIntervalMs = 300L
    var fadeColors = intArrayOf(0xFF000000.toInt(), 0xFF5A5A5A.toInt(), 0xFF9E9E9E.toInt(), 0xFFD0D0D0.toInt())
    var revealTickMs = 130L      // 羽毛笔书写节奏:每拍出 revealChunkChars 个字
    var revealChunkChars = 2

    // ---- 屏幕类型与配色 ----
    /** 非墨水屏:羊皮纸背景 + 深褐老墨水;墨水屏:纯白底黑墨保对比度。 */
    private val onParchment = !DeviceProfile.isEink
    private val inkColor = if (onParchment) Parchment.INK_COLOR else Color.BLACK
    private var parchmentBitmap: android.graphics.Bitmap? = null

    // ---- 笔迹 ----
    private val strokes = mutableListOf<Stroke>()
    private var currentStroke: Stroke? = null
    private var stylusSeen = false
    val baseStrokeWidth: Float = dp(2.2f)

    // 已完成笔迹烘焙到位图,onDraw 只画位图 + 当前一笔,避免每帧重画全部路径
    private var inkBitmap: android.graphics.Bitmap? = null
    private var inkCanvas: Canvas? = null
    private val dirtyRect = android.graphics.Rect()

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }.also { it.color = 0 } // 真正的颜色在 init 里统一设为 inkColor

    // ---- 渐隐 ----
    /**
     * STROKE_BY_STROKE(墨水屏默认): 按书写顺序逐笔被纸"喝掉"。只有黑→白变化,
     *   墨水屏走快速波形不闪屏,且每步只局部刷新该笔的包围盒。
     * ALPHA_SMOOTH(普通屏默认): 真正的平滑透明度淡出,墨水一点点渗进纸里。
     * GRAY_STEPS: 灰度阶梯渐隐。灰阶变化在多数墨水屏上强制慢波形,会闪,慎用。
     */
    enum class FadeStyle { STROKE_BY_STROKE, ALPHA_SMOOTH, GRAY_STEPS }
    var fadeStyle = if (DeviceProfile.isEink) FadeStyle.STROKE_BY_STROKE else FadeStyle.ALPHA_SMOOTH
    var fadeStrokeIntervalMs = 110L
    var fadeSmoothDurationMs = 1400L
    private val fadeSmoothTickMs = 33L
    private var fadeAlpha = 255

    private var fadeStep = -1
    private var onFadeDone: (() -> Unit)? = null
    private val fadeRunnable = object : Runnable {
        override fun run() {
            when (fadeStyle) {
                FadeStyle.STROKE_BY_STROKE -> {
                    val removed = strokes.removeFirstOrNull()
                    if (removed != null) {
                        bakeAllStrokes()
                        invalidateStrokeBounds(removed)
                    }
                    if (strokes.isEmpty()) finishFade() else postDelayed(this, fadeStrokeIntervalMs)
                }
                FadeStyle.ALPHA_SMOOTH -> {
                    fadeAlpha -= (255L * fadeSmoothTickMs / fadeSmoothDurationMs).toInt().coerceAtLeast(1)
                    if (fadeAlpha <= 0) {
                        strokes.clear()
                        bakeAllStrokes()
                        finishFade()
                    } else {
                        invalidate()
                        postDelayed(this, fadeSmoothTickMs)
                    }
                }
                FadeStyle.GRAY_STEPS -> {
                    fadeStep++
                    if (fadeStep >= fadeColors.size) {
                        strokes.clear()
                        bakeAllStrokes()
                        finishFade()
                    } else {
                        invalidateAllStrokeBounds()
                        postDelayed(this, fadeIntervalMs)
                    }
                }
            }
        }
    }

    private fun finishFade() {
        fadeStep = -1
        invalidate() // 结束时一次完整重绘,交给 EpdRefresher 决定是否全刷清残影
        val cb = onFadeDone
        onFadeDone = null
        cb?.invoke()
    }

    private val boundsF = android.graphics.RectF()

    private fun invalidateStrokeBounds(s: Stroke) {
        s.path().computeBounds(boundsF, true)
        val m = (baseStrokeWidth * 4).toInt() + 4
        dirtyRect.set(
            boundsF.left.toInt() - m, boundsF.top.toInt() - m,
            boundsF.right.toInt() + m, boundsF.bottom.toInt() + m
        )
        invalidate(dirtyRect)
    }

    private fun invalidateAllStrokeBounds() {
        for (s in strokes) invalidateStrokeBounds(s)
    }

    // ---- 答案 ----
    private val answerText = StringBuilder()
    private var visibleChars = 0
    private var streamingDone = false
    private var revealTicking = false
    private var answerRevealedFired = false
    private var answerLayout: StaticLayout? = null

    // ---- 排版:按屏幕短边比例自适应(墨水屏 density 配置常不可靠,不用 sp) ----
    var answerTextRatio = 0.045f   // 答案字号 = 短边 × 比例
    var hintTextRatio = 0.032f
    var pagePaddingRatio = 0.06f

    // ---- 答案的"手写感"动态排布 ----
    var answerTopRatio = 0.26f       // 文字块从页面高度的该比例处开始
    var lineJitterXRatio = 0.35f     // 每行水平抖动幅度(× 字号)
    var lineJitterYRatio = 0.10f     // 每行垂直抖动幅度(× 字号)
    var lineMaxRotationDeg = 1.6f    // 每行最大旋转角度

    private var pagePadding = dp(36f)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(24f)
        typeface = loadMagicTypeface()
    }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(18f)
        textAlign = Paint.Align.CENTER
        typeface = textPaint.typeface
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val shortEdge = minOf(w, h).toFloat()
        if (shortEdge <= 0f) return
        textPaint.textSize = shortEdge * answerTextRatio
        hintPaint.textSize = shortEdge * hintTextRatio
        pagePadding = shortEdge * pagePaddingRatio
        if (answerLayout != null) rebuildAnswerLayout()

        // 笔迹烘焙层
        if (w > 0 && h > 0) {
            inkBitmap?.recycle()
            inkBitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).also {
                inkCanvas = Canvas(it)
            }
            bakeAllStrokes()
            // 羊皮纸背景(仅非墨水屏)
            if (onParchment) {
                parchmentBitmap?.recycle()
                parchmentBitmap = Parchment.render(w, h)
            }
        }
    }

    /** 把全部已完成笔迹重新烘焙进位图(尺寸变化/清屏时用)。 */
    private fun bakeAllStrokes() {
        val c = inkCanvas ?: return
        c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        inkPaint.color = inkColor
        for (s in strokes) {
            inkPaint.strokeWidth = baseStrokeWidth * (0.6f + 0.8f * s.avgPressure())
            c.drawPath(s.path(), inkPaint)
        }
    }

    private fun bakeStroke(s: Stroke) {
        val c = inkCanvas ?: return
        inkPaint.color = inkColor
        inkPaint.strokeWidth = baseStrokeWidth * (0.6f + 0.8f * s.avgPressure())
        c.drawPath(s.path(), inkPaint)
    }

    /** 只无效化新增线段附近的区域,墨水屏按损伤区域做局部刷新,这是降低书写延迟的关键。 */
    private fun invalidateSegment(x0: Float, y0: Float, x1: Float, y1: Float) {
        val m = (baseStrokeWidth * 4).toInt() + 4
        dirtyRect.set(
            (minOf(x0, x1)).toInt() - m, (minOf(y0, y1)).toInt() - m,
            (maxOf(x0, x1)).toInt() + m, (maxOf(y0, y1)).toInt() + m
        )
        invalidate(dirtyRect)
    }

    private val revealRunnable = object : Runnable {
        override fun run() {
            if (visibleChars < answerText.length) {
                visibleChars = (visibleChars + revealChunkChars).coerceAtMost(answerText.length)
                rebuildAnswerLayout()
                invalidate()
                postDelayed(this, revealTickMs)
            } else if (streamingDone) {
                revealTicking = false
                if (!answerRevealedFired) {
                    answerRevealedFired = true
                    listener?.onAnswerRevealed()
                }
            } else {
                // 已追上流,等待下一批 delta
                revealTicking = false
            }
        }
    }

    private val idleRunnable = Runnable {
        if (mode == Mode.WRITING && strokes.isNotEmpty() && currentStroke == null) {
            listener?.onInkIdle(strokes.toList())
        }
    }

    init {
        setBackgroundColor(if (onParchment) Parchment.BASE_COLOR else Color.WHITE)
        inkPaint.color = inkColor
        textPaint.color = inkColor
        hintPaint.color = if (onParchment) Parchment.HINT_COLOR else 0xFFBBBBBB.toInt()
        keepScreenOn = true
    }

    // ================= 输入 =================

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 双指点击 → 新会话
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2) {
            abandonCurrentStroke()
            listener?.onConversationReset()
            return true
        }
        if (mode == Mode.FADING) return true // 隐去动画期间忽略输入

        // 简单防误触:见过手写笔后,忽略手指画线(双指手势在上面已处理)
        val toolType = event.getToolType(0)
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
            stylusSeen = true
        } else if (stylusSeen) {
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 绕过系统输入事件合批,降低落笔到出墨的延迟
                requestUnbufferedDispatch(event)
                if (mode == Mode.ANSWERING) {
                    // 在答案页落笔 → 清答案,开始追问
                    clearAnswer()
                    mode = Mode.WRITING
                    listener?.onNewQuestion()
                }
                removeCallbacks(idleRunnable)
                currentStroke = Stroke().also {
                    it.add(event.x, event.y, event.pressure, event.eventTime)
                    strokes.add(it)
                }
                invalidateSegment(event.x, event.y, event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                val s = currentStroke ?: return true
                val fromX = s.points.last().x
                val fromY = s.points.last().y
                var minX = fromX; var minY = fromY; var maxX = fromX; var maxY = fromY
                for (i in 0 until event.historySize) {
                    val hx = event.getHistoricalX(i); val hy = event.getHistoricalY(i)
                    s.add(hx, hy, event.getHistoricalPressure(i), event.getHistoricalEventTime(i))
                    if (hx < minX) minX = hx; if (hx > maxX) maxX = hx
                    if (hy < minY) minY = hy; if (hy > maxY) maxY = hy
                }
                s.add(event.x, event.y, event.pressure, event.eventTime)
                if (event.x < minX) minX = event.x; if (event.x > maxX) maxX = event.x
                if (event.y < minY) minY = event.y; if (event.y > maxY) maxY = event.y
                // 只无效化新增线段附近区域,不整屏刷
                invalidateSegment(minX, minY, maxX, maxY)
            }
            MotionEvent.ACTION_UP -> {
                currentStroke?.let { bakeStroke(it) }
                currentStroke = null
                removeCallbacks(idleRunnable)
                postDelayed(idleRunnable, idleTimeoutMs)
            }
            MotionEvent.ACTION_CANCEL -> abandonCurrentStroke()
        }
        return true
    }

    private fun abandonCurrentStroke() {
        currentStroke?.let { strokes.remove(it) }
        currentStroke = null
        removeCallbacks(idleRunnable)
        bakeAllStrokes()
        invalidate()
    }

    // ================= 状态切换 =================

    /** 开始墨迹渐隐;结束后回调(笔迹已清空)。 */
    fun startFade(onDone: () -> Unit) {
        removeCallbacks(idleRunnable)
        mode = Mode.FADING
        onFadeDone = onDone
        when (fadeStyle) {
            FadeStyle.STROKE_BY_STROKE -> postDelayed(fadeRunnable, fadeStrokeIntervalMs)
            FadeStyle.ALPHA_SMOOTH -> {
                fadeAlpha = 255
                postDelayed(fadeRunnable, fadeSmoothTickMs)
            }
            FadeStyle.GRAY_STEPS -> {
                fadeStep = 0
                invalidateAllStrokeBounds()
                postDelayed(fadeRunnable, fadeIntervalMs)
            }
        }
    }

    /** 渐隐完成后进入答案模式。 */
    fun beginAnswer() {
        clearAnswer()
        mode = Mode.ANSWERING
        invalidate()
    }

    /** 流式追加答案文本。 */
    fun appendAnswer(delta: String) {
        answerText.append(delta)
        if (mode == Mode.ANSWERING && !revealTicking) {
            revealTicking = true
            postDelayed(revealRunnable, revealTickMs)
        }
    }

    /** 流结束。 */
    fun finishAnswer() {
        streamingDone = true
        if (mode == Mode.ANSWERING && !revealTicking) {
            revealTicking = true
            post(revealRunnable)
        }
    }

    /** 全新会话:清空一切,回到空白页。 */
    fun resetPage() {
        removeCallbacks(idleRunnable)
        removeCallbacks(fadeRunnable)
        onFadeDone = null
        fadeStep = -1
        strokes.clear()
        currentStroke = null
        bakeAllStrokes()
        clearAnswer()
        mode = Mode.WRITING
        invalidate()
    }

    private fun clearAnswer() {
        removeCallbacks(revealRunnable)
        answerText.setLength(0)
        visibleChars = 0
        streamingDone = false
        revealTicking = false
        answerRevealedFired = false
        answerLayout = null
    }

    // ================= 绘制 =================

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        parchmentBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        when (mode) {
            Mode.WRITING -> {
                if (strokes.isEmpty() && currentStroke == null) drawHint(canvas)
                // 已完成笔迹来自烘焙位图,只有当前一笔按路径实画
                inkBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
                currentStroke?.let { s ->
                    inkPaint.color = inkColor
                    inkPaint.strokeWidth = baseStrokeWidth * (0.6f + 0.8f * s.avgPressure())
                    canvas.drawPath(s.path(), inkPaint)
                }
            }
            Mode.FADING -> when (fadeStyle) {
                FadeStyle.STROKE_BY_STROKE ->
                    inkBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
                FadeStyle.ALPHA_SMOOTH -> {
                    val a = fadeAlpha.coerceIn(0, 255)
                    drawStrokes(
                        canvas,
                        Color.argb(a, Color.red(inkColor), Color.green(inkColor), Color.blue(inkColor))
                    )
                }
                FadeStyle.GRAY_STEPS -> {
                    val color = fadeColors.getOrElse(fadeStep) { fadeColors.last() }
                    drawStrokes(canvas, color)
                }
            }
            Mode.ANSWERING -> drawAnswer(canvas)
        }
    }

    private fun drawStrokes(canvas: Canvas, color: Int) {
        inkPaint.color = color
        for (stroke in strokes) {
            inkPaint.strokeWidth = baseStrokeWidth * (0.6f + 0.8f * stroke.avgPressure())
            canvas.drawPath(stroke.path(), inkPaint)
        }
        inkPaint.color = inkColor
    }

    private fun drawHint(canvas: Canvas) {
        canvas.drawText("写下你的问题 …", width / 2f, height / 2f, hintPaint)
    }

    /**
     * 逐行手绘答案:每行带确定性的轻微偏移与旋转,像一只看不见的手一行行写出来,
     * 而不是排版引擎印上去的。抖动以行号为种子,重绘之间完全稳定(墨水屏不闪)。
     */
    private fun drawAnswer(canvas: Canvas) {
        val layout = answerLayout ?: return
        val text = visibleText
        canvas.save()
        canvas.translate(pagePadding, height * answerTopRatio)
        for (line in 0 until layout.lineCount) {
            val start = layout.getLineStart(line)
            val end = layout.getLineVisibleEnd(line)
            if (start >= end) continue
            val baseline = layout.getLineBaseline(line).toFloat()
            val left = layout.getLineLeft(line)
            val x = left + jitter(line * 7919L + 1, textPaint.textSize * lineJitterXRatio)
            val y = baseline + jitter(line * 104729L + 2, textPaint.textSize * lineJitterYRatio)
            val rot = jitter(line * 1299709L + 3, lineMaxRotationDeg)
            canvas.save()
            canvas.rotate(rot, x, y)
            canvas.drawText(text, start, end, x, y, textPaint)
            canvas.restore()
        }
        canvas.restore()
    }

    /** 确定性伪随机抖动,范围 [-amp, amp]。 */
    private fun jitter(seed: Long, amp: Float): Float =
        (kotlin.random.Random(seed).nextFloat() * 2f - 1f) * amp

    private var visibleText: String = ""

    private fun rebuildAnswerLayout() {
        visibleText = answerText.substring(0, visibleChars)
        val textWidth = (width - 2 * pagePadding).toInt().coerceAtLeast(1)
        // 左对齐:逐字浮现时已出的字不会因新字加入而移位(居中会向两边"扩散")
        answerLayout = StaticLayout.Builder.obtain(visibleText, 0, visibleText.length, textPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(textPaint.textSize * 0.3f, 1.12f)
            .build()
    }

    // ================= 工具 =================

    private fun loadMagicTypeface(): Typeface = try {
        Typeface.createFromAsset(context.assets, "fonts/magic.ttf")
    } catch (e: Exception) {
        Typeface.create(Typeface.SERIF, Typeface.ITALIC)
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
}
