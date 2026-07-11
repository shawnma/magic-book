# 魔法书 Magic Book

墨水屏 Android 平板上的"汤姆·里德尔日记":全屏手写提问,停笔后墨迹被纸"吸走",
答案以手写体逐字浮现。识别与回答由 Claude(多模态)一步完成,天然支持中英混合。

## 构建与安装

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- `minSdk 26 / targetSdk 34`,专为系统偏旧的墨水屏平板设计,全程 AndroidX 兼容 API
- 需要 `local.properties` 指向 Android SDK(Android Studio 打开会自动生成)

## 使用

1. 首次启动输入 Anthropic API Key(存于 EncryptedSharedPreferences)
2. 用笔(或手指)在页面上写问题,**停笔 2 秒**后墨迹渐隐、答案浮现
3. 在答案页直接落笔 = 追问(保留对话上下文)
4. **双指点击** 或 **摇一摇** = 抖掉墨水,开始全新会话

### 彩蛋

- 写下 **Lumos** / **Nox** —— 点亮 / 熄灭屏幕光(通过窗口亮度,多数墨水屏映射到前光)
- 开卷时书会先自我介绍:"My name is… what is yours?"

## 手写字体(可选,推荐)

默认用系统衬线斜体。想要真正的"魔法手写体",下载一个中英皆有手写感的免费商用字体
(如 杨任东竹石体、沐瑶软笔手写体、站酷快乐体),放到:

```
app/src/main/assets/fonts/magic.ttf
```

重新构建即可自动生效。

## 架构速览

| 模块 | 职责 |
|---|---|
| `ui/MagicBookView` | 手写采集(historySize + 压感)、灰度阶梯渐隐、答案逐字浮现,全部参数化 |
| `ink/` | Stroke 模型 + 白底 PNG 光栅化(长边 1280px,发给 Claude) |
| `llm/MagicBookClient` | anthropic-java 流式调用,vision 输入,多轮 history,魔法书人设 prompt |
| `epd/EpdRefresher` | 刷新控制抽象:通用 no-op;检测到 Onyx 后可换厂商 SDK 增强实现(M4) |
| `MainActivity` | 状态机:WRITING → FADING(掩盖首 token 延迟)→ ANSWERING |

## 真机适配(M4 待办)

- 先跑通用实现,评估书写延迟与残影
- 若是 Onyx Boox:加独立 Gradle module 接 Pen SDK(TouchHelper 直写)与
  `EpdController`(DU/A2/GC16 刷新模式),参考 github.com/onyx-intl/OnyxAndroidDemo
- 残影严重的通用设备:`EpdRefresher` 里有预留的"黑白闪刷"兜底思路
