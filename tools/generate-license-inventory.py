# Copyright (c) 2026 Ringophilia and xiaomao
# SPDX-License-Identifier: MPL-2.0
"""Generates and verifies Miru v2.0 Chromium + Rust dependency & license inventory (SBOM)."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from typing import Any

FORBIDDEN_MAVEN_PREFIXES: tuple[str, ...] = (
    "com.google.android.gms:",
    "com.google.firebase:",
    "com.google.android.play:",
    "org.mozilla.",
    "io.sentry:",
)

FORBIDDEN_LICENSE_TOKENS: tuple[str, ...] = ("GPL-3.0", "GPL-2.0", "AGPL")

KNOWN_LOCAL_METADATA: dict[str, dict[str, Any]] = {
    "app.miru:miru-chromium-engine": {
        "licenses": [{"name": "BSD-3-Clause (Chromium + Cromite de-Googling patch lineage)", "url": "https://chromium.googlesource.com/chromium/src/+/HEAD/LICENSE"}],
        "source": "https://chromium.googlesource.com/chromium/src/ + tools/chromium-build/",
    },
    "com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava": {
        "licenses": [{"name": "The Apache Software License, Version 2.0", "url": "https://www.apache.org/licenses/LICENSE-2.0.txt"}],
        "source": "https://github.com/google/guava",
    },
}

# A requested version can be a rich constraint such as "{prefer 2.1.0} -> 2.5.0".
DEP_LINE_RE = re.compile(
    r"[+\\]---\s+(?!project\s)([A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+):"
    r"(\{[^}]+\}|[^\s(]+)(?:\s+->\s+([^\s(]+))?"
)


def find_cargo(explicit: pathlib.Path | None) -> pathlib.Path:
    if explicit and explicit.is_file():
        return explicit
    default = pathlib.Path.home() / ".cargo" / "bin" / ("cargo.exe" if os.name == "nt" else "cargo")
    if default.is_file():
        return default
    return pathlib.Path("cargo")


def resolve_gradle_dependencies(repo_root: pathlib.Path, deps_file: pathlib.Path | None) -> list[str]:
    if deps_file is not None:
        raw_bytes = deps_file.read_bytes()
        if raw_bytes.startswith((b"\xff\xfe", b"\xfe\xff")):
            raw = raw_bytes.decode("utf-16", errors="replace")
        else:
            raw = raw_bytes.decode("utf-8-sig", errors="replace")
    else:
        gradlew = repo_root / ("gradlew.bat" if os.name == "nt" else "gradlew")
        proc = subprocess.run(
            [str(gradlew), ":app:dependencies", "--configuration", "releaseRuntimeClasspath", "--no-daemon", "--console=plain"],
            cwd=repo_root,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=True,
        )
        raw = proc.stdout

    resolved: set[str] = set()
    in_runtime = False
    for line in raw.splitlines():
        if line.startswith("releaseRuntimeClasspath"):
            in_runtime = True
            continue
        if in_runtime and not line.strip():
            break
        if not in_runtime:
            continue
        if line.rstrip().endswith(" FAILED"):
            raise RuntimeError(f"Unresolved release dependency: {line.strip()}")
        m = DEP_LINE_RE.search(line)
        if not m:
            continue
        ga, ver1, ver2 = m.group(1), m.group(2), m.group(3)
        version = ver2 or ver1
        if version.startswith("{"):
            raise ValueError(f"Cannot determine selected version: {line.strip()}")
        resolved.add(f"{ga}:{version}")
    if not resolved:
        raise RuntimeError("Parsed 0 coordinates from :app releaseRuntimeClasspath")
    return sorted(resolved)


def build_pom_index(repo_root: pathlib.Path) -> dict[tuple[str, str, str], pathlib.Path]:
    index: dict[tuple[str, str, str], pathlib.Path] = {}
    gradle_cache = pathlib.Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1"
    if gradle_cache.is_dir():
        for pom in gradle_cache.glob("*/*/*/*/*.pom"):
            parts = pom.parts
            version = parts[-3]
            artifact = parts[-4]
            group = parts[-5]
            index[(group, artifact, version)] = pom
    local_repo = repo_root / "tools" / "local-chromium-repo"
    if local_repo.is_dir():
        for pom in local_repo.rglob("*.pom"):
            rel = pom.relative_to(local_repo).parts
            if len(rel) >= 4:
                version = rel[-2]
                artifact = rel[-3]
                group = ".".join(rel[:-3])
                index[(group, artifact, version)] = pom
    return index


def parse_pom(
    pom_path: pathlib.Path,
    pom_index: dict[tuple[str, str, str], pathlib.Path],
    depth: int = 0,
) -> tuple[list[dict[str, str]], str | None]:
    root = ET.fromstring(pom_path.read_text(encoding="utf-8", errors="replace"))
    ns = ""
    if root.tag.startswith("{"):
        ns = root.tag.split("}", 1)[0] + "}"

    licenses: list[dict[str, str]] = []
    for lic in root.findall(f".//{ns}licenses/{ns}license"):
        name = (lic.findtext(f"{ns}name") or "").strip()
        url = (lic.findtext(f"{ns}url") or "").strip()
        if name or url:
            licenses.append({"name": name, "url": url})

    url_el = root.findtext(f"{ns}url")
    scm_url = root.findtext(f"{ns}scm/{ns}url")
    source = (scm_url or url_el or "").strip() or None

    if (not licenses or not source) and depth < 5:
        parent = root.find(f"{ns}parent")
        if parent is not None:
            pg = (parent.findtext(f"{ns}groupId") or "").strip()
            pa = (parent.findtext(f"{ns}artifactId") or "").strip()
            pv = (parent.findtext(f"{ns}version") or "").strip()
            parent_pom = pom_index.get((pg, pa, pv))
            if parent_pom is not None:
                plic, psrc = parse_pom(parent_pom, pom_index, depth + 1)
                if not licenses:
                    licenses = plic
                if not source:
                    source = psrc
    return licenses, source


def inspect_gradle_packages(repo_root: pathlib.Path, coords: list[str]) -> list[dict[str, Any]]:
    pom_index = build_pom_index(repo_root)
    entries: list[dict[str, Any]] = []
    for coord in coords:
        for prefix in FORBIDDEN_MAVEN_PREFIXES:
            if coord.startswith(prefix):
                raise AssertionError(f"Forbidden proprietary/legacy runtime Maven coordinate: {coord}")
        group, artifact, version = coord.split(":", 2)
        pom_path = pom_index.get((group, artifact, version))
        licenses: list[dict[str, str]] = []
        source: str | None = None
        if pom_path is not None:
            licenses, source = parse_pom(pom_path, pom_index)
        override = KNOWN_LOCAL_METADATA.get(coord) or KNOWN_LOCAL_METADATA.get(f"{group}:{artifact}")
        if override:
            if not licenses:
                licenses = override["licenses"]
            if not source:
                source = override["source"]
        for lic in licenses:
            lic_name = lic.get("name", "").upper()
            if any(tok in lic_name for tok in FORBIDDEN_LICENSE_TOKENS):
                raise AssertionError(f"Unexpected GPL/AGPL license on Maven runtime artifact {coord}: {lic}")
        entries.append(
            {
                "coordinate": coord,
                "licenses": licenses,
                "source": source,
                "pom_cached": pom_path is not None,
            }
        )
    return entries


def inspect_cargo_crates(repo_root: pathlib.Path, cargo_exe: pathlib.Path) -> list[dict[str, Any]]:
    proc = subprocess.run(
        [str(cargo_exe), "metadata", "--manifest-path", str(repo_root / "native" / "Cargo.toml"), "--format-version", "1", "--locked"],
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=True,
    )
    meta = json.loads(proc.stdout)
    ws_ids = set(meta.get("workspace_members", []))
    crates: list[dict[str, Any]] = []
    for pkg in meta.get("packages", []):
        if pkg["id"] in ws_ids:
            continue
        lic = (pkg.get("license") or "").strip()
        if not lic:
            raise AssertionError(f"Cargo crate missing SPDX license field: {pkg['name']} {pkg['version']}")
        for tok in FORBIDDEN_LICENSE_TOKENS:
            if tok in lic.upper():
                raise AssertionError(f"Forbidden copyleft Cargo crate license: {pkg['name']} {pkg['version']} ({lic})")
        crates.append(
            {
                "name": pkg["name"],
                "version": pkg["version"],
                "license": lic,
                "repository": pkg.get("repository") or pkg.get("homepage") or None,
            }
        )
    return sorted(crates, key=lambda item: (item["name"], item["version"]))


def inspect_data_assets_and_chromium(repo_root: pathlib.Path, coords: list[str]) -> dict[str, Any]:
    prefix = "app.miru:miru-chromium-engine:"
    versions = [c.removeprefix(prefix) for c in coords if c.startswith(prefix)]
    if len(versions) != 1 or not re.fullmatch(r"[0-9][0-9A-Za-z._-]*", versions[0]):
        raise ValueError(f"Expected one resolved Chromium AAR version, found {versions}")
    version = versions[0]
    engine = repo_root / "tools/local-chromium-repo/app/miru/miru-chromium-engine" / version
    aar = engine / f"miru-chromium-engine-{version}.aar"
    sha_file = engine / "SHA256SUMS"
    patches = sorted(p.name for p in (repo_root / "tools" / "chromium-build" / "patches").glob("*.patch"))
    adblock_assets = sorted(p.name for p in (repo_root / "browser" / "engine-chromium" / "src" / "main" / "assets" / "adblock").glob("*.txt"))
    shader_assets = sorted(p.name for p in (repo_root / "feature" / "superres" / "src" / "main" / "assets" / "anime4k").glob("*.glsl"))

    digest = hashlib.sha256()
    with aar.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    aar_sha = digest.hexdigest()
    pins = [line.split() for line in sha_file.read_text(encoding="utf-8").splitlines()]
    if [aar_sha, aar.name] not in pins:
        raise ValueError(f"Chromium AAR does not match {sha_file}")

    return {
        "chromiumEngine": {
            "version": version,
            "license": "BSD-3-Clause (plus Chromium third-party notices)",
            "aarSha256": aar_sha,
            "patchFiles": patches,
            "deGooglingLineage": "Chromium Stable + Cromite privacy/de-Googling patches + GN feature removals",
        },
        "bundledDataAssets": {
            "adblockLists": [
                {
                    "file": name,
                    "scope": "standalone data asset (not executable code)",
                    "license": "Permissive attribution (Peter Lowe)" if "hosts" in name else "CC BY-SA 3.0 (elected from upstream GPL-3.0 / CC BY-SA 3.0)",
                }
                for name in adblock_assets
            ],
            "superresShaders": {
                "count": len(shader_assets),
                "license": "MIT (Anime4K v4 & AMD FidelityFX FSR 1.0); adapter wrapper BSD-3-Clause",
                "files": shader_assets,
            },
        },
    }


def generate_inventory(repo_root: pathlib.Path, deps_file: pathlib.Path | None, cargo_exe: pathlib.Path) -> dict[str, Any]:
    coords = resolve_gradle_dependencies(repo_root, deps_file)
    gradle_entries = inspect_gradle_packages(repo_root, coords)
    cargo_entries = inspect_cargo_crates(repo_root, cargo_exe)
    native_and_assets = inspect_data_assets_and_chromium(repo_root, coords)

    cargo_license_counts = dict(sorted(Counter(c["license"] for c in cargo_entries).items()))
    gradle_license_counts = dict(
        sorted(Counter(", ".join(sorted(l["name"] for l in e["licenses"])) or "UNKNOWN" for e in gradle_entries).items())
    )

    app_build = (repo_root / "app/build.gradle.kts").read_text(encoding="utf-8")
    version_name = re.search(r'^\s*versionName\s*=\s*"([^"]+)"', app_build, re.MULTILINE)
    version_code = re.search(r"^\s*versionCode\s*=\s*(\d+)\s*$", app_build, re.MULTILINE)
    if not version_name or not version_code:
        raise ValueError("Missing app version in app/build.gradle.kts")

    return {
        "schemaVersion": 2,
        "architecture": "v2.0-chromium-rust",
        "appVersionName": version_name[1],
        "appVersionCode": int(version_code[1]),
        "policyChecks": {
            "forbiddenMavenArtifacts": 0,
            "forbiddenCargoCopyleftCrates": 0,
            "gmsOrFirebaseRuntimeDependencies": 0,
            "mozillaOrGeckoRuntimeDependencies": 0,
        },
        "summary": {
            "gradleRuntimeCoordinateCount": len(gradle_entries),
            "gradleLicenseBreakdown": gradle_license_counts,
            "cargoExternalCrateCount": len(cargo_entries),
            "cargoLicenseBreakdown": cargo_license_counts,
        },
        **native_and_assets,
        "gradleReleaseRuntimeDependencies": gradle_entries,
        "cargoExternalCrates": cargo_entries,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate and verify Miru v2.0 license inventory.")
    parser.add_argument("--repo-root", type=pathlib.Path, default=pathlib.Path(__file__).resolve().parents[1])
    parser.add_argument("--output", type=pathlib.Path, default=None)
    parser.add_argument("--gradle-deps-file", type=pathlib.Path, default=None)
    parser.add_argument("--cargo", type=pathlib.Path, default=None)
    parser.add_argument("--verify", action="store_true")
    args = parser.parse_args()

    repo_root = args.repo_root.resolve()
    out_path = args.output or (repo_root / "third_party" / "dependency-license-inventory.json")
    inventory = generate_inventory(repo_root, deps_file=args.gradle_deps_file, cargo_exe=find_cargo(args.cargo))
    serialized = json.dumps(inventory, indent=2, ensure_ascii=False) + "\n"

    if args.verify:
        if not out_path.is_file():
            raise AssertionError(f"Missing inventory file for --verify: {out_path}")
        existing = out_path.read_text(encoding="utf-8")
        if existing != serialized:
            raise AssertionError(f"Committed {out_path} is out of date vs resolved Gradle + Cargo graph")
        print(json.dumps({"status": "VERIFIED", "summary": inventory["summary"], "sha256": hashlib.sha256(serialized.encode("utf-8")).hexdigest()}))
        return 0

    out_path.write_text(serialized, encoding="utf-8")
    print(json.dumps({"status": "WRITTEN", "path": str(out_path), "summary": inventory["summary"]}))
    return 0


if __name__ == "__main__":
    sys.exit(main())
