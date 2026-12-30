import gzip
from http.client import HTTPResponse, IncompleteRead
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, call, patch

from PIL import Image

import artwork
import build
import catalog
import grouping
import manifest
import release
import verify_pin
from gutenberg import gutenberg
from test_catalog import A, B, opf, sitemap


class CoverDownloadTest(unittest.TestCase):
    @patch("artwork.MAX_COVER_BYTES", 8)
    @patch("artwork.urlopen")
    def test_download_reads_at_most_one_byte_past_limit(self, open_url):
        response = open_url.return_value.__enter__.return_value
        response.length = None
        response.read.side_effect = [b"12345678", b"123456789"]
        self.assertEqual(artwork.download(A), b"12345678")
        self.assertIsNone(artwork.download(B))
        self.assertEqual(response.read.call_args_list, [call(9), call(9)])

    @patch("artwork.time.sleep")
    @patch("artwork.urlopen")
    def test_retries_interrupted_reads(self, open_url, sleep):
        response = open_url.return_value.__enter__.return_value
        response.read.side_effect = [IncompleteRead(b"partial"), ConnectionResetError(), b"complete"]
        response.length = 0
        self.assertEqual(artwork.download(A), b"complete")
        self.assertEqual(open_url.call_count, 3)
        self.assertEqual(sleep.call_args_list, [call(1), call(2)])

    @patch("artwork.time.sleep")
    @patch("artwork.urlopen")
    def test_retries_short_bounded_read(self, open_url, sleep):
        def response(body):
            sock = Mock()
            sock.makefile.return_value = io.BytesIO(b"HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\n" + body)
            result = HTTPResponse(sock)
            result.begin()
            return result

        open_url.side_effect = [response(b"part"), response(b"complete")]
        self.assertEqual(artwork.download(A), b"complete")
        sleep.assert_called_once_with(1)

    @patch("artwork.time.sleep")
    @patch("artwork.urlopen")
    def test_stops_after_four_interrupted_reads(self, open_url, sleep):
        open_url.return_value.__enter__.return_value.read.side_effect = ConnectionResetError()
        with self.assertRaises(ConnectionResetError):
            artwork.download(A)
        self.assertEqual(open_url.call_count, 4)
        self.assertEqual(sleep.call_args_list, [call(1), call(2), call(4)])


