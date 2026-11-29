# Copyright (c) 2026 Ringophilia and xiaomao
# SPDX-License-Identifier: MPL-2.0
"""End-to-end R8 Release verification: ARM64 audit, exact DEX x86_64 parity, ReleaseRuntimeProbe & adblock smoke."""

from __future__ import annotations

import argparse
import base64
import hashlib
import http.server
import importlib.util
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from typing import Any

DEFAULT_SDK_ROOT = pathlib.Path(r"G:\Projects\Ringo-oneghg-ad-free\tools\android-sdk")
DEFAULT_JAVA_HOME = pathlib.Path(r"C:/Users/tocml/AppData/Local/REA/tools/jdk-21.0.12.1+1")


def load_module(path: pathlib.Path, name: str) -> Any:
    spec = importlib.util.spec_from_file_location(name, path)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def run_cmd(cmd: list[str], cwd: pathlib.Path, env: dict[str, str], log_path: pathlib.Path | None = None, check: bool = True) -> subprocess.CompletedProcess[str]:
    proc = subprocess.run(cmd, cwd=cwd, env=env, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if log_path is not None:
        log_path.parent.mkdir(parents=True, exist_ok=True)
        log_path.write_text(proc.stdout + ("\n--- STDERR ---\n" + proc.stderr if proc.stderr else ""), encoding="utf-8")
    if check and proc.returncode != 0:
        raise RuntimeError(f"Command failed ({proc.returncode}): {' '.join(cmd)}\n{proc.stderr[-800:]}")
    return proc


def tracked_sources_manifest(repo_root: pathlib.Path) -> list[dict[str, str]]:
    proc = subprocess.run(["git", "-c", "core.quotepath=false", "ls-files", "--cached"], cwd=repo_root, capture_output=True, text=True, check=True)
    out = []
    for rel in sorted(proc.stdout.splitlines()):
        p = repo_root / rel
        if p.is_file():
            out.append({"path": rel, "sha256": hashlib.sha256(p.read_bytes()).hexdigest()})
    return out


def verify_installed_apk(adb: pathlib.Path, device: str, package: str, local_apk: pathlib.Path, expected_sha: str, expected_bytes: int, tmp_dir: pathlib.Path) -> None:
    pm = subprocess.run([str(adb), "-s", device, "shell", "pm", "path", package], capture_output=True, text=True, check=True)
    lines = [l.strip() for l in pm.stdout.splitlines() if l.strip()]
    if len(lines) != 1 or not lines[0].startswith("package:/"):
        raise AssertionError(f"Expected single base APK for {package}, got: {lines}")
    remote = lines[0][len("package:"):].strip()
    pulled = tmp_dir / f"pulled-{package}.apk"
    try:
        subprocess.run([str(adb), "-s", device, "pull", remote, str(pulled)], capture_output=True, text=True, check=True)
        actual_sha = hashlib.sha256(pulled.read_bytes()).hexdigest()
        actual_bytes = pulled.stat().st_size
        if actual_sha != expected_sha or actual_bytes != expected_bytes:
            raise AssertionError(f"Installed {package} mismatch: {actual_bytes}/{actual_sha} != {expected_bytes}/{expected_sha}")
    finally:
        if pulled.exists():
            pulled.unlink()


def run_adblock_and_telemetry_smoke(adb: pathlib.Path, device: str, run_dir: pathlib.Path) -> dict[str, Any]:
    ad_requests: list[str] = []
    ok_requests: list[str] = []
    page_requests: list[str] = []
    ok_event = threading.Event()

    html = (
        "<!doctype html><html><head><meta charset='utf-8'><title>R8 Adblock Smoke</title></head>"
        "<body><h1>Miru R8 Adblock Smoke</h1>"
        "<script src='/ads/custom_ads.js'></script>"
        "<script>fetch('/ok-beacon.json?t=' + Date.now()).catch(() => {});</script>"
        "</body></html>"
    ).encode("utf-8")

    class SmokeHandler(http.server.BaseHTTPRequestHandler):
        def do_GET(self) -> None:  # noqa: N802
            if self.path.startswith("/ads/custom_ads.js"):
                ad_requests.append(self.path)
                body = b"window.__adLoaded = true;"
                ctype = "application/javascript"
            elif self.path.startswith("/ok-beacon.json"):
                ok_requests.append(self.path)
                ok_event.set()
                body = b'{"ok":true}'
                ctype = "application/json"
            else:
                page_requests.append(self.path)
                body = html
                ctype = "text/html; charset=utf-8"
            self.send_response(200)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            return

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), SmokeHandler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        subprocess.run([str(adb), "-s", device, "reverse", f"tcp:{port}", f"tcp:{port}"], check=True)
        subprocess.run([str(adb), "-s", device, "logcat", "-c"], check=True)
        url = f"http://127.0.0.1:{port}/adblock-smoke.html"
        subprocess.run(
            [str(adb), "-s", device, "shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", url, "app.miru.browser/.MainActivity"],
            capture_output=True,
            text=True,
            check=True,
        )
        if not ok_event.wait(timeout=20.0):
            raise AssertionError("R8 adblock smoke did not observe /ok-beacon.json within 20s")
        time.sleep(1.5)
        if ad_requests:
            raise AssertionError(f"R8 Release APK failed to block /ads/custom_ads.js: {ad_requests}")
        if not page_requests or not ok_requests:
            raise AssertionError(f"Incomplete page smoke: page={page_requests}, ok={ok_requests}")
    finally:
        subprocess.run([str(adb), "-s", device, "reverse", "--remove-all"], capture_output=True)
        server.shutdown()
        server.server_close()

    logcat_proc = subprocess.run([str(adb), "-s", device, "logcat", "-d", "-v", "threadtime", "-t", "5000"], capture_output=True, text=True, encoding="utf-8", errors="replace", check=True)
    (run_dir / "adblock-logcat.log").write_text(logcat_proc.stdout, encoding="utf-8")
    for bad in ("FATAL EXCEPTION", "Fatal signal", "UnsatisfiedLinkError"):
        if bad in logcat_proc.stdout:
            raise AssertionError(f"Crash marker {bad!r} detected in R8 adblock smoke logcat")
    telemetry_hits = [
        marker
        for marker in ("safebrowsing.googleapis.com", "clients2.google.com", "firebaselogging", "google-analytics.com")
        if marker in logcat_proc.stdout
    ]
    if telemetry_hits:
        raise AssertionError(f"Unexpected telemetry markers in R8 logcat: {telemetry_hits}")

    return {
        "status": "PASSED",
        "pageRequests": len(page_requests),
        "allowedBeaconRequests": len(ok_requests),
        "blockedAdScriptRequests": len(ad_requests),
        "telemetryLogMarkers": telemetry_hits,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Phase C4 non-debuggable R8 Release runtime smoke.")
    parser.add_argument("--run-name", required=True)
    parser.add_argument("--device", default="emulator-5554")
    parser.add_argument("--sdk-root", type=pathlib.Path, default=pathlib.Path(os.environ.get("ANDROID_HOME") or DEFAULT_SDK_ROOT))
    parser.add_argument("--java-home", type=pathlib.Path, default=pathlib.Path(os.environ.get("JAVA_HOME") or DEFAULT_JAVA_HOME))
    args = parser.parse_args()

    repo_root = pathlib.Path(__file__).resolve().parents[1]
    run_dir = repo_root / "artifacts" / "r8-device-smoke" / args.run_name
    if run_dir.exists():
        raise FileExistsError(f"Use a fresh --run-name; already exists: {run_dir}")
    run_dir.mkdir(parents=True, exist_ok=True)

    env = os.environ.copy()
    env["JAVA_HOME"] = str(args.java_home)
    env["ANDROID_HOME"] = str(args.sdk_root)
    adb = args.sdk_root / "platform-tools" / "adb.exe"
    gradlew = repo_root / "gradlew.bat"
    verifier = load_module(repo_root / "tools" / "verify-release-apk.py", "verify_release_apk")

    sources_before = tracked_sources_manifest(repo_root)
    (run_dir / "sources-before.json").write_text(json.dumps(sources_before, indent=2) + "\n", encoding="utf-8")

    arm64_apk_repo = repo_root / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
    probe_apk_repo = repo_root / "tools" / "release-runtime-probe" / "build" / "outputs" / "apk" / "debug" / "MiruReleaseRuntimeProbe-debug.apk"

    with tempfile.TemporaryDirectory(prefix="miru-r8-smoke-") as tmp_str:
        tmp_dir = pathlib.Path(tmp_str)
        arm64_saved = tmp_dir / "arm64-release.apk"
        x86_saved = tmp_dir / "x86_64-release.apk"

        try:
            # 1. Build stock ARM64 Release APK & copy aside before x86_64 build overwrites app-release.apk.
            run_cmd([str(gradlew), ":app:assembleRelease", "--no-daemon", "--console=plain"], cwd=repo_root, env=env, log_path=run_dir / "build-arm64.log")
            arm64_audit = verifier.audit_apk(arm64_apk_repo, "arm64-v8a", 150_000_000, args.sdk_root, args.java_home)
            (run_dir / "arm64-release-audit.json").write_text(json.dumps(arm64_audit, indent=2) + "\n", encoding="utf-8")
            shutil.copy2(arm64_apk_repo, arm64_saved)

            # 2. Build x86_64 R8 Release APK via verification-only init script.
            run_cmd(
                [str(gradlew), ":app:assembleRelease", "-I", "tools/release-runtime-probe/x86-release.init.gradle", "--no-daemon", "--console=plain"],
                cwd=repo_root,
                env=env,
                log_path=run_dir / "build-x86.log",
            )
            shutil.copy2(arm64_apk_repo, x86_saved)
        finally:
            if arm64_saved.is_file():
                shutil.copy2(arm64_saved, arm64_apk_repo)

        # Confirm restored ARM64 release APK hash is exact.
        if verifier.sha256_file(arm64_apk_repo) != arm64_audit["sha256"]:
            raise AssertionError("Restored stock ARM64 release APK hash mismatch")

        # 3. Verify x86_64 R8 APK (16 KB ELF, stripped, zero forbidden, exact byte-for-byte DEX equality vs ARM64!).
        x86_audit = verifier.audit_apk(x86_saved, "x86_64", 160_000_000, args.sdk_root, args.java_home, compare_dex=arm64_saved)
        (run_dir / "x86-release-audit.json").write_text(json.dumps(x86_audit, indent=2) + "\n", encoding="utf-8")

        # 4. Build & verify dependency-free instrumentation harness.
        run_cmd(
            [str(gradlew), "--project-dir", "tools/release-runtime-probe", "--no-daemon", "--console=plain", f"-PmiruRoot={repo_root}", "assembleDebug"],
            cwd=repo_root,
            env=env,
            log_path=run_dir / "build-probe.log",
        )
        probe_manifest = run_dir / "harness-manifest.json"
        run_cmd(
            ["python", str(repo_root / "tools" / "verify_release_runtime_probe.py"), "--apk", str(probe_apk_repo), "--report", str(probe_manifest)],
            cwd=repo_root,
            env=env,
        )
        probe_info = json.loads(probe_manifest.read_text(encoding="utf-8"))
        probe_info["testCount"] = 3
        probe_manifest.write_text(json.dumps(probe_info, indent=2) + "\n", encoding="utf-8")

        sources_after = tracked_sources_manifest(repo_root)
        (run_dir / "sources-after.json").write_text(json.dumps(sources_after, indent=2) + "\n", encoding="utf-8")
        if sources_before != sources_after:
            raise AssertionError("Tracked source drift detected during release build")

        # 5. Prepare emulator, install x86_64 Release + Probe, verify installed hashes, execute probe!
        subprocess.run([str(adb), "-s", args.device, "wait-for-device"], check=True)
        for prep in (
            ["shell", "settings", "put", "global", "http_proxy", ":0"],
            ["shell", "settings", "delete", "global", "global_http_proxy_host"],
            ["shell", "settings", "delete", "global", "global_http_proxy_port"],
            ["shell", "settings", "delete", "global", "global_http_proxy_exclusion_list"],
            ["reverse", "--remove-all"],
            ["shell", "input", "keyevent", "KEYCODE_WAKEUP"],
            ["shell", "wm", "dismiss-keyguard"],
            ["uninstall", "app.miru.browser"],
            ["uninstall", "app.miru.releaseprobe"],
        ):
            subprocess.run([str(adb), "-s", args.device, *prep], capture_output=True)

        run_cmd([str(adb), "-s", args.device, "install", "-r", str(x86_saved)], cwd=repo_root, env=env, log_path=run_dir / "install-main.log")
        run_cmd([str(adb), "-s", args.device, "install", "-r", str(probe_apk_repo)], cwd=repo_root, env=env, log_path=run_dir / "install-probe.log")
        verify_installed_apk(adb, args.device, "app.miru.browser", x86_saved, x86_audit["sha256"], x86_audit["bytes"], tmp_dir)
        verify_installed_apk(adb, args.device, "app.miru.releaseprobe", probe_apk_repo, probe_info["sha256"], probe_info["bytes"], tmp_dir)

        subprocess.run([str(adb), "-s", args.device, "logcat", "-c"], check=True)
        instr = subprocess.run(
            [str(adb), "-s", args.device, "shell", "am", "instrument", "-w", "-r", "app.miru.releaseprobe/app.miru.releaseprobe.ReleaseRuntimeProbe"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        (run_dir / "probe-runner.log").write_text(instr.stdout + ("\n--- STDERR ---\n" + instr.stderr if instr.stderr else ""), encoding="utf-8")
        probe_logcat = subprocess.run([str(adb), "-s", args.device, "logcat", "-d", "-v", "threadtime", "-t", "5000"], capture_output=True, text=True, encoding="utf-8", errors="replace", check=True)
        (run_dir / "probe-logcat.log").write_text(probe_logcat.stdout, encoding="utf-8")

        if instr.returncode != 0 or not re.search(r"(?m)^OK \(3 tests\)\s*$", instr.stdout):
            raise AssertionError(f"ReleaseRuntimeProbe failed:\n{instr.stdout[-1500:]}")
        report_match = re.search(r"(?m)^INSTRUMENTATION_RESULT:\s*report=(.+)$", instr.stdout)
        if not report_match:
            raise AssertionError("Missing INSTRUMENTATION_RESULT: report= line")
        probe_report = json.loads(report_match.group(1))
        for frame in probe_report.get("frames", []):
            raw_png = base64.b64decode(frame["pngBase64"])
            if hashlib.sha256(raw_png).hexdigest() != frame["sha256"]:
                raise AssertionError(f"Frame PNG SHA-256 mismatch: {frame['name']}")
            (run_dir / frame["name"]).write_bytes(raw_png)
        # Strip base64 blobs from saved compact report JSON while keeping metadata/hashes.
        compact_report = {k: v for k, v in probe_report.items() if k != "frames"}
        compact_report["frames"] = [{k: v for k, v in f.items() if k != "pngBase64"} for f in probe_report.get("frames", [])]
        (run_dir / "probe-report.json").write_text(json.dumps(compact_report, indent=2) + "\n", encoding="utf-8")
        if probe_report.get("status") != "PASSED" or probe_report.get("passed") != 3 or probe_report.get("debuggable") is not False:
            raise AssertionError(f"Unexpected ReleaseRuntimeProbe report status: {compact_report}")

        # 6. Run live R8 Release Adblock + zero-telemetry smoke on the installed non-debuggable APK.
        adblock_smoke = run_adblock_and_telemetry_smoke(adb, args.device, run_dir)

        summary = {
            "status": "PASSED",
            "gitHead": subprocess.run(["git", "rev-parse", "HEAD"], cwd=repo_root, capture_output=True, text=True, check=True).stdout.strip(),
            "arm64Release": {"bytes": arm64_audit["bytes"], "sha256": arm64_audit["sha256"], "isDebugCertificate": arm64_audit["signature"]["isDebugCertificate"]},
            "x86Release": {"bytes": x86_audit["bytes"], "sha256": x86_audit["sha256"], "identicalDex": x86_audit["identicalDex"]},
            "releaseRuntimeProbe": {"passed": probe_report["passed"], "debuggable": probe_report["debuggable"], "frames": [f["name"] for f in compact_report["frames"]]},
            "adblockSmoke": adblock_smoke,
            "temporaryApksRetained": False,
        }
        (run_dir / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
