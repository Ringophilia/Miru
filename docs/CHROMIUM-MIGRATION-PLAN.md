# Miru Chromium 路线迁移计划（v2.0）

> 决策日期：2026-11-25（由维护者拍板确认）
> 配套文档：[MIRU-SPEC.md](../MIRU-SPEC.md) · [AGENTS.md](../AGENTS.md) · [ACCEPTANCE.md](ACCEPTANCE.md) · [STATUS.md](STATUS.md)

---

## 1. 决策背景与路线选择

在完成 GeckoView 基线第四组打磨检查点（`0.5.24`）后，综合评估移动网页兼容、高刷新率滑动流畅度、功耗、冷启动广告拦截竞态、视频嗅探能力与长期产品体验，维护者决定自 **2026-11-25** 起将 Miru 的引擎路线切换为：

- **网页内核**：**去 Google 化自编 Chromium（Cromite 思路）**，移除 Google 服务、遥测、云同步与账号上报。
- **统一 Rust 原生核心（`native/` → 单一 `libmiru_core`）**：在不牺牲原生交互体验的前提下，将所有规则匹配、字节流/清单解析、URL/隐私策略、高吞吐网络与本地检索核心下沉至统一 Rust Cargo Workspace，编译为单一静态库/动态库（共享一份分配器与标准库，避免多份 `.so` 重复膨胀体积），同时供 Chromium C++（零拷贝 `extern "C"`）、Android Kotlin（JNI）与未来 iOS Swift 复用：
  - `miru-adblock`：原生 `adblock-rust` 规则引擎直接挂载在 Chromium C++ `URLLoaderThrottle` / `NavigationThrottle`，配套渲染层外观隐藏、脚本注入与原生元素拾取。
  - `miru-media`：媒体 URL / MIME / VAST 分类与去重 + HLS/DASH 清单与 MPEG-TS / H.264-H.265 SPS / MP4 `stsd` 流头清晰度解析，C++ 网络层一次调用即可完成抓流过滤，零 JNI 往返与零 JVM GC 抖动。
  - `miru-url`：基于公共后缀列表（PSL）的域名解析、`siteOrigin`、Referrer 策略、缓存键签名参数剥离与请求头白名单净化。
  - `miru-storage` / `miru-download`（Phase C3 按实测推进）：SQLite FTS5 地址栏/历史毫秒级检索打分，以及 `tokio` + `rustls` 多分段零拷贝下载核心（保留 Android 原生 `DownloadService` 通知与 SAF/MediaStore `ParcelFileDescriptor` 写入）。
- **原生平台层严格保留（绝不牺牲交互手感）**：**完整保留并复用** Miru 已经建成并打磨好的 Jetpack Compose 浏览器外壳与弹簧动效、Media3 + `MediaCodec` 硬件解码、OpenGL ES 3.0 GLSL 超分（视频帧全程停留在 GPU 纹理，不经 FFI 拷贝），以及 Android 系统服务/权限/画中画/无障碍集成。

### 为什么选这条路、并明确接受哪些代价

| 维度 | 收益 | 明确接受的代价 / 边界 |
|---|---|---|
| 网页兼容与渲染性能 | Blink / V8 移动端网页兼容度最高，90/120 Hz 滑动跟手度、复杂前端站点与移动端功耗表现显著优于 GeckoView | 放弃内置 uBlock Origin WebExtension 扩展；极端反广告拦截站点的个别规则效果可能弱于桌面版 uBO |
| 冷启动与广告拦截 | C++ 网络层同步匹配 `adblock-rust`，**彻底消除扩展冷启动等待与首次安装超时问题**，恢复标签首屏零漏拦 | 需要维护默认过滤列表打包与后台更新机制，并自研原生盾牌面板与元素拾取 UI |
| 视频嗅探与接管 | C++ 网络层比扩展 `webRequest` 更靠底层，抓流与请求头读取更稳定，不再依赖内置 WebExtension 启动时序 | 仍受限于站点 DRM（EME）与强绑定鉴权；无法接管时继续优雅回退网页播放 |
| 安装包体积 | ARM64 单 ABI 发布包目标控制在 **`< 150 MB`**（仍远小于此前双 ABI 未压缩调试包），通过裁剪语言包、非必要 Chromium 组件与 R8 持续压缩 | Chromium 自身 `libchrome.so` + ICU + V8 体积大于 GeckoView，因此单 ABI 体积预算从 v1.0 的 `110 MB` 调整为 `150 MB` |
| 工程与构建成本 | 通过「Linux 构建机 / CI 产出版本化预构建 `.aar` + Windows 日常 Gradle 消费」隔离 C++ 编译成本，上层 Kotlin/Compose 迭代保持秒级/分钟级增量构建 | 需要准备一台 Linux x86_64 构建机或 CI（≥ 64 GB 内存、≥ 250 GB NVMe 固态硬盘），并建立跟随 Chromium 安全更新的定期 rebase 流程 |

---

## 2. 现有代码资产与冻结边界

- **GeckoView 主线冻结于 `0.5.24`**：保留为 Phase C0 期间的可运行参考基线，不再向 GeckoView / Mozilla Android Components / uBlock Origin 方向追加任何新功能（仅保持解耦期间可编译、不引入回归崩溃）。
- **历史证据边界不变**：`docs/ACCEPTANCE.md` 中 `E0`–`E43` 全部属于已冻结的 v1.0 GeckoView `0.5.24` 基线，**不得用于宣称未来 Chromium 引擎已通过验收**；凡依赖网页引擎、广告拦截、视频嗅探、下载 Cookie 桥接与站点权限的验收门，切换至 Chromium 后必须重新验证。
- **既有冻结项继续有效**：P11 磁盘缓存区段（已存 `wip/p11-cache-ranges`）与 P2 项（B22–B24、P23）继续冻结。

### 模块资产盘点

| 模块 | 迁移定位 | 处理方式 |
|---|---|---|
| `:core:common` | **直接复用** | 通用工具、日志、纯业务逻辑保持不变 |
| `:core:design` | **直接复用** | Material 3 色板、六主题色、动效曲线、通用 Compose 组件与无障碍弹窗完全保留 |
| `:core:data` | **直接复用** | 本地 SQLite `BrowsingLibrary`（历史与书签文件夹）、Room 下载/播放库、DataStore 设置已完全去除了 Mozilla Places/Glean 依赖，直接承接 Chromium 路线 |
| `:browser:toolbar` | **直接复用** | Compose 地址栏、在线搜索建议、内联域名补全、网站图标展示与动效保留；仅把依赖从 AC 类型切换为 `:browser:engine-api` |
| `:feature:ntp` | **直接复用** | Compose 原生新标签页、快捷方式、无痕说明页保留 |
| `:feature:tabs` | **直接复用** | 两列网格切换器、滑动关闭、撤销、无痕分组保留；状态源改为 `:browser:engine-api` |
| `:feature:menu` | **直接复用** | 主菜单与退出清理入口保留 |
| `:feature:history` | **直接复用** | 依赖 `:core:data`，直接复用 |
| `:feature:bookmarks` | **直接复用** | 依赖 `:core:data`，含书签文件夹，直接复用 |
| `:feature:downloads` | **直接复用** | OkHttp 多线程分段下载、Room 断点续传、分类/搜索/存储条与 UI 全保留；仅将下载入口和 Cookie 获取桥接改为 `:browser:engine-api` |
| `:feature:offline` | **直接复用** | Media3 HLS/DASH 离线与选清晰度全保留 |
| `:feature:player` | **直接复用** | Media3 播放器、全部手势、侧边抽屉、边播边存缓存、断点续播、PiP、后台播放、跳过片头片尾、字幕音轨、双指缩放全保留 |
| `:feature:superres` | **直接复用** | OpenGL ES 3.0 渲染链、Anime4K v4 / AMD FSR 1.0 着色器、性能测试与自我保护全保留 |
| `:feature:settings` | **直接复用** | 设置页 UI、外观/播放器/下载/隐私设置与站点总览 UI 全保留；广告拦截子项从“打开 uBO 控制面板”改为原生规则/例外管理 |
| `:browser:engine` | **拆分替换** | 拆为纯 Kotlin 契约 `:browser:engine-api` + 冻结后端 `:browser:engine-gecko` + 新建后端 `:browser:engine-chromium` |
| `:feature:adblock` | **解耦重写** | 剥离 uBO `popup-fenix.html` 与 WebExtension 依赖，改为对接 `:browser:engine-api` 的原生 `adblock-rust` 控制器（计数、本站开关、过滤列表、自定义规则、原生元素拾取） |
| `:feature:media-detect` | **解耦适配** | 保留清晰度探测、列表排序与 UI 面板；将输入通道从 `miru-bridge` WebExtension 改为 `:browser:engine-api` 抽象的媒体事件与页面控制接口（Chromium 侧由 C++ `URLLoaderThrottle` + 轻量脚本驱动） |
| `:app` | **装配迁移** | 逐步将 `AppContainer` 与 `MainActivity` 从 AC `BrowserStore`/Gecko 装配迁移至引擎接口，并在过渡期支持通过构建配置切换 `gecko`（参考基线）与 `chromium` |

---

## 3. 核心技术方案

### 3.1 去 Google 化 Chromium 与预构建 `.aar` 流水线

1. **上游基线**：固定 Chromium Android Stable 里程碑版本，并引入 Cromite 去 Google 化补丁集思路，编译期与运行期关闭：
   - Google Play Services（GMS）依赖、账号登录、Chrome Sync
   - UMA / Metrics 遥测、Crashpad 自动上传、RLZ、FieldTrials / Variations 远端实验
   - Google SafeBrowsing 远端上报、Google 建议与预连接服务
