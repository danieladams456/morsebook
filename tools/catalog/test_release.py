import subprocess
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
        self.ahead = 1
        self.pr_queries = []
        self.author = release.BOT
        self.paths = release.TRACKED
        _, self.hashes, self.fingerprint = release.verify(self.directory, False)
        self.writes = []
        self.refs = {}
        self.main = "tested"
        self.enterContext(patch("release.api", side_effect=self.fake_api))
        self.command = self.enterContext(patch("release.subprocess.run"))

    def fake_api(self, path, method="GET", **body):
        if method != "GET":
            self.writes.append((path, body))
        if path.startswith("pulls?"):
            self.pr_queries.append(path)
            return self.previous
        if path == "commits/old":
            return dict(author=dict(login=self.author), commit=dict(verification=dict(verified=True)),
                        parents=[dict(sha="base")], files=[dict(filename=name, status="modified") for name in self.paths])
        if path == "compare/tested...old":
            return dict(ahead_by=self.ahead)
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

    def setup_branch(self):
        self.refs["git/matching-refs/heads/" + release.BRANCH] = [
            {"ref": "refs/heads/" + release.BRANCH, "object": {"sha": "old"}}]

    def publish(self):
        release.publish(self.directory, "tested", "run", False, self.fingerprint)

    def test_publish_tested_files_then_open_pr_from_main(self):
        self.publish()
        self.assertEqual(self.command.call_count, 5)
        draft, tag, publication, *_, pr = self.writes
        self.assertTrue(draft[1]["draft"])
        self.assertEqual(draft[1]["target_commitish"], "tested")
        self.assertEqual(tag, ("git/refs", dict(ref="refs/tags/catalog-2026.12.21.1", sha="tested")))
        self.assertEqual(publication, ("releases/42", dict(draft=False, make_latest="false")))
        tree = dict(self.writes)["git/trees"]
        self.assertEqual([e["path"] for e in tree["tree"]],
                         ["catalog/manifest.json", "tools/catalog/standardebooks.pb.gz"])
        self.assertIn("--force-with-lease=refs/heads/automation/catalog-update:", self.command.call_args.args[0])
        self.assertEqual(pr[1]["head"], release.BRANCH)
        self.assertFalse(pr[1].get("draft", False))
        self.assertIn("Current main", pr[1]["body"])
        self.assertIn(self.pin["sha256"], pr[1]["body"])

    def test_similarly_named_branch_does_not_block_promotion(self):
        self.refs[f"git/matching-refs/heads/{release.BRANCH}"] = [
            {"ref": f"refs/heads/{release.BRANCH}-backup"}
        ]
        self.assertIsNone(release.promotion_head("tested"))

    def test_tag_collision_stops_before_writing(self):
        day = "2026.12.21"
        tag = "catalog-" + day + ".1"
        self.assertEqual(release.next_version(day, {tag}), day + ".2")
        self.refs["git/matching-refs/tags/" + tag] = [{"ref": "refs/tags/" + tag}]
        with self.assertRaisesRegex(RuntimeError, "Tag collision"):
            self.publish()
        self.assertFalse(self.writes)

    def test_main_advances_during_upload(self):
        def advance(*args, **kwargs):
            self.main = "new-baseline"
        self.command.side_effect = advance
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

    def test_manifest_integer_bounds(self):
        maximum = 2**31 - 1
        fixture = Path(__file__).resolve().parents[2] / "catalog/fixtures/manifest-max.json"
        pin = json.loads(fixture.read_text())
        manifest.validate(pin)
        for value in (0, -1, True, maximum + 1):
            with self.assertRaises(ValueError):
                manifest.validate(dict(pin, compressedBytes=value))
        with self.assertRaises(ValueError):
            manifest.validate(dict(pin, editions=maximum + 1,
                                   providers=dict(gutenberg=maximum, standardEbooks=1)))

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

    def test_replace_pending_branch_from_main_then_update_pr(self):
        self.setup_branch()
        self.previous = [dict(user=dict(login=release.BOT), number=64,
                              head=dict(sha="new", repo=dict(full_name=manifest.REPO)))]
        self.publish()
        writes = dict(self.writes)
        self.assertEqual(writes["git/commits"]["parents"], ["tested"])
        self.assertIn("releases", writes)
        self.assertIn("--force-with-lease=refs/heads/automation/catalog-update:old", self.command.call_args.args[0])
        self.assertEqual(self.command.call_args.args[0][-1], "new:refs/heads/automation/catalog-update")
        self.assertIn("2026.12.21.1", writes["pulls/64"]["title"])
        self.assertIn("Current main", writes["pulls/64"]["body"])
        self.assertNotIn("pulls", writes)

    def test_no_open_pr_creates_fresh_proposal_without_checking_history(self):
        self.setup_branch()
        self.publish()
        self.assertIn("pulls", dict(self.writes))
        self.assertEqual(len(self.pr_queries), 1)
        self.assertIn("state=open", self.pr_queries[0])

    def test_return_to_main_deletes_only_existing_bot_branch(self):
        release.PIN.write_text(json.dumps(self.pin))
        self.publish()
        self.command.assert_not_called()
        self.setup_branch()
        self.publish()
        self.command.assert_called_once()
        push = self.command.call_args.args[0]
        self.assertIn("--force-with-lease=refs/heads/automation/catalog-update:old", push)
        self.assertEqual(push[-1], ":refs/heads/automation/catalog-update")
        self.assertFalse(self.writes)
        self.assertFalse(self.pr_queries)

    def test_unexpected_branch_stops_replacement_and_cleanup(self):
        self.setup_branch()
        for attr, value in [("author", "maintainer"), ("paths", ["app/build.gradle.kts"]), ("ahead", 2)]:
            with patch.object(self, attr, value), self.assertRaisesRegex(RuntimeError, "Unexpected"):
                self.publish()
        release.PIN.write_text(json.dumps(self.pin))
        self.author = "maintainer"
        with self.assertRaisesRegex(RuntimeError, "Unexpected"):
            self.publish()
        self.assertFalse(self.writes)
        self.command.assert_not_called()

    def test_failed_lease_stops_before_pr_lookup(self):
        def race(command, **kwargs):
            if "push" in command:
                raise subprocess.CalledProcessError(1, command)
        self.setup_branch()
        self.command.side_effect = race
        with self.assertRaises(subprocess.CalledProcessError):
            self.publish()
        self.assertFalse(self.pr_queries)