class BuildTest(unittest.TestCase):
    def setUp(self):
        self.data = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.dict("os.environ", GITHUB_STEP_SUMMARY=str(self.data / "summary")))
        self.enterContext(patch("build.BUILD", self.data / "build"))
        self.enterContext(patch("build.ASSET", build.BUILD / "catalog.pb.gz"))
        self.download = self.enterContext(patch("artwork.download", return_value=None))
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

    def test_textless_thumbnail_cache_and_offline_publication(self):
        jpeg = io.BytesIO()
        Image.new("RGB", (200, 300), "orange").save(jpeg, "JPEG", exif=b"Exif\x00\x00private")
        self.download.return_value = jpeg.getvalue()
        cache = self.data / "covers"
        source = catalog.parse_book(A, opf(A))
        artwork.refresh([source], cache)
        encoded = source.cover_art.thumbnail_webp
        with Image.open(io.BytesIO(encoded)) as image:
            image.load()
            self.assertEqual((image.format, image.size), ("WEBP", (48, 72)))
            self.assertNotIn("exif", image.info)
            self.assertIn(b"VP8 ", encoded)
        # A restarted refresh reuses the JPEG. A clean checkout reuses the snapshot.
        retry = catalog.parse_book(A, opf(A))
        artwork.refresh([retry], cache)
        self.assertEqual(retry, source)
        catalog.write_records(self.snapshot, [source])
        artwork.refresh(list(catalog.snapshot_books(self.snapshot)), self.data / "empty")
        self.download.assert_called_once_with(A)
        build.publish(self.snapshot, gutenberg(self.csv), self.output)
        build.verify_snapshot(self.snapshot, self.output)
        books = [b for e in catalog.read_records(self.output, build.CatalogEntry, compressed=True) for b in e.editions]
        self.assertEqual([(b.id, b.cover_art.thumbnail_webp) for b in books if b.HasField("cover_art")],
                         [(source.id, encoded)])
        source.ClearField("cover_art")
        catalog.write_records(self.snapshot, [source])
        with self.assertRaisesRegex(ValueError, "snapshot mismatch"):
            build.verify_snapshot(self.snapshot, self.output)

    def test_oversized_cached_cover_only_skips_affected_edition(self):
        jpeg = io.BytesIO()
        Image.new("RGB", (96, 144)).save(jpeg, "JPEG")
        data = jpeg.getvalue()
        small_jpeg = io.BytesIO()
        Image.new("RGB", (16, 24)).save(small_jpeg, "JPEG")
        for limit, pixels in [(len(data) - 1, Image.MAX_IMAGE_PIXELS), (len(data), 1000)]:
            with self.subTest(limit=limit, pixels=pixels):
                large, small = [catalog.parse_book(slug, opf(slug)) for slug in (A, B)]
                path = self.data / (large.id + ".jpg")
                path.write_bytes(data)
                (self.data / (small.id + ".jpg")).write_bytes(small_jpeg.getvalue())
                with patch("artwork.MAX_COVER_BYTES", limit), patch.object(Image, "MAX_IMAGE_PIXELS", pixels):
                    artwork.refresh([large, small], self.data)
                self.assertFalse(path.exists())
                self.assertFalse(large.HasField("cover_art"))
                self.assertTrue(small.cover_art.thumbnail_webp)

    def test_unreadable_cover_evicts_corrupt_or_superseded_cache(self):
        jpeg = io.BytesIO()
        Image.new("RGB", (96, 144), "green").save(jpeg, "JPEG")
        for force in (False, True):
            with self.subTest(force=force):
                source = catalog.parse_book(A, opf(A))
                path = self.data / (source.id + ".jpg")
                path.write_bytes(jpeg.getvalue() if force else b"broken")
                if force:
                    source.cover_art.thumbnail_webp = artwork.thumbnail(jpeg.getvalue())
                self.download.return_value = b"broken"
                artwork.refresh([source], self.data, force=force)
                self.assertFalse(path.exists())
                self.assertFalse(source.HasField("cover_art"))
                self.download.reset_mock()
                self.download.return_value = jpeg.getvalue()
                artwork.refresh([source], self.data)
                self.download.assert_called_once_with(A)
                self.assertTrue(source.cover_art.thumbnail_webp)
                self.assertEqual(path.read_bytes(), jpeg.getvalue())

    def test_missing_or_corrupt_art_does_not_change_cover_score(self):
        for data in (None, b"broken"):
            source = catalog.parse_book(A, opf(A))
            source.has_cover = True
            self.download.return_value = data
            artwork.refresh([source], self.data / "covers")
            book = grouping.generate_groups([source])[0][0]
            self.assertFalse(book.HasField("cover_art"))
            self.assertEqual(book.quality, 60)

    def test_dry_run_framed_stream_and_removal_policy(self):
        books = [catalog.parse_book(slug, opf(slug)) for slug in (A, B)]
        catalog.write_records(self.snapshot, books)
        inputs = gutenberg(self.csv)
        baseline = self.data / "baseline.gz"
        stats = build.publish(self.snapshot, inputs, baseline)
        pin = self.data / "pin.json"
        pin.write_text(json.dumps(manifest.create("2026.12.21.1", baseline, stats)))
        snapshot = build.BUILD / catalog.SNAPSHOT
        build.BUILD.mkdir(exist_ok=True)

        def candidate():
            stats = build.publish(snapshot, inputs, self.output)
            (build.BUILD / "manifest.json").write_text(json.dumps(
                manifest.create("2026.12.21.2", self.output, stats)))

        with patch.object(release, "PIN", pin), patch.object(release, "TRACKED", (pin, self.snapshot)), \
                patch.object(release, "api") as api:
            snapshot.write_bytes(self.snapshot.read_bytes())
            candidate()
            self.output.write_bytes(gzip.compress(gzip.decompress(self.output.read_bytes()), mtime=1))
            (build.BUILD / "manifest.json").write_text(json.dumps(
                manifest.create("2026.12.21.2", self.output, stats)))
            self.assertFalse(release.validate_candidate(build.BUILD, baseline, False)[0])
            inputs[0][4].title = "Changed"
            candidate()
            self.assertTrue(release.validate_candidate(build.BUILD, baseline, False)[0])
            catalog.write_records(snapshot, books[:1])
            candidate()
            with self.assertRaisesRegex(ValueError, "Review catalog"):
                release.validate_candidate(build.BUILD, baseline, False)
            removal, = json.loads((build.BUILD / "removals.json").read_text())
            self.assertEqual(removal["id"], books[1].id)
            self.assertEqual(books[1].source.external_id, B)
            self.assertEqual(removal["source"], catalog.BASE + B)
            self.assertTrue(release.validate_candidate(build.BUILD, baseline, True)[0])
            snapshot.write_bytes(self.snapshot.read_bytes())
            with self.assertRaisesRegex(ValueError, "Missing snapshot"):
                release.validate_candidate(build.BUILD, baseline, True)
            for name in ("removals.json", "decision.json"):
                self.assertFalse((build.BUILD / name).exists())
            api.assert_not_called()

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
        entries = list(catalog.read_records(self.output, build.CatalogEntry, compressed=True))
        self.assertEqual(len(entries), 5)
        self.assertEqual(sum(len(e.editions) for e in entries), 8)
        mixed = next(e for e in entries if len(e.editions) == 3)
        self.assertEqual([b.id for b in mixed.editions[:2]], [books[1].id, books[0].id])
        self.assertEqual([b.source.external_id for b in mixed.editions[:2]], [A, B])
        self.assertEqual(mixed.editions[2].id, "pg-4")
        self.assertIn([unique.id], [[b.id for b in e.editions] for e in entries[:2]])
        self.assertEqual([[b.id for b in e.editions] for e in entries[2:]],
                         [["pg-5"], ["pg-6"], ["pg-10", "pg-2"]])
        pg = entries[-1].editions[0]
        self.assertEqual(pg.source.external_id, "10")
        self.assertEqual(list(pg.authors), ["Alex Marín", "Jane Doe"])
        self.assertEqual(list(pg.subjects), ["Sea", "Adventure"])
        self.assertFalse(pg.HasField("revision"))
        self.assertFalse(pg.HasField("subtitle"))
        catalog.write_records(self.snapshot, [unique, *reversed(books)])
        build.publish(self.snapshot, gutenberg(self.csv), self.output)
        self.assertEqual(self.output.read_bytes(), first)

    def test_subtitles_propagate_and_are_verified_against_snapshot(self):
        se = catalog.parse_book(A, opf(A))
        se.subtitle = "A Canonical Subtitle"
        catalog.write_records(self.snapshot, [se])
        with gzip.open(self.csv, "wt", encoding="utf-8-sig", newline="") as stream:
            stream.write('Text#,Type,Language,Title,Authors,Subjects\n'
                         '84,Text,en,"Frankenstein; or, The modern Prometheus","Shelley, Mary, 1797-1851",Horror\n')
        build.publish(self.snapshot, gutenberg(self.csv), self.output)
        build.verify_snapshot(self.snapshot, self.output)
        by_id = {b.id: b for e in catalog.read_records(self.output, build.CatalogEntry, compressed=True)
                 for b in e.editions}
        self.assertEqual(by_id[se.id].subtitle, "A Canonical Subtitle")
        self.assertEqual(by_id["pg-84"].title, "Frankenstein")
        self.assertEqual(by_id["pg-84"].subtitle, "Or, The modern Prometheus")
        self.assertEqual(list(by_id["pg-84"].authors), ["Mary Shelley"])
        se.subtitle = "Changed Subtitle"
        catalog.write_records(self.snapshot, [se])
        with self.assertRaisesRegex(ValueError, "snapshot mismatch"):
            build.verify_snapshot(self.snapshot, self.output)

    def test_editions_are_non_increasing_by_score_before_tie_breaks(self):
        books = [catalog.parse_book(slug, opf(slug, "<dc:creator>Writer</dc:creator>")) for slug in (A, B)]
        books[1].has_cover = True
        catalog.write_records(self.snapshot, books)
        inputs = gutenberg(self.csv)
        baseline = self.snapshot.read_bytes()
        build.publish(self.snapshot, inputs, self.output)
        entries = catalog.read_records(self.output, build.CatalogEntry, compressed=True)
        mixed = next(e for e in entries if len(e.editions) == 3)
        self.assertEqual([b.quality for b in mixed.editions], [60, 40, 40])
        with patch("grouping.book_quality", side_effect=lambda *, has_cover: 10 if has_cover else 90):
            build.publish(self.snapshot, inputs, self.output)
        entries = catalog.read_records(self.output, build.CatalogEntry, compressed=True)
        mixed = next(e for e in entries if len(e.editions) == 3)
        self.assertEqual([b.id for b in mixed.editions], [books[0].id, "pg-4", books[1].id])
        self.assertEqual([b.quality for b in mixed.editions], [90, 90, 10])
        self.assertEqual(self.snapshot.read_bytes(), baseline)

    def test_results_ordered_by_quality_folded_title_and_id(self):
        book = catalog.parse_book(A, opf(A))
        book.has_cover = True
        catalog.write_records(self.snapshot, [book])
        inputs = gutenberg(self.csv)
        for n, title in [(2, "Zulu"), (4, "Éclair"), (5, "Zoo"), (6, "ECLAIR"), (10, "Alpha")]:
            inputs[0][n].title = title
        build.publish(self.snapshot, inputs, self.output)
        entries = catalog.read_records(self.output, build.CatalogEntry, compressed=True)
        self.assertEqual([e.editions[0].id for e in entries],
                         [book.id, "pg-10", "pg-4", "pg-6", "pg-5", "pg-2"])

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
            source = catalog.parse_book(A, opf(A))
            catalog.write_records(self.snapshot, [source])
            build.publish(self.snapshot, gutenberg(self.csv), self.output)
            entries = catalog.read_records(self.output, build.CatalogEntry, compressed=True)
            book = next(b for entry in entries for b in entry.editions if b.id == source.id)
            if field == "revision":
                book.revision = ""
            else:
                book.chapters.add()
            catalog.write_records(self.output, [build.CatalogEntry(editions=[book])], compressed=True)
            with self.assertRaisesRegex(ValueError, "Installed content"):
                build.verify_snapshot(self.snapshot, self.output)
            catalog.write_records(self.snapshot, [book])
            with self.assertRaisesRegex(ValueError, "Invalid source fields"):
                list(catalog.snapshot_books(self.snapshot))

    def test_snapshot_requires_explicit_cover_flag(self):
        source = catalog.parse_book(A, opf(A))
        source.ClearField("has_cover")
        catalog.write_records(self.snapshot, [source])
        with self.assertRaisesRegex(ValueError, "missing cover flag"):
            list(catalog.snapshot_books(self.snapshot))

    def test_offline_uses_baseline_or_explicit_snapshot_and_clears_stale_candidates(self):
        explicit = self.data / "explicit.pb"
        custom = self.data / "custom.pb.gz"
        candidates = [self.output, build.BUILD / catalog.SNAPSHOT, build.BUILD / "manifest.json"]
        build.BUILD.mkdir()
        args = ["build.py", "--offline", "--gutenberg", str(self.csv)]
        with patch("build.SNAPSHOT", self.snapshot), patch("builtins.print"):
            for slug, source, output in [(A, self.snapshot, self.output), (B, explicit, custom)]:
                book = catalog.parse_book(slug, opf(slug))
                catalog.write_records(source, [book])
                baseline = source.read_bytes()
                for candidate in candidates:
                    candidate.write_bytes(b"stale")
                options = [] if source == self.snapshot else ["--snapshot", str(source), "--output", str(output)]
                with patch("sys.argv", [*args, *options]):
                    build.main()
                build.verify_snapshot(source, output)
                self.assertEqual(source.read_bytes(), baseline)
                if output == custom:
                    self.assertFalse(any(path.exists() for path in candidates))

    def test_rejects_output_overwriting_baseline_or_feed(self):
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        for path in (self.snapshot, self.csv):
            before = path.read_bytes()
            args = ["build.py", "--offline", "--gutenberg", str(self.csv), "--output", str(path)]
            with (patch("build.SNAPSHOT", self.snapshot), patch("sys.argv", args),
                  patch("sys.stderr", io.StringIO()), self.assertRaises(SystemExit)):
                build.main()
            self.assertEqual(path.read_bytes(), before)

    def test_symlinked_build_rejects_canonical_snapshot_collision(self):
        target = self.data / "real-build"
        target.mkdir()
        build.BUILD.symlink_to(target, target_is_directory=True)
        source = target / catalog.SNAPSHOT
        catalog.write_records(source, [catalog.parse_book(A, opf(A))])
        before = source.read_bytes()
        self.output.write_bytes(b"previous")
        args = ["build.py", "--offline", "--gutenberg", str(self.csv), "--snapshot", str(source)]
        with (patch("sys.argv", args), patch("sys.stderr", io.StringIO()),
              self.assertRaises(SystemExit)):
            build.main()
        self.assertEqual(source.read_bytes(), before)
        self.assertEqual(self.output.read_bytes(), b"previous")

    def test_default_publication_through_symlinked_build_directory(self):
        target = self.data / "real-build"
        target.mkdir()
        build.BUILD.symlink_to(target, target_is_directory=True)
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        args = ["build.py", "--offline", "--gutenberg", str(self.csv)]
        with (patch("build.SNAPSHOT", self.snapshot), patch("sys.argv", args),
              patch("builtins.print")):
            build.main()
        asset = target / self.output.name
        build.verify_snapshot(target / catalog.SNAPSHOT, asset)
        pin = json.loads((target / "manifest.json").read_text())
        self.assertEqual(pin["compressedBytes"], asset.stat().st_size)

    def test_aliased_publish_cache_protects_cached_files(self):
        cache = self.data / "cache"
        cache.mkdir()
        alias = self.data / "alias"
        alias.symlink_to(cache, target_is_directory=True)
        cached = cache / "cached.opf"
        cached.write_bytes(b"cached")
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        args = ["build.py", "--offline", "--gutenberg", str(self.csv), "--output", str(cached)]
        with (patch("build.PUBLISH_CACHE", alias), patch("build.SNAPSHOT", self.snapshot),
              patch("sys.argv", args), patch("sys.stderr", io.StringIO()),
              self.assertRaises(SystemExit)):
            build.main()
        self.assertEqual(cached.read_bytes(), b"cached")

    def test_custom_export_survives_missing_snapshot_and_failed_generation(self):
        custom = self.data / "export.pb.gz"
        custom.write_bytes(b"previous")
        args = ["build.py", "--offline", "--gutenberg", str(self.csv), "--output", str(custom)]
        with patch("build.SNAPSHOT", self.snapshot), patch("sys.argv", args):
            with self.assertRaises(FileNotFoundError):
                build.main()
            self.assertEqual(custom.read_bytes(), b"previous")
            catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
            with (patch("build.publish", side_effect=OSError("disk full")),
                  self.assertRaisesRegex(OSError, "disk full")):
                build.main()
            self.assertEqual(custom.read_bytes(), b"previous")

    def test_failed_asset_replace_discards_already_written_candidates(self):
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        baseline = self.snapshot.read_bytes()
        cached = self.csv.read_bytes()
        args = ["build.py", "--offline", "--gutenberg", str(self.csv)]
        replace = Path.replace

        def fail_asset(path, target):
            if target == self.output:
                raise OSError("asset replacement failed")
            return replace(path, target)

        with (patch("build.SNAPSHOT", self.snapshot), patch("sys.argv", args),
              patch.object(Path, "replace", fail_asset),
              self.assertRaisesRegex(OSError, "asset replacement failed")):
            build.main()
        self.assertFalse(any(build.BUILD.glob("*")))
        self.assertEqual(self.snapshot.read_bytes(), baseline)
        self.assertEqual(self.csv.read_bytes(), cached)

    def test_pin_rejects_an_extra_gzip_member_even_with_matching_digest(self):
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        stats = build.publish(self.snapshot, gutenberg(self.csv), self.output)
        self.output.write_bytes(self.output.read_bytes() + gzip.compress(b""))
        pin = self.data / "manifest.json"
        pin.write_text(json.dumps(manifest.create("2026.12.21.1", self.output, stats)))
        with self.assertRaisesRegex(ValueError, "one complete gzip"):
            verify_pin.verify(pin, self.snapshot, self.output)

    def test_generation_rejects_incorrect_score_and_swapped_ties(self):
        sources, _ = gutenberg(self.csv)
        pg = {int(b.source.external_id): b for group in grouping.generate_groups(sources.values())
              for b in group}
        for groups, error in [([[pg[6]], [pg[5]]], "Result out of order"),
                              ([[pg[2], pg[10]]], "Edition out of order"),
                              ([[pg[4]]], "Incorrect quality")]:
            scores = {b.id: b.quality for group in groups for b in group}
            if error == "Incorrect quality":
                scores["pg-4"] += 1
            catalog.write_records(self.output, [build.CatalogEntry(editions=g) for g in groups], compressed=True)
            with self.assertRaisesRegex(ValueError, error):
                build.verify_generated(self.output, scores)

    def test_duplicate_input_rejected(self):
        book = catalog.parse_book(A, opf(A))
        catalog.write_records(self.snapshot, [book, book])
        with self.assertRaisesRegex(ValueError, "duplicate"):
            build.publish(self.snapshot, gutenberg(self.csv), self.output)
        self.assertFalse(self.output.exists())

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
            with (patch("sys.argv", ["build.py", "--force-se-refresh", "--gutenberg", str(self.csv),
                                     "--output", str(self.output)]),
                  patch("catalog.urlopen", return_value=io.BytesIO(sitemap(A, B))),
                  patch("github.fetch", return_value=[(A, changed), (B, opf(B))]),
                  patch("build.urlopen", return_value=io.BytesIO(self.csv.read_bytes()))):
                build.main()
            self.assertEqual(list(catalog.snapshot_books(build.BUILD / catalog.SNAPSHOT))[0].authors[0], "New")
            self.assertEqual(self.snapshot.read_bytes(), before)
            catalog.refresh(diagnostic, offline=True)
            self.assertEqual((diagnostic / catalog.SNAPSHOT).read_bytes(), before)

    def test_failed_second_refresh_discards_candidates(self):
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        args = ["build.py", "--gutenberg", str(self.csv)]
        with (patch("build.SNAPSHOT", self.snapshot), patch("build.PUBLISH_CACHE", self.data / "opf"),
              patch("builtins.print"), patch("catalog.urlopen", return_value=io.BytesIO(sitemap(A, B))),
              patch("github.fetch", return_value=[(B, opf(B))]),
              patch("build.urlopen", return_value=io.BytesIO(b"invalid feed"))):
            with patch("sys.argv", [*args, "--offline"]):
                build.main()
            baseline = self.snapshot.read_bytes()
            with patch("sys.argv", args), self.assertRaises(gzip.BadGzipFile):
                build.main()
            self.assertFalse(any(build.BUILD.glob("*")))
            self.assertEqual(self.snapshot.read_bytes(), baseline)
            self.assertTrue(any((self.data / "opf").rglob("*.opf")))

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
            entries = catalog.read_records(self.output, build.CatalogEntry, compressed=True)
            self.assertTrue(all(b.HasField("quality") for e in entries for b in e.editions))
            snapshot = list(catalog.snapshot_books(build.BUILD / catalog.SNAPSHOT))
            self.assertTrue(all(b.HasField("has_cover") for b in snapshot))
            with patch("sys.argv", [*args, "--offline"]):
                build.main()
            mirror.assert_called_once_with(build.MIRROR, timeout=60)
            refresh.assert_not_called()
            self.assertEqual(first, self.output.read_bytes())
            mirror.return_value = io.BytesIO(b"bad response")
            with patch("sys.argv", [*args, "--skip-se-refresh"]), self.assertRaises(gzip.BadGzipFile):
                build.main()
            self.assertEqual(cache.read_bytes(), self.csv.read_bytes())
            self.assertFalse(self.output.exists())

    def test_partial_write_discards_candidates_and_preserves_inputs(self):
        catalog.write_records(self.snapshot, [catalog.parse_book(A, opf(A))])
        baseline = self.snapshot.read_bytes()
        cached = self.csv.read_bytes()
        args = ["build.py", "--offline", "--gutenberg", str(self.csv)]

        def fail_write(path, records, **kwargs):
            path.write_bytes(b"partial")
            raise OSError("disk full")

        with (patch("build.SNAPSHOT", self.snapshot), patch("sys.argv", args),
              patch("catalog.write_records", side_effect=fail_write),
              self.assertRaisesRegex(OSError, "disk full")):
            build.main()
        self.assertFalse(any(build.BUILD.glob("*")))
        self.assertEqual(self.snapshot.read_bytes(), baseline)
        self.assertEqual(self.csv.read_bytes(), cached)
