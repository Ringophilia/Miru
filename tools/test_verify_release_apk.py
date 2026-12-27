# Copyright (c) 2026 Ringophilia and xiaomao
# SPDX-License-Identifier: MPL-2.0
"""Unit tests for tools/verify-release-apk.py."""

import importlib.util
import pathlib
import tempfile
import unittest
import zipfile

SPEC = importlib.util.spec_from_file_location(
    "verify_release_apk",
    pathlib.Path(__file__).with_name("verify-release-apk.py"),
)
MOD = importlib.util.module_from_spec(SPEC)
assert SPEC and SPEC.loader
SPEC.loader.exec_module(MOD)


def write_synthetic_apk(path: pathlib.Path, *, overrides: dict[str, tuple[bytes, int]] | None = None, skip: set[str] | None = None) -> None:
    entries: dict[str, tuple[bytes, int]] = {
        "classes.dex": (b"dex-payload-v2", zipfile.ZIP_DEFLATED),
        "lib/arm64-v8a/libmiru_chromium.so": (b"ELF-CHROMIUM", zipfile.ZIP_DEFLATED),
        "lib/arm64-v8a/libmiru_core.so": (b"ELF-RUST", zipfile.ZIP_DEFLATED),
        "assets/icudtl.dat": (b"icu", zipfile.ZIP_STORED),
        "assets/miru_chromium.pak": (b"pak", zipfile.ZIP_STORED),
        "assets/snapshot_blob_64.bin": (b"snap", zipfile.ZIP_STORED),
        "assets/adblock/default-core.txt": (b"||ads.example^", zipfile.ZIP_DEFLATED),
        "assets/adblock/default-privacy.txt": (b"||track.example^", zipfile.ZIP_DEFLATED),
        "assets/adblock/default-hosts.txt": (b"||host.example^", zipfile.ZIP_DEFLATED),
        "assets/adblock/default-china.txt": (b"||cn.example^", zipfile.ZIP_DEFLATED),
        "assets/licenses/BSD-3-Clause.txt": (b"BSD", zipfile.ZIP_DEFLATED),
        "assets/licenses/MPL-2.0.txt": (b"MPL", zipfile.ZIP_DEFLATED),
        "assets/licenses/Apache-2.0.txt": (b"Apache", zipfile.ZIP_DEFLATED),
        "assets/licenses/NOTICE.txt": (b"Notice", zipfile.ZIP_DEFLATED),
        "assets/licenses/Miru-NOTICE.txt": (b"Miru", zipfile.ZIP_DEFLATED),
    }
    if skip:
        for key in skip:
            entries.pop(key, None)
    if overrides:
        entries.update(overrides)
    with zipfile.ZipFile(path, "w") as zf:
        for name, (data, compression) in entries.items():
            zf.writestr(name, data, compress_type=compression)


