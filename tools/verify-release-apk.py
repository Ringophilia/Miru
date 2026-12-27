# Copyright (c) 2026 Ringophilia and xiaomao
# SPDX-License-Identifier: MPL-2.0
"""Comprehensive Chromium v2.0 Release APK verifier (size, ABI, 16 KB ELF, assets, forbidden entries, badging, signature, DEX parity)."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from typing import Any

DEFAULT_SDK_ROOT = pathlib.Path(r"G:\Projects\Ringo-oneghg-ad-free\tools\android-sdk")
DEFAULT_JAVA_HOME = pathlib.Path(r"C:/Users/tocml/AppData/Local/REA/tools/jdk-21.0.12.1+1")

REQUIRED_UNCOMPRESSED_ASSETS: tuple[str, ...] = (
    "assets/icudtl.dat",
    "assets/miru_chromium.pak",
    "assets/snapshot_blob_64.bin",
)

REQUIRED_ADBLOCK_ASSETS: tuple[str, ...] = (
    "assets/adblock/default-core.txt",
    "assets/adblock/default-privacy.txt",
    "assets/adblock/default-hosts.txt",
    "assets/adblock/default-china.txt",
)

REQUIRED_LICENSE_ASSETS: tuple[str, ...] = (
    "assets/licenses/BSD-3-Clause.txt",
    "assets/licenses/MPL-2.0.txt",
    "assets/licenses/Apache-2.0.txt",
    "assets/licenses/NOTICE.txt",
    "assets/licenses/Miru-NOTICE.txt",
)

FORBIDDEN_SUBSTRINGS: tuple[str, ...] = (
    "geckoview",
    "mozilla",
    "libxul",
    "omni.ja",
    "ublock",
    "ubo",
    "play-services",
    "firebase",
    "gms",
    "crashlytics",
    "sentry",
)

EXPECTED_ELF_MACHINES: dict[str, str] = {
    "arm64-v8a": "AArch64",
    "x86_64": "Advanced Micro Devices X86-64",
}

REQUIRED_NATIVE_LIBS: tuple[str, ...] = ("libmiru_chromium.so", "libmiru_core.so")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def find_sdk_tool(sdk_root: pathlib.Path, pattern: str) -> pathlib.Path:
    matches = sorted(sdk_root.glob(pattern))
    if not matches:
        raise FileNotFoundError(f"Could not find SDK tool matching {pattern} under {sdk_root}")
    return matches[-1]


def verify_zip_structure(
    apk_path: pathlib.Path,
    expected_abi: str,
    max_bytes: int,
) -> dict[str, Any]:
    apk_bytes = apk_path.stat().st_size
    if apk_bytes >= max_bytes:
        raise AssertionError(f"APK size {apk_bytes} B meets or exceeds limit {max_bytes} B")

    with zipfile.ZipFile(apk_path, "r") as zf:
        infos = zf.infolist()
        by_name = {info.filename: info for info in infos}

        forbidden_hits = [
            info.filename
            for info in infos
            if any(token in info.filename.lower() for token in FORBIDDEN_SUBSTRINGS)
        ]
        if forbidden_hits:
            raise AssertionError(f"Forbidden entries found in APK: {forbidden_hits[:10]}")

        so_entries = [info.filename for info in infos if info.filename.endswith(".so")]
        if not so_entries:
            raise AssertionError("APK contains zero .so native libraries")
        wrong_abi = [name for name in so_entries if not name.startswith(f"lib/{expected_abi}/")]
        if wrong_abi:
            raise AssertionError(f"Unexpected ABI libraries (expected only {expected_abi}): {wrong_abi}")

        so_basenames = {pathlib.PurePosixPath(name).name for name in so_entries}
        missing_libs = [lib for lib in REQUIRED_NATIVE_LIBS if lib not in so_basenames]
        if missing_libs:
            raise AssertionError(f"Missing required native libraries: {missing_libs}")

        uncompressed_issues: list[str] = []
        for asset in REQUIRED_UNCOMPRESSED_ASSETS:
            info = by_name.get(asset)
            if info is None:
                uncompressed_issues.append(f"missing:{asset}")
            elif info.compress_type != zipfile.ZIP_STORED:
                uncompressed_issues.append(f"compressed({info.compress_type}):{asset}")
        if uncompressed_issues:
            raise AssertionError(f"Chromium startup asset check failed: {uncompressed_issues}")

        missing_adblock = [a for a in REQUIRED_ADBLOCK_ASSETS if a not in by_name]
        if missing_adblock:
            raise AssertionError(f"Missing bundled adblock assets: {missing_adblock}")

        missing_licenses = [lic for lic in REQUIRED_LICENSE_ASSETS if lic not in by_name]
        if missing_licenses:
            raise AssertionError(f"Missing bundled license assets: {missing_licenses}")

        dex_map = {
            info.filename: {"bytes": info.file_size, "sha256": sha256_bytes(zf.read(info.filename))}
            for info in sorted(infos, key=lambda i: i.filename)
            if re.fullmatch(r"classes\d*\.dex", info.filename)
        }
        if not dex_map:
            raise AssertionError("APK contains no classes*.dex entries")

        return {
            "bytes": apk_bytes,
            "sha256": sha256_file(apk_path),
            "forbiddenEntries": forbidden_hits,
            "soEntries": sorted(so_entries),
            "uncompressedAssets": {
                a: {"bytes": by_name[a].file_size, "compressType": by_name[a].compress_type}
                for a in REQUIRED_UNCOMPRESSED_ASSETS
            },
            "adblockAssets": list(REQUIRED_ADBLOCK_ASSETS),
            "licenseAssets": list(REQUIRED_LICENSE_ASSETS),
            "dex": dex_map,
        }


def inspect_elf_libraries(
    apk_path: pathlib.Path,
    expected_abi: str,
    so_entries: list[str],
    readelf_path: pathlib.Path,
) -> list[dict[str, Any]]:
    expected_machine = EXPECTED_ELF_MACHINES.get(expected_abi)
    if not expected_machine:
        raise AssertionError(f"Unsupported expected ABI for ELF check: {expected_abi}")

    results: list[dict[str, Any]] = []
    with zipfile.ZipFile(apk_path, "r") as zf, tempfile.TemporaryDirectory() as tmp:
        tmp_dir = pathlib.Path(tmp)
        for entry in so_entries:
            out_so = tmp_dir / pathlib.PurePosixPath(entry).name
            out_so.write_bytes(zf.read(entry))

            hdr = subprocess.run([str(readelf_path), "-h", str(out_so)], capture_output=True, text=True, check=True)
            machine_match = re.search(r"Machine:\s+(.+)", hdr.stdout)
            machine = machine_match.group(1).strip() if machine_match else ""
            if expected_machine not in machine:
                raise AssertionError(f"{entry}: expected ELF machine {expected_machine!r}, got {machine!r}")

            phdr = subprocess.run([str(readelf_path), "-W", "-l", str(out_so)], capture_output=True, text=True, check=True)
            load_aligns: list[int] = []
            for line in phdr.stdout.splitlines():
                stripped = line.strip()
                if stripped.startswith("LOAD"):
                    tokens = stripped.split()
                    align_tok = tokens[-1]
                    align_val = int(align_tok, 16) if align_tok.startswith("0x") else int(align_tok)
                    load_aligns.append(align_val)
            if not load_aligns or any(a < 0x4000 for a in load_aligns):
                raise AssertionError(f"{entry}: 16 KB LOAD alignment check failed; aligns={load_aligns}")

            shdr = subprocess.run([str(readelf_path), "-W", "-S", str(out_so)], capture_output=True, text=True, check=True)
            if ".debug_info" in shdr.stdout:
                raise AssertionError(f"{entry}: unstripped .debug_info section present")

            results.append(
                {
                    "name": entry,
                    "bytes": out_so.stat().st_size,
                    "machine": machine,
                    "loadAlignments": [hex(a) for a in load_aligns],
                    "strippedDebugInfo": True,
                }
            )
    return results


def inspect_locale_configs(configurations: str) -> list[str]:
    config = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/res/xml/locales_config.xml"
    tags = {node.attrib["{http://schemas.android.com/apk/res/android}name"] for node in ET.parse(config).iter("locale")}
    # AAPT prints Android's legacy language codes and BCP 47 qualifiers (b+zh+Hant).
    aliases = {"in": "id", "iw": "he", "ji": "yi"}
    allowed = {aliases.get(lang, lang) for lang in (tag.split("-")[0] for tag in tags)}
    found = {}
    for line in configurations.splitlines():
        cfg = line.strip()
        match = re.match(r"^(?:mcc\d+-)?(?:mnc\d+-)?(?:b\+)?([a-z]{2,3})(?=[+-]|$)", cfg)
        if match and match[1] != "car":  # UI mode, not a locale.
            found[cfg] = aliases.get(match[1], match[1])
    unexpected = sorted(key for key, language in found.items() if language not in allowed)
    if unexpected:
        raise AssertionError(f"Undeclared locale configs found: {unexpected[:15]}")
    # English is stored in unqualified resources, so an explicit en entry is optional.
    missing = allowed.difference(found.values(), {"en"})
    if missing:
        raise AssertionError(f"Missing packaged languages: {sorted(missing)}")
    for tag in tags:
        if "-" in tag:
            qualifier = "b+" + tag.replace("-", "+")
            if not any(c == qualifier or c.startswith(qualifier + "-") for c in found):
                raise AssertionError(f"Missing packaged locale: {tag}")
    return sorted(found)


def inspect_badging_and_locales(apk_path: pathlib.Path, aapt2_path: pathlib.Path) -> dict[str, Any]:
    badging = subprocess.run([str(aapt2_path), "dump", "badging", str(apk_path)], capture_output=True, text=True, encoding="utf-8", check=True)
    stdout = badging.stdout
    pkg_match = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", stdout)
    if not pkg_match or pkg_match.group(1) != "app.miru.browser":
        raise AssertionError(f"Unexpected package header in badging: {stdout[:200]}")
    if "application-debuggable" in stdout:
        raise AssertionError("Release APK must NOT have application-debuggable")

    configs = subprocess.run([str(aapt2_path), "dump", "configurations", str(apk_path)], capture_output=True, text=True, encoding="utf-8", check=True)
    locale_configs = inspect_locale_configs(configs.stdout)

    return {
        "packageName": pkg_match.group(1),
        "versionCode": int(pkg_match.group(2)),
        "versionName": pkg_match.group(3),
        "debuggable": False,
        "localeConfigurations": locale_configs,
        "unexpectedLocaleConfigurations": [],
    }


def inspect_signature(apk_path: pathlib.Path, java_exe: pathlib.Path, apksigner_jar: pathlib.Path) -> dict[str, Any]:
    proc = subprocess.run(
        [str(java_exe), "-jar", str(apksigner_jar), "verify", "--verbose", "--print-certs", str(apk_path)],
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=True,
    )
    out = proc.stdout
    dns = re.findall(r"certificate DN:\s*(.+)", out)
    digests = re.findall(r"certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", out)
    if not digests:
        raise AssertionError(f"apksigner did not print certificate SHA-256 digest:\n{out}")
    is_debug_cert = any("CN=Android Debug" in dn for dn in dns)
    return {
        "verified": True,
        "signerDns": dns,
        "signerSha256": [d.lower() for d in digests],
        "isDebugCertificate": is_debug_cert,
    }


def compare_dex_payloads(primary_dex: dict[str, Any], other_apk: pathlib.Path) -> list[dict[str, Any]]:
    with zipfile.ZipFile(other_apk, "r") as zf:
        other_dex = {
            info.filename: {"bytes": info.file_size, "sha256": sha256_bytes(zf.read(info.filename))}
            for info in sorted(zf.infolist(), key=lambda i: i.filename)
            if re.fullmatch(r"classes\d*\.dex", info.filename)
        }
    if list(primary_dex.keys()) != list(other_dex.keys()):
        raise AssertionError(f"DEX entry lists differ: {list(primary_dex)} vs {list(other_dex)}")
    identical: list[dict[str, Any]] = []
    for name, info in primary_dex.items():
        if info != other_dex[name]:
            raise AssertionError(f"DEX mismatch for {name}: {info} vs {other_dex[name]}")
        identical.append({"name": name, "bytes": info["bytes"], "sha256": info["sha256"]})
    return identical


def audit_apk(
    apk_path: pathlib.Path,
    expected_abi: str,
    max_bytes: int,
    sdk_root: pathlib.Path,
    java_home: pathlib.Path,
    compare_dex: pathlib.Path | None = None,
    allow_debug_cert: bool = True,
) -> dict[str, Any]:
    readelf_path = find_sdk_tool(sdk_root, "ndk/*/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe")
    aapt2_path = find_sdk_tool(sdk_root, "build-tools/*/aapt2.exe")
    apksigner_jar = find_sdk_tool(sdk_root, "build-tools/*/lib/apksigner.jar")
    java_exe = java_home / "bin" / "java.exe"
    if not java_exe.is_file():
        raise FileNotFoundError(f"Missing java.exe at {java_exe}")

    zip_info = verify_zip_structure(apk_path, expected_abi=expected_abi, max_bytes=max_bytes)
    elf_info = inspect_elf_libraries(apk_path, expected_abi=expected_abi, so_entries=zip_info["soEntries"], readelf_path=readelf_path)
    badging_info = inspect_badging_and_locales(apk_path, aapt2_path=aapt2_path)
    sig_info = inspect_signature(apk_path, java_exe=java_exe, apksigner_jar=apksigner_jar)
    if not allow_debug_cert and sig_info["isDebugCertificate"]:
        raise AssertionError("Debug certificate rejected because --allow-debug-cert=false")

    report: dict[str, Any] = {
        "status": "PASSED",
        "apkPath": str(apk_path.resolve()),
        "expectedAbi": expected_abi,
        "maxBytes": max_bytes,
        "bytes": zip_info["bytes"],
        "sha256": zip_info["sha256"],
        "badging": badging_info,
        "signature": sig_info,
        "nativeLibraries": elf_info,
        "uncompressedAssets": zip_info["uncompressedAssets"],
        "adblockAssets": zip_info["adblockAssets"],
        "licenseAssets": zip_info["licenseAssets"],
        "forbiddenEntries": zip_info["forbiddenEntries"],
        "dex": zip_info["dex"],
    }
    if compare_dex is not None:
        report["comparedDexApk"] = {
            "path": str(compare_dex.resolve()),
            "bytes": compare_dex.stat().st_size,
            "sha256": sha256_file(compare_dex),
        }
        report["identicalDex"] = compare_dex_payloads(zip_info["dex"], compare_dex)
    return report


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Miru v2.0 Chromium Release APK invariants.")
    parser.add_argument("--apk", type=pathlib.Path, required=True)
    parser.add_argument("--expected-abi", default="arm64-v8a")
    parser.add_argument("--max-bytes", type=int, default=150_000_000)
    parser.add_argument("--sdk-root", type=pathlib.Path, default=pathlib.Path(os.environ.get("ANDROID_HOME") or DEFAULT_SDK_ROOT))
    parser.add_argument("--java-home", type=pathlib.Path, default=pathlib.Path(os.environ.get("JAVA_HOME") or DEFAULT_JAVA_HOME))
    parser.add_argument("--compare-dex", type=pathlib.Path, default=None)
    parser.add_argument("--report", type=pathlib.Path, default=None)
    parser.add_argument("--reject-debug-cert", action="store_true")
    args = parser.parse_args()

    report = audit_apk(
        apk_path=args.apk,
        expected_abi=args.expected_abi,
        max_bytes=args.max_bytes,
        sdk_root=args.sdk_root,
        java_home=args.java_home,
        compare_dex=args.compare_dex,
        allow_debug_cert=not args.reject_debug_cert,
    )
    text = json.dumps(report, indent=2, ensure_ascii=False) + "\n"
    if args.report is not None:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(text, encoding="utf-8")
    print(json.dumps({
        "status": report["status"],
        "bytes": report["bytes"],
        "sha256": report["sha256"],
        "abi": report["expectedAbi"],
        "libs": len(report["nativeLibraries"]),
        "debuggable": report["badging"]["debuggable"],
        "isDebugCertificate": report["signature"]["isDebugCertificate"],
        "identicalDexCount": len(report.get("identicalDex", [])),
    }))
    return 0


if __name__ == "__main__":
    sys.exit(main())
