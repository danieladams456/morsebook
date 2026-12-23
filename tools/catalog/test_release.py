import gzip
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import manifest
import release


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.asset = self.directory / "catalog.pb.gz"
        self.asset.write_bytes(gzip.compress(b"catalog"))
        (self.directory / "standardebooks.pb.gz").write_bytes(gzip.compress(b"snapshot"))
        self.pin = manifest.create("2026.12.21.1", self.asset,
                                   dict(groups=9000, editions=20000, gutenberg=10000, standard_ebooks=10000))
        (self.directory / "manifest.json").write_text(json.dumps(self.pin))
        _, self.hashes, self.fingerprint = release.verify(self.directory, False)
        self.writes = []
        self.refs = {}
        self.main = "tested"
        self.enterContext(patch("release.api", side_effect=self.fake_api))
        self.upload = self.enterContext(patch("release.subprocess.run"))

    def fake_api(self, path, method="GET", **body):
        if method != "GET":
            self.writes.append((path, body))
        if path.startswith("git/matching-refs/"):
            return self.refs.get(path, [])
        if path == "git/ref/heads/main":
            return {"object": {"sha": self.main}}
        if path == "releases/42/assets":
            return [dict(name=k, digest="sha256:" + v) for k, v in self.hashes.items()]
        if path == "releases":
            return dict(id=42, upload_url="https://uploads.github.com/test{?name,label}")
        if path == "git/commits/tested":
            return {"tree": {"sha": "base"}}
        return dict(sha="new", html_url="https://github.com/test")

    def publish(self):
        release.publish(self.directory, "tested", "run", False, self.fingerprint)

    def test_publish_tested_files_then_draft_from_main(self):
        self.publish()
        self.assertEqual(self.upload.call_count, 3)
        draft, tag, publication, *_, branch, pr = self.writes
        self.assertTrue(draft[1]["draft"])
        self.assertEqual(draft[1]["target_commitish"], "tested")
        self.assertEqual(tag, ("git/refs", dict(ref="refs/tags/catalog-2026.12.21.1", sha="tested")))
        self.assertEqual(publication, ("releases/42", dict(draft=False, make_latest="false")))
        tree = dict(self.writes)["git/trees"]
        self.assertEqual([e["path"] for e in tree["tree"]],
                         ["catalog/manifest.json", "tools/catalog/standardebooks.pb.gz"])
        self.assertEqual(branch[1]["ref"], "refs/heads/automation/catalog-update")
        self.assertTrue(pr[1]["draft"])
        self.assertIn(self.pin["sha256"], pr[1]["body"])

    def test_similarly_named_branch_does_not_block_promotion(self):
        self.refs[f"git/matching-refs/heads/{release.BRANCH}"] = [
            {"ref": f"refs/heads/{release.BRANCH}-backup"}
        ]
        release.check_main("tested")

    def test_collision_or_existing_branch_stops_before_writing(self):
        day = "2026.12.21"
        tag = "catalog-" + day + ".1"
        self.assertEqual(release.next_version(day, {tag}), day + ".2")
        for ref in ["tags/" + tag, "heads/" + release.BRANCH]:
            self.refs = {"git/matching-refs/" + ref: [{"ref": "refs/" + ref}]}
            with self.assertRaises(RuntimeError):
                self.publish()
        self.assertFalse(self.writes)

    def test_main_advances_during_upload(self):
        def advance(*args, **kwargs):
            self.main = "new-baseline"
        self.upload.side_effect = advance
        with self.assertRaisesRegex(RuntimeError, "main changed"):
            self.publish()
        self.assertEqual([path for path, _ in self.writes], ["releases"])

    def test_corrupt_transfer_stops_before_writing(self):
        (self.directory / "standardebooks.pb.gz").write_bytes(gzip.compress(b"changed"))
        with self.assertRaisesRegex(ValueError, "files changed"):
            self.publish()
        self.asset.write_bytes(b"corrupt")
        with self.assertRaisesRegex(ValueError, "differ"):
            self.publish()
        self.assertFalse(self.writes)

    def test_extra_gzip_member_rejected(self):
        path = self.directory / "standardebooks.pb.gz"
        path.write_bytes(path.read_bytes() * 2)
        with self.assertRaisesRegex(ValueError, "one complete gzip"):
            self.publish()
        self.assertFalse(self.writes)

    def test_upload_failure_leaves_draft(self):
        self.hashes.pop("manifest.json")
        with self.assertRaisesRegex(ValueError, "Draft assets"):
            self.publish()
        self.assertEqual([path for path, _ in self.writes], ["releases"])

    def test_provider_floor_and_override(self):
        with self.assertRaisesRegex(ValueError, "No catalog change"):
            release.check_baseline(self.pin, self.pin, True)
        for provider in self.pin["providers"]:
            def candidate(n):
                return dict(self.pin, sha256="a" * 64, editions=n + 10000,
                            providers={**self.pin["providers"], provider: n})
            release.check_baseline(candidate(9900), self.pin, False)
            with self.assertRaisesRegex(ValueError, provider):
                release.check_baseline(candidate(9899), self.pin, False)
            release.check_baseline(candidate(9899), self.pin, True)
            with self.assertRaises(ValueError):
                release.check_baseline(candidate(0), self.pin, True)

    def test_invalid_manifest_even_with_override(self):
        for change in [dict(url="https://example.org"), dict(schemaVersion=2), dict(sha256="bad"),
                       dict(entries=-1), dict(editions=1), dict(version="2026.02.30.1")]:
            with self.assertRaises(ValueError):
                release.check_baseline(dict(self.pin, **change), None, True)
