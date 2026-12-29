import csv
import gzip
from pathlib import Path
import tempfile
import unittest

from google.protobuf.proto import serialize_length_prefixed

import analyze
import build
import catalog
from test_catalog import opf


class AnalysisTest(unittest.TestCase):
    def setUp(self):
        self.data = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (self.data / "opf").mkdir()
        self.csv = self.data / "pg.csv.gz"

    def report(self, editions, rows, creator="Jane Áusten", cover=None):
        with (self.data / catalog.SNAPSHOT).open("wb") as stream:
            for slug, ids in editions:
                extra = f"<dc:creator>{creator}</dc:creator>"
                extra += "<dc:source>https://gutenberg.net.au/ebooks/77</dc:source>"
                for number in ids:
                    extra += f"<dc:source>https://www.gutenberg.org/ebooks/{number}</dc:source>"
                raw = opf(slug, extra)
                if slug == cover:
                    raw = raw.replace(b"</package>", b'<manifest><item properties="cover-image"/></manifest></package>')
                (self.data / "opf" / (slug.replace("/", "_") + ".opf")).write_bytes(raw)
                serialize_length_prefixed(catalog.parse_book(slug, raw), stream)
        with gzip.open(self.csv, "wt", encoding="utf-8-sig", newline="") as stream:
            writer = csv.writer(stream)
            writer.writerow(["Text#", "Title", "Authors", "Type", "Language", "Subjects"])
            for number, title, author, *media in rows:
                writer.writerow([number, title, author, *(media or ["Text", "en"]), ""])
        return analyze.analyze(self.data, self.csv)

    def test_study_matches_generated_groups_and_edition_order(self):
        report = self.report([("j/b", []), ("j/a", [])], [
            (2, "The Book", "Austen, Jane"),
            (3, "Other", "Doe, Jo"),
            (4, "Other", "Doe, Jo"),
        ], cover="j/b")
        asset = self.data / "catalog.pb.gz"
        build.publish(self.data / catalog.SNAPSHOT, analyze.gutenberg(self.csv), asset)
        entries = catalog.read_records(asset, build.CatalogEntry, compressed=True)
        expected = [[analyze.edition(book)["id"] for book in entry.editions]
                    for entry in entries if len(entry.editions) > 1]
        actual = [[edition["id"] for edition in group["editions"]] for group in report["groups"]]
        self.assertEqual(actual, expected)
        self.assertEqual(actual[0][0], catalog.BASE + "j/b")

    def test_citations_and_groups_are_independent(self):
        report = self.report([("j/c", []), ("j/b", [2, 2]), ("j/a", [2, 3, 4, 99])], [
            (2, "THE\nBOOK!", "Austen, Jane, 1775-1817; Extra, Ed [Editor]", "Text", "fr; en"),
            (3, "The Book and Other Stories", "Austen, Jane"),
            (4, "The Book", "Austen, Jane", "Sound", "en"),
            (5, "The Book", "Austen, Jane", "Text", "de"),
            (10, "The Book", "Austen, Jane"),
        ])
        self.assertEqual(report["summary"], dict(
            gutenberg=3, standard_ebooks=3, zero=1, one=1, multiple=1, distinct_sources=4,
            shared_sources=1, matched=2, different=1, excluded=1, missing=1, uncited_matches=4,
            groups=1, mixed=1, pg_only=0, se_only=0, flagged_groups=0, before=6, after=2, flagged_reduction=0, unflagged_reduction=4))
        self.assertEqual(report["shared"], {2: [catalog.BASE + "j/b", catalog.BASE + "j/a"]})
        self.assertEqual(report["records"][0]["uncited_matches"], [2, 10])
        self.assertEqual(report["groups"][0]["preferred"], catalog.BASE + "j/a")

    def test_automatic_groups_keep_qualifiers_and_ignore_translator_credits(self):
        report = self.report([("j/a", [])], [
            (9, "Tales, Vol. 1", "Doe, Jo; One [Translator]"),
            (10, "Tales — Vol 1", "Doe, Jo; Two [Translator]"),
            (11, "Tales, Vol. 2", "Doe, Jo"),
            (12, "Tales, Vol. 1", "Doe, Jo; Smith, Ann"),
            (13, "Tales, Vol. 1", "Doe, Jo Jr."),
            (14, "Tales, Vol. 1", ""),
            (15, "Tales, Vol. 1", "Someone [Editor]"),
            (16, "Monthly, July 4", "Various"),
            (17, "Monthly, July 4", "Various"),
            (18, "The Book: a novel", "Austen, Jane"),
        ])
        group, = report["groups"]
        self.assertEqual(group["preferred"], "pg-10")
        self.assertEqual(group["flags"], ["collection", "translation", "volume"])
        self.assertEqual(report["summary"]["flagged_reduction"], 1)
        self.assertEqual(report["summary"]["after"], 10)

    def test_verified_expansions_normalize_gutenberg_credits(self):
        credit = "Fitzgerald, F. Scott (Francis Scott), 1896-1940"
        report = self.report([("f/book", [1])], [
            (1, "The Book", credit),
            (2, "The Book", "Fitzgerald, F. Scott (Francis Sean)"),
            (3, "The Book", "Fitzgerald, F. Scott (George Scott)"),
            (4, "The Book", "Fitzgerald, F. Scott (Francis John Scott)"),
            (5, "The Book", credit + "; Doe, Jo"),
            (6, "The Books", credit),
        ], creator="F. Scott Fitzgerald")
        group, = report["groups"]
        self.assertEqual(report["summary"]["matched"], 1)
        self.assertEqual([e["id"] for e in group["editions"]], [catalog.BASE + "f/book", "pg-1"])
        self.assertEqual(group["editions"][1]["authors"], ["F. Scott Fitzgerald"])

    def test_multiple_initials_and_distinct_middle_names(self):
        report = self.report([("w/book", [])], [
            (1, "The Book", "Wells, H. G. (Herbert George), 1866-1946"),
            (5047, "State of the Union Addresses", "Bush, George, 1924-2018"),
            (5049, "State of the Union Addresses", "Bush, George W. (George Walker), 1946-"),
        ], creator="H. G. Wells")
        group, = report["groups"]
        self.assertEqual(group["authors"], ("h g wells",))
        self.assertEqual(report["records"][0]["uncited_matches"], [1])

    def test_missing_opf_is_not_zero_citations(self):
        self.report([("j/a", [])], [(1, "Other", "")])
        (self.data / "opf/j_a.opf").unlink()
        with self.assertRaises(FileNotFoundError):
            analyze.analyze(self.data, self.csv)
