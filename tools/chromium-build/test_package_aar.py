# Copyright (c) 2026 Ringophilia and xiaomao
# SPDX-License-Identifier: MPL-2.0
"""Run with python -m unittest discover -s tools/chromium-build."""

import importlib.util
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("package_aar", HERE / "package-aar.py")
aar = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(aar)


class EnginePackagingTest(unittest.TestCase):
    def test_only_bridged_and_existing_public_resources_are_exported(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            for package, symbol in (("ui", "color.link"), ("content", "styleable.Input")):
                path = root / "app/src/main/java/org/chromium" / package / "R.java"
                path.parent.mkdir(parents=True)
                path.write_text(f"field = app.miru.chromium.engine.R.{symbol};", encoding="utf-8")
            symbols = b"int color other 1\nint[] styleable Input { 1 }\nint color internal 2\n"
            with self.assertRaisesRegex(ValueError, "missing Chromium resources"):
                aar.bridge_resources(root, symbols, b"")
            symbols = symbols + b"int color link 3\n"
            self.assertEqual(b"color link\nstring title\n", aar.bridge_resources(root, symbols, b"string title\n"))

    def test_scoped_r8_rules_survive(self):
        keep = b"-keep,allowaccessmodification class org.chromium.** { *; }\r\n"
        self.assertEqual(keep, aar.consumer_rules(b" -allowaccessmodification \r\n" + keep))

    def test_android_17_renderers_are_isolated_and_keep_legacy_services(self):
        app = ET.parse(HERE / "miru_engine/android/AndroidManifest.xml").find("application")
        android = "{http://schemas.android.com/apk/res/android}"
        services = {node.get(android + "name").split(".")[-1]: node for node in app.findall("service")}
        lib = "libmiru_chromium.so"
        self.assertEqual(lib, app.get(android + "zygotePreloadNativeLib"))
        for index in (0, 1):
            native = services[f"NativeOnlySandboxedProcessService{index}"]
            java = services[f"SandboxedProcessService{index}"]
            self.assertEqual("true", native.get(android + "nativeService"))
            self.assertEqual("true", native.get(android + "isolatedProcess"))
            self.assertEqual("false", native.get(android + "exported"))
            self.assertEqual(java.get(android + "process"), native.get(android + "process"))
            self.assertEqual(index == 0, native.get(android + "useAppZygote") == "true")
            props = {p.get(android + "name"): p.get(android + "value") for p in native.findall("property")}
            self.assertEqual(lib, props["android.app.PROPERTY_NATIVE_SERVICE_LIBRARY_NAME"])
            self.assertEqual("NativeChildProcessService_onCreate",
                             props["android.app.PROPERTY_NATIVE_SERVICE_FUNCTION_NAME"])
