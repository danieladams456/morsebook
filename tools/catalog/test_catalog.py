import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import catalog
import github

A = "a-writer/a-book"
B = "b-writer/second-book/a-translator"


def sitemap(*slugs):
    pages = [catalog.BASE + "an-author", catalog.BASE + "an-author/draft"]
    for slug in slugs:
        pages.extend([catalog.BASE + slug, catalog.BASE + slug + "/text", catalog.BASE + slug + "/text/single-page"])
    entries = "".join(f"<url><loc>{page}</loc></url>" for page in pages)
    return f'<urlset xmlns="https://www.sitemaps.org/schemas/sitemap/0.9">{entries}</urlset>'.encode()


def opf(slug, extra=""):
    return f"""<package xmlns="http://www.idpf.org/2007/opf"
                   xmlns:dc="http://purl.org/dc/elements/1.1/">
        <metadata>
            <dc:identifier>{catalog.BASE}{slug}</dc:identifier>
            <dc:title>The   Book</dc:title>{extra}
        </metadata></package>""".encode()


class CatalogTest(unittest.TestCase):
    def test_cover_flag_requires_manifest_declaration(self):
        raw = opf(A).replace(b"</package>", b'<manifest><item properties="svg cover-image"/></manifest></package>')
        self.assertTrue(catalog.parse_book(A, raw).has_cover)
        self.assertFalse(catalog.parse_book(A, opf(A)).has_cover)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.data = Path(tmp.name)
        self.output = self.data / catalog.SNAPSHOT
        self.open = self.enterContext(patch("catalog.urlopen"))
        self.fetch = self.enterContext(patch("github.fetch"))
        self.fetch.side_effect = lambda batch: [(s, opf(s)) for s in batch]
        self.enterContext(patch("builtins.print"))

    def refresh(self, *slugs, **kwargs):
        self.open.return_value = io.BytesIO(sitemap(*slugs))
        catalog.refresh(self.data, **kwargs)

    def test_inconsistent_sitemap(self):
        incomplete = sitemap(A, B).replace(b"second-book/a-translator/text/single-page", b"missing")
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            catalog.listing(incomplete)

    def test_metadata(self):
        raw = opf(A, """<dc:title>Subtitle</dc:title>
            <dc:creator>A. Writer</dc:creator><dc:creator>B. Writer</dc:creator>
            <dc:subject>Fiction</dc:subject>
            <dc:source>https://www.gutenberg.org/ebooks/1</dc:source>
            <dc:source>https://www.gutenberg.org/ebooks/2</dc:source>""")
        book = catalog.parse_book(A, raw)
        self.assertEqual(book.title, "The Book")
        self.assertFalse(book.HasField("subtitle"))
        self.assertEqual(list(book.authors), ["A. Writer", "B. Writer"])
        self.assertEqual(list(book.subjects), ["Fiction"])
        self.assertRegex(book.id, r"^se-[0-9a-f]{32}$")
        self.assertEqual(book.id, catalog.edition_id(catalog.BASE + A))
        self.assertEqual(book.source.type, catalog.STANDARD_EBOOKS)
        self.assertEqual(book.source.external_id, A)

    def test_canonical_opf_title_and_subtitle(self):
        raw = f"""<package xmlns="http://www.idpf.org/2007/opf"
                       xmlns:dc="http://purl.org/dc/elements/1.1/">
            <metadata>
                <dc:identifier>{catalog.BASE}{A}</dc:identifier>
                <dc:title id="fulltitle">Frankenstein, or the Modern Prometheus</dc:title>
                <meta property="title-type" refines="#fulltitle">expanded</meta>
                <dc:title id="title">Frankenstein</dc:title>
                <meta property="title-type" refines="#title">main</meta>
                <dc:title id="subtitle">Or, the Modern Prometheus</dc:title>
                <meta property="title-type" refines="#subtitle">subtitle</meta>
            </metadata></package>""".encode()
        book = catalog.parse_book(A, raw)
        self.assertEqual(book.title, "Frankenstein")
        self.assertEqual(book.subtitle, "Or, the Modern Prometheus")

    def test_incremental_and_offline(self):
        self.refresh(B)
        self.refresh(B, A)
        self.fetch.assert_called_with([A])
        before = self.output.read_bytes()
        books = list(catalog.read_records(self.output))
        self.assertEqual([b.source.external_id for b in books], [A, B])
        self.assertFalse(books[0].authors)
        self.fetch.reset_mock()
        self.refresh(A, B)
        self.open.reset_mock()
        self.output.unlink()
        catalog.refresh(self.data, offline=True)
        self.assertEqual(self.output.read_bytes(), before)
        self.open.assert_not_called()
        self.fetch.assert_not_called()
        self.refresh(A, B, force=True)
        self.fetch.assert_called_once_with([A, B])

    def test_removal_guard_and_reuse(self):
        self.refresh(A, B)
        before = self.output.read_bytes()
        with self.assertRaisesRegex(ValueError, "allow-removals"):
            self.refresh(B)
        self.assertEqual(self.output.read_bytes(), before)
        self.refresh(B, allow_removals=True)
        self.assertEqual(len(list(catalog.read_records(self.output))), 1)
        self.fetch.reset_mock()
        self.refresh(A, B)
        self.fetch.assert_not_called()

    def test_reject_incomplete_refresh(self):
        self.refresh(A)
        before = self.output.read_bytes()
        for invalid in [(), (A, A)]:
            with self.assertRaises(ValueError):
                self.refresh(*invalid)
        for bad in (opf(A), opf(B).replace(b"The   Book", b" ")):
            self.fetch.side_effect = lambda batch: [(B, bad)]
            with self.assertRaises(ValueError):
                self.refresh(A, B)
        catalog.refresh(self.data, offline=True)
        self.assertEqual(self.output.read_bytes(), before)

    def test_missing_offline_input(self):
        self.refresh(A)
        before = self.output.read_bytes()
        next((self.data / "opf").glob("*.opf")).unlink()
        self.open.reset_mock()
        self.fetch.reset_mock()
        with self.assertRaisesRegex(ValueError, "Missing cached OPF"):
            catalog.refresh(self.data, offline=True)
        self.open.assert_not_called()
        self.fetch.assert_not_called()
        self.assertEqual(self.output.read_bytes(), before)

    def test_failed_sitemap_save_preserves_offline_replay(self):
        self.refresh(A)
        before = self.output.read_bytes()
        replace = catalog.os.replace

        def fail_manifest(src, dest):
            if dest == self.data / "sitemap.xml":
                raise OSError("manifest failed")
            replace(src, dest)

        with patch("catalog.os.replace", side_effect=fail_manifest):
            with self.assertRaisesRegex(OSError, "manifest failed"):
                self.refresh(A, B)
        self.assertEqual(self.output.read_bytes(), before)
        catalog.refresh(self.data, offline=True)
        self.assertEqual(self.output.read_bytes(), before)

    def test_failed_write_keeps_snapshot(self):
        self.refresh(A)
        before = self.output.read_bytes()
        with patch("catalog.serialize_length_prefixed", side_effect=OSError("disk full")):
            with self.assertRaisesRegex(OSError, "disk full"):
                self.refresh(A, B)
        self.assertEqual(self.output.read_bytes(), before)
        self.assertEqual((self.data / "sitemap.xml").read_bytes(), sitemap(A))

    def test_resume_after_failure(self):
        self.fetch.side_effect = [[(A, opf(A))], RuntimeError("offline")]
        with patch("catalog.time.sleep") as sleep, self.assertRaises(RuntimeError):
            self.refresh(A, B, batch_size=1)
        sleep.assert_called_once_with(5)
        self.assertFalse(self.output.exists())
        self.fetch.side_effect = None
        self.fetch.return_value = [(B, opf(B))]
        self.refresh(A, B)
        self.fetch.assert_called_with([B])

    def test_refresh_normalizes_legacy_url_snapshot_without_refetch(self):
        legacy = catalog.parse_book(A, opf(A))
        legacy.source.external_id = catalog.BASE + A
        snapshot = self.data / "tracked.pb"
        catalog.write_records(snapshot, [legacy])
        self.refresh(A, B, output=snapshot)
        self.fetch.assert_called_once_with([B])
        migrated = list(catalog.snapshot_books(snapshot))
        self.assertEqual([b.source.external_id for b in migrated], [A, B])
        self.assertEqual(migrated[0].id, legacy.id)


