import base64
from datetime import date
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
        baseline = self.directory / "baseline.json"
        self.enterContext(patch.object(release, "PIN", baseline))
        baseline.write_text(json.dumps(dict(self.pin, sha256="a" * 64)))
        self.previous = []
        self.proposed = dict(self.pin, sha256="b" * 64)
        self.author = release.BOT
        self.paths = release.TRACKED
        _, self.hashes, self.fingerprint = release.verify(self.directory, False)
        self.writes = []
        self.refs = {}
        self.main = "tested"
        self.enterContext(patch("release.api", side_effect=self.fake_api))
        self.upload = self.enterContext(patch("release.subprocess.run"))

    def fake_api(self, path, method="GET", **body):
        if method != "GET":
            self.writes.append((path, body))
        if path.startswith("pulls?"):
            return self.previous
        if path.startswith("pulls/64/commits"):
            return [dict(sha="old", author=dict(login=self.author), commit=dict(verification=dict(verified=True)))]
        if path.startswith("pulls/64/files"):
            return [dict(filename=name, status="modified") for name in self.paths]
        if path.startswith("contents/"):
            return dict(content=base64.b64encode(json.dumps(self.proposed).encode()))
        if path == "pulls/64" and method == "GET":
            return dict(state="open", head=dict(sha="new"))
        if path.startswith("git/matching-refs/"):
            return self.refs.get(path, [])
        if path == "git/ref/heads/main":
            return {"object": {"sha": self.main}}
        if path == "releases/42/assets":
            return [dict(name=k, digest="sha256:" + v) for k, v in self.hashes.items()]
        if path == "releases":
            return dict(id=42, upload_url="https://uploads.github.com/test{?name,label}")
        if path in ("git/commits/tested", "git/commits/old"):
            return {"tree": {"sha": "base"}}
        return dict(sha="new", html_url="https://github.com/test")

    def setup_pr(self, state="open", merged=False):
        self.previous = [dict(user=dict(login=release.BOT), head=dict(sha="old", repo=dict(full_name=manifest.REPO)),
                              number=64, state=state, title="Promote catalog", body="Original release",
                              merged_at="date" if merged else None)]
        self.refs["git/matching-refs/heads/" + release.BRANCH] = [
            {"ref": "refs/heads/" + release.BRANCH, "object": {"sha": "old"}}]

    def publish(self, scheduled=False, expected=None):
        if expected is None:
            expected = release.fingerprint_state(release.proposal())
        release.publish(self.directory, "tested", "run", False, self.fingerprint, expected, scheduled)

    def test_publish_tested_files_then_open_pr_from_main(self):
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
        self.assertFalse(pr[1].get("draft", False))
        self.assertIn("Current main", pr[1]["body"])
        self.assertIn(self.pin["sha256"], pr[1]["body"])

    def test_similarly_named_branch_does_not_block_promotion(self):
        self.refs[f"git/matching-refs/heads/{release.BRANCH}"] = [
            {"ref": f"refs/heads/{release.BRANCH}-backup"}
        ]
        release.check_state("tested", None)

    def test_collision_or_existing_branch_stops_before_writing(self):
        day = "2026.12.21"
        tag = "catalog-" + day + ".1"
        self.assertEqual(release.next_version(day, {tag}), day + ".2")
        for ref in ["tags/" + tag, "heads/" + release.BRANCH]:
            self.refs = {"git/matching-refs/" + ref: [{"ref": "refs/" + ref, "object": {"sha": "other"}}]}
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
                release.check_baseline(dict(self.pin, **change), self.pin, True)

    def test_alternate_mondays_across_year_and_month(self):
        for day in ("2026-12-21", "2027-01-04", "2027-01-18", "2027-02-01"):
            self.assertTrue(release.due(date.fromisoformat(day)))
        for day in ("2026-12-28", "2027-01-11", "2027-01-25", "2027-02-08"):
            self.assertFalse(release.due(date.fromisoformat(day)))

    def test_append_superseding_commit_and_update_existing_pr(self):
        self.setup_pr()
        self.publish(scheduled=True)
        writes = dict(self.writes)
        self.assertEqual(writes["git/commits"]["parents"], ["old"])
        self.assertEqual(writes["git/refs/heads/" + release.BRANCH], dict(sha="new", force=False))
        self.assertIn("2026.12.21.1", writes["pulls/64"]["title"])
        self.assertIn("Current main", writes["pulls/64"]["body"])
        self.assertNotIn("pulls", writes)

    def test_unchanged_or_pending_digest_never_publishes(self):
        self.setup_pr()
        self.proposed = self.pin
        self.publish()
        self.previous = []
        self.refs = {}
        release.PIN.write_text(json.dumps(self.pin))
        self.publish()
        self.assertFalse(self.writes)

    def test_return_to_main_flags_obsolete_proposal_without_release(self):
        self.setup_pr()
        release.PIN.write_text(json.dumps(self.pin))
        self.publish()
        self.assertEqual([path for path, _ in self.writes], ["pulls/64"])
        self.assertIn("Obsolete", self.writes[0][1]["title"])
        self.assertIn("Original release", self.writes[0][1]["body"])

    def test_closed_digest_skipped_on_schedule_but_manual_can_retry(self):
        self.setup_pr("closed")
        self.proposed = self.pin
        self.publish(scheduled=True)
        self.assertFalse(self.writes)
        self.publish()
        self.assertEqual(dict(self.writes)["git/commits"]["parents"], ["tested"])
        self.assertIn("pulls", dict(self.writes))
        self.assertIn("--force-with-lease=refs/heads/automation/catalog-update:old", self.upload.call_args.args[0])

    def test_merged_branch_deleted_by_github_needs_no_cleanup(self):
        self.setup_pr("closed", merged=True)
        self.refs = {}
        self.publish(scheduled=True)
        self.assertEqual(self.upload.call_count, 3)
        self.assertIn("pulls", dict(self.writes))

    def test_human_commits_unexpected_files_and_branch_races_stop_writes(self):
        self.setup_pr()
        expected = release.fingerprint_state(release.proposal())
        self.author = "maintainer"
        with self.assertRaisesRegex(RuntimeError, "Unexpected"):
            self.publish(expected=expected)
        self.author = release.BOT
        self.paths = ["app/build.gradle.kts"]
        with self.assertRaisesRegex(RuntimeError, "Unexpected"):
            self.publish(expected=expected)
        self.paths = release.TRACKED
        self.setup_pr("closed")
        with self.assertRaisesRegex(RuntimeError, "changed during validation"):
            self.publish(expected=expected)
        self.refs["git/matching-refs/heads/" + release.BRANCH][0]["object"]["sha"] = "race"
        with self.assertRaisesRegex(RuntimeError, "head"):
            self.publish(expected=expected)
        self.assertFalse(self.writes)

    def test_proposal_changes_during_upload_stop_before_publishing(self):
        self.setup_pr()
        self.upload.side_effect = lambda *args, **kwargs: self.setup_pr("closed")
        with self.assertRaisesRegex(RuntimeError, "Promotion changed"):
            self.publish()
        self.assertEqual([path for path, _ in self.writes], ["releases"])
