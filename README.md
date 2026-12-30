# AutoMediaPlayer

Android 12+ 智能座舱本地音乐播放器：一套状态驱动的双屏音频体验，覆盖本地曲库、有声书、网络电台、离线拼音搜索、车速门控与音频焦点管理（Kotlin / XML View / MediaPlayer / MediaSession）。

> **课程项目说明**：AutoMediaPlayer 是课程学习期间完成的项目，不是商业产品，也没有量产或上车计划。课程结束后整理公开，仅供学习与交流。

![AutoMediaPlayer 封面](docs/images/auto-media-player-cover.webp)

## 项目亮点

- **本地音乐与 U 盘曲库**：基于 MediaStore 扫描本机音频，自动跳过系统安装分区；监听 USB 存储插拔并刷新曲库，拔出正在播放的 U 盘时自动暂停并移除对应曲目。支持按标题 / 艺术家 / 专辑搜索、排序与多种播放模式（顺序、列表循环、随机、单曲循环）。
- **副驾独立 Activity，双屏共用一套状态**：副驾屏由真实 `PassengerDisplayActivity` 承载，与主屏共享同一个 `PlaybackController` 与状态流；副驾屏可直接控制播放、切歌、±10 秒跳转、拖动进度、查看同步歌词、点歌与关闭释放，驱动逻辑全部收敛在宿主无关的 `PassengerScreenController`。
- **音频焦点策略**：把 Android 音频焦点回调抽象为纯决策逻辑（`AudioFocusPolicy`），区分永久丢失、临时丢失、可压低音量（duck 到 20% 继续播放）与重新获得焦点；临时失焦后仅在原本播放且收到 GAIN 时恢复，避免误恢复或音量泄漏。
- **车速门控**：由车速派生 `PARKED / DRIVING / UNKNOWN` 驾驶模式，5 km/h 与 10 km/h 双阈值滞回加去抖；行驶中禁止自动进入可视化、搜索与设置（副驾屏放行），速度丢失时保持限制而不是放开限制。默认装配 Mock 演示速度源，未设置演示速度时自动回退 GPS。
- **离线拼音键盘**：自绘车机键盘（中 / 英切换、数字符号、候选词栏），配合随包内置的拼音词库与分词逻辑，全程离线完成拼音检索，不依赖系统输入法。
- **有声书模式**：自动识别有声书目录与书籍 / 章节结构，支持章节列表、播放速度切换、按书记录进度与断点续听。
- **网络电台**：支持用户手动添加自定义直播流地址（http/https 校验、持久化、删除与重试），直播分支与本地曲目共用播放队列、通知与副驾屏展示。
- **歌词与可视化**：解析 LRC / 增强型 LRC 歌词并驱动主屏与副驾屏滚动歌词；音频可视化只分析当前播放会话输出，不录音、不上传，支持无操作后自动进入可视化。
- **音频修正与外观**：内置均衡器预设（流行 / 摇滚 / 人声 / 低音增强）与低音 / 高音调节，切换主题（浅色 / 暗夜 / 跟随系统）与语言（简体中文 / English / 跟随系统）。
- **后台播放**：前台服务 + MediaSession + MediaBrowserService，通知栏提供播放控制与封面展示。

## 界面截图

### 主界面

![主界面](docs/images/auto-media-player-main.webp)

### 网络电台

![网络电台](docs/images/auto-media-player-radio.webp)

### 音频焦点状态机

![音频焦点状态机](docs/images/auto-media-player-audio-focus.webp)

## 架构

![架构图](docs/images/auto-media-player-architecture.webp)

分层概览（源码位于 `app/src/main/java/com/example/automediaplayer/`）：

- `data/`：MediaStore 音乐源、U 盘与卷检测、有声书识别与进度、拼音词典与匹配、电台清单解析与自定义电台、播放状态快照。
- `playback/`：`PlaybackController`（队列、播放模式、错误恢复）、`MusicPlayService`（MediaSession / 前台通知 / 音频焦点）、`AudioFocusPolicy`、`AudioTuner`、歌词仓库。
- `safety/`：`DriveSafetyPolicy`（滞回 + 去抖）、`DriveSafetyController`（全局单例）、`DriveSpeedSource`（GPS / Mock）。
- `ui/`：`MainActivity`、`SettingsActivity`、`VisualizerActivity`、`PassengerDisplayActivity` 与副驾控制器 / 歌词视图、自绘键盘与可视化控件。
- `lyrics/`、`model/`、`adapter/`、`util/`、`innovation/`：歌词解析、数据模型、列表适配器、工具与创新功能开关。

## 技术栈

| 项目 | 版本 / 选型 |
| --- | --- |
| 语言 | Kotlin 2.2.10 |
| UI | XML View + ViewBinding + Material Components |
| 播放 | Android `MediaPlayer` + `MediaSession` + `MediaBrowserService` |
| 状态与持久化 | Kotlin Coroutines / StateFlow、`SharedPreferences` |
| 构建 | Gradle 9.5.0（Wrapper）、Android Gradle Plugin 9.3.0 |
| SDK | `compileSdk 37`、`minSdk 31`、`targetSdk 31` |
| 应用版本 | `versionName 1.0.2` / `versionCode 31` |
| JDK | 17 |

## 构建与测试

环境要求：JDK 17、Android SDK Platform 37（以及对应 Build-Tools）。首次构建前确保 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 指向本机 Android SDK，或在根目录临时创建 `local.properties`（已加入 `.gitignore`，不要提交）：