class GithubTest(unittest.TestCase):
    @patch("github.request")
    def test_quota_exhaustion(self, request):
        request.return_value = (200, {}, {"data": {
            "b0": {"object": {"text": "xml", "isTruncated": False}},
            "rateLimit": {"remaining": 0, "resetAt": "later"}}})
        stream = github.fetch([A])
        self.assertEqual(next(stream), (A, b"xml"))
        with self.assertRaisesRegex(RuntimeError, "Resume after later"):
            next(stream)

    @patch("github.time.sleep")
    @patch("github.request")
    def test_backoff(self, request, sleep):
        success = {"data": {"b0": {"object": {"text": "xml", "isTruncated": False}},
                            "rateLimit": {"remaining": 1}}}
        request.side_effect = [(429, {"retry-after": "75"}, {}),
                               (200, {}, {"errors": [{"type": "RATE_LIMITED", "message": "limited"}]}),
                               (200, {}, success)]
        self.assertEqual(list(github.fetch([A])), [(A, b"xml")])
        self.assertEqual([c.args[0] for c in sleep.call_args_list], [75, 120])

    @patch("github.time.time", return_value=100)
    @patch("github.time.sleep")
    @patch("github.request")
    def test_primary_reset(self, request, sleep, now):
        request.side_effect = [
            (403, {"x-ratelimit-remaining": "0", "x-ratelimit-reset": "500"}, {}),
            (401, {}, {"message": "unauthorized"}),
        ]
        with self.assertRaisesRegex(RuntimeError, "unauthorized"):
            list(github.fetch([A]))
        sleep.assert_called_once_with(401)

    @patch("github.request")
    def test_partial_response(self, request):
        request.return_value = (200, {}, {"data": {"b0": None}, "errors": [{"message": "missing"}]})
        with self.assertRaisesRegex(RuntimeError, "missing"):
            list(github.fetch([A]))
