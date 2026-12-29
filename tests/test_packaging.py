import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
spec = importlib.util.spec_from_file_location("packaging_tool", ROOT / "tools/package_repositories.py")
packaging = importlib.util.module_from_spec(spec)
spec.loader.exec_module(packaging)


class PackagingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory()
        cls.output = Path(cls.temporary.name) / "delivery"
        cls.names = packaging.package("xore-stud", cls.output)

    @classmethod
    def tearDownClass(cls):
        cls.temporary.cleanup()

    def test_all_seven_repositories(self):
        self.assertEqual(7, len(self.names))
        self.assertTrue(all((self.output / name).is_dir() for name in self.names))

    def test_registry_points_to_actual_owner(self):
        entries = json.loads((self.output / "library-registry/sources.json").read_text())
        self.assertEqual(["xore-stud/lectures-chem", "xore-stud/lectures-bio", "xore-stud/lectures-mahp", "xore-stud/lectures-common"],
                         [entry["repository"] for entry in entries["sources"]])
        self.assertTrue((self.output / "library-registry/.github/workflows/catalog.yml").is_file())
        self.assertTrue((self.output / "library-registry/tools/build_catalog.py").is_file())

    def test_apk_channel_is_honestly_unpublished(self):
        manifest = json.loads((self.output / "library-updates/updates/stable.json").read_text())
        self.assertFalse(manifest["published"])
        self.assertNotIn("apk_url", manifest)

    def test_archives_preserve_hidden_workflows_and_wrapper(self):
        with zipfile.ZipFile(self.output / "archives/library-app.zip") as archive:
            names = archive.namelist()
            self.assertIn(".github/workflows/check.yml", names)
            self.assertIn("gradle/wrapper/gradle-wrapper.jar", names)
            self.assertNotIn("local.properties", names)
            self.assertFalse(any("build/" in name or name.endswith((".apk", ".jks", ".pyc")) for name in names))

    def test_refuses_to_overwrite_delivery(self):
        with self.assertRaises(FileExistsError): packaging.package("xore-stud", self.output)


if __name__ == "__main__":
    unittest.main()