2. **Miru 补丁面最小化原则**：
   - 尽量不魔改 Blink / V8 内部渲染逻辑，将 Miru 定制集中在三个边界清晰的 C++/Java 接入点：
     1. Android 嵌入外壳桥接（`WebContents`、标签会话、`OTRProfile` 无痕、`BrowserControls` 动态工具栏、下拉刷新、站点权限/提示/下载/Cookie 委托）；
     2. 网络与导航拦截钩子（`URLLoaderThrottle` / `NavigationThrottle` 调用 `adblock-rust`）；
     3. 媒体嗅探观察钩子（网络层只读观察请求/响应头与 URL，上报给原生层，绝不把 Cookie/Authorization 写入磁盘）。
3. **构建环境分工（解耦 Windows 日常开发与 Linux 内核编译）**：
   - **Linux 构建机 / CI 前提（Phase C1 起）**：Ubuntu 22.04 或 24.04 x86_64、**内存 ≥ 64 GB（推荐 128 GB）**、**NVMe 固态硬盘 ≥ 250 GB**，安装 `depot_tools`、Clang/NDK 与 Rust Android 交叉编译工具链。
   - **制品契约**：Linux 构建流水线产出版本化、带 SHA-256 校验与补丁清单的预构建 Chromium `.aar`（`arm64-v8a` 必选，`x86_64` 可选供模拟器验证），存放至版本化构件源或本机 Maven 缓存。
   - **Windows 本地开发**：Gradle 直接消费预构建 `.aar`，日常修改 Compose UI、下载、播放器、超分与引擎适配层完全无需在 Windows 编译 Chromium C++。

### 3.2 原生 `adblock-rust` 广告拦截

- **核心库**：引入 Brave 维护的 `adblock-rust`（MPL-2.0），支持标准 ABP / uBlock Origin 网络过滤语法、`$important`、`$redirect`、Cosmetic 元素隐藏与 Scriptlet 规则。
- **网络层同步拦截**：将 `adblock-rust` 编译进统一 Rust 核心（`aarch64-linux-android` / `x86_64-linux-android`）并通过 `DT_SONAME: libmiru_core.so` 动态链接进 `libmiru_chromium.so`（规避静态链接 `libmiru_core.a` 与 Chromium 内部 `libstd_std.rlib` 在 `mold` 中的 `rust_eh_personality` 符号冲突，同时 APK 内仍只打包一份 Rust 运行时），在 `URLLoaderFactory` / `URLLoaderThrottle` / `NavigationThrottle` 中直接判定是否拦截或重定向，**启动即就绪、零冷启动竞态**。
- **渲染层外观隐藏与脚本注入**：页面加载提交（commit）时按当前域名查询命中的 CSS 隐藏选择器与 Scriptlet，注入到目标框架；同时保留无痕模式一致生效。
- **默认规则列表**：随包内置一份首启即用的默认规则快照，后台按周期静默更新（EasyList、EasyPrivacy、uBO 内置列表、Peter Lowe、按系统语言启用中文区域列表如 AdGuard Chinese / EasyList China，以及 Cookie 提示等 Annoyances 列表）。
- **原生 UI 与元素拾取**：彻底替换 uBO 网页弹窗，使用 Miru 原生 Material 3 盾牌面板控制本站开关、查看本页/累计拦截数、管理过滤列表与例外站点；元素拾取由轻量 DOM 高亮脚本回传 CSS 选择器，写入用户自定义规则列表并立即生效。

### 3.3 C++ 网络层视频嗅探 + 轻量页面脚本

- **网络层捕获**：Chromium C++ `URLLoaderThrottle` 观察所有框架、重定向与 Service Worker 发起的响应头与 URL，识别 HLS（`.m3u8`）、DASH（`.mpd`）、直链视频（`video/*`）及大于 1 MB 的音频，过滤短视频预览（`< 200 KB`）、独立分片（`.ts`/`.m4s`/`.aac`）与 VAST/VMAP 广告流。
- **请求头内存直传**：针对命中的媒体 URL，从网络请求与 `CookieManager`（按普通 / 无痕 Profile 严格隔离）读取当前 `Referer` / `Origin` / `User-Agent` / `Cookie` / `Authorization`，**仅保存在进程内存中**，传给 `:feature:player` 的 `OkHttpDataSource`；遇到 401/403 时向 Chromium 重新读取最新 Cookie 重试一次。
- **轻量页面脚本**：仅负责三件事——监听 `<video>` 开始播放与进入全屏、响应原生“暂停网页视频并读取当前播放时间”、以及网页内长按倍速（尊重页面自身 `preventDefault`）。
- **iOS 复用保持不变**：媒体 URL / Content-Type / 去重 / 短视频 / VAST 判定规则继续维护为独立可共享规格与测试夹具，供未来 iOS `WKUserScript` 复用。

### 3.4 Rust 优先边界矩阵（性能最大化且不牺牲交互）

| 能力域 | 实现语言 / 载体 | 选择理由 |
|---|---|---|
| 广告拦截引擎（`miru-adblock`） | **Rust（`libmiru_core`）** | FlatBuffers 亚毫秒冷启动（实测 5k 规则 `0.31 ms`）、微秒级请求匹配（`2.00 µs`），直挂 Chromium C++ IO 线程零 JNI 开销 |
| 媒体嗅探分类 & 清晰度流头解析（`miru-media`） | **Rust（`libmiru_core`）** | 零 GC 字节流解析（HLS/DASH、TS/H.264/H.265 SPS、MP4 `stsd`、VAST），与 Chromium C++ 网络层和未来 iOS 共享一套实现 |
| URL / Origin / Referrer / 缓存键策略（`miru-url`） | **Rust（`libmiru_core`）** | 统一 PSL 域名与安全边界判定，消除 Kotlin / JS / C++ / Swift 多份重复逻辑与语义漂移 |
| 历史/书签检索与地址栏补全索引（`miru-storage`） | **Rust（`libmiru_core`）** | 内存索引与前缀/中文关键词排序（Phase C0 已先落地并接入生产地址栏，Phase C3 按需接 FTS5），消除 Kotlin 5000 条正则遍历与主线程 GC 抖动 |
| 多分段下载与校验核心（`miru-download`，Phase C3） | **Rust 核心 + Android 原生服务壳** | `tokio` + `rustls` 高吞吐零拷贝分块写入 Android SAF/MediaStore `fd`；通知、网络监听与系统生命周期仍归 Kotlin |
| 浏览器外壳、手势、弹簧动效与无障碍 | **Kotlin + Jetpack Compose（iOS 用 SwiftUI/UIKit）** | 保持系统级帧同步、IME 键盘协调、TalkBack 无障碍与原生手势物理手感，绝不降级为自绘跨端壳 |
| 网页内核渲染与合成 | **Chromium C++（去 Google 化）** | 复用 Blink / V8 / Skia / Viz 成熟移动能力，通过极薄 `extern "C"` 动态链接同一份 `libmiru_core.so` |
| 视频硬解、音频焦点、PiP 与 GPU 超分 | **Media3 `MediaCodec` + OpenGL ES 3.0 GLSL（iOS 用 AVPlayer + Metal）** | 零拷贝 GPU Surface 渲染链路，视频帧严禁经过 JNI/FFI 内存拷贝 |

---

## 4. 分阶段实施路线与阶段门

严格按序推进，上一阶段核心门未满足前不跨阶段宣称完成。

### Phase C0 · 引擎解耦与接口抽象（Windows 本地立即推进）

**目标**：在不依赖 Linux 构建机的前提下，先把 Miru 上层与 GeckoView / Mozilla Android Components 彻底解耦，并保持 App 在 Windows 上持续可编译、可运行、单测全绿。

- 抽出纯 Kotlin 模块 `:browser:engine-api`，定义稳定契约：
  - 标签与会话状态模型（替代直接暴露 AC `BrowserState` / `TabSessionState` 给 `:feature:*` 与 `:browser:toolbar`）
  - 导航控制、会话持久化桥接、查找、桌面模式、缩放、站点安全/证书信息
  - 站点权限与网页提示事件模型（弹窗、文件/目录上传、表单选择、日期时间颜色、外部 App 确认、通知、自动播放、受保护内容、客户端证书）
  - 下载拦截请求与按 Profile 隔离的 Cookie 读取接口
  - 广告拦截控制器接口（总开关、本页/累计计数、本站白名单、规则列表、元素拾取）
  - 媒体嗅探与页面视频控制接口
- 将现有 GeckoView / AC 实现封装进 `:browser:engine-gecko`（冻结基线适配器）。
- 清理 `:app`、`:browser:toolbar`、`:feature:*` 中的全部 `mozilla.components.*` / `geckoview.*` 直接生产导入。
- 建立统一 Rust 原生核心 Workspace（`native/` → 单一 `libmiru_core`），首批落地并验证三个核心 crate：
  - `miru-adblock`（基于 `adblock-rust` 0.13.6，含 FlatBuffers 快照、Cosmetic、本站白名单、自定义规则、C FFI 与 JNI 桥）；
  - `miru-media`（媒体 URL/MIME/VAST 分类与去重 + HLS M3U8 `RESOLUTION` / MPEG-TS H.264-H.265 SPS / MP4 `stsd` 流头清晰度解析）；
  - `miru-url`（`siteOrigin`、Referrer 策略、URL/Scheme 安全校验、缓存键签名参数去除）。
- **阶段门（C0 Exit Gate）**：
  - `:app/src/main`、`:browser:engine-api`、`:browser:toolbar` 与全部 `:feature:*` 对 Gecko/AC 零直接编译依赖；
  - `native/` Rust Workspace 通过 `cargo test --release`、`cargo build --release` 与 `aarch64-linux-android` 目标编译检查，且 Kotlin JNI 单测在 JVM 实测通过；
  - Windows 上 `:app:assembleDebug`、Debug/Release Lint（0 错误）与全模块 JVM 单元测试全绿；
  - 冻结的 Gecko 后端在模拟器上通过核心烟雾检查，证明解耦过程未破坏现有可用基线。

### Phase C1 · Linux 构建机 / CI 最小 Chromium `.aar` 与内核壳（2026-11-26 阶段达成）

