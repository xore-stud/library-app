import copy
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("builder", ROOT / "tools/build_catalog.py")
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)
scaffold_spec = importlib.util.spec_from_file_location("scaffold", ROOT / "tools/scaffold.py")
scaffold = importlib.util.module_from_spec(scaffold_spec)
scaffold_spec.loader.exec_module(scaffold)


class CatalogBuilderTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.registry = self.root / "registry"
        self.sources = self.root / "sources"
        self.source = self.sources / "chem"
        self.collection = self.source / "collections/hgs"
        self.pdf = self.collection / "lectures/lecture-0001.pdf"
        self.output = self.root / "site"
        self.entries = {"schema_version": 1, "sources": [
            {"id": "chem", "repository": "example/lectures-chem", "branch": "main", "enabled": True, "revision": "a" * 40}
        ]}
        self.direction = {"schema_version": 1, "id": "chemical-technology", "title": "Химическая технология", "order": 1,
                          "subjects": [{"id": "hgs", "title": "ХГС", "order": 1, "source_id": "chem", "collection_id": "hgs"}]}
        self.write(self.registry / "sources.json", self.entries)
        self.write(self.registry / "directions/chemical-technology/direction.json", self.direction)
        self.write(self.source / "source.json", {"schema_version": 1, "id": "chem", "title": "Химтех"})
        self.write(self.collection / "collection.json", {"schema_version": 1, "id": "hgs", "title": "ХГС", "lecture_titles": {"1": "Введение"}})
        self.pdf.parent.mkdir(parents=True)
        self.pdf.write_bytes(b"%PDF-1.4\n% Synthetic test fixture, not a lecture\n%%EOF\n")

    def write(self, path, data):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")

    def build(self):
        return builder.build(self.registry, self.sources, self.output, "https://example.github.io/library-registry")

    def test_valid_catalog_immutable_url_size_and_hash(self):
        catalog, pointer = self.build()
        lecture = catalog["collections"][0]["lectures"][0]
        self.assertEqual(lecture["number"], 1)
        self.assertEqual(lecture["size_bytes"], self.pdf.stat().st_size)
        self.assertEqual(lecture["sha256"], hashlib.sha256(self.pdf.read_bytes()).hexdigest())
        self.assertIn('/' + 'a' * 40 + '/', lecture["url"])
        payload = self.output / pointer["catalog_url"].rsplit('/', 1)[1]
        self.assertEqual(pointer["sha256"], hashlib.sha256(payload.read_bytes()).hexdigest())

    def test_rejects_bad_pdf_name(self):
        self.pdf.rename(self.pdf.with_name("Лекция 1.pdf"))
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_non_pdf_bytes(self):
        self.pdf.write_bytes(b"<html>download error</html>")
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_oversize(self):
        with self.pdf.open("wb") as handle: handle.truncate(builder.MAX_PDF + 1)
        with self.assertRaises(builder.CatalogError): self.build()

    def test_accepts_pdf_at_100_mib_limit(self):
        self.assertEqual(builder.MAX_PDF, 100 * 1024 * 1024)
        with self.pdf.open("r+b") as handle: handle.truncate(builder.MAX_PDF)
        catalog, _ = self.build()
        self.assertEqual(catalog["collections"][0]["lectures"][0]["size_bytes"], builder.MAX_PDF)

    def test_rejects_zero_number(self):
        self.pdf.rename(self.pdf.with_name("lecture-0000.pdf"))
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_symlink(self):
        self.pdf.unlink()
        self.pdf.symlink_to(self.root / "secret.pdf")
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_slug_traversal(self):
        self.entries["sources"][0]["id"] = "../outside"
        self.write(self.registry / "sources.json", self.entries)
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_duplicate_source(self):
        self.entries["sources"].append(copy.deepcopy(self.entries["sources"][0]))
        self.write(self.registry / "sources.json", self.entries)
        with self.assertRaises(builder.CatalogError): self.build()

    def test_fetch_validates_entire_registry_before_network(self):
        from unittest.mock import patch
        self.entries["sources"].append({**self.entries["sources"][0], "id": "broken", "enabled": "yes"})
        self.write(self.registry / "sources.json", self.entries)
        with patch.object(builder.subprocess, "run") as run:
            with self.assertRaises(builder.CatalogError): builder.fetch_sources(self.registry, self.sources)
            run.assert_not_called()

    def test_rejects_wrong_manifest_id(self):
        self.write(self.source / "source.json", {"schema_version": 1, "id": "other", "title": "Другое"})
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_mutable_revision(self):
        self.entries["sources"][0]["revision"] = "main"
        self.write(self.registry / "sources.json", self.entries)
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_dangling_subject(self):
        self.direction["subjects"][0]["collection_id"] = "missing"
        self.write(self.registry / "directions/chemical-technology/direction.json", self.direction)
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_duplicate_subject(self):
        self.direction["subjects"].append(copy.deepcopy(self.direction["subjects"][0]))
        self.write(self.registry / "directions/chemical-technology/direction.json", self.direction)
        with self.assertRaises(builder.CatalogError): self.build()

    def test_shared_collection_is_explicit(self):
        second = copy.deepcopy(self.direction)
        second.update(id="biotechnology", title="Биотехнология", order=2)
        self.write(self.registry / "directions/biotechnology/direction.json", second)
        catalog, _ = self.build()
        self.assertEqual(len(catalog["directions"]), 2)
        self.assertEqual(len(catalog["collections"]), 1)

    def test_rejects_metadata_for_missing_lecture(self):
        self.pdf.unlink()
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_unknown_metadata(self):
        self.write(self.collection / "collection.json", {"schema_version": 1, "id": "hgs", "title": "ХГС", "command": "echo unsafe"})
        with self.assertRaises(builder.CatalogError): self.build()

    def test_rejects_duplicate_json_keys(self):
        (self.collection / "collection.json").write_text('{"schema_version":1,"id":"hgs","id":"other","title":"X"}')
        with self.assertRaises(builder.CatalogError): self.build()

    def test_does_not_execute_source_code(self):
        (self.source / "run.sh").write_text("exit 0")
        with self.assertRaises(builder.CatalogError): self.build()

    def test_failure_keeps_published_pointer(self):
        self.build()
        before = (self.output / "version.json").read_bytes()
        self.pdf.write_bytes(b"not pdf")
        with self.assertRaises(builder.CatalogError): self.build()
        self.assertEqual(before, (self.output / "version.json").read_bytes())

    def test_rejects_http_base_url(self):
        with self.assertRaises(builder.CatalogError): builder.build(self.registry, self.sources, self.output, "http://example.com")

    def test_scaffold_initial_subjects(self):
        output = self.root / "repos"
        scaffold.create("example", output)
        entries = json.loads((output / "library-registry/sources.json").read_text())
        for entry in entries["sources"]:
            entry["revision"] = "a" * 40
        self.write(output / "library-registry/sources.json", entries)
        sources = self.root / "prepared"
        sources.mkdir()
        import shutil
        for entry in entries["sources"]:
            shutil.copytree(output / scaffold.REPOSITORIES[entry["id"]], sources / entry["id"])
        catalog, _ = builder.build(output / "library-registry", sources, self.output, "https://example.github.io/catalog")
        self.assertEqual([4, 3, 3], [len(d["subjects"]) for d in catalog["directions"]])
        self.assertEqual(0, sum(len(c["lectures"]) for c in catalog["collections"]))

    def test_scaffold_does_not_overwrite(self):
        with self.assertRaises(FileExistsError): scaffold.create("example", self.root)


if __name__ == "__main__":
    unittest.main()
