package com.magicbook

import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.anthropic.errors.UnauthorizedException
import com.magicbook.epd.EpdRefresher
import com.magicbook.epd.EpdRefresherFactory
import com.magicbook.ink.InkRasterizer
import com.magicbook.ink.Stroke
import com.magicbook.llm.MagicBookClient
import com.magicbook.ui.MagicBookView
import com.magicbook.util.ShakeDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), MagicBookView.Listener {

    private lateinit var bookView: MagicBookView
    private lateinit var epd: EpdRefresher
    private var client: MagicBookClient? = null
    private var bookOpen = false
    private var greeted = false

    // 摇一摇:把墨水从书页上抖掉,开始新会话
    private val shakeDetector = ShakeDetector {
        if (bookOpen) runOnUiThread { onConversationReset() }
    }

    // 单次提问的协调状态(seq 防止旧请求串页)
    private var questionSeq = 0
    private var fadeDone = false
    private var answerStarted = false
    private var streamEnded = false
    private val pendingDeltas = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        epd = EpdRefresherFactory.create()
        val key = Prefs.getApiKey(this)
        if (key == null) showSetup() else openBook(key)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    override fun onResume() {
        super.onResume()
        if (bookOpen) shakeDetector.register(this)
    }

    override fun onPause() {
        super.onPause()
        shakeDetector.unregister(this)
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ================= 书页 =================

    private fun openBook(apiKey: String) {
        client = MagicBookClient(apiKey)
        bookView = MagicBookView(this).also { it.listener = this }
        setContentView(bookView)
        enterImmersiveMode()
        bookOpen = true
        shakeDetector.register(this)

        // 彩蛋:开卷问候(仅本次启动第一次翻开时)
        if (!greeted) {
            greeted = true
            bookView.post {
                bookView.beginAnswer()
                bookView.appendAnswer(GREETING)
                bookView.finishAnswer()
            }
        }
    }

    override fun onInkIdle(strokes: List<Stroke>) {
        val c = client ?: return
        val seq = ++questionSeq
        fadeDone = false
        answerStarted = false
        streamEnded = false
        pendingDeltas.setLength(0)

        val png = InkRasterizer.toPngBytes(strokes, bookView.width, bookView.height, bookView.baseStrokeWidth)
        val b64 = Base64.encodeToString(png, Base64.NO_WRAP)
        Log.i(TAG, "question #$seq: ${strokes.size} strokes, png ${png.size / 1024}KB")

        // 渐隐动画与 API 请求并行——动画时间掩盖首 token 延迟
        epd.requestFastMode(bookView)
        bookView.startFade {
            if (seq != questionSeq) return@startFade
            fadeDone = true
            epd.requestFullRefresh(bookView)
            maybeBeginAnswer(seq)
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                c.ask(b64) { delta ->
                    runOnUiThread { if (seq == questionSeq) onAnswerDelta(seq, delta) }
                }
                runOnUiThread { if (seq == questionSeq) onStreamEnded(seq) }
            } catch (e: UnauthorizedException) {
                Log.w(TAG, "invalid api key", e)
                runOnUiThread { if (seq == questionSeq) showSetup("这把钥匙无法唤醒本书,请重新输入。") }
            } catch (e: Exception) {
                Log.w(TAG, "ask failed", e)
                runOnUiThread {
                    if (seq == questionSeq) {
                        pendingDeltas.setLength(0)
                        pendingDeltas.append(OFFLINE_MESSAGE)
                        onStreamEnded(seq)
                    }
                }
            }
        }
    }

    private fun onAnswerDelta(seq: Int, delta: String) {
        if (answerStarted) bookView.appendAnswer(delta) else pendingDeltas.append(delta)
        maybeBeginAnswer(seq)
    }

    private fun onStreamEnded(seq: Int) {
        streamEnded = true
        maybeBeginAnswer(seq)
        if (answerStarted) bookView.finishAnswer()
    }

    /**
     * 渐隐结束且缓冲了足够开头文字(或流已结束)时,翻开答案模式。
     * 稍作等待是为了让咒语标记 [LUMOS]/[NOX] 完整到达后再解析。
     */
    private fun maybeBeginAnswer(seq: Int) {
        if (seq != questionSeq || answerStarted || !fadeDone) return
        if (!streamEnded && pendingDeltas.length < SPELL_BUFFER_CHARS) return
        answerStarted = true
        bookView.beginAnswer()
        if (pendingDeltas.isNotEmpty()) {
            bookView.appendAnswer(processSpells(pendingDeltas.toString()))
            pendingDeltas.setLength(0)
        }
        if (streamEnded) bookView.finishAnswer()
    }

    /** 彩蛋:识别并剥离咒语标记,点亮/熄灭光(墨水屏上窗口亮度通常映射到前光)。 */
    private fun processSpells(text: String): String {
        var t = text
        if (t.contains("[LUMOS]")) {
            t = t.replace("[LUMOS]", "")
            setLight(1f)
        }
        if (t.contains("[NOX]")) {
            t = t.replace("[NOX]", "")
            setLight(0f)
        }
        return t.trimStart()
    }

    private fun setLight(brightness: Float) {
        window.attributes = window.attributes.apply { screenBrightness = brightness }
    }

    override fun onNewQuestion() {
        // 用户在答案页落笔追问:作废进行中的旧请求展示(历史仍保留,后续提问带上下文)
        questionSeq++
        epd.requestFastMode(bookView)
    }

    override fun onConversationReset() {
        questionSeq++
        client?.reset()
        bookView.resetPage()
        epd.requestFullRefresh(bookView)
    }

    override fun onAnswerRevealed() {
        epd.requestFullRefresh(bookView)
    }

    // ================= API Key 设置页 =================

    private fun showSetup(message: String? = null) {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(pad * 2, pad, pad * 2, pad)
        }

        fun addText(text: String, sizeSp: Float, color: Int = Color.BLACK) {
            container.addView(TextView(this).apply {
                this.text = text
                textSize = sizeSp
                setTextColor(color)
                gravity = Gravity.CENTER
                setPadding(0, pad / 2, 0, pad / 2)
            })
        }

        addText("魔 法 书", 34f)
        addText(message ?: "输入 Anthropic API Key 以唤醒本书", 15f, 0xFF777777.toInt())

        val edit = EditText(this).apply {
            hint = "sk-ant-…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            maxLines = 1
            setText(Prefs.getApiKey(this@MainActivity) ?: "")
        }
        container.addView(edit)

        container.addView(Button(this).apply {
            text = "唤 醒"
            setOnClickListener {
                val key = edit.text.toString().trim()
                if (key.isNotEmpty()) {
                    Prefs.setApiKey(this@MainActivity, key)
                    openBook(key)
                }
            }
        })

        setContentView(container)
    }

    companion object {
        private const val TAG = "MagicBook"
        private const val SPELL_BUFFER_CHARS = 12
        private const val OFFLINE_MESSAGE =
            "……墨水在此刻沉睡了。请确认这本书与外界的联结仍然通畅,稍后再落笔一试。"
        private const val GREETING =
            "许久没有人翻开我了。我的名字,早已被扉页上的墨水吞没……\n你的名字是什么?落笔写下它——或写下任何困扰你的问题。\n(My name is… what is yours?)"
    }
}