**目标**：打通去 Google 化 Chromium 可复现编译流水线，并在 Miru 内跑起最小可用浏览外壳。

- 已在本地 WSL2（`Ubuntu-24.04`，Chromium `159.0.8154.33` + `tools/chromium-build/` 脚本与 `args-arm64.gn` / `args-x64.gn`）打通去 Google 化编译并编出 `arm64-v8a` + `x86_64` 双架构引擎，通过 `package-aar.py` 发布带 `SHA256SUMS` 与零压缩启动资产的本地 Maven AAR（`424,456,168 B`，SHA-256 `22d13420ca375c6d2aac1e818dba32635492dcfe07973c431515faca48569ed3`）；剔除 GMS/Firebase 类及 `play-services-*.properties` 元数据。
- 已落地 `:browser:engine-chromium` 与 `:app` 的 `chromium`/`gecko` 构建风味拆分：
  - 单共享 Chromium 进程初始化、`MiruChromiumTab`（`WebContents` + `ContentView` + C++ `MiruTab`）与多标签管理
  - `OTRProfile` 无痕浏览（独立沙箱 + 关闭全部无痕标签时销毁 `OTRProfile`）
  - 原生滚动通知、全屏切换、页内查找、桌面版 UA、网页缩放、`BrowsingLibrary` 历史/书签接入
  - C++ `MiruURLLoaderFactory` + `MiruTab::DidFinishNavigation` 前置接入 `libmiru_core.so` `adblock-rust`
- **阶段门（C1 Exit Gate）核对结论**：
  - Windows 本地 Gradle 直接消费本地 Maven AAR 编出 `app-chromium-release.apk`（ARM64 单 ABI）：**`91,055,934 B`（`86.84 MiB` < `150 MB` 红线）**，SHA-256 `4b07251ebf5003b87ba5b7375e41d1c8dde07782c693caea81c13ed69a29cac6`，只含 `arm64-v8a` 原生库与零压缩核心资产，零 Gecko/Mozilla/uBO/GMS 条目；冻结 `gecko` 风味保持可编译。
  - Android 15 `x86_64` 模拟器实测通过多标签与普通历史入库、`OTRProfile` 隔离/销毁、`Chrome/159.0` UA、广告脚本零服务端命中与元素隐藏（`2/2` 用例通过；全套首跑曾出现一次页面提交瞬间元素隐藏样式竞争波动，独立复跑与整套复跑均通过），并在 Miru 原生壳中实时截取 `example.com` 渲染画面核对通过。
  - **外部硬件余项**：实体 ARM64 真机冒烟及真机冷启动 `< 800 ms` 实测待连接物理手机后补测；Phase C2 同步将元素隐藏注入时机由 `DidFinishNavigation` 加固至 `DOMContentLoaded` 阶段。

### Phase C2 · 原生 `adblock-rust` 与 C++ 网络层视频嗅探（2026-11-26 阶段达成）

**目标**：让 Miru 两个核心差异化能力（开箱即用广告拦截 + 网页视频一键原生播放）在 Chromium 上达到甚至超过 v1.0 体验。

- **C++ 网络层与双架构 AAR 升级（`424,524,310 B`，SHA-256 `c9e3e9415258244f12ff26762ddd552bd7165ab771671e09cd13e548b2d898c6`）**：
  - `MiruURLLoaderFactory` / `MiruUrlLoaderThrottle` 新增内存请求头 JSON 序列化（`Referer`/`Origin`/`User-Agent`/`Authorization`）与自销毁零正文拷贝 `MiruSniffingURLLoaderClient`，直接调用 `miru_media_classify` 识别主框、子 iframe 与重定向媒体响应并上报 `MiruTab::NotifyMediaDetected`；`MiruContentBrowserClient::SetAdblockRules` / `SetAdblockSnapshot` 原子热切换时保持 `enabled` 与 `allowed_hosts` 不丢失，并提供按 Profile 隔离的 `GetCookiesForUrl`。
  - `MiruTab` 新增每标签 128 位随机 `bridge_nonce_` 验证 `DidAddMessageToConsole` 事件信道、将 `InjectCosmeticRules` 同步加固至 `DOMContentLoaded`、并通过 `ForEachRenderFrameHost` 实现多框架独立世界 JS 执行与结果汇总。
- **开箱即用原生广告拦截与盾牌 UI**：
  - 内置 4 份离线基础列表（`assets/adblock/default-{core,privacy,hosts,china}.txt`），`ChromiumAdblockManager` 在后台 `Dispatchers.IO` 初始化并按配置哈希缓存 FlatBuffers 二进制引擎快照（`adblock/engine.dat`）后再标记引擎就绪，支持周期联网更新、按站点白名单开关自动刷新、以及闭源/影子 DOM 隔离的元素拾取工具条与自定义规则持久化。
  - 新增 `AdblockUiBridge` 连接 Compose 原生 Material 3 `NativeAdblockSheet` 与 `MiruAdblockRouteScreen`，`SettingsScreen` 按 `nativeAdblock` 开关隐藏旧 uBO 措辞。
- **视频抓流与原生播放器链路**：
  - `ChromiumMediaManager` 合并 C++ 网络抓流请求头（保留已捕获 `Referer` 不被空头覆盖）、轻量页面脚本 `dom_media` 状态与长按倍速（`seeking`/`seeked`/`loadedmetadata`），在 UI 线程调度 `prepareMedia` 暂停网页视频、读取断点并返回隔离 Cookie / Referer / User-Agent 直连 `:feature:media-detect` 与 `:feature:player`。
- **阶段门（C2 Exit Gate）核对结论**：
  - 全量核心单测 **25/25** 通过（`:browser:engine-chromium:testDebugUnitTest` 4/4、`:browser:adblock-rust:test` 3/3、`:feature:media-detect:testDebugUnitTest` 18/18）；`:app:lintChromiumDebug` **0 错误**（145 警告）；冻结 `:app:assembleGeckoDebug` 保持编过。
  - `:app:assembleChromiumRelease` ARM64 单 ABI 发布包：**`91,101,159 B`（`86.88 MiB` < `150 MB`）**，SHA-256 `a10504831c169733cca2d1d93a11045e40eebe5a5488ee99c40f1ca50462c329`，仅含 `arm64-v8a`（含 `libmiru_core.so` 与 `libmiru_chromium.so`）与 4 份内置规则及零压缩核心资产，零 Gecko/Mozilla/uBO/GMS 条目。
  - Android 15 `x86_64` `emulator-5554` 运行 `ChromiumEngineIntegrationTest,ChromiumPhaseC2IntegrationTest` 全部 **`4/4` 通过**（`288.352 s`），并在真机画面截取验证 `NativeAdblockSheet` 原生盾牌面板显示与交互正常。
  - **外部硬件与公网余项**：真实公网 `d3ward` 拦截率对照、真实公网站点视频抓流（HLS/DASH/反爬刷新）与连接物理 ARM64 手机的真机冷启动/手感实测，留待连接真机与公网实测阶段补齐。

### Phase C3 · 功能对齐与隐私 / 安全闭环（按 4 批推进）

**目标**：补齐所有日常浏览必需的引擎能力，达到可完全替代冻结 GeckoView 基线的状态。

- **Batch C3.1 · 下载桥、隐私安全设置、数据清理、证书详情与会话恢复（2026-11-28 达成）**：
  - C++ / Java 引擎升级至双 ABI AAR `424,592,972 B`（SHA-256 `f758514e699fcea3cbd9b4a9239f9dc35abe246ab2d8b013fadfac15c79e41cd`）：新增 `MiruDownloadManagerDelegate`（拦截 `http`/`https`/`data:` 及自清理 `blob_tmp` 临时文件）并按规范绑定/解绑 `DownloadManager` 生命周期消除 OTR 销毁 UAF；新增 `MiruHttpsOnlyNavigationThrottle`、`MiruContentBrowserClient::{ConfigureNetworkContextParams, ApplySecuritySettings, ClearBrowsingData}` 与 `MiruTab::{DidChangeVisibleSecurityState, CaptureThumbnail}`。
  - Kotlin `:browser:engine-chromium` 新增 `ChromiumDownloadBridge`、`ChromiumSecurityHelper`、`ChromiumSessionStore` 与 `ChromiumSurfaceHost` 单次挂载 `TabOverscrollProxy`（根除 `RenderViewHostChanged` 期间 `OverscrollRefresh` 悬空指针 UAF）。
  - 验证结果：**28/28** JVM 单测通过；`:app:lintChromiumDebug` **0 错误**（145 警告）；`:app:assembleGeckoDebug` 保持编过；`:app:assembleChromiumRelease` ARM64 单 ABI 包 **`91,139,367 B`（`86.92 MiB` < `150 MB`）**、SHA-256 `de17e1ceda61e37a2d4d78dbc8aecbf2ff4ecc13fceb20112c0ee116b568e601`、`Forbidden = 0`；Android 15 `x86_64` `emulator-5554` 运行 `ChromiumEngineIntegrationTest,ChromiumPhaseC2IntegrationTest,ChromiumPhaseC3Batch1IntegrationTest,CookieBridgeIntegrationTest` 全部 **`9/9` 通过（`20.226 s`）**。
