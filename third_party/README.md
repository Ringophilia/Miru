# 第三方组件与授权范围（v2.0 Chromium + Rust 架构）

Miru 自有源码与文档使用 MPL-2.0，不会改变任何第三方依赖、构建工具或图形素材的原有权利与许可条款。自 `2.0.0-beta.1` 起，Miru 已彻底移除 GeckoView、Mozilla Android Components、Google Play services FIDO 与 uBlock Origin（GPL-3.0 扩展及 XPI 资源）。

| 组件 | 当前版本 / 来源 | 许可与说明 |
| --- | --- | --- |
| 去 Google 化 Chromium 内核（`miru-chromium-engine`） | `159.0.8154.33`，基于上游 Chromium + Cromite 去 Google / 隐私补丁自编 | BSD-3-Clause（以及 Chromium 内部各自组件的第三方声明）；本地集成与补丁脚本见 `tools/chromium-build/` |
| `adblock-rust`（Miru 统一 Rust 核心 `libmiru_core.so` 与内核过滤引擎） | Cargo workspace `native/` | MPL-2.0；[项目源码](https://github.com/brave/adblock-rust)，内置离线冷启动基线子集见 `browser/engine-chromium/src/main/assets/adblock/` |
| AndroidX / Jetpack Compose / Room / DocumentFile / Kotlin / kotlinx.coroutines | 见 `gradle/libs.versions.toml` | 主要为 Apache-2.0（Room 编译器与 KSP 仅用于构建期） |
| AndroidX Media3 | `1.11.1`（ExoPlayer / HLS / DASH / OkHttp datasource / session / UI） | Apache-2.0；未引入 IMA、Cast 或 FFmpeg 扩展；`Mp4ReadSchedule.kt` 保留 AOSP 版权与 Apache-2.0 文件头 |
| OkHttp / Okio | `4.12.0` | Apache-2.0 |
| Gradle Wrapper | `9.3.1` | Apache-2.0；[许可原文](gradle/Apache-2.0.txt) 与 [说明](gradle/NOTICE.txt) |
| Anime4K / AMD FSR 1.0 | 14 个 GLSL 着色器文件 | 保留各自 MIT 许可与原始 shader 文件；见 `feature/superres/NOTICE.md` 与 `assets/anime4k/` |
| 测试依赖（JUnit / Hamcrest） | `4.13.2` / `1.3` | JUnit 为 EPL-1.0，Hamcrest 为 BSD；仅用于 `test` / `androidTest`，不进入 release 运行时类路径 |

## 历史说明（v1.x GeckoView 基线，已于 2.0.0-beta.1 移除）

早期的 M0–M3 版本（至 `0.5.24`）曾使用 Mozilla Reference Browser 参考组合、Android Components `158.0.2`、GeckoView `158.0.20261021001945`、Google Play services FIDO 及未修改的 uBlock Origin `1.75.0` XPI，相关快照清单 `dependency-license-inventory.json` 仅反映旧架构状态。

`2.0.0-beta.1` 的 release 安装包仅保留单一 `arm64-v8a` ABI，不包含任何 GMS / Play Services、Mozilla / GeckoView 或 GPL 扩展代码；公开发布正式二进制前，Phase C4 将针对 Chromium 与 Cargo `release` 产物完成最终第三方版权告知汇编与验证。