class VerifyReleaseApkTest(unittest.TestCase):
    def test_locale_pruning_respects_the_app_language_picker(self):
        config = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/res/xml/locales_config.xml"
        languages = [n.attrib["{http://schemas.android.com/apk/res/android}name"] for n in MOD.ET.parse(config).iter("locale")]
        qualifiers = ["in" if tag == "id" else "b+" + tag.replace("-", "+") if "-" in tag else tag
                      for tag in languages if tag != "en"]
        data = "\n".join(qualifiers + ["car", "anydpi-v26", "zh-rTW-v29", "en-rGB"])
        self.assertEqual(sorted(qualifiers + ["zh-rTW-v29", "en-rGB"]), MOD.inspect_locale_configs(data))
        for undeclared in ("zz-rZZ-v31", "b+zzz+Latn", "mcc123-zz-land"):
            with self.assertRaisesRegex(AssertionError, "Undeclared"):
                MOD.inspect_locale_configs(data + "\n" + undeclared)
        with self.assertRaisesRegex(AssertionError, "Missing"):
            MOD.inspect_locale_configs("en\nzh")
        with self.assertRaisesRegex(AssertionError, "Missing packaged locale: zh-Hant"):
            MOD.inspect_locale_configs(data.replace("b+zh+Hant", "zh"))

    def test_valid_synthetic_zip_structure_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            apk = pathlib.Path(tmp) / "valid.apk"
            write_synthetic_apk(apk)
            info = MOD.verify_zip_structure(apk, expected_abi="arm64-v8a", max_bytes=150_000_000)
            self.assertEqual([], info["forbiddenEntries"])
            self.assertIn("classes.dex", info["dex"])

    def test_rejects_oversized_apk(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            apk = pathlib.Path(tmp) / "big.apk"
            write_synthetic_apk(apk)
            with self.assertRaisesRegex(AssertionError, "exceeds limit"):
                MOD.verify_zip_structure(apk, expected_abi="arm64-v8a", max_bytes=100)

    def test_rejects_forbidden_mozilla_or_gms_entries(self) -> None:
        for bad_entry in ("lib/arm64-v8a/libxul.so", "play-services-fido.properties", "assets/ublock/manifest.json"):
            with tempfile.TemporaryDirectory() as tmp:
                apk = pathlib.Path(tmp) / "bad.apk"
                write_synthetic_apk(apk, overrides={bad_entry: (b"x", zipfile.ZIP_DEFLATED)})
                with self.assertRaisesRegex(AssertionError, "Forbidden entries"):
                    MOD.verify_zip_structure(apk, expected_abi="arm64-v8a", max_bytes=150_000_000)

    def test_rejects_wrong_abi_and_compressed_chromium_assets(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            apk = pathlib.Path(tmp) / "wrong-abi.apk"
            write_synthetic_apk(apk, overrides={"lib/x86_64/libmiru_core.so": (b"ELF", zipfile.ZIP_DEFLATED)})
            with self.assertRaisesRegex(AssertionError, "Unexpected ABI"):
                MOD.verify_zip_structure(apk, expected_abi="arm64-v8a", max_bytes=150_000_000)

        with tempfile.TemporaryDirectory() as tmp:
            apk = pathlib.Path(tmp) / "compressed-icu.apk"
            write_synthetic_apk(apk, overrides={"assets/icudtl.dat": (b"icu" * 20, zipfile.ZIP_DEFLATED)})
            with self.assertRaisesRegex(AssertionError, "compressed"):
                MOD.verify_zip_structure(apk, expected_abi="arm64-v8a", max_bytes=150_000_000)

    def test_compare_dex_detects_match_and_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = pathlib.Path(tmp)
            a = tmp_dir / "arm64.apk"
            b = tmp_dir / "x86.apk"
            c = tmp_dir / "diff.apk"
            write_synthetic_apk(a)
            write_synthetic_apk(b, overrides={"lib/x86_64/libmiru_chromium.so": (b"x86", zipfile.ZIP_DEFLATED), "lib/x86_64/libmiru_core.so": (b"x86", zipfile.ZIP_DEFLATED)}, skip={"lib/arm64-v8a/libmiru_chromium.so", "lib/arm64-v8a/libmiru_core.so"})
            write_synthetic_apk(c, overrides={"classes.dex": (b"different-dex", zipfile.ZIP_DEFLATED)})

            primary = MOD.verify_zip_structure(a, expected_abi="arm64-v8a", max_bytes=150_000_000)
            identical = MOD.compare_dex_payloads(primary["dex"], b)
            self.assertEqual(1, len(identical))
            with self.assertRaisesRegex(AssertionError, "DEX mismatch"):
                MOD.compare_dex_payloads(primary["dex"], c)

    def test_apksigner_v2_regex_matches_build_tools_35_output(self) -> None:
        sample = (
            "Verifies\n"
            "V2 Signer: certificate DN: C=US, O=Android, CN=Android Debug\n"
            "V2 Signer: certificate SHA-256 digest: 5aa1a00e59b8638298dbddcc5a61053ca245249136edb67199e0c9a3e4cb1f84\n"
        )
        dns = MOD.re.findall(r"certificate DN:\s*(.+)", sample)
        digests = MOD.re.findall(r"certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", sample)
        self.assertEqual(["C=US, O=Android, CN=Android Debug"], dns)
        self.assertEqual(["5aa1a00e59b8638298dbddcc5a61053ca245249136edb67199e0c9a3e4cb1f84"], digests)


if __name__ == "__main__":
    unittest.main()