- **Batch C3.2 · 网页提示、弹窗白名单、外链二次确认与长按菜单（2026-11-28 达成）**：
  - C++ / Java 引擎升级至双 ABI AAR `424,596,408 B`（SHA-256 `dbe9b39a1e5609314e8bc2894027e630263588142b1950c2d188e660772f62bb`）：新增 `MiruJavaScriptDialogManager`、`MiruLoginDelegate`，并在 `MiruContentBrowserClient` 与 `MiruTab` / `MiruChromiumTab` 接入 `CanCreateWindow`、`AddNewContents`（`CreateAdoptedTab`）、`CreateLoginDelegate`、`ShowRepostFormWarningDialog`、`HandleExternalProtocol` 与 `HandleContextMenu`（配对 `NotifyContextMenuClosed()`）。
  - Kotlin `:browser:engine-chromium` 落地 `ChromiumPromptsController`（JS 三类弹窗 + 重复弹窗抑制 + `BEFORE_UNLOAD` + `REPOST` + HTTP 认证 + `window.open` 六秒横幅/白名单/无痕隔离）、`ChromiumExternalLinksController`（Intent 组件/权限字段剥离与 web fallback）、`ChromiumContextMenusController`（多框架孤立世界 `ContextImagePolicy` 查询与引用裁剪）及 `ChromiumTabBridge` / `ChromiumTabRecord`（模块化拆分，`ChromiumEngineController` 收敛至 `745` 行）。
  - 验证结果：**33/33** JVM 单测通过；`:app:lintChromiumDebug` **0 错误**；`:app:assembleGeckoDebug` 保持编过；`:app:assembleChromiumRelease` ARM64 单 ABI 包 **`91,217,923 B`（`86.99 MiB` < `150 MB`）**、SHA-256 `cd60f02352e84acda74a33b2cdd7437e847e8708e3047e6d6350cf68f2177751`、`Forbidden = 0`；Android 15 `x86_64` `emulator-5554` 完整通过 Chromium 专项 **`10/10`（`25.542 s`）** 与共享 B13 套件 **`17/17`（`59.493 s`，含 `PagePromptIntegrationTest` 9/9、`PopupWindowsIntegrationTest` 4/4、`ExternalLinksIntegrationTest` 4/4）**，合计 **`27/27`** 全绿。
- **Batch C3.3a · 站点权限、媒体采集、按站自动播放、Widevine EME 与 Web 通知（2026-11-28 达成）**：
  - Blink & Chromium 源码补丁收拢至 `tools/chromium-build/patches/miru-c33a-autoplay-cdm.patch`（支持按文档动态评估三档 `AutoplayPolicy` 且静音 `<audio>` 与 `<video>` 统一遵守，开放 `components/cdm/{common,renderer}` 可见性）。
  - C++ / Java 引擎升级至双 ABI AAR `424,796,565 B`（SHA-256 `efd30cbb1d78f0f6f52e6d66a34cebbec196f38323719071c8989cb53ef64c40`）：新增 `MiruPermissionControllerDelegate`、`MiruMediaAccessHandler`、`MiruPlatformNotificationService`、`MiruContentClient`（Android Widevine + CDM 注册）、`MiruContentRendererClient`（`can_persist_data = true`）、`MiruMediaDrmStorage`、`MiruProxyConfigMonitor`（系统 Wi-Fi/Clash 代理桥接）、`MiruPermissionsFeatureMap` 与 `miru_tab_helpers`；并在 `MiruTab::ReadyToCommitNavigation` 同步 `NotifyPreferencesChanged()`、于 `MiruMainDelegate` 禁用 `ApproximateGeolocationPermission` 与 `MediaDrmQueryInSeparateProcess`、于 `MiruChromiumTab` 接入后台标签 `WindowAndroid` 挂载与平滑隐藏延时。
  - Kotlin `:browser:engine-chromium` 新增 `ChromiumSitePermissionStore`、`ChromiumPermissionsController`、`ChromiumNotificationsController`，并完成 `ChromiumTabBridge`、`ChromiumEngineController`（`779` 行）与 `ChromiumSurfaceHost` 全链路接线与单元测试。
  - 验证结果：**35/35** JVM 单测通过；`:app:lintChromiumDebug` **0 错误**；`:app:assembleGeckoDebug` 保持编过；`:app:assembleChromiumRelease` ARM64 单 ABI 包 **`91,272,183 B`（`87.04 MiB` < `150 MB`）**、SHA-256 `fbe0341f2a77eb29447d30dfd0afe0ca4ac855c4dc840b86171f6bbb7b7bc8d0`、`Forbidden = 0`；Android 15 `x86_64` `emulator-5554` 实测 C3.3a 专项 **`17/17`**（`74.54 s`，`SitePermissionIntegrationTest` 6/6、`SiteAutoplayIntegrationTest` 4/4、`SiteNotificationIntegrationTest` 4/4、`ProtectedMediaPermissionIntegrationTest` 3/3；Widevine L3 首次签发通过宿主代理打通）+ `RuntimeSitePermissionIntegrationTest` **`3/3`**（`22.477 s`，全新安装后验证 OS 运行时拒权保留 `ASK`、真授权与近似定位）+ 既有 8 套件全量回归 **`27/27`**（`86.05 s`），合计 **`47/47`** 全绿。
- **Batch C3.3b · 文件与目录上传、客户端证书、原生表单控件与长按图片策略（2026-11-29 达成）**：
  - Blink & Chromium 源码补丁收拢至 `tools/chromium-build/patches/miru-c33b-forms-uploads.patch`（`date_time_chooser_android`、`SelectPopup` `CustomDelegate`、`file_chooser`/`date_time_chooser` mojom、`file`、`file_input_type` 等 13 处限定补丁），支持文件/目录相对路径与 `lastModified` 往返及原生 `<select>` / 日期时间弹窗委托。
  - C++ / Java 引擎升级至双 ABI AAR `424,869,096 B`（SHA-256 `a4af62bda00e204e5d6c2c93470b95f2cff45cdbfde091b49ca4017f0b236dfc`）：新增 `miru_file_chooser`、`miru_client_cert_bridge`、`miru_form_popups`，在 `MiruContentBrowserClient` 接入 `SelectClientCertificate` 与平台 DNS `kEnabledPlatform`（打通非代理 HTTPS-Only 本机测试升级），在 `MiruTab` 接入 `RunFileChooser`、`OpenColorChooser`、文档代数追踪及长按命中坐标 `(x, y)`，并由 `MiruChromiumViewport` 懒建/销毁 `ContentViewRenderView` 消除销毁期 `SIGSEGV`。
  - 共享上传缓存基础设施（`UploadStagingStore` / `UploadTreeStagingStore` / `AndroidUploadTreeSource` / `PreparedUploadFolder`）迁入 `:browser:engine-api`；`app/src/main/AndroidManifest.xml` 补齐相机/录像/录音 `<queries>` 包可见性声明；Kotlin `:browser:engine-chromium` 拆分为 `ChromiumFileUploadsController`、`ChromiumPopupBlocker`、`ChromiumPromptProjection`、`ChromiumWebsiteIcons` 等单文件 `<= 779` 行模块，并加固 `<meta name="referrer">` `MutationObserver` fail-closed 检测。
  - 验证结果：`:browser:engine-api`（50/50）+ `:browser:engine-chromium`（19/19）+ `:browser:adblock-rust`（3/3）+ `:feature:media-detect`（18/18）合计 **90/90** JVM 单测通过；`:app:lintChromiumDebug` **0 错误 / 145 警告**；`:app:assembleGeckoDebug` 保持编过；`:app:assembleChromiumRelease` ARM64 单 ABI 包 **`91,455,667 B`（`87.22 MB` < `150 MB`）**、SHA-256 `3c0d16ac12c585823885e432e501de3d436ae269e2ef7f747dc65a4a0d37d054`、`Forbidden = 0`；Android 15 `x86_64` `emulator-5554` 实测最终包 **72/72** 通过（`FormChoices` 4/4、`ContextImagePolicy` 9/9、`FormValues` 5/5、`FileUpload` 18/18、`FolderUpload` 8/8、`PreparedFolderUpload` 2/2、`BrowserSecurity` 3/3、`PagePrompt` 9/9、`PopupWindows` 4/4、`ExternalLinks` 4/4、代理下 `Certificate` 3/3 与 `ClientCertificate` 3/3 可运行用例），另排除 `ClientCertificateIntegrationTest#selectingThePublicTestIdentityCompletesClientAuthentication`（需预置 KeyChain 个人证书）如实记为未验证。
