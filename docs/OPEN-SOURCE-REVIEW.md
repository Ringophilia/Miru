# 公开源码与分发许可审查（v2.0 Chromium + Rust）

初审日期：2026-10-22；**v2.0 架构复审日期：2026-11-29**（Asia/Shanghai）。开发者：Ringophilia 与 xiaomao。

## 结论与许可证选择

截至 `2.0.0-beta.1`，Miru 已彻底切换至**去 Google 化自编 Chromium `159.0.8154.33` + 统一 Rust 原生核心 `libmiru_core.so`（`adblock-rust`）**。通过重新生成的自动化依赖审计与 APK 产物核验：

1. **零专有 SDK 与零强 Copyleft 可执行代码**：`:app` 的 `releaseRuntimeClasspath`（共 **159** 个解析后 Maven 坐标）与 `native/Cargo.lock`（共 **82** 个外部 crate）经 `tools/generate-license-inventory.py --verify` 确认：
   - **0 个** Google Play services / Firebase / Play Core 专有依赖（此前 v1.x 的 `play-services-fido` 等已全部移除）。
   - **0 个** Mozilla / GeckoView 依赖。
   - **0 个** GPL-2.0 / GPL-3.0 / AGPL 许可的 Maven 工件或 Cargo crate。
2. **主许可证与数据/素材边界**：Miru 自有源码、原生 Rust 代码与构建脚本继续采用 **MPL-2.0**（见 [LICENSE](../LICENSE)）。内嵌过滤规则子集（`browser/engine-chromium/src/main/assets/adblock/default-{core,privacy,hosts}.txt` 与 `default-china.txt`）作为**独立数据资产**而非可执行代码打包：EasyList/EasyPrivacy/EasyList China 上游允许在 GPL-3.0 与 **CC BY-SA 3.0** 间择一适用，Miru 按 CC BY-SA 3.0 保留出处与条款告知；Peter Lowe hosts 列表按其宽松署名条款保留。
3. **打包内嵌许可全文**：Release APK 的 `assets/licenses/` 已实装并由 `tools/verify-release-apk.py` 强制校验包含：`BSD-3-Clause.txt`（Chromium 内核）、`MPL-2.0.txt`（Miru 与 `adblock-rust`）、`Apache-2.0.txt`（AndroidX / Compose / Media3 / Room / OkHttp / Kotlin）、`NOTICE.txt`（六类第三方组件总览，含过滤器 CC BY-SA 3.0 与 Peter Lowe 说明）与 `Miru-NOTICE.txt`（署名与适应声明），同时 `feature/superres` 随包保留 Anime4K/FSR 1.0 MIT 与 `Flutter-BSD-3-Clause.txt`。

## 已核对的 v2.0 证据

- **依赖清单与 SPDX 统计**（`third_party/dependency-license-inventory.json`，Schema v2）：
  - Gradle `:app:releaseRuntimeClasspath`：159 个解析坐标，全数来自 `Apache-2.0` 家族（156 个）、`BSD-3-Clause`（2 个：`app.miru:miru-chromium-engine` 与 `androidx.datastore:datastore-preferences-external-protobuf`）与 `The MIT License`（1 个：`org.checkerframework:checker-qual`），`UNKNOWN = 0`。
  - Cargo `native/Cargo.lock`：82 个外部 crate，含 `MPL-2.0`（1，`adblock`）、`MIT / Apache-2.0` 双许可与变体（52）、`Unicode-3.0`（18）、`MIT`（5）、`Unlicense OR MIT` 变体（5）、`Apache-2.0`（1），`GPL/AGPL = 0`。
- **Release APK 静态解包与非调试核验**（`tools/verify-release-apk.py`）：
  - 验证最终 ARM64 Release APK 仅含单一 `arm64-v8a` 四个 16 KB 页对齐且剥离调试符号的 `.so`、零禁用关键词（`geckoview`/`mozilla`/`libxul`/`ublock`/`ubo`/`play-services`/`firebase`/`gms`/`crashlytics`/`sentry` 均为 0）、非可调试（`debuggable=false`）且语言资源裁剪仅保留 `en`/`zh` 变体。
- **凭据与未提交密钥隔离**：`local.properties`、`keystore.properties`、`*.jks`/`*.keystore`、`artifacts/` 均受 `.gitignore` 保护；仓库仅提供不含真实密码的模板 [keystore.properties.example](../keystore.properties.example)。

## 图形素材与正式发布前余项

1. **品牌图形素材（仍保留边界）**：如 [design/PROVENANCE.md](../design/PROVENANCE.md) 所述，`miru-icon-source.png` 及其矢量化派生图标与文字标识不纳入 MPL-2.0 授权范围；若对外公开发布正式品牌版并希望全部素材均具可追踪商用自由授权，维护者需在发布前确认生成工具条款或替换独立原创图标。
2. **正式签名与物理真机签收**：本仓开发/测试构建默认使用本地 Debug 证书签名（`isDebugCertificate = true`）；公开发行正式 `2.0.0` APK 前，维护者需提供受保护的正式 `keystore.properties` 签名并在实体 ARM64 手机上完成真机冒烟与性能签收。