```properties
sdk.dir=/path/to/Android/sdk
```

Windows 下示例（PowerShell，请将占位符替换为本机实际路径）：

```powershell
$env:JAVA_HOME = "<path-to-jdk-17>"
$env:ANDROID_HOME = "<path-to-Android-sdk>"

.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
```

macOS / Linux：

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

- `testDebugUnitTest`：运行 JVM 单元测试（31 个测试类，共 415 项）。
- `assembleDebug`：生成 debug APK，输出到 `app/build/outputs/apk/debug/app-debug.apk`。

## 目录结构

```text
.
├─ app/
│  ├─ build.gradle.kts
│  └─ src/
│     ├─ main/
│     │  ├─ AndroidManifest.xml
│     │  ├─ java/com/example/automediaplayer/   # 业务源码
│     │  ├─ res/                                # 布局、资源、中英文字符串
│     │  └─ assets/
│     │     └─ pinyin/                          # 离线拼音词库与各自 MIT 许可
│     ├─ debug/                                 # 仅 debug 构建的 adb 调试入口
│     └─ test/                                  # JVM 单元测试
├─ docs/
│  ├─ images/                                   # README 配图
│  └─ radio_stations.example.json               # 自定义内置电台清单格式示例
├─ gradle/
│  ├─ libs.versions.toml
│  └─ wrapper/                                  # Gradle Wrapper
├─ build.gradle.kts
├─ settings.gradle.kts
├─ gradle.properties
├─ gradlew / gradlew.bat
├─ LICENSE
└─ README.md
```

## 公开版删减说明

本仓库是在 v1.0.2 基础上面向公开发布整理的副本，除以下三项外保持原有业务逻辑：

1. **已移除 `app/libs/caradapter.jar` 与第三方车控 SDK 耦合**
   - `app/build.gradle.kts` 不再引用本地 `caradapter.jar`，`DriveSpeedSource.kt` 中依赖该 SDK 的 `CarAdapterDriveSpeedSource` 已删除。
   - 行车速度源默认仍为 Mock（`drive_demo_speed_kmh` 可调），未设置演示速度时回退到 GPS（`LocationDriveSpeedSource`）。
   - 影响：车控速度源不可用，仅保留 Mock 与 GPS 两种速度来源；`CarAdapterCompat` 为纯反射兼容探测工具类，无第三方依赖，予以保留。
2. **已移除 Live2D 模型与运行时（`app/src/main/assets/live2d/`）**
   - 副驾舞台不再内置任何模型、纹理与 WebView 运行时脚本。
   - `PassengerScreenController.setupMascot()` 在初始化前检查 `assets/live2d/` 是否存在：资产缺失时直接走封面回退（`mascotEnabled = false`、`mascotFallbackActive = true`），`PassengerMascotView` 也不会创建 WebView 或访问 `live2d/index.html`；原有 `onError` 回退逻辑保留。
   - 影响：副驾屏左栏始终以 156dp 专辑封面（无封面时显示音符占位）回退显示，歌词、播控与点歌功能不受影响。
3. **已移除内置网络电台 URL 清单（`app/src/main/assets/radio/radio_stations.json`）**
   - 公开版不内置任何真实电台地址；`RadioStationCatalog.load()` 在资产缺失时返回空列表，电台页默认只展示用户手动添加的自定义电台。
   - 如需内置清单，可按 [`docs/radio_stations.example.json`](docs/radio_stations.example.json) 的格式自行创建 `app/src/main/assets/radio/radio_stations.json`（文件内为 `example.com` 示例地址，非真实电台）。

## 已知限制

- 演示包默认装配 Mock 速度源（`drive_demo_speed_kmh`），GPS 速度源与（原）车控对接未在实车上完成标定；车控速度源已从公开版移除。
- 仅提供 debug 签名构建配置，未包含发布签名；`release` 构建未启用混淆 / 优化。
- 双屏投放依赖厂商对副屏显示器的实现，未穷举各厂商 ROM 的差异。
- 在线曲库、账号体系与云同步不在本项目范围内；网络电台仅播放用户自行提供的 http(s) 直播流。
- 创新页中的场景自适应、节拍可视化、独立音区为预留入口（对应 `FeatureFlags` 默认关闭），尚未实现。
- 公开版不包含 Live2D 歌姬模型与运行时，副驾舞台以封面回退。

## 许可

本项目采用 **MIT + NO CLAUDE License（MITNC-1.0）**，版权人为 `wdsjdr`，完整文本见根目录 [`LICENSE`](LICENSE)。

- 除 Anthropic, PBC 及其关联方（"Excluded Party"）外，任何个人或实体均可免费使用、复制、修改、合并、发布、分发、再许可及/或出售本作品的副本，并可用于商业用途，但须保留版权与许可声明，且不得向 Excluded Party 再许可或提供本作品（详见 `LICENSE` 第 2 节 NO CLAUDE EXCLUSION）。
- 该许可属于 **source-available** 许可，**不是 OSI 认可的开源许可**。
- 许可官方文本与说明：<https://github.com/the-shop/mitnc>。

### 第三方许可

- `app/src/main/assets/pinyin/` 下的拼音词库（`pinyin_chars.tsv`、`pinyin_words.tsv`）来自 **pinyin-data**、**phrase-pinyin-data** 与 **jieba**，保留各自的 MIT 许可与说明，见 `app/src/main/assets/pinyin/licenses/` 与 `app/src/main/assets/pinyin/NOTICE.md`。
