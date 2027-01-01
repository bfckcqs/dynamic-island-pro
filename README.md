# 灵动岛 Live · Android 原生悬浮窗 × Web/PWA × Node.js 实时同步

[![Build Debug APK](https://github.com/bfckcqs/dynamic-island-pro/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/bfckcqs/dynamic-island-pro/actions/workflows/build.yml)
[![last commit](https://img.shields.io/github/last-commit/bfckcqs/dynamic-island-pro/main)](https://github.com/bfckcqs/dynamic-island-pro/commits/main)
[![minSdk 26 · targetSdk 35](https://img.shields.io/badge/minSdk-26%20%C2%B7%20targetSdk-35-3DDC84?logo=android&logoColor=white)](https://github.com/bfckcqs/dynamic-island-pro/blob/main/app/build.gradle.kts)
[![Kotlin 2.0.21](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?logo=kotlin&logoColor=white)](https://github.com/bfckcqs/dynamic-island-pro/blob/main/build.gradle.kts)
[![Node.js + ws](https://img.shields.io/badge/Node.js%20%2B%20ws-8080-339933?logo=nodedotjs&logoColor=white)](https://github.com/bfckcqs/dynamic-island-pro/blob/main/server/server.js)
[![Repo](https://img.shields.io/badge/github-bfckcqs%2Fdynamic--island--pro-181717?logo=github)](https://github.com/bfckcqs/dynamic-island-pro)

> 从零设计的一套**三端联动**灵动岛：Android 原生（Kotlin + MVVM + WindowManager 自绘 View）负责全局悬浮窗，Web/PWA 负责手机浏览器全屏体验，Node.js + `ws` 负责广播与收敛。任一端点击，另一端立即执行果冻弹性形变。
>
> 仓库：<https://github.com/bfckcqs/dynamic-island-pro> · Actions：<https://github.com/bfckcqs/dynamic-island-pro/actions/workflows/build.yml>

---

## 一、前置研究：GitHub 开源项目提炼与取长补短

| 项目 | 定位 / 实现 | 值得借鉴的创意 | 它的短板（本项目如何补） |
|---|---|---|---|
| [agupta07505/SmartIsland](https://github.com/agupta07505/SmartIsland)（~579★，Kotlin） | Android 灵动岛，把通知 / 媒体 / 来电 / 计时器 / 充电等实时活动统一成悬浮岛 | 用 **sealed 实时活动模型** 组织多状态；系统事件驱动的状态机 | 业务与 Service 耦合重，缺少跨端同步；本项目用**单一 `IslandRepository`（StateFlow）** 做唯一真源，本地交互与远端同步共用一条渲染链路 |
| [Arusaky/Dynamic-Island-](https://github.com/Arusaky/Dynamic-Island-)（~367★，Kotlin/Compose） / [Angel-Studio/MaterialYou-Dynamic-Island](https://github.com/Angel-Studio/MaterialYou-Dynamic-Island)（~311★） | Compose 实现的 iPhone 风格灵动岛，含媒体控制、通知、计时器等 | 胶囊 ↔ 面板的**连续几何形变**（宽度 / 高度 / 圆角同时插值）+ 分阶段内容淡入 | Compose 放进 `TYPE_APPLICATION_OVERLAY` 需要额外挂 `ViewTreeLifecycleOwner` 等宿主桥接（易踩生命周期坑、包体 16MB+）；本项目改用**自绘 View + 逐帧 WindowManager 几何同步**，无 Compose 运行时依赖，APK 更小、无宿主 Owner 崩溃面 |
| [EvanKoe/expressive-cutout](https://github.com/EvanKoe/expressive-cutout)（~315★，Kotlin/Compose） | Material Expressive 风格的挖孔 / 灵动岛 | **绕开挖孔的安全区计算**；边缘对齐与位置约束 | 本项目用 `WindowMetrics.windowInsets.getInsetsIgnoringVisibility(statusBars \| displayCutout)` 计算安全顶边 + `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`，确保任何刘海屏都不遮挡状态栏 |
| [appsfolder/livebridge](https://github.com/appsfolder/livebridge)（~1.2k★，跨端） | 用通知 / 实时更新驱动灵动岛样式 | **外部事件 → 岛状态**的解耦思路 | 本项目把「外部事件」升级为**WebSocket 帧**：本地点击、Web 端点击、服务端快照三种来源在仓库层归一为 `expanded: Boolean` |
| [technicalnihilist-lgtm/dynamic-island](https://github.com/technicalnihilist-lgtm/dynamic-island)（Web 单文件 + APK） | 单文件 Web 灵动岛：弹簧物理驱动的形变，含毛玻璃 / 退化为纯黑胶囊的诚实降级 | **弹簧仿真**而非线性缓动；`backdrop-filter` 毛玻璃 + 明确降级；「点岛外收起」 | Web 端用 `cubic-bezier(.25,1,.5,1)` 实现果冻回弹并处理 `prefers-reduced-motion`；Android 用欠阻尼弹簧阶跃响应 `JellyInterpolator`，并在 Android 12+ 用 `FLAG_BLUR_BEHIND` 做原生模糊，失败自动降级为渐变玻璃 |

**吸收后的最终设计取舍**

1. **悬浮窗生命周期**：选 `ForegroundService(specialUse)` + `TYPE_APPLICATION_OVERLAY`（比无障碍/通知监听更轻、无需敏感权限）；WebSocket 连接严格绑定 `Service.onCreate / onDestroy`，Activity 不持有 socket。
2. **动画插值**：Android 不再用 `OvershootInterpolator` 的固定过冲，而是自写 `JellyInterpolator`（ζ=0.68，ω=14，约 5% 过冲后收敛），并保证 `getInterpolation(1) == 1`，宽度最终严格落在 130dp / 260dp；按下反馈独立用 ζ=0.55 的弹簧做「压缩 → 回弹」。
3. **状态机**：`IslandState(expanded)` 是唯一真源；`IslandView` 只负责把 `fraction: 0..1` 画出来，窗口尺寸由 `onMorph(fraction)` 逐帧回写给 `WindowManager`，窗口外永远没有透明可点区域。
4. **权限引导**：`Settings.canDrawOverlays` 检测 + `ACTION_MANAGE_OVERLAY_PERMISSION(package:…)` 直达，对没有该页面的 ROM 回退到应用详情页；`onResume` 复检。
5. **同步协议**：在「toggle 广播」之上加了 `hello` 握手与 `sync` 快照，解决「离线期间点开、重连后被对端旧状态覆盖」的收敛问题；并有代际号防重连竞态。

---

## 二、最终架构

```text
┌──────────────────────────── 手机 A（Android 原生） ────────────────────────────┐
│  MainActivity ──▶ MainViewModel ──┐                                            │
│                                   ▼                                            │
│  IslandOverlayService ──▶ IslandWindowController ──▶ IslandView (自绘 Canvas)  │
│        │  onCreate / onDestroy           ▲ onMorph / 手势回调                  │
│        │                                 │                                     │
│        └──────────────▶ IslandRepositoryImpl（StateFlow 唯一真源）             │
│                                   ▲  ▲                                         │
│                    applyRemote    │  │ setExpanded(broadcast)                  │
│                                   │  ▼                                         │
│                         IslandWebSocketManager（OkHttp WS）                    │
│                         · 20s 应用层 ping    · 指数退避 0.5→5s                 │
│                         · generation 防串扰  · 连接绑定 Service 生命周期       │
└───────────────────────────────────┬────────────────────────────────────────────┘
                                    │ ws://<局域网IP>:8080
                                    ▼
                 ┌──────────────────────────────────────┐
                 │  server.js  (Node.js + ws, :8080)    │
                 │  · clients Map + lastSeenAt 超时清理  │
                 │  · islandState 最近确认状态           │
                 │  · hello→sync 收敛 / toggle 广播      │
                 │  · ping→pong 心跳                     │
                 │  · GET / → web/index.html（同端口）   │
                 │  · GET /health → 状态 / 在线端数      │
                 └──────────────────┬───────────────────┘
                                    │ 同源 WebSocket
                                    ▼
                 ┌──────────────────────────────────────┐
                 │  手机 B 浏览器 / PWA（web/index.html） │
                 │  · 毛玻璃胶囊 130×28 ↔ 260×70         │
                 │  · backdrop-filter: blur(20px)        │
                 │  · cubic-bezier(.25,1,.5,1) 果冻回弹   │
                 │  · 指数退避重连 + 20s ping（同一套协议）│
                 └──────────────────────────────────────┘
```

### 同步协议（三端一致）

```jsonc
// 客户端 → 服务端
{"type":"hello","status":"expanded|collapsed"}        // 建连握手，携带本端当前状态
{"action":"toggle","status":"expanded|collapsed"}     // 本地点击后广播
{"type":"ping"}                                       // 应用层心跳，每 20s

// 服务端 → 客户端
{"type":"hello","id":"a1b2","clients":2}              // 分配 id + 在线端数
{"action":"sync","status":"expanded","clients":2}     // 全量快照（握手 / 同状态确认）
{"action":"toggle","status":"expanded","from":"a1b2","ts":1767...}  // 广播，不回声给发送方
{"type":"pong","ts":1767...}                          // 心跳应答
```

- **广播不回送发送方** + 客户端 `applyRemote` 状态去重 → 双保险杜绝 A→B→A 回声；
- **握手收敛**：新端带自身状态 `hello`，若与服务端状态不同，服务端更新并广播给其他端，再给新端 `sync`；离线期间被点开的端重连后不会丢失状态；
- **半开连接清理**：服务端 65s 未收到任何消息（含 ping）即 `terminate`，客户端 20s 心跳保活。

---

## 三、目录树

```text
dynamic-island-pro/
├─ .github/workflows/build.yml          # Ubuntu + JDK17 + Android SDK → assembleDebug → Artifacts
├─ .gitignore
├─ README.md
├─ settings.gradle.kts                  # 仓库源（google / mavenCentral / 腾讯镜像兜底）
├─ build.gradle.kts                     # AGP 8.7.3 · Kotlin 2.0.21
├─ gradle.properties                    # JVM 参数、useAndroidX、overridePathCheck
├─ gradlew / gradlew.bat / gradle/wrapper/*   # Gradle 8.9 wrapper
├─ app/                                 # ① Android 原生客户端（Kotlin + MVVM）
│  ├─ build.gradle.kts                  # compileSdk 35 / minSdk 26 / targetSdk 35 / JVM 17
│  ├─ proguard-rules.pro
│  └─ src/main/
│     ├─ AndroidManifest.xml            # INTERNET / SYSTEM_ALERT_WINDOW / FGS specialUse / cleartext
│     ├─ java/com/island/live/
│     │  ├─ IslandApp.kt                # Application：预热仓库单例
│     │  ├─ core/
│     │  │  ├─ Prefs.kt                 # SharedPreferences：ws 地址 / 模糊开关 / 位置记忆
│     │  │  ├─ WsUrl.kt                 # 地址规范化（补 ws:// 与 :8080）+ 回环地址检测
│     │  │  ├─ OverlayPermission.kt     # canDrawOverlays / 跳转授权 / 通知权限判断
│     │  │  └─ ServiceLocator.kt        # 进程内唯一 Prefs / Repository
│     │  ├─ domain/
│     │  │  ├─ IslandState.kt           # 唯一业务状态（expanded + 标题/副标题）
│     │  │  ├─ SyncModels.kt            # SyncStatus / ServerMessage / SyncManager 接口
│     │  │  └─ IslandRepository.kt      # 仓库接口（Model 层边界）
│     │  ├─ data/
│     │  │  ├─ SyncProtocol.kt          # JSON 协议编解码（容错解析）
│     │  │  ├─ IslandWebSocketManager.kt# OkHttp WS：心跳 / 指数退避 / 代际号 / 线程安全
│     │  │  └─ IslandRepositoryImpl.kt  # 本地交互 + 远端状态收敛为 StateFlow
│     │  ├─ ui/
│     │  │  ├─ MainActivity.kt          # 设置页：权限引导 / 地址配置 / 启停 / 测试切换
│     │  │  ├─ MainViewModel.kt         # 组合 UI 状态（combine 5 条流）
│     │  │  └─ MainUiState.kt
│     │  └─ overlay/
│     │     ├─ IslandOverlayService.kt  # 前台 Service：窗口挂载 + WS 生命周期绑定
│     │     ├─ IslandWindowController.kt# WindowManager 几何 / 锚点贴边 / 拖拽 / 点击外部
│     │     ├─ IslandView.kt            # 自绘 Canvas：折叠/展开内容 + 呼吸音符 + 波形 + 手势
│     │     └─ JellyInterpolator.kt     # 欠阻尼弹簧阶跃响应插值器
│     └─ res/
│        ├─ layout/activity_main.xml    # 设置页布局（深色卡片）
│        ├─ drawable/                   # 卡片 / 输入框 / 按钮 ripple / 通知图标 / 启动图标前景
│        ├─ mipmap-anydpi-v26/          # 自适应图标
│        └─ values/                     # colors / strings / themes
├─ web/index.html                       # ② Web/PWA 端（单文件：毛玻璃 + 果冻动画 + 同步 + 配置面板）
├─ server/                              # ③ 同步服务端（Node.js + ws）
│  ├─ server.js                         # WS 广播 / 心跳 / 超时清理 / 同端口托管 Web 端
│  ├─ package.json
│  └─ test-sync.js                      # 协议自测（握手 / 广播 / 无回声 / 心跳 / 收敛）
└─ verification/                        # 实测截图与校验记录
```

---

## 四、视觉与尺寸规格（三端一致）

| 项目 | 折叠态 | 展开态 |
|---|---|---|
| Android 窗口 | **130dp × 28dp** | **260dp × 70dp** |
| Web 胶囊 | **130px × 28px**（窄屏 `min(130px, 34vw)`） | **260px × 70px**（`min(260px, 85vw)`） |
| 圆角 | 14dp / 999px 胶囊 | 19.5dp / 19px |
| 左侧 | 14dp 蓝青渐变圆角徽标（三根信号柱）+ `SIM1 5G` 10.5sp/px | — |
| 右侧 | 抖音双色叠影音符 15dp，1.6s 呼吸（缩放 0.95→1.06 + 透明度 + 光晕） | — |
| 展开内容 | — | 46dp 渐变封面 + 12sp 标题 + 9.5sp 状态 + **6 根**圆头跳动音轨（青→粉渐变） |
| 材质 | 半透明黑渐变 + 顶边高光描边；Web `backdrop-filter: blur(20px)`；Android 11+ 可用 `FLAG_BLUR_BEHIND`，但实测 API 35 上会把**整屏背景**一起模糊（见排查表），因此默认关闭，改用渐变玻璃（`Prefs.blurEnabled` 可手动开启） | 同左 |
| 位置 | Android：`safeTop + 6dp`，`safeTop = statusBars ∪ displayCutout`；Web：`env(safe-area-inset-top)` 之下 | 同左 |

**Android 动画参数**

- 形变：`JellyInterpolator(damping=0.68, omega=14)`，展开 560ms / 收起 460ms，宽度与高度同步插值（几何夹取到 `[130dp, 1.04×展开]`，不会小于折叠尺寸）；
- 按压：`JellyInterpolator(0.7, 22)` 按下 150ms → `scale = 1 − 0.055×press`，松手 340ms 弹性回弹（过冲时 `press < 0` → 轻微放大）；
- 内容分阶段淡入：封面 `t∈[0.22,0.74]`、文字 `t∈[0.50,1.0]`、波形 `t∈[0.56,1.0]`；折叠内容 `t∈[0,0.45]` 淡出；
- Web：`transition: width/height/border-radius 620ms cubic-bezier(0.25,1,0.5,1)`、按压 `scale(.94)` 160ms、松手 260ms 同曲线回弹；`will-change: transform, width, height`；波形 `transform: scaleY` 只走合成层。

**Android 交互**

- 单击：展开 / 折叠（并广播）；
- 展开态点击岛外：`FLAG_WATCH_OUTSIDE_TOUCH` → `ACTION_OUTSIDE` → 收起并广播；窗口带 `FLAG_NOT_TOUCH_MODAL`，外部点击继续透传给下层应用；
- 长按 440ms：收起并复位到顶部居中（带触感反馈）；
- 拖拽：超过 `1.35×touchSlop` 进入拖动，松手用弹簧动画吸附最近左右边缘（6dp 边距）；拖拽后的纵向位置持久化；
- 快速上滑（<340ms、↑ 超过 16dp）：收起；
- 触摸区域 = 窗口尺寸 = 当前胶囊尺寸，**没有任何透明热区**。

---

## 五、快速开始

### 1) 启动同步服务端（电脑）

```bash
cd dynamic-island-pro/server
npm install            # 只装 ws 一个依赖
node server.js         # 或 npm start；默认 0.0.0.0:8080
```

启动日志会直接打印本机可用地址：

```text
[12:00:00.000] Dynamic Island sync server listening on ws://0.0.0.0:8080
[12:00:00.000] Web 端: http://localhost:8080
[12:00:00.000]   局域网 Web 端:   http://192.168.1.100:8080
[12:00:00.000]   局域网 Android:  ws://192.168.1.100:8080
```

> 换端口：`PORT=8081 node server.js`；健康检查：`curl http://127.0.0.1:8080/health`。

**查找电脑局域网 IP**

- Windows：`ipconfig` → 无线局域网适配器 WLAN → `IPv4 地址`（如 `192.168.1.100`）
- macOS：`ipconfig getifaddr en0`
- Linux：`hostname -I`
- 也可直接看 `server.js` 启动日志打印的地址；手机与电脑必须连**同一个 Wi-Fi**（或电脑开热点给手机连）。
- Windows 首次启动会弹防火墙提示，请勾选「专用网络」允许；否则手机访问会被拦截（见排查 1）。

### 2) 打开 Web/PWA 端（手机 B 或同一手机）

- 由 server.js 同端口托管：手机浏览器打开 `http://192.168.1.100:8080`（即 Web 端，默认自动连接同主机 8080 的 WS，无需填写地址）；
- 或直接双击打开 `web/index.html`：此时无法推断电脑 IP，点底部连接胶囊 → 输入 `192.168.1.100:8080` → 保存并连接（页面内点「分享 → 添加到主屏幕」即可全屏 Standalone 运行；也支持 `?ws=192.168.1.100:8080` 覆盖地址）。

### 3) 编译 / 安装 Android 端（手机 A）

本机（Windows，已配置 JDK 17 + Android SDK 35）：

```bat
cd dynamic-island-pro
gradlew.bat --no-daemon assembleDebug
:: 产物 app\build\outputs\apk\debug\app-debug.apk
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

或直接使用本仓库已构建的 `app/build/outputs/apk/debug/app-debug.apk`。

手机 A 操作顺序：

1. 打开「灵动岛 Live」→ 点「去授权『显示在其他应用上层』」→ 在系统列表里允许本应用 → 返回（页面显示 `已授予 ✓`）；
2. 在「② 同步服务地址」填入 `192.168.1.100:8080`（只填 IP:端口即可，自动补 `ws://` 与 `:8080`）→ 点「保存并重连」；
3. 点「启动灵动岛」（Android 13+ 会请求通知权限，可拒绝，不影响功能）→ 屏幕顶部出现 `130×28dp` 胶囊，通知栏显示「已连接 · ws://…」；
4. 手机 B 浏览器打开 `http://192.168.1.100:8080`，底部胶囊显示「已连接 · 2 端在线」；
5. **任一端点击岛屿**：另一端立即同步展开 / 折叠；在 Android 设置页点「切换展开 / 折叠」同样会驱动 Web 端。

### 4) 模拟器联调提示

Android 模拟器访问宿主机使用 `10.0.2.2`：在设置页填 `10.0.2.2:8080`（服务端保持 `0.0.0.0` 监听）。真机不要填 `127.0.0.1` / `localhost`（那指向手机自己），页面会给出黄色警告。

---

## 六、GitHub Actions 自动打包（5 步）

> 本仓库已接入：<https://github.com/bfckcqs/dynamic-island-pro/actions/workflows/build.yml>（推送任意分支 / 手动 `Run workflow` 均触发）。

1. 把 `dynamic-island-pro/` 目录**里面的全部内容**推到仓库根目录（`git init -b main && git add . && git commit -m "feat: dynamic island live" && git remote add origin <你的仓库地址> && git push -u origin main`；注意 `.github/`、`gradlew`、`gradle/wrapper/` 必须在仓库根）；
2. 打开仓库 **Actions** 页，`Build Debug APK` 工作流会自动运行（也可点 `Run workflow` 手动触发）；它并行跑两个 job：`android`（`./gradlew assembleDebug`）与 `server-test`（`npm test` 协议自测）；
3. 等 `android` 变绿后点进该次运行，页面底部 **Artifacts** 下载 `dynamic-island-debug-apk.zip`（内含 `app-debug.apk`；另有 `dynamic-island-web-server.zip` 含 Web 端与服务端）；
4. 解压得到 `app-debug.apk` → 传到手机安装（允许「安装未知来源应用」）；
5. 按上文「快速开始」授权「显示在其他应用上层」并启动灵动岛。

> **云端编译说明**：首次云端编译所需的全部 Gradle 文件（`settings.gradle.kts`、`build.gradle.kts`、`gradle.properties`、`gradlew`、`gradlew.bat`、`gradle/wrapper/*`、`app/build.gradle.kts`）都在仓库根，无需本地 `local.properties`。
> `JAVA_HOME` 由 `actions/setup-java@v4` 提供 JDK 17；Android SDK 由 `ubuntu-latest` runner 预装的 `/usr/local/lib/android/sdk` 提供，工作流直接用其中 `cmdline-tools/*/bin/sdkmanager` 安装 `platforms;android-35` 与 `build-tools;35.0.0`。
> **不要再用 `android-actions/setup-android@v3`**：它默认安装已下线的 `tools` 包，会以 `Warning: Failed to find package 'tools'` + `exit code 1` 直接失败（本项目实测踩过，已在 commit `6706f43` 修复）。
> 根目录 `.gitattributes` 把 `gradlew` 锁成 LF（`* text=auto eol=lf`、`gradlew text eol=lf`、`*.bat text eol=crlf`），避免 Windows 上 `core.autocrlf=true` 把脚本改成 CRLF 后 Linux CI 报 `/bin/sh^M: bad interpreter`。

---

## 七、常见报错排查

| 现象 | 原因 | 解决 |
|---|---|---|
| Web/Android 一直「重连中」，`/health` 本机正常但手机连不上 | ① 填了 `127.0.0.1`/`localhost`；② Windows 防火墙拦截 8080；③ 手机与电脑不在同一网段（如电脑有线、手机 Wi-Fi / 路由器开了 AP 隔离） | 填电脑真实局域网 IP；在「Windows Defender 防火墙 → 高级设置 → 入站规则」新建 TCP 8080 允许（或 `netsh advfirewall firewall add rule name="Island8080" dir=in action=allow protocol=TCP localport=8080`）；手机连电脑热点或同一路由器，关闭 AP 隔离 |
| 手机浏览器打不开 `http://IP:8080` | 同上 + 服务端只监听了 `127.0.0.1` | 必须 `node server.js` 默认 `HOST=0.0.0.0`；用 `curl http://<电脑IP>:8080/health` 从另一台设备验证；确认 URL 是 `http://` 不是 `https://` |
| 启动灵动岛无反应 / 通知栏没有 | 未授予 `SYSTEM_ALERT_WINDOW`，或厂商 ROM 后台清理了前台服务 | 设置页确认「已授予 ✓」；小米/华为/OPPO/vivo 需在电池 / 自启动管理里允许后台运行；看 `adb logcat -s IslandWindow IslandService IslandWs` |
| 点通知 / 启动后闪退，日志 `BadTokenException` 或 `addView failed` | 授权被系统回收，或 ROM 禁止后台弹窗 | 重新走一遍授权；`Service` 已对 `addView` 做 try/catch 并自动 `stopSelf`，不会崩溃；开发者选项里关闭「不显示后台弹窗」限制 |
| 动画卡顿 | ① Android 12+ 跨窗口模糊在低端 GPU 上逐帧重算；② 模拟器无硬件加速 | 低端机可把 `Prefs.blurEnabled` 置为 `false`（Android 自动降级为渐变玻璃）；模拟器确认已启用硬件加速；Web 端勿在低端机同时开省电模式（浏览器会限帧） |
| 尺寸看起来偏大 / 偏小 | 系统「显示大小 / 字体大小」被调大（会缩放 dp 或 sp），或屏幕密度特殊 | 灵动岛窗口用 `dp`（随 density），文字用 `sp`；把系统显示大小调回默认即可得到精确 130×28dp / 260×70dp；Web 端用 `min(130px, 34vw)` 与 `min(260px, 85vw)` 防窄屏溢出；可用 `adb shell wm size` 检查分辨率 |
| 展开后被状态栏 / 挖孔遮挡 | 安全区取值异常（极少数 ROM 的 insets 返回 0） | 本项目取 `statusBars ∪ displayCutout` 的 `top` 再 +6dp；若仍偏上，长按复位一次（会重新按当前 insets 居中） |
| 灵动岛在某个 App 界面上「突然消失」 | 该界面声明了 `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`（如系统权限弹窗、Chrome 权限对话框 / 地址栏聚焦、部分银行 / 支付页），WindowManager 给窗口打上 `mForceHideNonSystemOverlayWindow=true` 临时隐藏第三方悬浮窗，离开该界面自动恢复 | 属于系统安全机制，无需处理；日志可见 `dumpsys window windows` 中该值，退出该界面或回到桌面即恢复显示 |
| 开启毛玻璃后整个屏幕背景都糊了 | `FLAG_BLUR_BEHIND` 作用在 OVERLAY 窗口上时，跨窗口模糊对窗口背后整块屏幕生效（API 35 模拟器实测），而非仅胶囊区域 | 已默认关闭（`Prefs.blurEnabled = false`），使用自绘渐变玻璃；如某 ROM 表现正常可自行改为 `true` |
| 两端状态不同步 | 一端在离线期间切换过，重连后看到旧状态 | 正常设计：重连时客户端发 `hello` 携当前状态，服务端收敛后广播，1 个 RTT 内一致；若长期不一致，检查是否有一端连到了不同 IP / 端口（看两端底部显示的 `ws://` 地址是否相同） |
| `npm install` 慢 / 失败 | npm 源网络问题 | `npm install --registry=https://registry.npmmirror.com` |
| Gradle 首次构建慢 | 下载 Gradle 8.9 与依赖 | `settings.gradle.kts` 已配置腾讯镜像兜底；本机需 `JAVA_HOME` 指向 JDK 17（勿用 JDK 25） |
| 云端构建失败 `SDK location not found` | 缺 `local.properties` 且未装 SDK | 仓库已用 `android-actions/setup-android` + `sdkmanager` 安装 platform 35 / build-tools 35.0.0，无需提交 `local.properties`（且已被 `.gitignore` 忽略） |

---

## 八、验证记录（本机实测）

构建与协议：

- `gradlew.bat --no-daemon assembleDebug` → **BUILD SUCCESSFUL**，产物 `app-debug.apk` 约 **2.8 MB**；`aapt dump badging` 确认 `package com.island.live`、`minSdk 26 / targetSdk 35`，`INTERNET / SYSTEM_ALERT_WINDOW / FOREGROUND_SERVICE / FOREGROUND_SERVICE_SPECIAL_USE / POST_NOTIFICATIONS` 权限齐全。
- `cd server && npm test` → **ALL SYNC TESTS PASSED**（握手 hello/sync、A→B 广播且 A 无回声、B→A 反向、ping→pong、新端 hello 状态收敛、同状态重复 toggle 仅回 ack 不广播）。

模拟器（`capsule35`，1080×2400 / 420dpi，Android 15 / API 35）端到端：

| 验证项 | 结果 | 证据 |
|---|---|---|
| 设置页权限检测与引导、地址保存（`ws://127.0.0.1:8080` 经 `adb reverse` 映射到电脑 8080） | 通过，`SharedPreferences` 落盘 `ws://127.0.0.1:8080` | `verification/01-settings.png`、`02-settings-saved.png` |
| 折叠态窗口尺寸 | `dumpsys window`：`(370,144)(341x74)` → **130.0dp × 28.2dp**（420dpi） | `03-island-collapsed.png` |
| 展开态窗口尺寸 | `dumpsys window`：`(199,144)(683x184)` → **260.2dp × 70.1dp** | `04-island-expanded.png` |
| 服务端/另一端 → Android 同步展开 | probe 客户端发 `toggle expanded`，悬浮窗 560ms 果冻形变展开 | `04-island-expanded.png` |
| Android 点击 → 另一端 → 反向同步收起 | `input tap` 点悬浮窗中心，probe 收到 `{"action":"toggle","status":"collapsed","from":"<android-id>"}` | `05-island-collapsed-by-tap.png` |
| 展开态点击岛外收起 | 点击 (200,1000)，悬浮窗收起并广播，probe 收到 toggle collapsed | `06/07-island-collapsed-by-outside.png` |
| Web 端在模拟器 Chrome 打开 `http://10.0.2.2:8080/` | 连接成功，底部显示「已连接 ws://10.0.2.2:8080 · 2 端在线」；两端同时展开/折叠保持一致 | `08-web-in-chrome.png`、`09-web-collapsed.png`、`10-web-expanded.png` |
| `mForceHideNonSystemOverlayWindow` | Chrome 弹出通知权限对话框时系统临时隐藏悬浮窗，关闭对话框后恢复（系统机制，已写入排查表） | `08` / `10` 截图对比 |
| 跨窗口模糊 `FLAG_BLUR_BEHIND` | 实测会把窗口背后的整屏内容模糊，已改为默认关闭、渐变玻璃 | 见 `Prefs.kt` 注释与排查表 |

> 说明：模拟器使用软件 GPU（swiftshader），Web 端 `backdrop-filter` + 尺寸过渡的单帧耗时较高，动画进行中的截图会看到中间帧；实机硬件加速下 620ms 过渡流畅。
