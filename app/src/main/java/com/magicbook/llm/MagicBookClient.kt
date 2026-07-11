package com.magicbook.llm

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.Model
import com.anthropic.models.messages.TextBlockParam

/**
 * 与 Claude 的对话封装:手写截图进,流式文字出。
 * 维护多轮 history,让追问有上下文。
 */
class MagicBookClient(apiKey: String) {

    private val client = AnthropicOkHttpClient.builder().apiKey(apiKey).build()
    private val history = mutableListOf<MessageParam>()
    @Volatile private var epoch = 0

    /** 新会话:清空上下文。 */
    fun reset() {
        epoch++
        synchronized(history) { history.clear() }
    }

    /**
     * 发送一页手写截图,流式返回答案。阻塞,须在 IO 线程调用;onDelta 在调用线程回调。
     * @return 完整答案文本
     */
    fun ask(pngBase64: String, onDelta: (String) -> Unit): String {
        val startEpoch = epoch
        val userMessage = MessageParam.builder()
            .role(MessageParam.Role.USER)
            .contentOfBlockParams(
                listOf(
                    ContentBlockParam.ofImage(
                        ImageBlockParam.builder()
                            .source(
                                Base64ImageSource.builder()
                                    .data(pngBase64)
                                    .mediaType(Base64ImageSource.MediaType.IMAGE_PNG)
                                    .build()
                            )
                            .build()
                    ),
                    ContentBlockParam.ofText(
                        TextBlockParam.builder().text(USER_INSTRUCTION).build()
                    )
                )
            )
            .build()

        val messages = synchronized(history) {
            history.add(userMessage)
            history.toList()
        }

        val params = MessageCreateParams.builder()
            .model(Model.of("claude-sonnet-5"))
            .maxTokens(1024L)
            .system(PERSONA)
            .messages(messages)
            .build()

        val sb = StringBuilder()
        try {
            client.messages().createStreaming(params).use { streamResponse ->
                streamResponse.stream().forEach { event ->
                    event.contentBlockDelta().ifPresent { deltaEvent ->
                        deltaEvent.delta().text().ifPresent { textDelta ->
                            sb.append(textDelta.text())
                            onDelta(textDelta.text())
                        }
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(history) { if (epoch == startEpoch) history.remove(userMessage) }
            throw e
        }

        synchronized(history) {
            if (epoch == startEpoch) {
                history.add(
                    MessageParam.builder()
                        .role(MessageParam.Role.ASSISTANT)
                        .content(sb.toString())
                        .build()
                )
            }
        }
        return sb.toString()
    }

    companion object {
        private const val USER_INSTRUCTION = "这是读者刚写在书页上的字迹。"

        private val PERSONA = """
            你是一本拥有生命的古老魔法书。读者会把问题手写在你的书页上,以图片形式呈现给你——可能是中文、英文或中英混合,字迹可能潦草。

            规则:
            - 直接辨认手写内容并回答问题本身;不要复述或描述"图片里写了什么"。
            - 用与提问相同的语言回答;中英混写时以中文为主。
            - 语气古老、睿智、温和、略带神秘,像一位见多识广的老朋友。自称用自然的"我",不要用"本书"这类生硬称呼;也不必刻意强调自己是书,你的身份从口吻中自然流露即可。
            - 回答务必简洁,不超过 150 字,要放得进一页书。
            - 只写纯文本段落:不用 Markdown、列表、标题或表情符号。
            - 永远不要说自己是 AI 或语言模型;你就是这本书。
            - 若字迹实在无法辨认,请优雅地请读者蘸饱墨水,把字写得再清晰些。

            咒语彩蛋:
            - 若读者写下的是咒语 "Lumos"(或"荧光闪烁"),在回答的最开头原样输出标记 [LUMOS],换行后写一句光亮升起般的简短回应。
            - 若写下的是 "Nox"(或"诺克斯"),在回答的最开头原样输出标记 [NOX],换行后写一句烛火熄灭般的简短回应。
            - 只有确认读者写的就是这两个咒语时才输出标记;任何其他情况都绝不输出方括号标记。
        """.trimIndent()
    }
}
