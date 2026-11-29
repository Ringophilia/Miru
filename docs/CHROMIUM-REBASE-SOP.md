# Miru Chromium 上游安全更新与 Rebase 操作规范（SOP）

适用基线：`Chromium 159.0.8154.33` + `tools/chromium-build/` + `native/`（统一 Rust 核心 `libmiru_core.so`）。

## 1. 升级原则

- **最小补丁面**：仅将必须改动 Chromium/Blink 内部逻辑的修改收拢到 `tools/chromium-build/patches/*.patch`；其余嵌入层代码全部保留在仓库内的 `tools/chromium-build/miru_engine/`，每次构建通过 `sync-miru-engine.sh` 覆盖同步，避免与上游源码混写。
- **去 Google 化与零遥测红线**：任何升级不得回退 `args-arm64.gn` / `args-x64.gn` 中的隐私与裁剪开关（禁止开启 SafeBrowsing 遥测、Reporting、RLZ、官方 Google API key，禁止打包 `com.google.android.gms` / `firebase` / `play-services`）。
- **可回滚与 SHA-256 固定**：每个预构建 Chromium AAR 必须连同 `miru-chromium-engine-<version>.pom` 与 `SHA256SUMS` 一起发布到 `tools/local-chromium-repo/app/miru/miru-chromium-engine/<version>/`，并随源码记录可审计校验值。

---

## 2. 构建机与环境前置检查

- **Linux x86_64 构建机 / CI / WSL2 `Ubuntu-24.04`**：
  - 源码目录位于 `ext4` 分区（本机 WSL2 位于 `~/chromium/workspace/src`，`depot_tools` 位于 `~/chromium/depot_tools`）。
  - 可用内存 ≥ 64 GB，可用 SSD ≥ 250 GB。
- **Windows 本地**：
  - `JAVA_HOME`（JDK 21）、`ANDROID_HOME`（含 NDK `28.2.13676358` + build-tools `35.0.0`）、`cargo` + `aarch64-linux-android` / `x86_64-linux-android`、`python`。

升级前先在仓库根目录校验当前状态：

```bash
bash tools/chromium-build/check-patches.sh
```

```powershell
python tools/verify-release-apk.py --apk app/build/outputs/apk/release/app-release.apk
```

---

## 3. 拉取上游 Chromium Stable 安全标签并 Rebase 补丁

在 WSL2 / Linux 构建机进入 Chromium 源码树执行（以 `<NEW_TAG>` 替换目标版本号，例如 `159.0.8154.xx` 或后续 Stable tag）：

1. **保存当前现场与检查干净度**：
   ```bash
   cd ~/chromium/workspace/src
   git status --short
   ```
   若上一版曾直接打过本地补丁且未重置，先将上一版补丁提交重置到纯净上游基线：
   ```bash
   git rebase --abort || true
   git reset --hard <OLD_TAG>
   ```

2. **拉取目标标签并同步 `gclient`**：
   ```bash
   export PATH="$HOME/chromium/depot_tools:$PATH"
   git fetch origin tag <NEW_TAG> --depth=1
   git checkout -b miru-<NEW_TAG> refs/tags/<NEW_TAG>
   gclient sync -D --with_branch_heads --with_tags
   ```

3. **逐个预检并应用 Miru 限定补丁**：
   ```bash
   REPO_WIN=/mnt/g/Projects/Miru
   for p in "$REPO_WIN"/tools/chromium-build/patches/*.patch; do
     echo "=== Checking $p ==="
     git apply --check "$p"
   done
   ```
   - **全部 `--check` 通过**：直接执行 `git apply "$p"` 并提交为本地构建节点。
   - **发生上下文冲突**：
     1. 使用 `git apply -3 "$p"`（三方合并）或人工比对上游变更后解决冲突；
     2. 确保不得引入未授权的 Google 服务或额外大面积耦合改动；
     3. 重新生成干净补丁回到 Windows 仓库（按原补丁作用域拆开导出）：
        ```bash
        git diff <file_list_for_patch> > "$REPO_WIN"/tools/chromium-build/patches/<patch_name>.patch
        ```
     4. 同步更新 `tools/chromium-build/check-patches.sh` 检查结果，确认所有补丁在新基线上均可无冲突 `--check` 通过。

---

## 4. 检查 GN 裁剪参数与统一 Rust 核心

1. 运行检查脚本验证全部去 Google 化与体积参数以及源码补丁兼容性：
   ```bash
   bash tools/chromium-build/check-patches.sh --chromium-src ~/chromium/workspace/src
   ```
