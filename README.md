# MuseRooms Assistant (Android Tablet / Smart Display Edition)

一个面向 **Android 11+ 横屏平板、桌面副屏、智慧屏与中控屏** 改造的 [Muse](https://muse.ai/) 系统级全局语音助手客户端（基于 [muserooms/android](https://github.com/muserooms/android) 深度重构）。

去除了原版 Echo Show 桌面启动器、唤醒词常驻录音与 Kiosk 锁定，改为**「全局实体按键拦截 + 按需开启麦克风 + 素笺浅米亮色磨砂全局浮窗 + 设置/配对面板」**形态，可在任意前台应用之上随时呼出通话、按住对讲或接收文字通知。

---

## 核心特性

- **自由映射全局实体按键（免常驻麦克风）**
  - 基于系统 `AccessibilityService` 拦截指定物理键（支持标准 Android `KeyEvent` 与 `scanCode` 扫描码兜底，也可随时清空绑定改用纯触控测试）：
    - **短按（`< 320ms`）**：全局开关实时双向语音通话，或接听/挂断 Muse 来电。
    - **长按（`>= 320ms`，对讲 PTT）**：按下瞬间本地缓冲 24 kHz PCM 语音并弹出声波条；松手即刻释放麦克风并发送整段语音，播报完成后自动收起。
- **素笺浅米全局悬浮卡片（`TYPE_APPLICATION_OVERLAY`）**
  - **通话大卡片（`340×720` 等比缩放）**：支持在设置中预设停靠屏幕 **左 / 中 / 右** 位置；接入动态循环视频头像（`idle` / `waking` / `working` MP4）与隐性状态环（AI 暖金呼吸光晕、拾音鼠尾草绿涟漪）、AI 专属顶部渐隐无边界滚动字幕，以及极简「打断 / 挂断」纯图标圆钮。
  - **通话中右上角收起态（`340×64`）**：点击右上角收缩图标折叠为紧贴状态栏下方的小卡片（迷你头像 + 单行最新 AI 回复 + 挂断钮），点击展开，挂断即彻底销毁不留悬浮球。
  - **PTT 对讲与 `display.card` 文字通知卡**：同款浅米磨砂圆角卡片与统一顶部基准线；文字通知支持「左头像 + 右自适应正文」、随通话展开/折叠智能靠边避让，以及左右跟手滑动消除。
- **清晰重构的设置与配对向导**
  - 按原生 `dp/sp` 分辨率重绘，分为 **按键与悬浮 / 语音与对话 / 设备连接 / 权限与安全** 4 大板块。
  - 媒体音频流统一走 `USAGE_MEDIA`，机侧音量键与媒体滑块可直接调节通话音量。

---

## 运行要求与权限说明

- **系统版本**：Android 11+（`minSdk = 30`，受底层 `muse-gadget-android` SDK 限制）
- **Root 说明**：**非必需**。无 Root 的普通平板、智慧屏、中控屏可通过设置页「权限与安全」中的 **无障碍 / 悬浮窗 / 麦克风 / 省电白名单** 按钮手动开启。
- **部分无完整无障碍设置入口的精简版智慧屏（零 Root ADB 开启）**：
  ```bash
  adb shell settings put secure enabled_accessibility_services "$(adb shell settings get secure enabled_accessibility_services | tr -d '\r'):io.github.muserooms/io.github.muserooms.input.KeyInterceptorService"
  adb shell settings put secure accessibility_enabled 1
  adb shell appops set io.github.muserooms SYSTEM_ALERT_WINDOW allow
  adb shell pm grant io.github.muserooms android.permission.RECORD_AUDIO
  adb shell dumpsys deviceidle whitelist +io.github.muserooms
  ```
- 若设备已 Root（如 Magisk），也可直接点击设置页中的 **「Root授权」** 一键完成以上配置（自动保留设备原本已开启的其它无障碍服务）。

---

## 本地构建与测试

环境要求：JDK 17 + Android SDK（`compileSdk = 35`）

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

编译产物位于 `app/build/outputs/apk/debug/app-debug.apk`。

---

## 致谢与许可

- 本项目改造自 [muserooms/android](https://github.com/muserooms/android)（MIT License），其早期架构衍生自 [nuitsjp/echo-muse](https://github.com/nuitsjp/echo-muse)（MIT License）。
- Muse 连接通信能力基于 [muserooms/muse-gadget-android](https://github.com/muserooms/muse-gadget-android)。
- 代码主体基于 [MIT License](LICENSE) 开源；Muse 相关商标、音效与视觉版权归 Meta Platforms, Inc. 所有（详见 [docs/third-party-notices.md](docs/third-party-notices.md)）。
