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
    var revealTickMs = 90L
    var revealChunkChars = 3

    // ---- 笔迹 ----
    private val strokes = mutableListOf<Stroke>()
    private var currentStroke: Stroke? = null
    private var stylusSeen = false
    val baseStrokeWidth: Float = dp(2.2f)

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // ---- 渐隐 ----
    private var fadeStep = -1
    private var onFadeDone: (() -> Unit)? = null
    private val fadeRunnable = object : Runnable {
        override fun run() {
            fadeStep++
            if (fadeStep >= fadeColors.size) {
                strokes.clear()
                fadeStep = -1
                invalidate()
                val cb = onFadeDone
                onFadeDone = null
                cb?.invoke()
            } else {
                invalidate()
                postDelayed(this, fadeIntervalMs)
            }
        }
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

    private var pagePadding = dp(36f)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = sp(24f)
        typeface = loadMagicTypeface()
    }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFBBBBBB.toInt()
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
        setBackgroundColor(Color.WHITE)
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
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val s = currentStroke ?: return true
                for (i in 0 until event.historySize) {
                    s.add(event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalPressure(i), event.getHistoricalEventTime(i))
                }
                s.add(event.x, event.y, event.pressure, event.eventTime)
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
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
        invalidate()
    }

    // ================= 状态切换 =================

    /** 开始墨迹渐隐;结束后回调(笔迹已清空)。 */
    fun startFade(onDone: () -> Unit) {
        removeCallbacks(idleRunnable)
        mode = Mode.FADING
        fadeStep = 0
        onFadeDone = onDone
        invalidate()
        postDelayed(fadeRunnable, fadeIntervalMs)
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
        when (mode) {
            Mode.WRITING -> {
                if (strokes.isEmpty() && currentStroke == null) drawHint(canvas)
                drawStrokes(canvas, Color.BLACK)
            }
            Mode.FADING -> {
                val color = fadeColors.getOrElse(fadeStep) { fadeColors.last() }
                drawStrokes(canvas, color)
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
    }

    private fun drawHint(canvas: Canvas) {
        canvas.drawText("写下你的问题 …", width / 2f, height / 2f, hintPaint)
    }

    private fun drawAnswer(canvas: Canvas) {
        val layout = answerLayout ?: return
        canvas.save()
        canvas.translate(pagePadding, pagePadding)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun rebuildAnswerLayout() {
        val visible = answerText.substring(0, visibleChars)
        val textWidth = (width - 2 * pagePadding).toInt().coerceAtLeast(1)
        answerLayout = StaticLayout.Builder.obtain(visible, 0, visible.length, textPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(textPaint.textSize * 0.25f, 1.1f)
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
