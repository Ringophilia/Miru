# Copyright (c) 2026 Ringophilia and xiaomao
# SPDX-License-Identifier: MPL-2.0
"""Check Android string resources for every locale advertised by the app."""
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
CONFIG = ROOT / "app/src/main/res/xml/locales_config.xml"
ANDROID_NAME = "{http://schemas.android.com/apk/res/android}name"
QUANTITIES = {"zero", "one", "two", "few", "many", "other"}
FORMAT = re.compile(r"%(?:(\d+)\$)?[-#+ 0,(<]*\d*(?:\.\d+)?([tT][a-zA-Z]|[bBhHsScCdoxXeEfgGaA%n])")


def values_directory(locale):
    if locale == "en":
        return "values"
    if "-" in locale:
        return "values-b+" + locale.replace("-", "+")
    return "values-" + {"id": "in"}.get(locale, locale)


def required_forms(locale):
    language = locale.split("-")[0]
    if language == "ar":
        return QUANTITIES
    if language in {"es", "fr", "it", "pt"}:
        return {"one", "many", "other"}
    if language == "ru":
        return {"one", "few", "many", "other"}
    if language in {"zh", "ja", "ko", "in", "id", "vi", "th"}:
        return {"other"}
    return {"one", "other"}


def arguments(text):
    """Compare Java Formatter arguments by position, independent of word order."""
    result = set()
    implicit = 0
    for match in FORMAT.finditer(text):
        index, conversion = match.groups()
        if conversion in {"%", "n"}:
            continue
        if index is None:
            implicit += 1
        result.add((int(index) if index else implicit, conversion))
    if result and "%" in FORMAT.sub("", text):
        raise AssertionError(f"Unescaped percent in formatted string: {text}")
    return result


def resources(directory):
    entries = {}
    for path in directory.glob("*.xml"):
        for element in ET.parse(path).getroot():
            if element.tag not in {"string", "plurals"} or element.get("translatable") == "false":
                continue
            key = element.tag, element.attrib["name"]
            if key in entries:
                raise AssertionError(f"{path}: duplicate {key}")
            forms = {}
            for item in [element] if element.tag == "string" else element.findall("item"):
                quantity = item.get("quantity") if element.tag == "plurals" else None
                text = "".join(item.itertext()).strip()
                if not text or quantity in forms or (element.tag == "plurals" and quantity not in QUANTITIES):
                    raise AssertionError(f"{path}: invalid or duplicate {key} ({quantity})")
                forms[quantity] = text
            entries[key] = forms
    return entries


class LocalizationTest(unittest.TestCase):
    def test_configured_locales_have_matching_resources(self):
        locales = [entry.attrib[ANDROID_NAME] for entry in ET.parse(CONFIG).findall("locale")]
        self.assertIn("en", locales)
        self.assertEqual(len(locales), len(set(locales)), "Duplicate locale in locales_config.xml")
        settings = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
        modules = re.findall(r'"(:[\w:-]+)"', settings)
        self.assertIn(":app", modules)
        for module in modules:
            res = ROOT.joinpath(*module[1:].split(":"), "src/main/res")
            default = resources(res / "values")
            if module == ":app":
                self.assertTrue(default)
            for locale in locales:
                with self.subTest(module=module, locale=locale):
                    localized = resources(res / values_directory(locale))
                    self.assertSetEqual(set(default), set(localized))
                    for key, forms in localized.items():
                        if key[0] == "plurals":
                            missing = required_forms(locale) - forms.keys()
                            self.assertFalse(missing, f"{key} missing quantities {missing}")
                        for quantity, text in forms.items():
                            original = default[key].get(quantity) or default[key]["other"]
                            expected = arguments(original)
                            actual = arguments(text)
                            # Arabic singular/dual and other fixed counts may spell out
                            # the number. All non-count arguments must still be present.
                            if quantity in {"zero", "one", "two"}:
                                counts = {arg for arg in expected if arg[1] == "d"}
                                if len(counts) == 1 and counts.isdisjoint(actual):
                                    expected -= counts
                            self.assertEqual(expected, actual, f"{key} ({quantity}): {text}")

    def test_formatter_handles_localized_percent_and_argument_order(self):
        self.assertEqual(arguments("%1$s %2$d%%"), arguments("%%%2$d %1$s"))
        self.assertEqual(arguments("%d"), arguments("%1$d"))
        self.assertEqual(arguments("%1$+d · %2$.1f"), {(1, "d"), (2, "f")})
        self.assertNotEqual(arguments("%1$s %2$d"), arguments("%1$d %2$s"))
        with self.assertRaises(AssertionError):
            arguments("%1$d%")


if __name__ == "__main__":
    unittest.main()
