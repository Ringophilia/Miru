# 第三方组件与授权范围（v2.0 Chromium + Rust 架构）

Miru 自有源码与文档使用 **MPL-2.0**，不会改变任何第三方依赖、构建工具或图形素材的原有权利与许可条款。自 `2.0.0-beta.1` 起，Miru 已彻底移除 GeckoView、Mozilla Android Components、Google Play services FIDO 与 uBlock Origin（GPL-3.0 扩展及 XPI 资源）。

完整机器核验依赖清单见 [dependency-license-inventory.json](dependency-license-inventory.json)，可由 `python tools/generate-license-inventory.py --verify` 复核（实测 `releaseRuntimeClasspath` 共 **159** 个解析后 Maven 坐标、`native/Cargo.lock` 共 **82** 个外部 Cargo crate，含 **0** 个 GMS/Firebase/Play Services、**0** 个 Mozilla/Gecko 节点、**0** 个 GPL/AGPL 可执行依赖）。

| 组件 | 当前版本 / 来源 | 许可与说明 |
| --- | --- | --- |
| 去 Google 化 Chromium 内核（`miru-chromium-engine`） | `159.0.8154.33`，基于上游 Chromium + Cromite 去 Google / 隐私补丁自编 | **BSD-3-Clause**（以及 Chromium 内部各自组件的第三方声明）；许可全文入包 `assets/licenses/BSD-3-Clause.txt`；本地集成、补丁与 GN 检查见 `tools/chromium-build/` |
| `adblock-rust` 与统一 Rust 核心（`libmiru_core.so`） | Cargo workspace `native/`（`82` 个外部 crate） | **MPL-2.0**（[brave/adblock-rust](https://github.com/brave/adblock-rust)）及 Cargo 传递依赖（MIT / Apache-2.0 / Unicode-3.0 / Unlicense，全部非 Copyleft）；`app/src/main/assets/licenses/MPL-2.0.txt` |
| 内置离线广告过滤规则（独立数据资产，非可执行代码） | `browser/engine-chromium/src/main/assets/adblock/default-{core,privacy,hosts,china}.txt` | EasyList / EasyPrivacy / EasyList China 上游双许可（GPL-3.0 / CC BY-SA 3.0），Miru 依 **CC BY-SA 3.0** 选用与署名；Hosts 子集来自 Peter Lowe（保留署名许可） |
| AndroidX / Jetpack Compose / Room / DocumentFile / Kotlin / Coroutines | 解析自 `:app` `releaseRuntimeClasspath` | 主要为 **Apache-2.0**（其中 Guava / failureaccess 与 kotlinx 等亦全数为 Apache-2.0，仅 `org.jetbrains:annotations` 为 Apache-2.0、`org.hamcrest` 仅在测试类路径）；KSP/Room 编译器不进入运行时 |
| AndroidX Media3 | `1.11.1`（ExoPlayer / HLS / DASH / OkHttp datasource / session / UI） | **Apache-2.0**；未引入 IMA、Cast 或 FFmpeg 扩展；`Mp4ReadSchedule.kt` 保留 AOSP 版权与 Apache-2.0 文件头 |
| OkHttp / Okio | `4.12.0` / `3.6.0` | **Apache-2.0** |
| Gradle Wrapper | `9.3.1` | **Apache-2.0**；[许可原文](gradle/Apache-2.0.txt) 与 [说明](gradle/NOTICE.txt) |
| Anime4K / AMD FSR 1.0 + 适配层 | 14 个 GLSL 着色器文件 + `feature/superres` | 着色器保留 **MIT** 许可；适配基线保留 `Flutter-BSD-3-Clause.txt`（详见 [feature/superres/NOTICE.md](../feature/superres/NOTICE.md)） |
| 测试依赖（JUnit / Hamcrest） | `4.13.2` / `1.3` | JUnit 为 EPL-1.0，Hamcrest 为 BSD；仅用于 `test` / `androidTest`，不进入 release 运行时类路径 |

## 历史参考记录（v1.x GeckoView 基线，已于 2.0.0-beta.1 移除）

早期的 M0–M3 版本（至 `0.5.24`）曾使用 Mozilla Reference Browser 参考组合、Android Components、GeckoView、Google Play services FIDO 及 uBlock Origin XPI。自 `2.0.0-beta.1` 起上述运行时依赖与代码已全部从构建产物移除；仓库内 `third_party/mozilla/` 仅作为早期历史归档与参考保留说明，不进入任何当前 APK 产物。

`2.0.0-beta.1` 的 release 安装包仅保留单一 `arm64-v8a` ABI，经 `tools/verify-release-apk.py` 与 `tools/generate-license-inventory.py` 验证：零 GMS/Play Services、零 Firebase、零 Mozilla/Gecko、零 GPL 可执行扩展/依赖。公开发布正式二进制前仍保留的外部确认项为：[design/PROVENANCE.md](../design/PROVENANCE.md) 中的品牌图标独立权利确认，以及维护者本地正式签名配置（`keystore.properties`）。
