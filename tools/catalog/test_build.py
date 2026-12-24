import gzip
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import build
import catalog
import manifest
import verify_pin
from grouping import gutenberg
from test_catalog import A, B, opf, sitemap


class BuildTest(unittest.TestCase):
    def setUp(self):
        self.data = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch("build.BUILD", self.data / "build"))
        self.enterContext(patch("build.ASSET", build.BUILD / "catalog.pb.gz"))
        self.snapshot = self.data / catalog.SNAPSHOT
        self.csv = self.data / "pg.csv.gz"
        self.output = build.ASSET
        with gzip.open(self.csv, "wt", encoding="utf-8-sig", newline="") as stream:
            stream.write('''Text#,Type,Language,Title,Authors,Subjects
10,Text,en,Wild Waves,"Marín, Alex; Doe, Jane",Sea; Adventure
2,Text,fr; en,"Wild
Waves","Marín, Alex; Doe, Jane",
1,Text,fr,Wild River,,
3,Audio,en,Wild Ocean,,
4,Text,en,The Book,Writer,
5,Text,en,Unknown,Anonymous,
6,Text,en,Unknown,Anonymous,
''')

    def test_all_editions_in_preference_order_and_repeatable_bytes(self):
        extra = """<dc:creator>Writer</dc:creator>
            <dc:source>https://www.gutenberg.org/ebooks/10</dc:source>"""
        books = [catalog.parse_book(s, opf(s, extra)) for s in [B, A]]
        unique = catalog.parse_book("x/solo", opf("x/solo", "<dc:creator>Other</dc:creator>"))
        catalog.write_records(self.snapshot, [*books, unique])
        stats = build.publish(self.snapshot, gutenberg(self.csv), self.output)
        first = self.output.read_bytes()
        self.assertEqual(stats, dict(csv_rows=7, gutenberg=5, standard_ebooks=3, editions=8,
                                     groups=5, multi_edition_groups=2, compressed_bytes=len(first)))
        entries = list(catalog.read_records(self.output, build.CatalogEntry))
        self.assertEqual(len(entries), 5)
        self.assertEqual(sum(len(e.editions) for e in entries), 8)
        mixed = next(e for e in entries if len(e.editions) == 3)
        self.assertEqual([b.id for b in mixed.editions[:2]], [books[1].id, books[0].id])
        self.assertEqual(mixed.editions[2].id, "pg-4")
        self.assertIn([unique.id], [[b.id for b in e.editions] for e in entries[:2]])
        self.assertEqual([[b.id for b in e.editions] for e in entries[2:]],
                         [["pg-5"], ["pg-6"], ["pg-10", "pg-2"]])
        pg = entries[-1].editions[0]
        self.assertEqual(pg.source.external_id, "10")
        self.assertEqual(list(pg.authors), ["Marín, Alex", "Doe, Jane"])
        self.assertEqual(list(pg.subjects), ["Sea", "Adventure"])
        self.assertFalse(pg.HasField("revision"))
        catalog.write_records(self.snapshot, [unique, *reversed(books)])
        build.publish(self.snapshot, gutenberg(self.csv), self.output)
        self.assertEqual(self.output.read_bytes(), first)

    def test_editions_are_non_increasing_by_score_before_tie_breaks(self):
        books = [catalog.parse_book(slug, opf(slug, "<dc:creator>Writer</dc:creator>")) for slug in (A, B)]
        books[0].quality, books[1].quality = 10, 20
        catalog.write_records(self.snapshot, books)
        inputs = gutenberg(self.csv)
        inputs[0][4].quality = 30
        build.publish(self.snapshot, inputs, self.output)
        entries = catalog.read_records(self.output, build.CatalogEntry)
        mixed = next(e for e in entries if len(e.editions) == 3)
        self.assertEqual([b.quality for b in mixed.editions], [30, 20, 10])

    def test_results_ordered_by_quality_folded_title_and_id(self):
        book = catalog.parse_book(A, opf(A))
        book.quality = 0
        catalog.write_records(self.snapshot, [book])
        inputs = gutenberg(self.csv)
        for n, title, score in [(2, "Zulu", 90), (4, "Éclair", 50), (5, "Zoo", 50),
                                (6, "ECLAIR", 50), (10, "Alpha", 1)]:
            inputs[0][n].title = title
            inputs[0][n].quality = score
        build.publish(self.snapshot, inputs, self.output)
        entries = catalog.read_records(self.output, build.CatalogEntry)
        self.assertEqual([e.editions[0].id for e in entries],
                         ["pg-2", "pg-4", "pg-6", "pg-5", "pg-10", book.id])

    def test_snapshot_must_match_every_standard_edition_including_metadata(self):
        a, b = [catalog.parse_book(slug, opf(slug)) for slug in (A, B)]
        catalog.write_records(self.snapshot, [a, b])
        build.publish(self.snapshot, gutenberg(self.csv), self.output)
        build.verify_snapshot(self.snapshot, self.output)
        catalog.write_records(self.snapshot, [a])
        with self.assertRaisesRegex(ValueError, "snapshot mismatch"):
            build.verify_snapshot(self.snapshot, self.output)
        build.publish(self.snapshot, gutenberg(self.csv), self.output)
        catalog.write_records(self.snapshot, [a, b])
        with self.assertRaisesRegex(ValueError, "Missing snapshot"):
            build.verify_snapshot(self.snapshot, self.output)
        a.quality += 1
        catalog.write_records(self.snapshot, [a])
        with patch("grouping.book_quality", return_value=99), patch("socket.socket", side_effect=AssertionError):
            build.verify_snapshot(self.snapshot, self.output)
        a.authors.append("Changed author")
        catalog.write_records(self.snapshot, [a])
        with self.assertRaisesRegex(ValueError, "snapshot mismatch"):
            build.verify_snapshot(self.snapshot, self.output)

    def test_manifest_only_rollback_selects_incompatible_asset(self):
        pin = self.data / "manifest.json"
        assets = {}
        for number, slug in enumerate((A, B), 1):
            catalog.write_records(self.snapshot, [catalog.parse_book(slug, opf(slug))])
            asset = self.data / f"{number}.gz"
            stats = build.publish(self.snapshot, gutenberg(self.csv), asset)
            metadata = manifest.create(f"2026.12.21.{number}", asset, stats)
            assets[metadata["sha256"]] = asset
            pin.write_text(json.dumps(metadata))
            verify_pin.verify(pin, self.snapshot, asset)
            if number == 1:
                old = pin.read_text()
        pin.write_text(old)
        with self.assertRaisesRegex(ValueError, "snapshot mismatch"):
            verify_pin.verify(pin, self.snapshot, assets[json.loads(pin.read_text())["sha256"]])

    def test_pair_rejects_installed_fields(self):
        for field in ("revision", "chapters"):
            book = catalog.parse_book(A, opf(A))
            catalog.write_records(self.snapshot, [book])
            if field == "revision":
                book.revision = ""
            else:
                book.chapters.add()
            catalog.write_records(self.output, [build.CatalogEntry(editions=[book])])
            with self.assertRaisesRegex(ValueError, "Installed content"):
                build.verify_snapshot(self.snapshot, self.output)
            catalog.write_records(self.snapshot, [book])
            with self.assertRaisesRegex(ValueError, "Installed content"):
                list(catalog.snapshot_books(self.snapshot))

    def test_pin_rejects_an_extra_gzip_member_even_with_matching_digest(self):
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        stats = build.publish(self.snapshot, gutenberg(self.csv), self.output)
        self.output.write_bytes(self.output.read_bytes() + gzip.compress(b""))
        pin = self.data / "manifest.json"
        pin.write_text(json.dumps(manifest.create("2026.12.21.1", self.output, stats)))
        with self.assertRaisesRegex(ValueError, "one complete gzip"):
            verify_pin.verify(pin, self.snapshot, self.output)

    def test_generation_rejects_incorrect_score_and_swapped_ties(self):
        pg, _ = gutenberg(self.csv)
        for groups, error in [([[pg[6]], [pg[5]]], "Result out of order"),
                              ([[pg[2], pg[10]]], "Edition out of order"),
                              ([[pg[4]]], "Incorrect quality")]:
            scores = {b.id: b.quality for group in groups for b in group}
            if error == "Incorrect quality":
                scores["pg-4"] += 1
            catalog.write_records(self.output, [build.CatalogEntry(editions=g) for g in groups])
            with self.assertRaisesRegex(ValueError, error):
                build.verify_generated(self.output, scores)

    def test_collision_keeps_previous_asset(self):
        self.output.parent.mkdir()
        self.output.write_bytes(b"previous")
        book = catalog.parse_book(A, opf(A))
        catalog.write_records(self.snapshot, [book, book])
        with self.assertRaisesRegex(ValueError, "duplicate"):
            build.publish(self.snapshot, gutenberg(self.csv), self.output)
        self.assertEqual(self.output.read_bytes(), b"previous")

    def test_clean_checkout_refresh_only_fetches_new_urls(self):
        first = catalog.parse_book(A, opf(A))
        catalog.write_records(self.snapshot, [first])
        with patch("catalog.urlopen", return_value=io.BytesIO(sitemap(A, B))), \
             patch("github.fetch", return_value=[(B, opf(B))]) as fetch:
            catalog.refresh(self.data / "empty", output=self.snapshot)
        fetch.assert_called_once_with([B])
        self.assertEqual(list(catalog.snapshot_books(self.snapshot)), [first, catalog.parse_book(B, opf(B))])

    def test_publisher_leaves_diagnostic_replay_intact(self):
        diagnostic = self.data / "diagnostic"
        with (patch("catalog.DATA", diagnostic), patch("build.PUBLISH_CACHE", self.data / "publish"),
              patch("build.SNAPSHOT", self.snapshot), patch("builtins.print"),
              patch("catalog.urlopen", return_value=io.BytesIO(sitemap(A))),
              patch("github.fetch", return_value=[(A, opf(A))])):
            catalog.refresh(diagnostic)
            before = (diagnostic / catalog.SNAPSHOT).read_bytes()
            self.snapshot.write_bytes(before)
            changed = opf(A, "<dc:creator>New</dc:creator>")
            with (patch("sys.argv", ["build.py", "--force", "--gutenberg", str(self.csv),
                                     "--output", str(self.output)]),
                  patch("catalog.urlopen", return_value=io.BytesIO(sitemap(A, B))),
                  patch("github.fetch", return_value=[(A, changed), (B, opf(B))]),
                  patch("build.urlopen", return_value=io.BytesIO(self.csv.read_bytes()))):
                build.main()
            self.assertEqual(list(catalog.snapshot_books(build.BUILD / catalog.SNAPSHOT))[0].authors[0], "New")
            self.assertEqual(self.snapshot.read_bytes(), before)
            catalog.refresh(diagnostic, offline=True)
            self.assertEqual((diagnostic / catalog.SNAPSHOT).read_bytes(), before)

    def test_failed_second_refresh_keeps_last_candidate(self):
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        args = ["build.py", "--gutenberg", str(self.csv)]
        with (patch("build.SNAPSHOT", self.snapshot), patch("build.PUBLISH_CACHE", self.data / "opf"),
              patch("builtins.print"), patch("catalog.urlopen", return_value=io.BytesIO(sitemap(A, B))),
              patch("github.fetch", return_value=[(B, opf(B))]),
              patch("build.urlopen", return_value=io.BytesIO(b"invalid feed"))):
            with patch("sys.argv", [*args, "--offline"]):
                build.main()
            previous = {p: p.read_bytes() for p in build.BUILD.iterdir()}
            with patch("sys.argv", args), self.assertRaises(gzip.BadGzipFile):
                build.main()
            self.assertEqual(previous, {p: p.read_bytes() for p in build.BUILD.iterdir()})

    def test_ci_download_and_offline_replay_without_opfs(self):
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        cache = self.data / "download.csv.gz"
        args = ["build.py", "--gutenberg", str(cache), "--output", str(self.output)]
        with (patch("build.SNAPSHOT", self.snapshot), patch("catalog.refresh") as refresh,
              patch("build.urlopen", return_value=io.BytesIO(self.csv.read_bytes())) as mirror,
              patch("builtins.print")):
            with patch("sys.argv", [*args, "--skip-se-refresh"]):
                build.main()
            first = self.output.read_bytes()
            pin = json.loads((build.BUILD / "manifest.json").read_text())
            self.assertEqual(pin["entries"], 5)
            self.assertEqual(pin["providers"], {"gutenberg": 5, "standardEbooks": 1})
            self.assertEqual(pin["compressedBytes"], len(first))
            entries = catalog.read_records(self.output, build.CatalogEntry)
            self.assertTrue(all(b.HasField("quality") for e in entries for b in e.editions))
            snapshot = list(catalog.snapshot_books(build.BUILD / catalog.SNAPSHOT))
            self.assertTrue(all(b.HasField("quality") for b in snapshot))
            with patch("sys.argv", [*args, "--offline"]):
                build.main()
            mirror.assert_called_once_with(build.MIRROR, timeout=60)
            refresh.assert_not_called()
            self.assertEqual(first, self.output.read_bytes())
            mirror.return_value = io.BytesIO(b"bad response")
            with patch("sys.argv", [*args, "--skip-se-refresh"]), self.assertRaises(gzip.BadGzipFile):
                build.main()
            self.assertEqual(cache.read_bytes(), self.csv.read_bytes())
            self.assertEqual(first, self.output.read_bytes())