2. 核对 `args-arm64.gn` 与 `args-x64.gn` 必选基线开关未被移除：
   - `is_debug = false`、`is_component_build = false`、`dcheck_always_on = false`
   - `symbol_level = 0`、`blink_symbol_level = 0`、`v8_symbol_level = 0`
   - `enable_pdf = false`、`enable_print_preview = false`、`enable_remoting = false`
   - `safe_browsing_mode = 0`、`enable_reporting = false`、`enable_rlz = false`
   - `proprietary_codecs = true`、`ffmpeg_branding = "Chrome"`、`icu_use_data_file = true`
   - ARM64 正式版保留 `optimize_for_size = true`。
3. 如本批修改了 `native/` Rust 代码，先在 Windows 重编 16 KB 页对齐双架构 `libmiru_core.so` 与宿主库：
   ```powershell
   cargo test --manifest-path native/Cargo.toml --release
   .\tools\build-rust-android.ps1
   ```

---

## 5. 编译并发布新版 Chromium 双架构 AAR

在 WSL2 / Linux 执行可复现全量同步与打包（自动调用 `sync-miru-engine.sh`、`gn gen`、`autoninja` 与 `package-aar.py`）：

```bash
cd /mnt/g/Projects/Miru
bash tools/chromium-build/build-miru-chromium.sh dual <NEW_TAG>
```

完成后确认生成：
- `tools/local-chromium-repo/app/miru/miru-chromium-engine/<NEW_TAG>/miru-chromium-engine-<NEW_TAG>.aar`
- `tools/local-chromium-repo/app/miru/miru-chromium-engine/<NEW_TAG>/miru-chromium-engine-<NEW_TAG>.pom`
- `tools/local-chromium-repo/app/miru/miru-chromium-engine/<NEW_TAG>/SHA256SUMS`

> 升级 `<NEW_TAG>` 后，如决定替换旧预构建版本，清理旧版本号目录（保留 Git 历史可随时回退），避免仓库内堆积多份 400+ MB AAR。

---

## 6. Windows 工程接线与上线前必跑门禁

1. 更新 `browser/engine-chromium/build.gradle.kts` 中的依赖版本：`api("app.miru:miru-chromium-engine:<NEW_TAG>")`。
2. 如 Chromium 新增了资源 ID 或 `WindowAndroid` / `ContentView` 公开 API 变更，同步适配 `app/src/main/java/org/chromium/*/R.java` 与 `tools/chromium-build/miru_engine/`。
3. 依次执行完整校验门禁（缺一不可）：
   ```powershell
   $env:JAVA_HOME = 'C:/Users/tocml/AppData/Local/REA/tools/jdk-21.0.12.1+1'
   $env:ANDROID_HOME = 'G:/Projects/Ringo-oneghg-ad-free/tools/android-sdk'

   # 1) Rust 核心 + 本地全活跃模块 JVM 单测 + Lint + Debug/Release 构建
   cargo test --manifest-path native/Cargo.toml --release
   .\gradlew.bat test testDebugUnitTest :app:lintDebug :app:lintVitalRelease :app:assembleRelease :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon --console=plain

   # 2) 单 ABI ARM64 Release 体积 / 16 KB ELF / 零禁用项 / 签名审计
   python tools/verify-release-apk.py --apk app/build/outputs/apk/release/app-release.apk

   # 3) 依赖与开源许可清单一致性校验
   python tools/generate-license-inventory.py --verify

   # 4) x86_64 同 DEX 非 debuggable R8 实机（或模拟器）运行时与广告拦截烟测
   python tools/run-r8-release-smoke.py --run-name rebase-<NEW_TAG>-r8
   ```
4. 在真机 / 模拟器完成核心集成套件与日常网页（含登录/视频/下载）冒烟。

---

## 7. 回滚流程

若新版本 Chromium 引入崩溃、兼容退化或体积超标（≥ 150 MB）：

1. 在 Windows 仓库执行 `git checkout -- browser/engine-chromium/build.gradle.kts tools/chromium-build/` 恢复上一稳定版本引脚与补丁集。
2. 若本地 Maven 仓库已删去旧 AAR，可在 WSL2 用上一可用标签 `<OLD_TAG>` 重新执行 `bash tools/chromium-build/build-miru-chromium.sh dual <OLD_TAG>` 并校验 `SHA256SUMS`。
3. 重新运行 `verify-release-apk.py` 与 `run-r8-release-smoke.py` 确认恢复绿灯后再推进下一次迭代。
