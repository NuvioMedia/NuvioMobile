"""Build 19: validate localized resources without assuming all languages are fully translated."""
import collections
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
BASE = ROOT / "composeApp/src/commonMain/composeResources"
LOCALE_XML = ROOT / "composeApp/src/androidMain/res/xml/locale_config.xml"
APP_LANGUAGE = ROOT / "composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/AppLanguage.kt"
ANDROID = "{http://schemas.android.com/apk/res/android}"
FORMAT = re.compile(r"%(?:\d+\$[-#+ 0,(]*|[-#+0(]*)\d*(?:\.\d+)?[sdfcxX]")


def arguments(text):
    return collections.Counter(m.group(0) for m in FORMAT.finditer(text.replace("%%", "")))


def load(folder):
    resources = {}
    seen = set()
    for path in sorted(folder.glob("*.xml")):
        for node in ET.parse(path).getroot():
            if node.tag not in {"string", "plurals", "string-array"}:
                continue
            name = node.attrib["name"]
            identity = (node.tag, name)
            if identity in seen:
                raise AssertionError(f"{folder.name}: duplicate {node.tag} {name}")
            seen.add(identity)
            if node.tag == "string":
                resources[identity] = "".join(node.itertext())
            elif node.tag == "plurals":
                quantities = set()
                for item in node:
                    quantity = item.attrib["quantity"]
                    if quantity in quantities:
                        raise AssertionError(f"{folder.name}: duplicate plural {name}/{quantity}")
                    quantities.add(quantity)
                    resources[("plurals", name, quantity)] = "".join(item.itertext())
            else:
                for index, item in enumerate(node):
                    resources[("string-array", name, index)] = "".join(item.itertext())
    return resources


class AllLocaleResources(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.resources = {folder.name: load(folder) for folder in sorted(BASE.glob("values*"))
                         if folder.is_dir()}
        cls.english = cls.resources["values"]

    def test_system_locale_list_matches_in_app_languages_and_resources(self):
        declared = [node.attrib[ANDROID + "name"] for node in ET.parse(LOCALE_XML).getroot()]
        codes = set(re.findall(r'^\s*[A-Z_]+\("([^"]+)",\s*Res\.string\.', APP_LANGUAGE.read_text(encoding="utf-8"), re.M))
        codes.discard("device")
        self.assertEqual(len(declared), len(set(declared)), "duplicate Android locale")
        self.assertEqual(codes, set(declared))
        qualifiers = {"values-pt-rBR": "pt-BR", "values-b+zh+Hant": "zh-Hant"}
        folders = {qualifiers.get(name, name.removeprefix("values-"))
                   for name in self.resources if name != "values"}
        folders.discard("in")  # legacy Android/Java Indonesian alias
        folders.discard("iw")  # legacy Android/Java Hebrew alias (Nuvio 1.1.0-beta.7)
        self.assertEqual(codes - {"en"}, folders)

    def test_indonesian_alias_matches_canonical(self):
        self.assertEqual(self.resources["values-id"], self.resources["values-in"])

    def test_hebrew_alias_matches_canonical(self):
        self.assertEqual(self.resources["values-he"], self.resources["values-iw"])

    def test_all_translated_format_arguments(self):
        errors = []
        for folder, resources in self.resources.items():
            if folder == "values":
                continue
            for key, translated in resources.items():
                reference = self.english.get(key)
                if reference is None and key[0] == "plurals":
                    reference = self.english.get(("plurals", key[1], "other"))
                if reference is None:
                    # Check format safety only for keys with a reference; platform-specific
                    # resources are separately checked by resource compilation.
                    continue
                actual, expected = arguments(translated), arguments(reference)
                # Some languages express zero/one/two in words instead of showing a count.
                # Do not waive any nonempty, mistyped, or extra argument.
                if key[0] == "plurals" and key[2] in {"zero", "one", "two"} and not actual:
                    if not expected or all(re.fullmatch(r"%(?:1\$)?d", token) for token in expected):
                        continue
                if actual != expected:
                    errors.append(f"{folder} {key}: {dict(actual)} != {dict(expected)}")
        self.assertFalse(errors, "\n" + "\n".join(errors))

    def test_detector_rejects_lost_and_wrong_arguments(self):
        self.assertNotEqual(arguments("%1$s"), arguments("%1$s %2$d"))
        self.assertNotEqual(arguments("%1$d"), arguments("%1$s"))
        self.assertEqual(arguments("100%% %1$s"), arguments("%1$s"))
        self.assertFalse(arguments("100%, additional support"))
        self.assertFalse(arguments("100% dodatkowe wsparcie"))
        self.assertEqual(arguments("%1$,d"), collections.Counter({"%1$,d": 1}))


if __name__ == "__main__":
    unittest.main()
