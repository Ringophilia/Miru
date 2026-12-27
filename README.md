<div align="center">

<img src="design/miru-icon.svg" width="112" alt="Miru 图标">

# Miru

**見る — 像 Chrome 一样干净的浏览器，自带开箱即用的广告拦截，<br>网页里的视频一键交给好用的原生播放器。**

[![Platform](https://img.shields.io/badge/Android-8.0%2B-BE1625?style=flat-square&logo=android&logoColor=white)](#-构建)
[![Engine](https://img.shields.io/badge/Chromium-159-321E19?style=flat-square)](tools/chromium-build/README.md)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4-775650?style=flat-square&logo=kotlin&logoColor=white)](gradle/libs.versions.toml)
[![Native core](https://img.shields.io/badge/Rust-libmiru__core-47643B?style=flat-square)](native/Cargo.toml)
[![License](https://img.shields.io/badge/License-MPL--2.0-BE1625?style=flat-square)](LICENSE)

[特性](#-特性) · [当前进展](#-当前进展) · [构建](#-构建) · [测试](#-测试) · [工程结构](#-工程结构) · [文档](#-文档索引) · [许可](#-许可与致谢)

</div>

---

## ✦ 设计原则

Miru 的取舍遵循产品规范 [MIRU-SPEC.md](MIRU-SPEC.md)（唯一需求来源），冲突时按顺序让步：

1. **少即是多** — 主界面只有地址栏、标签数、菜单；新标签页只有 Logo、搜索框、快捷方式。没有信息流，没有运营位。
2. **默认就对** — 广告拦截无需注册、无需配置；普通用户永远不必打开设置。
3. **视频是一等公民** — 检测到视频时出现轻量入口；播放器手势与主流视频 App 一致。
4. **一切操作可撤销** — 关标签、删下载、清记录都用 Snackbar「撤销」，而不是确认弹窗。
5. **动效服务于空间关系** — 动画只说明东西从哪来、到哪去，并尊重系统「移除动画」设置。

## ✦ 特性

<table>
<tr>
<td width="50%" valign="top">

### 🌐 浏览器

- **自编 Chromium 内核**，通过统一的引擎接口向 Compose 提供标签与导航状态
- 普通 / 无痕标签组，启动恢复普通标签，撤销关闭可恢复导航栈；无痕不落盘并启用 `FLAG_SECURE`
- Compose 地址栏：地址 / 搜索判断，历史、书签、已打开标签建议
- 原生新标签页，支持快捷方式、语音搜索和继续观看
- 本地历史与书签（SQLite，无同步、无遥测）
- 页内查找、桌面站点、长按菜单、跟手隐藏工具栏、清除浏览数据
- 摄像头 / 麦克风 / 定位的站点权限，网站许可与系统许可分离

</td>
<td width="50%" valign="top">

### 🛡️ 广告拦截

- Chromium 网络层接入原生 `adblock-rust`，启动时载入本地规则
- 按网站启停拦截，支持自定义规则和元素选择
- 工具栏盾牌显示本页计数，可查看近期被拦截的请求

### ⬇️ 下载

- OkHttp 分段下载 + Room 断点，进程被杀后自动续传
- 暂停 / 继续 / 重试，分组通知，MediaStore / SAF 落盘
- 分类、搜索、多选与离页后仍有效的撤销

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 🎬 视频嗅探与播放器

- 「本页视频」面板：有界读取清单 / 媒体头，显示真实清晰度
- Media3 播放器：长按倍速、双击快进、横滑拖动、PiP、媒体会话
- 内嵌字幕与音轨切换；本地 SRT / VTT / ASS 仅保存在内存
- 可调缓存上限与预缓冲；无痕播放不读写缓存与进度

</td>
<td width="50%" valign="top">

### ✨ 离线与超分

- HLS / DASH 离线：选择清晰度，关联音轨与字幕一起保存
- 离线缓存与播放缓存分区，清缓存不会误删离线视频
- 实时超分：**Anime4K**（CNN，动画线条）与 **AMD FSR 1.0**（通用）
- 自动模式按片源与设备负载保护：HDR、受保护内容、高倍速、PiP 直通

</td>
</tr>
</table>

## ✦ 当前进展

当前开发版本为 **2.0.0-beta.2**。主应用已切换到 Chromium 159.0.8154.33，广告拦截、媒体识别、网址策略和历史检索共用 Rust 核心。最近一批改动和实际测试范围见 [维护者近况](docs/STATUS.md)。

- 界面支持 16 种语言，默认跟随系统，Android 13 及以上可在「设置 → 外观 → 应用语言」中单独选择。
- 浏览时可在地址栏搜索历史、书签和打开的标签。标签支持长按拖动排序和多选关闭，普通与无痕分组独立。
- 下载列表统一显示普通下载与离线媒体。原生播放器保留 Media3 硬解、字幕音轨、手势和超分链路。
- 签名及图形素材确认仍需维护者处理。当前调试包不能当作正式发行版。
- GeckoView 0.5.24 的历史记录保留在 [验收矩阵](docs/ACCEPTANCE.md)，Chromium 验证进度见 [迁移计划](docs/CHROMIUM-MIGRATION-PLAN.md)。

## ✦ 构建

Windows 本地使用 JDK 21、Android SDK、Rust 和 PowerShell 7。项目自带 Gradle Wrapper。部分 JVM 模块使用 JDK 17 工具链。依赖版本见 [版本目录](gradle/libs.versions.toml)。

1. 在未提交的 `local.properties` 中设置 `sdk.dir`，或为终端设置 `ANDROID_HOME`。安装 SDK 和 NDK，并添加 Rust 的两个 Android 目标。

   ```powershell
   sdkmanager "platforms;android-37.2" "build-tools;37.0.0" "platform-tools" "ndk;28.2.13676358"
   rustup target add aarch64-linux-android x86_64-linux-android
   ```

2. 按 [Chromium 构建说明](tools/chromium-build/README.md) 准备双架构 AAR、POM 和 `SHA256SUMS`，核对摘要后放入 `tools/local-chromium-repo/app/miru/miru-chromium-engine/159.0.8154.33-miru.1/`。已有旧版双架构包可从仓库根目录运行 `python tools/chromium-build/package-aar.py --repackage-local`。本地 Maven 仓库不随 Git 分发。
3. 编译 Rust 核心并检查应用能否编译。修改 `native/` 后也要刷新本机和 Android 原生库。

   ```powershell
   .\tools\build-rust-android.ps1
   .\gradlew.bat :app:compileDebugKotlin :core:native-core:test
   ```

开发调试可用 `.\gradlew.bat :app:assembleDebug`，产物位于 `app/build/outputs/apk/debug/app-debug.apk`。设备验证使用下方脚本固定输入包。

| | Debug | Release |
| :-- | :-- | :-- |
| 最低系统 | Android 8.0（API 26） | Android 8.0（API 26） |
| ABI | `arm64-v8a` + `x86_64`（模拟器） | 仅 `arm64-v8a` |
| 签名 | 调试密钥 | 读取未提交的 `keystore.properties`；未配置时回退调试密钥，仅供开发安装 |

## ✦ 测试

每批按改动范围选择测试。下面用历史检索和书签数据库做示例。性能数据来自一万条合成记录，适合同机对比核心查询耗时。

```powershell
cargo test --manifest-path native/Cargo.toml --locked --release -p miru-storage
cargo run --manifest-path native/Cargo.toml --locked --release -p miru-storage --example history_bench
.\gradlew.bat :core:data:testDebugUnitTest :core:native-core:test
```

先用 `adb devices` 确认测试设备，再生成固定的 Debug 快照。已有日常安装的真机可用 [隔离验证配置](docs/VALIDATION-ARTIFACTS.md#testing-beside-a-personal-installation)，构建和运行时都传 `-IsolatedApp`，单独安装 Miru Test。下面以普通模拟器为例，先设置 `JAVA_HOME` 和 `ANDROID_HOME`。

```powershell
$batch = "library-" + (Get-Date -Format "yyyyMMdd-HHmmss")
.\tools\build-player-validation.ps1 -BuildName $batch
.\tools\run-device-validation.ps1 -App -BuildName $batch -RunName "$batch-check" `
    -Device emulator-5554 -Selector app.miru.browser.BrowsingLibraryTest -Expected 9
.\tools\clean-validation-artifacts.ps1 -Apply
```

完整回归、ARM64 发布包验证和版本调整留到阶段检查点。设备用例的环境要求与产物保留策略见 [验证说明](docs/VALIDATION-ARTIFACTS.md)。模拟器不能代替真机验收。

## ✦ 工程结构

```text
Miru
├── app                    Application / AppContainer / Activity / 导航
├── core
│   ├── common             地址判断、搜索引擎定义、Omnibox 建议（接入 libmiru_core，纯 JVM）
│   ├── data               DataStore 设置，本地历史与书签（SQLite）
│   ├── design             主题、设计与动效 token、矢量字标
│   └── native-core        统一 Rust 原生库 `:core:native-core` JNI 网关与安全回退
├── browser
│   ├── engine-api         引擎抽象契约（标签/视图/权限/提示/下载/拦截/嗅探）
│   ├── engine-chromium    Chromium 会话、渲染视图、站点权限与网络事件
│   ├── adblock-rust       Kotlin `adblock-rust` 封装层（经 `:core:native-core` 对接 libmiru_core）
│   └── toolbar            Compose 地址栏
├── native                 统一 Rust 原生核心 Workspace（miru-adblock / miru-media / miru-url / miru-storage → libmiru_core）
├── feature
│   ├── ntp                原生新标签页与快捷方式
│   ├── tabs               普通 / 无痕标签切换器
│   ├── menu               主菜单
│   ├── history            历史记录：日期分组、搜索、可撤销删除
│   ├── bookmarks          书签：星标、列表、编辑
│   ├── adblock            原生盾牌面板、规则、例外和全局开关
│   ├── downloads          分段断点下载、通知、MediaStore / SAF、下载管理
│   ├── media-detect       媒体模型、按标签隔离的内存索引、清晰度探测
│   ├── player             Media3 播放器、手势、缓存、字幕音轨、PiP
│   ├── offline            HLS / DASH 离线、独立缓存、前台服务、持久索引
│   ├── superres           Anime4K / FSR 渲染链、设备保护与性能测试
│   └── settings           设置与关于
├── design                 跨平台 token JSON 与可编辑 SVG 图标
├── third_party            第三方许可、来源与固定资源说明
├── tools                  Chromium 构建、Rust 交叉编译、测试服务器和验证工具
└── docs                   进度、验收矩阵与各批次验证记录
```

### 架构要点

- **浏览器状态**由 Chromium 后端通过 `BrowserSnapshot` 提供，Compose 负责原生界面、手势、动画与无障碍。
- **会话恢复**只将普通标签的标题、网址、顺序、桌面模式和选择写入会话文件。撤销关闭用的导航记录留在内存。无痕标签不写入会话文件，也不保存页面缩略图。
- **历史和书签**保存在本地 SQLite。历史搜索会按需建立进程内 Rust 索引。在线搜索建议可关闭，无痕时不请求。
- **视频**由 Chromium 提供页面和网络线索，播放器使用 Media3 与 OpenGL ES，视频帧无需跨语言复制。

## ✦ 文档索引

| 主题 | 文档 |
| :-- | :-- |
| 产品与实现规范 | [MIRU-SPEC.md](MIRU-SPEC.md) |
| Chromium 路线迁移计划 · 现状说明 | [CHROMIUM-MIGRATION-PLAN.md](docs/CHROMIUM-MIGRATION-PLAN.md) · [STATUS.md](docs/STATUS.md) |
| 实现进度 · 全量验收矩阵 | [PROGRESS.md](docs/PROGRESS.md) · [ACCEPTANCE.md](docs/ACCEPTANCE.md) |
| 内核与工具链 | [Chromium 构建](tools/chromium-build/README.md) · [升级步骤](docs/CHROMIUM-REBASE-SOP.md) |
| 浏览器外壳 | [M0](docs/M0-VALIDATION.md) · [浏览器核心](docs/BROWSER-CORE-VALIDATION.md) |
| 历史基线的广告拦截与下载 | [uBO 接口与限制](docs/M1-ADBLOCK.md) · [blocklist](docs/M1-BLOCKLIST-VALIDATION.md) · [M1 记录](docs/M1-VALIDATION.md) |
| 播放器 | [M2](docs/M2-VALIDATION.md) · [0.3.1 补齐](docs/M2-031-VALIDATION.md) |
| 媒体增强 | [M3 首批](docs/M3-VALIDATION.md) · [离线](docs/M3-OFFLINE-VALIDATION.md) · [超分](docs/M3-SUPERRES-VALIDATION.md) |
| 权限与网页提示 | [B13 权限](docs/B13-PERMISSIONS-VALIDATION.md) · [网页提示](docs/B13-PROMPTS-VALIDATION.md) · [文件上传](docs/B13-FILE-UPLOAD-VALIDATION.md) |
| 开源合规 | [开源检查](docs/OPEN-SOURCE-REVIEW.md) · [第三方说明](third_party/README.md) |

## ✦ 许可与致谢

Miru 由 [**Ringophilia**](https://github.com/Ringophilia) 与 **xiaomao** 共同开发，署名见 [AUTHORS.md](AUTHORS.md)。

- 项目自有代码、构建脚本与文档采用 [**Mozilla Public License 2.0**](LICENSE)，范围见 [NOTICE](NOTICE)。
- 第三方组件保留各自的许可证与署名。当前构建请核对 [依赖清单](third_party/dependency-license-inventory.json)、[开源审查](docs/OPEN-SOURCE-REVIEW.md) 和应用内「关于 Miru」中的许可说明。旧版说明中的 GeckoView 和 uBlock Origin 对应历史基线。

图标由维护者以《Ringo EXPO 08》封面为灵感、通过 AI 生成，素材授权范围与来源见 [design/PROVENANCE.md](design/PROVENANCE.md)。

<sub>Miru 与椎名林檎、相关唱片公司、Mozilla 或 Google 均无隶属或背书关系。</sub>

<div align="center">
<br>
<img src="design/miru-wordmark.svg" height="28" alt="Miru">
</div>