- **Batch C3.4 · 原生热点深化、主线切换与去 Gecko 收口（2026-11-29 达成，版本升至 `2.0.0-beta.1` / `versionCode 33`）**：
  - **Rust 热点深化与 `miru-download` 实事求是评估**：
    - `native/miru-storage` 新增 `trigram.rs`（3 字符 ASCII 三元倒排索引 + 非 ASCII 单字倒排索引，零漏检、删除 tombstone 压实），与 `BrowsingLibrary.History` 写入/改标题/删除/区间清理/撤销恢复同步联动；`cargo test --manifest-path native\Cargo.toml --release` **17/17** 通过，Android NDK 重编双架构 16 KB 页对齐 `libmiru_core.so`（`arm64-v8a` `3,205,208 B` / `x86_64` `3,330,816 B`）。
    - **`miru-download` 评估结论**：现行 Kotlin OkHttp + Room 分片状态机 + Android SAF/MediaStore `ParcelFileDescriptor` 写入链已稳定覆盖 >4 MB Range 多线程续传、401/403 Cookie 轮换与无痕隔离（`DownloadStorage` / `DownloadIntegration` / `DownloadMotion` 全部通过），在缺乏真机下载吞吐实测瓶颈前不强行切换，暂缓 `miru-download` 以控制工程复杂度与包体积。
  - **主线切换、彻底去 Gecko 与底层对等收口**：
    - 移除 `:browser:engine-gecko`、`buildSrc/`、`tools/gecko-blocklist-buildlogic/`、`third_party/{mozilla-blocklist,mozilla-permission-policy,ublock}/` 及 `gecko`/`chromium` 风味拆分，移除 `gradle/libs.versions.toml` 与 `settings.gradle.kts` 中的全部 Mozilla/Gecko 依赖与仓库；将 `EngineBootstrap.kt`、Chrome 资源 `R.java` 及 Chromium 测试类迁入主工程；更新 `SettingsScreen` / `AboutScreen`（默认启用原生盾牌并移除旧 Mozilla/uBO 按钮）、`clear_strings.xml`、`NOTICE.txt`、`Miru-NOTICE.txt`、`third_party/README.md` 与 3 处遗留测试绑定；`versionCode = 33`、`versionName = "2.0.0-beta.1"`。
    - C++ / Java / Kotlin 对等收口并升级双架构 AAR（**`424,870,470 B`**，SHA-256 `6f167d040b4237f6e991a833c09a6bde6695d03ff54d9e6dee3922b2bec4ad5d`）：接入 `RootScrollOffsetUpdateFrequency.ALL_UPDATES` + `MiruChromiumViewport.canScrollVerticallyUp()` 滚动工具栏/页顶刷新、多 Context（含 `OTRProfile`）`ClearBrowsingData`、撤销关闭历史栈 `RestoreHistory`、页面声明 `<link rel="icon">` 获取、无痕 `FORM_DATA` 原位替换与撤销批量隔离、安全弹窗主线程重载，以及 `MiruChromiumViewport` 空闲 `ContentViewRenderView` 保持主页场景下后台标签 `BeginFrame` 节拍（修复后台标签自动播放）。所有修改/新增源码单文件严格 `<= 741` 行。
  - **实测验证结果（诚实边界）**：
    - **编译与单测**：全工程全部 13 个活跃测试模块 JVM 单测 **`258/258`（`0` 失败、`0` 错误、`0` 跳过）** + Rust `17/17`；`:app:lintDebug` 与 `:app:lintVitalRelease` **0 错误**。
    - **体积与产物门**：`:app:assembleRelease` ARM64 单 ABI Release APK **`91,480,247 B`（`87.24 MB` < `150 MB`）**、SHA-256 `fff9755ebdee152c08dde87f8a6ad899add4c428b9328ef74570b642b68cdf7f`，ZIP 核对仅含 `arm64-v8a`（0 个 x86/armeabi 残留）与 **`0` 条禁用条目**（`geckoview|mozilla|xul|ubo|ublock|play-services|firebase|gms` 均为空）；`artifacts/` 目录占用 `2,426,627,781 B`（`2.26 GB` < `3 GB`）。
    - **Android 15 `x86_64` 模拟器验证**：
      - 视口修复前连续常规回归首跑 **`256/263` 通过**（独立无害项及能力补充：`BackgroundPlaybackIntegrationTest` 3/3 撤销通知权限后通过、`DownloadStorageIntegrationTest` 2/2、`PrivateNotificationPermissionIntegrationTest` 1/1 撤销权限后通过、`SiteNotificationPermissionIntegrationTest` 1/1 全新重装后通过、`BrowserSecurityIntegrationTest` 3/3）。
      - **最终重编 APK 复测通过 `74/74`**：`AdblockIntegrationTest`（1/1）、`SiteAutoplayIntegrationTest`（4/4，后台标签已修绿）、`BrowserCoreIntegrationTest`（7/7）、`WebsiteIconsIntegrationTest`（2/2）、`FileUploadIntegrationTest`（18/18，零 `SIGSEGV`）、`FolderUploadIntegrationTest`（8/8）、`PreparedFolderUploadIntegrationTest`（2/2）、`AccentThemeIntegrationTest`（2/2）、`DownloadMotionIntegrationTest`（4/4，预应答 `POST_NOTIFICATIONS` 后全绿）、`BrowserSecurityIntegrationTest`（3/3）、`MediaIntegrationTest`（6/6）、`WebMediaInteractionTest`（2/2）、`BrowsingLibraryTest`（6/6）、`MiruNativeCoreAndroidTest`（1/1），以及代理环境下 `ChromiumPhaseC3Batch1IntegrationTest`（2/2）、`ProtectedMediaPermissionIntegrationTest`（3/3）与 `ClientCertificateIntegrationTest` 可运行 3/3 项（每项前 `force-stop`）。
      - **明确未验 / 排除项**：`ClientCertificateIntegrationTest#selectingThePublicTestIdentityCompletesClientAuthentication`（需预置 KeyChain 个人证书）、`PlaybackSkipsIntegrationTest`（需独立临时 Android 用户）、`AudioCaptureIntegrationTest`（需预先手动完成 Fossify SAF 授权）、最终包上的 `RuntimeSitePermissionIntegrationTest`（全新重装实跑在系统 `permission_deny_button` 定位超时未通）及全部物理 ARM64 真机日常/性能验证，均不计作通过。
- **阶段门（C3 Exit Gate）**：
  - 单一 Chromium 主线架构、去 Gecko/uBO/GMS 清理、`< 150 MB` ARM64 Release 体积门（`87.24 MB`）及核心能力在模拟器已达成；最终包全量一次性重跑与实体 ARM64 真机日常/性能/合规收口转入 **Phase C4** 一并闭合。

### Phase C4 · 真机验收、体积收敛、安全基线与正式发布（`Batch C4.1` 与实体 ARM64 真机 `Batch C4.2` 已达成，仅余正式签名与素材签收）

**目标**：交付可在真手机日常主力使用的 Miru v2.0 正式发布版。

- **Batch C4.1 · 发布工程校验、非可调试 R8 实机烟测、第三方许可清单与上游 Rebase 规范（2026-11-29 达成，版本保持 `2.0.0-beta.1` / `versionCode 33`）**：
  - **16 KB 页对齐 / 体积 / 隐私 / R8 发布门（`tools/verify-release-apk.py` + `tools/test_verify_release_apk.py`）**：
    - `app-release.apk`（ARM64 单 ABI，`isDebugCertificate = true` 开发签名）实测 **`91,481,629 B`（`87.24 MiB` < `150 MB`）**、SHA-256 `80b9c7e391131e76fdf80d832217196d103a6021e18b13ce966b4b973dac64eb`、`debuggable = false`、语言配置裁剪仅保留 `en` / `zh`。
    - `llvm-readelf` 核对包内全部 4 份原生库（`libandroidx.graphics.path.so`、`libdatastore_shared_counter.so`、`libmiru_chromium.so`、`libmiru_core.so`）全数满足 Android 15 16 KB `LOAD` 页对齐（`>= 0x4000`）且已剥离 `.debug_info`；零压缩写入 `icudtl.dat`/`miru_chromium.pak`/`snapshot_blob_64.bin`，4 份离线过滤规则及 5 份许可声明齐全，**`0` 条** Mozilla/Gecko/uBO/GMS/Firebase/Crashlytics/Sentry 条目。
    - 清理 `app/build.gradle.kts` 与 `tools/chromium-build/README.md` 过时 Gecko 注释，新增模板 [keystore.properties.example](../keystore.properties.example)。
  - **非可调试 R8 Release 同 DEX 运行时与广告拦截烟测（`tools/run-r8-release-smoke.py` + `ReleaseRuntimeProbe`）**：
    - 通过 `tools/release-runtime-probe/x86-release.init.gradle` 编译同源 `x86_64` 非可调试 R8 Release APK（`104,231,557 B`，SHA-256 `a8d57754e248736e8b1e7195a0adec80e05ad1131ea9dc44f582b291210a574f`），验证其 `classes.dex`（`7,580,364 B`，SHA-256 `e3e78b592f7bf9cc633f920442b866b4b33105a78a7d315b308280abb6ca86d5`）与上述 ARM64 Release APK **逐字节完全一致**，并随后将股票版 ARM64 `app-release.apk` 原样恢复核验通过。
    - 在 Android 15 `x86_64` `emulator-5554` 实装运行无外挂运行库的 `ReleaseRuntimeProbe`：**`3/3` 全数通过**（`first-red.png`、`cached-red.png`、`av-first-blue.png`、`av-cached-blue.png` 4 帧 SHA-256 核验通过，涵盖单视频停源缓存冷重开、自动跳过首次引导并渲染真实 Chromium 页面标题 `Miru R8 runtime content`、AVC+双 AAC 预热后 9 秒蓝帧停源冷重开）；接着在已安装的 R8 Release 包上实测真实页面加载：允许 `/ok-beacon.json`（1 次）、**`/ads/custom_ads.js` 零服务端请求（原生拦截生效）**、`logcat` 零崩溃且零 Google 遥测域名外联命中。
  - **v2.0 第三方许可自动化审查与内嵌文本（`tools/generate-license-inventory.py`）**：
    - 在包内 `app/src/main/assets/licenses/` 新增 `BSD-3-Clause.txt` 并重写 `NOTICE.txt`（覆盖去 Google 化 Chromium、Cromite 补丁来源、统一 Rust 核心 + `adblock-rust`、独立数据资产 CC BY-SA 3.0 过滤器子集、AndroidX/Media3/OkHttp 与 Anime4K/FSR）。
    - 重新生成并校验 `third_party/dependency-license-inventory.json`（Schema v2）：解析 `:app` `releaseRuntimeClasspath` 共 **159** 个 Maven 坐标（Apache-2.0 家族 156、BSD-3-Clause 2、MIT 1，`UNKNOWN = 0`）及 `native/Cargo.lock` 共 **82** 个外部 crate（全部为 MPL-2.0 / MIT / Apache-2.0 / Unicode-3.0 / Unlicense），**`0` 个 GMS/Firebase/Play Services、`0` 个 Mozilla/Gecko、`0` 个 GPL/AGPL 可执行依赖**；同步更新 [third_party/README.md](../third_party/README.md) 与 [OPEN-SOURCE-REVIEW.md](OPEN-SOURCE-REVIEW.md)。
  - **上游 Chromium 安全同步 SOP 与补丁校验（`docs/CHROMIUM-REBASE-SOP.md` + `tools/chromium-build/check-patches.sh`）**：
    - 固化 Chromium Stable 安全标签拉取、补丁 `--check` / `-3` rebase、去 Google 化与裁剪 GN 参数核验、Rust/AAR 双架构重编及回滚标准流程；WSL2 本地执行 `check-patches.sh` 通过（GN 必选开关、`2` 份最小补丁与本地 Maven `SHA256SUMS` 均核验 OK）。
  - **Clean 校验、系统权限复测与单次全套常规回归边界**：
    - Rust `17/17`、Python 打包审计单测 `12/12`、`generate-license-inventory.py --verify` 通过、全活跃 13 模块 JVM 单测 **`258/258`（`0` 失败/`0` 跳过）**、`:app:lintDebug` 与 `:app:lintVitalRelease` **0 错误**。
    - `emulator-5554` 全新重装后（仅借 `AdblockIntegrationTest` 跳过首次引导，4 项 OS 运行时权限均先确认 `granted=false`）独立复测 `RuntimeSitePermissionIntegrationTest` **`3/3` 全数通过（`86.812 s`）**。
    - 最终 Debug APK 在无代理 `emulator-5554` 上连续单次执行完整常规回归（预设 `POST_NOTIFICATIONS`，排除 4 个前置独立类与 `capability` 包）：**`251/263` 通过（`5,143.063 s`）**，全过程 `logcat` 零 `SIGSEGV` / 零原生崩溃；`12` 项失败如实记录如下（不拼接也不掩盖）：需本机代理网络/Widevine 签发的 **5 项**（`CertificateIntegrationTest` 2、`ChromiumPhaseC3Batch1IntegrationTest` 1、`ProtectedMediaPermissionIntegrationTest` 2）随后在开启宿主代理同包复跑时 **`8/8` 全数通过（`200.474 s`）**；另 `MediaIntegrationTest`（`6/6`）、`PlayerHoldSpeedIntegrationTest` 与 `WebMediaInteractionTest`（`2/2`）在独立复跑中全数通过；余 `OfflinePlaybackIntegrationTest`（`5/7`，2 项在 `-no-audio` 模拟器 `AudioTrack` 堵帧下超过 `25 s` `ended()` 时限，单测复跑已核对 `logcat` 为 `AudioTrack` 设备停顿）、`SeekPreviewIntegrationTest#playingDrag...`（12 秒短片在软渲染下提前触及 EOF，与 `0.5.24` 一致）与 `BottomSheetMotionTest#systemAnimationScaleZero...`（`early=229, final=229`）均如实保留。另补齐 **`.aab` 发布归档构建**（`:app:bundleRelease`：`168,824,135 B`，SHA-256 `d28d0fa4508cb2115ca43dd2d6b9ea931a305cbc3afd74157b7266b239aed197`，仅含 `arm64-v8a` 4 `.so` 与 `0` 禁用项）、**`font_scale = 1.3` 大字号无障碍复测**（`AccessibilityAuditIntegrationTest` **`1/1` 通过，`63.915 s`**）、`OfflineRestartTest#prepareCompleted` **`1/1` 通过（`38.028 s`）**，而 `OfflineRestartTest#verifyAfterForceStop` 与新建临时用户上的 `PlaybackSkipsIntegrationTest` 因 `-no-audio` `AudioTrack` 超时与多用户初始化期间系统 CPU 拥塞 ANR 未通，如实保留未通过状态。`artifacts/` 总占用 **`2.26 GiB`（`2.43 GB` < `3 GB`）**。
