from contextlib import redirect_stderr, redirect_stdout
from datetime import datetime, timedelta, timezone
import io
import json
import subprocess
import unittest
from unittest.mock import patch
from zoneinfo import ZoneInfo

import schedule_review as sr


EST = ZoneInfo("America/New_York")


def make_pr(
    number: int,
    *,
    title: str = "",
    is_draft: bool = False,
    author: dict | None = None,
    reviews: list[dict] | None = None,
    comments: list[dict] | None = None,
    checks: list[dict] | None = None,
) -> dict:
    return {
        "number": number,
        "title": title or f"PR {number}",
        "isDraft": is_draft,
        "author": author or {"login": "danieladams456", "is_bot": False},
        "reviews": reviews or [],
        "comments": comments or [],
        "statusCheckRollup": checks or [],
    }


def make_check(conclusion: str | None = "SKIPPED", status: str = "COMPLETED",
               started_at: str | None = None, completed_at: str | None = None) -> dict:
    return {
        "__typename": "CheckRun",
        "name": "CodeRabbit",
        "status": status,
        "conclusion": conclusion,
        "startedAt": started_at,
        "completedAt": completed_at,
    }


class FakeClock:
    def __init__(self, start: datetime) -> None:
        self.current = start.astimezone(timezone.utc)
        self.sleeps: list[float] = []

    def now(self) -> datetime:
        return self.current

    def sleep(self, seconds: float) -> None:
        self.sleeps.append(seconds)
        self.current += timedelta(seconds=seconds)


class ParsingTests(unittest.TestCase):
    def test_start_time_parsing_and_dst_rollover(self):
        now = datetime(2026, 12, 29, 21, 55, tzinfo=EST)
        self.assertEqual(sr.parse_start_time("now", now, tz=EST), now.astimezone(timezone.utc))
        self.assertEqual(
            sr.parse_start_time("23:15", now, tz=EST),
            datetime(2026, 12, 29, 23, 15, tzinfo=EST).astimezone(timezone.utc),
        )
        self.assertEqual(
            sr.parse_start_time("1:05", now, tz=EST),
            datetime(2026, 12, 30, 1, 5, tzinfo=EST).astimezone(timezone.utc),
        )
        self.assertEqual(
            sr.parse_start_time("2026-12-30 00:30", now, tz=EST),
            datetime(2026, 12, 30, 0, 30, tzinfo=EST).astimezone(timezone.utc),
        )
        # Spring-forward DST rollover (2026-03-08 02:00 EST -> 03:00 EDT).
        pre_dst = datetime(2026, 3, 7, 23, 0, tzinfo=EST)
        self.assertEqual(sr.parse_start_time("03:00", pre_dst, tz=EST) - pre_dst.astimezone(timezone.utc), timedelta(hours=3))

        for bad in ("2026-12-29 21:00", "2026-02-30 10:00", "25:00", "later"):
            with self.subTest(bad=bad):
                with self.assertRaises(ValueError):
                    sr.parse_start_time(bad, now, tz=EST)


class DiscoveryAndCooldownTests(unittest.TestCase):
    def test_find_unreviewed_filters_and_sorts_ascending(self):
        open_prs = [
            make_pr(124, comments=[{"author": {"login": "coderabbitai"}, "body": "skip review by coderabbit.ai"}],
                    checks=[make_check("SKIPPED")]),
            make_pr(121),
            make_pr(120, is_draft=True),
            make_pr(119, author={"login": "app/morsebook-catalog-publication", "is_bot": True}),
            make_pr(118, reviews=[{"author": {"login": "coderabbitai"}, "submittedAt": "2026-12-29T23:20:00Z"}]),
            make_pr(117, comments=[{"author": {"login": "coderabbitai"}, "body": sr.WALKTHROUGH_MARKER}],
                    checks=[make_check("SKIPPED")]),  # clean review + follow-up commit
            make_pr(116, checks=[make_check(None, status="IN_PROGRESS", started_at="2026-12-30T02:55:00Z")]),
        ]
        eligible, skipped = sr.find_unreviewed(open_prs)
        self.assertEqual([pr["number"] for pr in eligible], [121, 124])
        self.assertEqual({pr["number"]: reason for pr, reason in skipped}, {
            116: "review in progress",
            117: "already reviewed",
            118: "already reviewed",
            119: "bot (app/morsebook-catalog-publication)",
            120: "draft",
        })

    def test_compute_auto_start_handles_checks_reviews_and_elapsed(self):
        now = datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc)
        interval = timedelta(minutes=80)

        # SKIPPED checks are ignored.
        start, summary = sr.compute_auto_start([make_pr(120, checks=[make_check("SKIPPED", completed_at="2026-12-30T02:55:00Z")])],
                                               now, interval, tz=EST)
        self.assertEqual((start, summary), (now, None))

        # Elapsed review starts now.
        old = make_pr(115, reviews=[{"author": {"login": "coderabbitai"}, "submittedAt": "2026-12-29T23:20:00Z"}])
        start, summary = sr.compute_auto_start([old], now, interval, tz=EST)
        self.assertEqual(start, now)
        self.assertIn("elapsed", summary)

        # Recent completed check and in-progress check pick the latest timestamp + interval.
        completed = make_pr(118, checks=[make_check("SUCCESS", completed_at="2026-12-30T02:20:00Z")])
        running = make_pr(119, checks=[make_check(None, status="IN_PROGRESS", started_at="2026-12-30T02:50:00Z")])
        start, summary = sr.compute_auto_start([completed, running], now, interval, tz=EST)
        self.assertEqual(start, datetime(2026, 12, 30, 4, 10, tzinfo=timezone.utc))
        self.assertIn("PR #119", summary)