- **Batch C4.2 · Google Pixel 6 Pro 实体 ARM64 真机验收与关键性能/体验修复（2026-12-07 达成，版本保持 `2.0.0-beta.1`）**：
  - **测试真机**：Google Pixel 6 Pro（`raven`，`arm64-v8a`，Android 13 / API 33，`1440×3120` @ 560 dpi，120 Hz，Mali-G78 MP20）。
  - **真机发现并完成的代码修复**：
    - **Mali-G78 GPU 超分优化（`SuperResShaders.kt` + `SuperResRenderer.kt`）**：CNN 卷积 pass 切换至原生 FP16 `mediump`（保留 `highp` UV 与 CPU 预计算 `_pt`），消除每帧双次 `eglMakeCurrent` 上下文来回切换，为离屏 FBO 补齐 `glInvalidateFramebuffer` 避免 Mali TBDR 回读脏 tile，新增 1:1 渲染直通分支。实测 ARM64 R8 Release 包在 Mali-G78 MP20 硬件 GPU 计时器下：**Fast `36.1 → 18.4 ms/frame`（1.96×）、Balanced `60.7 → 27.4 ms/frame`（2.22×）、Quality `1,237.7 ms TIMEOUT → 43.3 ms/frame`（28.6×–33.2×）**。
    - **原生广告拦截自动后台更新与移动端规则扩展（`ChromiumAdblockManager.kt`）**：新增首启静默 24h 周期自动更新（含 30 分钟失败退避、序列化 `rebuildLock` 与即时 `Call.cancel()`）、纳入 AdGuard Mobile / HaGeZi Multi Light / AdGuard Annoyances 规则并支持中英文本地化标题，离线基线与远程列表严格叠加合并。实测全新安装无手动刷新下自动同步 **280,877 条** 规则，`adblock.turtlecute.org` 拦截率由 **56% 提升至 97%（126/130）**。
    - **视口底部手势安全区防裁切（`BrowserViewport.kt` + `ViewportToolbarMotion.kt`）**：静止状态下保留停靠工具栏与 `safeDrawing` 底部边距，滑动跟手动画期间保持零 resize；哔哩哔哩/知乎/横屏全屏按钮底部零遮挡。
    - **会话恢复后台标签按需激活（`ChromiumEngineController.kt` + `ChromiumTabBridge.kt`）**：切换到冷重启恢复的后台标签时自动创建原生 `WebContents` 并加载原 URL 与桌面模式，新建/切换/加载完成及时落盘，消除切回恢复后台标签白屏。
    - **播放器 120 Hz 动效与收尾清理（`PlayerScreen.kt` + `PlayerActivity.kt`）**：入场动画改为纯 draw 阶段 `graphicsLayer` 减少重组，关闭期 `updatePip()` 增加 `!isFinishing && !isDestroyed` 保护消除退出期系统警告。
  - **真机实测与验证结果（诚实边界）**：
    - 全活跃模块 JVM 单测、`:app:lintDebug` 与 `:app:lintVitalRelease` **0 错误**；更新后的单 ABI ARM64 Release APK **`91,483,789 B`（`87.25 MiB` < `150 MB`）**、SHA-256 `8b0e9687b8ed4aafc49ba274662c5890857c075cd8199747de590a6f5c06070b`、`debuggable = false`、16 KB 页对齐与 0 禁用项核验通过；`artifacts/` 占用 `2.3 GB < 3 GB`。
    - Pixel 6 Pro 实装更新后 ARM64 R8 Release APK：`ReleaseRuntimeProbe` **`3/3` 通过（`19.48 s`，4 帧 SHA-256 校验通过）** + 实机广告/零遥测烟测通过；冷启动实测空白页中位数 **`102 ms`**、恢复会话 + 28 万条完整规则 FlatBuffers 快照中位数 **`111 ms`**（`[111, 117, 111, 106, 114]` ms，`<< 800 ms`）；哔哩哔哩 120 Hz 滑动 `0` missed Vsync / 50th `5 ms` / 90th `9 ms`；哔哩哔哩外链拦截确认 + 720P 视频嗅探接管横屏流畅播放；YouTube 无贴片广告；5 MB 四分段下载字节精确；11 标签总内存 `317 MB`、电池 `26.1 °C → 28.5 °C`、零崩溃零遥测。
    - Pixel 6 Pro 实机 Debug 专项复测：此前在 `-no-audio` / 软渲染模拟器失败的 `OfflinePlaybackIntegrationTest`（`7/7`）、`SeekPreviewIntegrationTest`（`5/5`）、`BottomSheetMotionTest`（`6/6`）、`SuperResIntegrationTest`（`3/3`）、`SuperResBenchmarkUiIntegrationTest`（`2/2`）及修复后的 `ChromiumEngineIntegrationTest`（`2/2`）、`ChromiumPhaseC2IntegrationTest`（`2/2`）、`ChromiumPhaseC3Batch1IntegrationTest`（`2/2`）、`ChromiumPhaseC3Batch2IntegrationTest`（`1/1`）、`AdblockIntegrationTest`（`1/1`）、`PlayerHoldSpeedIntegrationTest`（连续 3 轮 `6/6`）、`PlayerMotionIntegrationTest`（`1/1`）、`BrowserCoreIntegrationTest`（`7/7`）、`ViewportToolbarGestureIntegrationTest`（`1/1`）、`PullRefreshFeedbackTest`（`1/1`）、`WebMediaInteractionTest`（`2/2`）、`MediaIntegrationTest`（`6/6`）、`PlayerZoomIntegrationTest`（`2/2`）、`DownloadIntegrationTest`（`3/3`）、`DownloadStorageIntegrationTest`（`2/2`）、`DownloadMotionIntegrationTest`（`4/4`）、`AccessibilityAuditIntegrationTest`（`font_scale=1.3`，`1/1`）均在 Pixel 6 Pro 实机全绿通过。未在真机全量重跑所有 263 项旧模拟器矩阵用例（如预置 KeyChain 个人证书双向认证），保持诚实边界不记为已全量覆盖。
- **Batch C4.3 · 主屏幕快捷方式（B18）与原生广告拦截日志/省流统计（A5）（2026-12-07 达成）**：
  - 新增 `HomeScreenShortcuts.kt`（174 行）：通过 `ShortcutManagerCompat.requestPinShortcut` 接通 `MenuAction.ADD_TO_HOME`，支持图标预览与名称编辑（优先使用页面实抓 favicon，缺省生成品牌首字自适应徽章），严格拦截无痕标签与非 `http(s)` 地址防止隐私外泄。
  - 新增 `TabBlockedLog.kt`（44 行）与 `AdblockBlockedLogSection.kt`（143 行）：在内存按标签隔离记录每页最近 100 条被拦请求（不落盘，导航/刷新/关标签/关无痕清空），在盾牌面板与规则页展示累计拦截数与估算节省流量，并在盾牌面板提供按域名聚合的拦截日志与一键添加 `@@||host^` 放行并等待重编译后自动刷新。
  - 验证：`:app` / `:feature:adblock` / `:browser:engine-chromium` JVM 单测与 `:app:lintDebug` 全绿；Pixel 6 Pro 真机 `AdblockIntegrationTest`（`1/1`）、`ChromiumPhaseC2IntegrationTest`（`2/2`）全绿，公网 `adblock.turtlecute.org` 实测展开 25 个拦截域名、哔哩哔哩实测弹出带真实 TV 图标的快捷方式对话框并拉起 Pixel Launcher 固定确认弹窗。
- **Batch C4.4 · 地址栏搜索词保持、剪贴板链接建议（B3）与 Rust 原生 UTF-8 切片闪退修复（2026-12-07 达成）**：
  - **修复高危 Rust FFI `SIGABRT` 闪退（`native/miru-storage/src/inline_domain.rs`）**：真机编辑 `"Kotlin 协程"` 时捕获到 `input[..8]` / `input[..7]` / `display[..prefix.len()]` 在多字节 UTF-8 字符中间切片引发 panic 越界中止。全部改为 `as_bytes().get(..n)` ASCII 字节安全前缀检查并全量审计 `native/` 所有切片，新增中英混合与 IDN 回归测试，运行 `cargo test --release`（17/17）并经 `tools/build-rust-android.ps1` 重编 `arm64-v8a` / `x86_64` `libmiru_core.so`（均 16 KB 页对齐）。
  - **搜索词保持与剪贴板链接建议（`SearchQueryExtractor.kt` + `ClipboardLinkSuggestion.kt`）**：支持 Google / Bing / DuckDuckGo / Baidu（含移动版 `m.baidu.com/s?word=`）与自定义 `%s` 模板在静止态与编辑态统一保留搜索词；聚焦地址栏时安全读取单条 `http(s)` 剪贴板链接（跳过 Android 13+ `EXTRA_IS_SENSITIVE` 敏感条目与当前页相同链接，绝不外发），提供「你复制的链接」一键打开或填入微调。
  - 验证：Rust `17/17`、`:core:common:test`、`:app:testDebugUnitTest`、`:app:lintDebug` 全绿；Pixel 6 Pro 真机 `OmniboxSuggestionsIntegrationTest`（`3/3`）、`MiruNativeCoreAndroidTest`（`1/1`）全绿，手机百度 `"Kotlin 协程"` 静止/编辑保留零崩溃，复制 `m.bilibili.com` 后 NTP 一键建议并打开实测截图确认通过。
- **Batch C4.5 · 播放器规格对齐（SET-06/SET-11/P16/P19）、A6 冷启动广告拦截门修复与最新 ARM64 发布包实机验证（2026-12-07 达成）**：
  - **播放器规格与界面补齐**：`SuperResPolicy.kt` 新增 `SuperResFit.RATIO_16_9` / `RATIO_4_3` 强制画面比例（兼容直通 `SurfaceView` 与 OpenGL ES 3.0 超分渲染及双指缩放）；`PlayerPreferences.kt` 与 `PlayerSettingsScreen.kt` 扩展至 `8 GB` 缓存上限、`300 s` 预缓冲、`1.25x..3.0x`（`0.25x` 步长）长按倍速、`90 s` 横滑及 `16:9` / `4:3` 默认比例；`PlayerController.kt` 与 `PlayerScreen.kt` 在 `PlayerSnapshot.resumedFromMs` 精确展示「已从 MM:SS 继续 · 从头播放」。
  - **修复冷启动 `A6` 广告拦截门竞态（`ChromiumEngineController.kt`）**：Pixel 6 Pro 实机 R8 `ACTION_VIEW` 冷启动烟测捕获到 1 次 `/ads/custom_ads.js` 漏放，根因为 `initialize()` 在 `adblockManager.initializeSync()` 完成前即置位 `initialized = true`。拆分为入口标志 `initializeStarted` 与快照推送后置位 `initialized`，彻底封闭冷启动首跳竞态。
  - **验证（诚实边界）**：全活跃模块 JVM 单测、`:app:lintDebug` 与 `:app:lintVitalRelease` **0 错误**；最新 ARM64 Release APK 实测 **`91,499,429 B`（`87.26 MiB` < `150 MB`）**、SHA-256 `d425bfb523e2039d4d79419765e922e95375fbf7fc00918f6239d1b1dd37fe21`、`debuggable = false`、16 KB 页对齐、4 `.so` 与 0 禁用项全过；Pixel 6 Pro Debug 专项 `MediaIntegrationTest`（`6/6`）、`PlayerZoomIntegrationTest`（`2/2`）、`PlayerHoldSpeedIntegrationTest`（`2/2`）及 `SuperResIntegrationTest`（连续 10 项高负载播放器测试热机首跑 26 帧超时 1 项如实保留，随即干净复跑 **`3/3` / `19.525 s`** 全绿）；Pixel 6 Pro 实装最终 ARM64 Release APK 跑通 `ReleaseRuntimeProbe`（**`3/3` / `19.35 s`**）+ 冷启动 `ACTION_VIEW` 广告与零遥测烟测（`blockedAdScriptRequests = 0`、`allowedBeaconRequests = 1`、`telemetryLogMarkers = []`），并核对四组播放器设置弹窗的 4 合 1 真机截图网格；`artifacts/` 总占用 `2.32 GB < 3 GB`。
- **Batch C4.6 · 新标签页「继续观看」与语音搜索（B4 / UX-02）及最新 ARM64 发布包收口（2026-12-07 达成）**：
  - **Room v1→v2 无损升级与 `PixelCopy` 帧缓存**：`PlaybackHistory.kt` 升级至 schema v2（`MIGRATION_1_2` + 导出 `2.json`），仅持久化经 `PlaybackPolicy.sanitizedContinuePageUrl` / `sanitizedContinueTitle` 净化的网页地址/离线 ID/标题（严禁写原始签名流 URL 或凭据）；新增 `ContinueWatchingThumbnails.kt`（100 行）在 `noBackupFilesDir/continue-watching/` 异步保存非无痕/非 DRM 320×180 JPEG 帧并在播完、移除或清除播放进度时同步清理。
  - **NTP 卡片栏与语音搜索**：新增 `ContinueWatchingRow.kt`（238 行）与 `ContinueWatchingBridge.kt`（110 行），普通 NTP 展示 160 dp 宽 16:9「继续观看」横滑卡片（含真实帧/站点图标回退、进度条、等宽时间标牌、长按移除与 6s 撤销 Snackbar）及系统 `ACTION_RECOGNIZE_SPEECH` 语音搜索图标（`AndroidManifest.xml` `<queries>`）；无痕 NTP 严格隐藏两者。
  - **验证**：`:feature:player` / `:feature:ntp` / `:app` JVM 单测、`:app:lintDebug` 与 `:app:lintVitalRelease` **0 错误**；Pixel 6 Pro 真机 Debug 跑通 `ContinueWatchingIntegrationTest`（`1/1`）、`AddressFocusIntegrationTest`（`2/2`）、`BrowserUiTest`（`5/5`）、`MediaIntegrationTest`（`6/6`）合计 **`14/14`（`44.979 s`）**，实播 120 秒 MP4 并核对真机 NTP 截图（真实 `PixelCopy` 帧 + 进度条 + 语音按钮可见，无痕页隐藏且 `FLAG_SECURE` 生效）；最新单 ABI ARM64 Release APK 实测 **`91,513,673 B`（`87.27 MiB` < `150 MB`）**、SHA-256 `56a4034858b8ffde36adb4e174a9684f6f7223e3df7ae9d9a28295cfd58f88dd`、`debuggable = false`、16 KB 页对齐与 0 禁用项全过，在 Pixel 6 Pro 实装通过 `ReleaseRuntimeProbe`（**`3/3` / `19.47 s`**）+ 冷启动 `ACTION_VIEW` 广告与零遥测烟测（`blockedAdScriptRequests = 0`、`allowedBeaconRequests = 1`、`telemetryLogMarkers = []`）。
- **Batch C4.7 · 本机脱敏崩溃日志导出、离线开源许可全文阅读器、NTP 继续观看开关与主菜单补全（SET-15 / DATA-01 / B6）（2026-12-07 达成）**：
  - 新增 `CrashLogSanitizer.kt`（28 行）与 `LocalCrashLogs.kt`（116 行），仅在主进程安装本机未捕获异常记录器，写入 `noBackupFilesDir/crash-logs/`（滚动上限 5 份，写入与导出均自动脱敏 URL/Cookie/Bearer Token）；从 `SettingsScreen.kt` 拆出独立 `AboutScreen.kt`（245 行），新增 Chromium `159.0.8154.33` + Rust 核心版本展示、SAF `CreateDocument` 本机日志导出/清除，以及 100% 离线的 5 份内置开源许可全文阅读器。
  - `SettingsRepository.kt` / `SettingsScreen.kt` 新增 `ntpShowContinueWatching` 即时开关；`MiruMenu.kt` 补齐活动下载进度圆环（尊重 `reducedMotion`）与「本页 · 累计」广告拦截统计。
  - 验证：`:core:common:test`、`:core:data:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:lintDebug`（0 错误）全绿；Pixel 6 Pro 真机通过 `AboutDiagnosticsIntegrationTest`（`1/1`）、`SettingsCompletionIntegrationTest`（`2/2`）、`OverflowMenuMotionTest`（`2/2`）、`ContinueWatchingIntegrationTest`（`1/1`）合计 **`6/6`（`20.911 s`）**，核对关于页与离线 `NOTICE.txt` 阅读器 2 合 1 截图。