class SchedulerFlowTests(unittest.TestCase):
    def test_auto_rechecks_each_slot_picks_up_new_and_skips_closed(self):
        clock = FakeClock(datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc))
        # Open PR snapshots returned on successive polls:
        # 1. Start: #121 and #122 are open.
        # 2. Wake for slot 2: #122 was closed, #123 was opened!
        # 3. Wake for slot 3: #124 was opened while sleeping!
        # Note: after triggering #123 at slot 2, #124 isn't seen until slot 3 only if slot 2 sees another PR;
        # so here slot 2 sees [#123, #124] and slot 3 sees [#124].
        snapshots = [
            [make_pr(122), make_pr(121)],
            [make_pr(121), make_pr(123), make_pr(124)],  # #121 still returned, excluded via `triggered`; #122 gone
            [make_pr(121), make_pr(123), make_pr(124)],
        ]
        poll_idx = 0

        def get_open():
            nonlocal poll_idx
            snap = snapshots[min(poll_idx, len(snapshots) - 1)]
            poll_idx += 1
            return snap

        triggers: list[tuple[int, datetime]] = []
        out = io.StringIO()
        with redirect_stdout(out):
            rc = sr.main(
                [],
                open_prs_fn=get_open,
                recent_prs_fn=lambda: [],
                comment_fn=lambda pr: triggers.append((pr, clock.now())) or "",
                now_fn=clock.now,
                sleep_fn=clock.sleep,
                tz=EST,
            )

        self.assertEqual(rc, 0)
        self.assertEqual(triggers, [
            (121, datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc)),
            (123, datetime(2026, 12, 30, 4, 20, tzinfo=timezone.utc)),
            (124, datetime(2026, 12, 30, 5, 40, tzinfo=timezone.utc)),
        ])
        self.assertTrue(all(s <= 60.0 for s in clock.sleeps))
        self.assertEqual(sum(clock.sleeps), 2 * 80 * 60)

    def test_auto_stops_cleanly_if_remaining_prs_disappear_while_waiting(self):
        clock = FakeClock(datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc))
        snapshots = [[make_pr(121), make_pr(122)], [make_pr(121)]]
        calls = 0

        def get_open():
            nonlocal calls
            snap = snapshots[min(calls, len(snapshots) - 1)]
            calls += 1
            return snap

        triggers: list[int] = []
        out = io.StringIO()
        with redirect_stdout(out):
            rc = sr.main(
                ["--start", "now"],
                open_prs_fn=get_open,
                recent_prs_fn=lambda: [],
                comment_fn=lambda pr: triggers.append(pr) or "",
                now_fn=clock.now,
                sleep_fn=clock.sleep,
                tz=EST,
            )

        self.assertEqual(rc, 0)
        self.assertEqual(triggers, [121])
        self.assertIn("No remaining open PRs", out.getvalue())

    def test_explicit_prs_respect_cooldown_and_anchor_interval_after_delay(self):
        clock = FakeClock(datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc))
        recent = [make_pr(120, reviews=[{"author": {"login": "coderabbitai"}, "submittedAt": "2026-12-30T02:30:00Z"}])]
        triggers: list[tuple[int, datetime]] = []

        def on_comment(pr: int) -> str:
            triggers.append((pr, clock.now()))
            if pr == 121:
                clock.current += timedelta(minutes=10)
            return ""

        with redirect_stdout(io.StringIO()):
            rc = sr.main(
                ["--prs", "121", "122"],
                open_prs_fn=lambda: self.fail("Should not fetch open PRs with --prs"),
                recent_prs_fn=lambda: recent,
                comment_fn=on_comment,
                now_fn=clock.now,
                sleep_fn=clock.sleep,
                tz=EST,
            )

        self.assertEqual(rc, 0)
        self.assertEqual(triggers, [
            (121, datetime(2026, 12, 30, 3, 50, tzinfo=timezone.utc)),
            (122, datetime(2026, 12, 30, 5, 20, tzinfo=timezone.utc)),
        ])

    def test_dry_run_and_validation_and_gh_invocation(self):
        clock = FakeClock(datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc))
        out = io.StringIO()
        with redirect_stdout(out):
            rc = sr.main(
                ["--dry-run"],
                open_prs_fn=lambda: [make_pr(122, title="Second"), make_pr(121, title="First")],
                recent_prs_fn=lambda: [],
                comment_fn=lambda _pr: self.fail("Dry run must not comment"),
                now_fn=clock.now,
                sleep_fn=clock.sleep,
                tz=EST,
            )
        self.assertEqual(rc, 0)
        self.assertEqual(clock.sleeps, [])
        self.assertIn("1. 2026-12-29 22:00 EST  #121  First", out.getvalue())
        self.assertIn("2. 2026-12-29 23:20 EST  #122  Second", out.getvalue())

        for bad_argv in (["--prs", "121", "121"], ["--prs", "0"], ["--interval", "0"], ["--start", "2026-12-29 01:00"]):
            with redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as ctx:
                    sr.main(bad_argv, open_prs_fn=lambda: [], recent_prs_fn=lambda: [], comment_fn=lambda _: "",
                            now_fn=clock.now, sleep_fn=clock.sleep, tz=EST)
            self.assertEqual(ctx.exception.code, 2)

        ok = subprocess.CompletedProcess(["gh"], 0, stdout=json.dumps([]), stderr="")
        with patch("schedule_review.subprocess.run", return_value=ok) as mock_run:
            sr.fetch_recent_prs("octo/demo")
        cmd = mock_run.call_args.args[0]
        self.assertIn("--search", cmd)
        self.assertIn("sort:updated-desc", cmd)
        self.assertEqual(cmd[-2:], ["-R", "octo/demo"])

    def test_timeout_and_read_retries_without_retrying_posts(self):
        # Read-only fetch retries transient failures/timeouts with bounded backoff.
        sleeps: list[float] = []
        responses = [
            subprocess.TimeoutExpired(["gh"], 60),
            subprocess.CompletedProcess(["gh"], 1, stdout="", stderr="502 Bad Gateway"),
            subprocess.CompletedProcess(["gh"], 0, stdout=json.dumps([make_pr(121)]), stderr=""),
        ]
        with patch("schedule_review.subprocess.run", side_effect=responses), redirect_stderr(io.StringIO()):
            prs = sr.fetch_open_prs(None, sleep_fn=sleeps.append)
        self.assertEqual([p["number"] for p in prs], [121])
        self.assertEqual(sleeps, [5.0, 15.0])

        # Posting a comment converts TimeoutExpired to RuntimeError and NEVER retries.
        with patch("schedule_review.subprocess.run", side_effect=subprocess.TimeoutExpired(["gh"], 60)) as mock_run:
            with self.assertRaisesRegex(RuntimeError, "gh pr comment timed out after 60s"):
                sr.comment_review(121, None)
        self.assertEqual(mock_run.call_count, 1)

    def test_transient_post_and_refresh_failures_do_not_abort_queue(self):
        clock = FakeClock(datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc))
        open_calls = 0

        def flaky_open():
            nonlocal open_calls
            open_calls += 1
            if open_calls == 1:
                return [make_pr(121), make_pr(122), make_pr(123)]
            if open_calls == 2:
                raise RuntimeError("temporary network outage")
            return [make_pr(121), make_pr(122), make_pr(123)]

        attempts: list[tuple[int, datetime]] = []

        def flaky_comment(pr: int) -> str:
            attempts.append((pr, clock.now()))
            if pr == 121:
                raise RuntimeError("gh pr comment timed out after 60s")
            return ""

        out, err = io.StringIO(), io.StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            rc = sr.main(
                ["--start", "now"],
                open_prs_fn=flaky_open,
                recent_prs_fn=lambda: [],
                comment_fn=flaky_comment,
                now_fn=clock.now,
                sleep_fn=clock.sleep,
                tz=EST,
            )

        self.assertEqual(rc, 1)
        self.assertEqual(attempts, [
            (121, datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc)),
            (122, datetime(2026, 12, 30, 4, 20, tzinfo=timezone.utc)),
            (123, datetime(2026, 12, 30, 5, 40, tzinfo=timezone.utc)),
        ])
        self.assertIn("Error requesting review on PR #121", err.getvalue())
        self.assertIn("using previous queue", err.getvalue())

        # Explicit --prs mode also continues after a failed comment and returns 1.
        clock2 = FakeClock(datetime(2026, 12, 30, 3, 0, tzinfo=timezone.utc))
        explicit_attempts: list[int] = []

        def fail_first(pr: int) -> str:
            explicit_attempts.append(pr)
            if pr == 121:
                raise RuntimeError("boom")
            return ""

        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            rc2 = sr.main(
                ["--prs", "121", "122", "--start", "now"],
                open_prs_fn=lambda: [],
                recent_prs_fn=lambda: [],
                comment_fn=fail_first,
                now_fn=clock2.now,
                sleep_fn=clock2.sleep,
                tz=EST,
            )
        self.assertEqual(rc2, 1)
        self.assertEqual(explicit_attempts, [121, 122])


if __name__ == "__main__":
    unittest.main()