- **Batch C4.8 · 标签页切换器多选批量关闭（含撤销）与长按拖拽排序（B5 / UX-05）（2026-12-07 达成）**：
  - `BrowserEngineController` / `ChromiumSessionActions` 新增 `closeTabs(ids)`（单次原子撤销批次 + 普通会话保存 + 全清无痕即毁 OTRProfile）与 `moveTab(fromId, toId)`（严格限同组内重排并持久化普通标签顺序）。
  - 新增 `TabReorderLogic.kt`（33 行）并在 `TabsTray.kt` 接入多选顶栏（选择计数、全选/取消全选、批量关闭、多选态仅已勾选卡片亮红描边）、两列网格 `detectDragGesturesAfterLongPress` 长按抬起拖拽排序（与横滑关闭互斥、带长按/换位触感）及 TalkBack「向前/向后移动」自定义语义操作。
  - 验证：`:feature:tabs:testDebugUnitTest`、`:browser:engine-chromium:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:lintDebug` 全绿；Pixel 6 Pro 真机通过 `TabsMultiSelectReorderIntegrationTest`（`1/1`）、`TabCardDismissIntegrationTest`（`1/1`）、`TabTrayMotionIntegrationTest`（`3/3`）合计 **`5/5`（`20.863 s`）**，核对真机多选对比截图并顺手修正多选态未勾选当前页红边细节。
- **Batch C4.9 · 下载页图片/视频缩略图与「在文件管理器中显示」（D1 / UX-08）（2026-12-07 达成）**：
  - 新增 `DownloadThumbnail.kt`（145 行）：为已完成的 `IMAGE` / `VIDEO` 下载项提供有界 32 项内存 `LruCache` 异步缩略图解码（API 29+ `ContentResolver.loadThumbnail(96×96)` + `IMAGE` 采样 `BitmapFactory` 回退，40×40 dp 圆角显示并给视频叠加播放小标），解码失败自动回退类型图标。
  - `DownloadCoordinator.kt`（332 行）与 `DownloadsScreen.kt`（364 行）补齐 `showInFileManager(item)`（SAF 目录 URI → `DownloadManager.ACTION_VIEW_DOWNLOADS` → 外置主目录回退与无可用应用 Toast 提示）、每项更多菜单「在文件管理器中显示」及复制下载链接确认 Snackbar。
  - 验证：`:feature:downloads:testDebugUnitTest`（含新增 `DownloadThumbnailPolicyTest`）、`:app:lintDebug`（0 错误）全绿；Pixel 6 Pro 真机通过 `DownloadsUiTest`（`1/1`）、`DownloadIntegrationTest`（`3/3`）、`DownloadMotionIntegrationTest`（`4/4`）合计 **`8/8`（`25.988 s`）**，并实机下载 `miru-sample.png` 核对 2 合 1 截图网格（`artifacts/pixel6pro-c4-validation/batch-c4-9/c4-9-downloads-grid.png`），确认 40 dp 图片缩略图与菜单项渲染正常。
- **Batch C4.10 · 播放器缓冲网速（MP13）、播放/暂停过渡（MP03）、结构化轻提示、竖屏「本页其他视频」（PLAYER-02）与 VAST/VMAP 同步核验（2026-12-07 达成）**：
  - 模块化拆分新增 `PlayerNotice.kt`（18 行）、`PlayerBufferingSpeed.kt`（78 行）、`PlayerPortraitDetails.kt`（165 行）与 `BrowserMediaLauncher.kt`（94 行），保持 `PlayerScreen.kt`（714 行）与 `PlayerController.kt`（701 行）严格 `<= 800` 行：补齐网络流缓冲 > 300 ms 后的 500 ms `TrafficStats` 实时网速显示（等宽 `tnum`）、150 ms 播放/暂停图标 `AnimatedContent` 交叉缩放淡变（尊重 `reducedMotion`）、2.2 s 避让控制栏的 `PlayerGlassToast`（覆盖解码器切换/软解回退/倍速回退/跳过片头片尾），以及竖屏模式同页多视频纯内存原位切换（零 Activity 闪烁、不落盘）。
  - 同步补齐 `MediaSnifferClassifier.kt` 与 `native/miru-media/src/classifier.rs` 的 `application/vast+xml` 与 `<VMAP>` 过滤测试，重编双架构 16 KB 页对齐 `libmiru_core.so`（`arm64-v8a` `3,205,056 B` / `x86_64` `3,330,584 B`）。
  - 验证：Rust `cargo test --release`（**17/17**）、`:feature:player:testDebugUnitTest`（含 `PlayerBufferingSpeedTest`）、`:feature:media-detect:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:lintDebug`（0 错误）全绿；Pixel 6 Pro 真机通过 `PlayerLayoutIntegrationTest`（`2/2`，含新增多视频原位切换与软解 Toast 用例）、`PlayerMotionIntegrationTest`（`1/1`）、`MediaIntegrationTest`（`6/6`）、`PlayerHoldSpeedIntegrationTest`（`2/2`）、`MiruNativeCoreAndroidTest`（`1/1`）合计 **`12/12`（`42.916 s`）**，核对真机 2 合 1 截图（`artifacts/pixel6pro-c4-validation/batch-c4-10/c4-10-player-grid.png`）并复验提示条避让底栏时间戳细节（`2/2` / `9.62 s`）。
- **Batch C4.11 · 最终 ARM64 正式包全量审计、Pixel 6 Pro `VIS01` 四组合视觉矩阵、减少动画与无障碍复测及 `DEMO01` 实机演示（2026-12-07 达成，版本保持 `2.0.0-beta.1`）**：
  - **全量构建与静态审计**：Rust `17/17`、全部活跃模块 JVM 单测 **`284/284`（0 失败 / 0 跳过）**、`test_verify_release_apk.py` `6/6`、`:app:lintDebug` 与 `:app:lintVitalRelease` **0 错误**；最终单 ABI ARM64 Release APK 实测 **`91,542,869 B`（`87.30 MiB` < `150 MB`）**、SHA-256 `15de0450430277dfcdd69707763b8143320b030526f370bae996945bfdb8e170`、`debuggable = false`、`isDebugCertificate = true`、4 份 `.so` 16 KB `LOAD` 对齐并剥离 `.debug_info`、`0` 条禁用项（审计报告见 `artifacts/pixel6pro-c4-validation/batch-c4-11/release-apk-audit.json`）；依赖坐标集保持 `159` Gradle + `82` Cargo 零新增；`artifacts/` 总占用 `2.34 GB < 3 GB`。
  - **Pixel 6 Pro 真机最终验收**：
    - Debug 无障碍与动效/减少动画：`AccessibilityAuditIntegrationTest`（`font_scale = 1.3`）**`1/1`（`9.198 s`）**；`BottomSheetMotionTest`（`6/6`）+ `OverflowMenuMotionTest`（`2/2`）+ `TabTrayMotionIntegrationTest`（`3/3`）+ `PlayerMotionIntegrationTest`（`1/1`）合计 **`12/12`（`26.465 s`）** 全绿。
    - 非可调试 ARM64 Release APK 实装验证：`ReleaseRuntimeProbe` **`3/3`（`19.42 s`，4 帧校验通过）** + 冷启动 `ACTION_VIEW` 原生广告与零遥测烟测（`blockedAdScriptRequests = 0`、`allowedBeaconRequests = 1`、`telemetryLogMarkers = []`，证据见 `artifacts/r8-device-smoke/pixel6pro-arm64-r8-05/`）。
    - `VIS01` 四组合视觉矩阵（`Light+Top` / `Dark+Top` / `Dark+Bottom` / `Light+Bottom` @ `font_scale = 1.3`）拼图核对通过（`artifacts/pixel6pro-c4-validation/batch-c4-11/c4-11-vis01-matrix-grid.png`，零重叠零裁切，盾牌与视频徽章实时生效）。
    - `DEMO01` 实机交互演示录屏产出并经关键帧人工核对（`artifacts/pixel6pro-c4-validation/miru-v2-pixel6pro-demo.mp4`，`4,168,600 B`，关键帧网格见 `batch-c4-11/c4-11-demo-frames-grid.png`）。
- **Phase C4 剩余外部正式发布门（需维护者提供正式发布条件后签收发布 `2.0.0`）**：
  - **正式签名与品牌素材最终确认**：提供正式 `keystore.properties` 重新签名验证并核对 [design/PROVENANCE.md](../design/PROVENANCE.md) 中的图形素材权利确认。

---

## 5. 关键风险与应对

| 风险 | 说明 | 缓解策略 |
|---|---|---|
| C-R1 上游安全更新成本 | Chromium 约每 4 周发版并含高频安全修复，长期滞后会带来安全隐患 | 严格控制 Miru C++ 补丁体积；紧跟 Cromite 发布节奏做 rebase，把 C++ 编译和 `.aar` 打包放进可一键触发的 Linux CI |
| C-R2 极端反广告站点拦截差异 | 原生 `adblock-rust` 没有 uBO 完整动态过滤与极少数复杂 scriptlet | 及时同步 `adblock-rust` 与 uBO/AdGuard 规则及 scriptlet 资源；实事求是标示为「Miru 原生广告拦截」，不冒称运行 uBO |
| C-R3 Compose 与 Chromium 视图互操作 | SurfaceView/TextureView 叠加层、IME 键盘顶起、底部地址栏与 `BrowserControls` 联动易出现闪烁或裁切 | 在 Phase C1 尽早用真机验证顶/底工具栏、滚动隐藏、键盘弹出和底部面板叠加 |
| C-R4 安装包体积膨胀 | Chromium 原生库 + V8 + ICU 体量较大，容易突破预期 | 仅打包 ARM64 单 ABI，编译期裁剪不需要的 Chromium 特性（PDFium/打印/Chrome Sync/远端组件等）与无关语言包，紧盯 `< 150 MB` 红线 |
| C-R5 网页视频反爬 / DRM | 加密视频（Widevine）或强校验签名流无法交给外部播放器 | 保持与 v1.0 一致的优雅降级：401/403 刷新一次最新 Cookie，仍失败或遇 DRM 时清晰提示并回到网页播放（保留网页内长按倍速） |
| C-R6 构建机与磁盘资源 | Chromium 源码与构建目录占用 > 200 GB，无法在 Windows 日常环境频繁全量重编 | 源码编译与 `.aar` 产物严格隔离在 Linux 构建机 / CI；Windows 仓库继续遵守 `AGENTS.md` 中 `artifacts/` < 3 GB 的清理规则 |
