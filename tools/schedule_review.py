#!/usr/bin/env python3
"""Schedule CodeRabbit PR reviews spaced past its hourly review limit.

Auto-discovers open unreviewed PRs by default (re-checking before each review),
or reviews an explicit list passed via --prs.

Requires Python 3.11+ and an authenticated GitHub CLI (`gh`).
"""

from __future__ import annotations

import argparse
from datetime import datetime, time as dt_time, timedelta, timezone, tzinfo
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time


REPO_ROOT = Path(__file__).resolve().parents[1]
REVIEW_COMMENT = "@coderabbitai review"
CODERABBIT_LOGINS = frozenset({"coderabbitai", "coderabbitai[bot]"})
ACTIVE_CHECK_STATUSES = frozenset({"IN_PROGRESS", "QUEUED", "PENDING", "WAITING", "REQUESTED"})
WALKTHROUGH_MARKER = "<!-- walkthrough_start -->"
IN_PROGRESS_MARKER = "<!-- This is an auto-generated comment: review in progress by coderabbit.ai -->"
READ_RETRY_DELAYS = (5.0, 15.0)
TIME_RE = re.compile(r"^(?:(?P<date>\d{4}-\d{2}-\d{2})[ T])?(?P<hour>[01]?\d|2[0-3]):(?P<minute>[0-5]\d)$")


def parse_iso(raw: str | None) -> datetime | None:
    if not raw:
        return None
    dt = datetime.fromisoformat(raw)
    return dt.replace(tzinfo=timezone.utc) if dt.tzinfo is None else dt.astimezone(timezone.utc)


def fmt_local(dt: datetime, tz: tzinfo | None = None) -> str:
    local = dt.astimezone(tz) if tz is not None else dt.astimezone()
    return local.strftime("%Y-%m-%d %H:%M %Z").strip()


def fmt_wait(delta: timedelta) -> str:
    minutes = max(1, int(round(delta.total_seconds() / 60)))
    hours, rem = divmod(minutes, 60)
    if hours and rem:
        return f"{hours}h{rem}m"
    return f"{hours}h" if hours else f"{rem}m"


def parse_positive_int(raw: str) -> int:
    if not re.fullmatch(r"[1-9]\d*", raw):
        raise argparse.ArgumentTypeError(f"Expected positive integer, got {raw!r}.")
    return int(raw)


def parse_start_time(raw: str, now: datetime, tz: tzinfo | None = None) -> datetime:
    text = raw.strip()
    now_utc = now.astimezone(timezone.utc)
    if text.lower() == "now":
        return now_utc

    match = TIME_RE.fullmatch(text)
    if not match:
        raise ValueError(f"Expected 'auto', 'now', or '[YYYY-MM-DD ]H:MM', got {raw!r}.")

    hour, minute = int(match.group("hour")), int(match.group("minute"))
    localize = (lambda dt: dt.replace(tzinfo=tz).astimezone(timezone.utc)) if tz is not None else (
        lambda dt: dt.astimezone().astimezone(timezone.utc)
    )

    if match.group("date"):
        try:
            year, month, day = (int(p) for p in match.group("date").split("-"))
            target = localize(datetime(year, month, day, hour, minute))
        except ValueError as exc:
            raise ValueError(f"Invalid date in start time {raw!r}.") from exc
        if target <= now_utc:
            raise ValueError("Choose a future date and time.")
        return target

    now_local = now_utc.astimezone(tz) if tz is not None else now_utc.astimezone()
    target = localize(datetime.combine(now_local.date(), dt_time(hour, minute)))
    if target <= now_utc:
        target = localize(datetime.combine(now_local.date() + timedelta(days=1), dt_time(hour, minute)))
    return target


def is_coderabbit(author: dict | None) -> bool:
    return ((author or {}).get("login") or "").lower() in CODERABBIT_LOGINS


def is_bot(author: dict | None) -> bool:
    if not author:
        return False
    login = (author.get("login") or "").lower()
    return bool(author.get("is_bot")) or login.startswith("app/") or login.endswith("[bot]")


def coderabbit_checks(pr: dict) -> list[dict]:
    return [
        ctx for ctx in (pr.get("statusCheckRollup") or [])
        if ctx and (ctx.get("name") or "").lower() == "coderabbit"
    ]


def skip_reason(pr: dict) -> str | None:
    """Return a skip reason if an open PR does not need an initial CodeRabbit review."""
    if pr.get("isDraft"):
        return "draft"
    if is_bot(pr.get("author")):
        return f"bot ({(pr.get('author') or {}).get('login') or 'bot'})"
    if any(is_coderabbit(r.get("author")) for r in (pr.get("reviews") or [])):
        return "already reviewed"
    for check in coderabbit_checks(pr):
        if (check.get("conclusion") or "").upper() == "SUCCESS":
            return "already reviewed"
        if (check.get("status") or "").upper() in ACTIVE_CHECK_STATUSES:
            return "review in progress"
    for comment in pr.get("comments") or []:
        if not is_coderabbit(comment.get("author")):
            continue
        body = comment.get("body") or ""
        if WALKTHROUGH_MARKER in body:
            return "already reviewed"
        if IN_PROGRESS_MARKER in body:
            return "review in progress"
    return None


def find_unreviewed(open_prs: list[dict], exclude: set[int] | None = None) -> tuple[list[dict], list[tuple[dict, str]]]:
    excluded = exclude or set()
    eligible: list[dict] = []
    skipped: list[tuple[dict, str]] = []
    for pr in sorted(open_prs, key=lambda p: p["number"]):
        if pr["number"] in excluded:
            continue
        reason = skip_reason(pr)
        if reason is None:
            eligible.append(pr)
        else:
            skipped.append((pr, reason))
    return eligible, skipped


def compute_auto_start(
    recent_prs: list[dict], now: datetime, interval: timedelta, tz: tzinfo | None = None
) -> tuple[datetime, str | None]:
    """Return (start_time_utc, human_summary) from recent CodeRabbit reviews/checks."""
    now_utc = now.astimezone(timezone.utc)
    latest: tuple[datetime, str] | None = None

    def consider(ts: datetime | None, label: str) -> None:
        nonlocal latest
        if ts and (latest is None or ts > latest[0]):
            latest = (ts, label)

    for pr in recent_prs:
        num = pr["number"]
        for review in pr.get("reviews") or []:
            if is_coderabbit(review.get("author")):
                ts = parse_iso(review.get("submittedAt"))
                consider(ts, f"PR #{num} review submitted at {fmt_local(ts, tz)}" if ts else "")
        for check in coderabbit_checks(pr):
            conclusion = (check.get("conclusion") or "").upper()
            status = (check.get("status") or "").upper()
            if conclusion == "SUCCESS":
                ts = parse_iso(check.get("completedAt")) or parse_iso(check.get("startedAt"))
                consider(ts, f"PR #{num} CodeRabbit check finished at {fmt_local(ts, tz)}" if ts else "")
            elif status in ACTIVE_CHECK_STATUSES:
                ts = parse_iso(check.get("startedAt")) or now_utc
                consider(ts, f"PR #{num} CodeRabbit review in progress since {fmt_local(ts, tz)}")

    if latest is None:
        return now_utc, None
    ready = latest[0] + interval
    if ready > now_utc:
        return ready, f"{latest[1]} -> starting at {fmt_local(ready, tz)}"
    return now_utc, f"{latest[1]} (elapsed; starting now)"


def run_gh(
    args: list[str], repo: str | None, *, retry_delays: tuple[float, ...] = (), sleep_fn=time.sleep
) -> str:
    cmd = ["gh", *args, *(["-R", repo] if repo else [])]
    label = " ".join(["gh", *args[:2]])
    attempt = 0
    while True:
        try:
            result = subprocess.run(cmd, cwd=None if repo else REPO_ROOT, text=True, capture_output=True, timeout=60)
            if result.returncode == 0:
                return result.stdout
            error = RuntimeError(result.stderr.strip() or result.stdout.strip() or f"{label} exited with {result.returncode}")
        except subprocess.TimeoutExpired as exc:
            error = RuntimeError(f"{label} timed out after {exc.timeout:g}s")
            error.__cause__ = exc
        if attempt >= len(retry_delays):
            raise error
        delay = retry_delays[attempt]
        print(f"Warning: {error}; retrying in {delay:g}s...", file=sys.stderr, flush=True)
        sleep_fn(delay)
        attempt += 1


def fetch_open_prs(repo: str | None, sleep_fn=time.sleep) -> list[dict]:
    fields = "number,title,isDraft,author,reviews,comments,statusCheckRollup"
    return json.loads(
        run_gh(["pr", "list", "--state", "open", "--limit", "100", "--json", fields], repo,
               retry_delays=READ_RETRY_DELAYS, sleep_fn=sleep_fn)
    )


def fetch_recent_prs(repo: str | None, sleep_fn=time.sleep) -> list[dict]:
    fields = "number,reviews,statusCheckRollup"
    args = ["pr", "list", "--state", "all", "--limit", "20", "--search", "sort:updated-desc", "--json", fields]
    return json.loads(run_gh(args, repo, retry_delays=READ_RETRY_DELAYS, sleep_fn=sleep_fn))


def comment_review(pr_number: int, repo: str | None) -> str:
    return run_gh(["pr", "comment", str(pr_number), "--body", REVIEW_COMMENT], repo).strip()


def wait_until(target: datetime, now_fn=lambda: datetime.now(timezone.utc), sleep_fn=time.sleep) -> None:
    target_utc = target.astimezone(timezone.utc)
    while (remaining := (target_utc - now_fn().astimezone(timezone.utc)).total_seconds()) > 0:
        sleep_fn(min(remaining, 60.0))


def trigger_pr(pr_number: int, label: str, comment_fn, now_fn, tz: tzinfo | None) -> bool:
    print(f"[{fmt_local(now_fn(), tz)}] Requesting CodeRabbit review on PR #{pr_number} ({label})...", flush=True)
    try:
        output = comment_fn(pr_number)
    except RuntimeError as exc:
        print(f"[{fmt_local(now_fn(), tz)}] Error requesting review on PR #{pr_number}: {exc}", file=sys.stderr, flush=True)
        return False
    if output:
        print(output, flush=True)
    return True


def wait_for_slot(target: datetime, description: str, now_fn, sleep_fn, tz: tzinfo | None) -> bool:
    now = now_fn().astimezone(timezone.utc)
    if target <= now:
        return False
    print(
        f"[{fmt_local(now, tz)}] Waiting {fmt_wait(target - now)} until {fmt_local(target, tz)} {description}...",
        flush=True,
    )
    wait_until(target, now_fn=now_fn, sleep_fn=sleep_fn)
    return True


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description=(
            "Request CodeRabbit reviews spaced past its hourly limit (default: every 80m). "
            "Auto-discovers open unreviewed PRs in ascending number order unless --prs is given."
        ),
    )
    parser.add_argument("--prs", nargs="+", type=parse_positive_int, metavar="PR",
                        help="Explicit PR numbers to review in order (omit to auto-discover).")
    parser.add_argument("--start", default="auto", metavar="WHEN",
                        help="First review time: 'auto' (default), 'now', or '[YYYY-MM-DD ]H:MM' local time.")
    parser.add_argument("--interval", type=parse_positive_int, default=80, metavar="MINUTES",
                        help="Minutes to wait between review requests (default: 80).")
    parser.add_argument("-R", "--repo", default=None, help="Target [HOST/]OWNER/REPO (defaults to this repo).")
    parser.add_argument("-n", "--dry-run", action="store_true",
                        help="Print discovered PRs and planned schedule without waiting or commenting.")
    return parser


def main(
    argv: list[str] | None = None,
    *,
    open_prs_fn=None,
    recent_prs_fn=None,
    comment_fn=None,
    now_fn=lambda: datetime.now(timezone.utc),
    sleep_fn=time.sleep,
    tz: tzinfo | None = None,
) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.prs and len(set(args.prs)) != len(args.prs):
        parser.error("Duplicate PR numbers in --prs.")

    interval = timedelta(minutes=args.interval)
    now = now_fn().astimezone(timezone.utc)
    explicit_start: datetime | None = None
    if args.start.lower() != "auto":
        try:
            explicit_start = parse_start_time(args.start, now, tz=tz)
        except ValueError as exc:
            parser.error(str(exc))

    if open_prs_fn is None or recent_prs_fn is None or comment_fn is None:
        if not shutil.which("gh"):
            print("gh is required.", file=sys.stderr)
            return 1
    get_open = open_prs_fn or (lambda: fetch_open_prs(args.repo, sleep_fn=sleep_fn))
    get_recent = recent_prs_fn or (lambda: fetch_recent_prs(args.repo, sleep_fn=sleep_fn))
    post_comment = comment_fn or (lambda pr: comment_review(pr, args.repo))

    try:
        eligible: list[dict] = []
        if not args.prs:
            eligible, skipped = find_unreviewed(get_open())
            if skipped:
                print("Skipped open PRs:", flush=True)
                for pr, reason in skipped:
                    print(f"  #{pr['number']:<4}  {reason}  {pr.get('title') or ''}".rstrip(), flush=True)
            if not eligible:
                print("No open PRs need an initial CodeRabbit review.", flush=True)
                return 0

        if args.start.lower() == "auto":
            start_time, summary = compute_auto_start(get_recent(), now, interval, tz=tz)
            print(f"Cooldown: {summary or 'no recent CodeRabbit reviews found (starting now)'}", flush=True)
        else:
            assert explicit_start is not None
            start_time = explicit_start

        planned = [(num, "") for num in args.prs] if args.prs else [(p["number"], p.get("title") or "") for p in eligible]
        note = ", dry run" if args.dry_run else ("; Ctrl+C cancels" if args.prs else "; re-checks before each slot, Ctrl+C cancels")
        print(f"Planned schedule ({len(planned)} PR{'s' if len(planned) != 1 else ''}, interval {fmt_wait(interval)}{note}):", flush=True)
        for i, (num, title) in enumerate(planned):
            print(f"  {i + 1}. {fmt_local(start_time + interval * i, tz)}  #{num}  {title}".rstrip(), flush=True)
        if args.dry_run:
            return 0

        next_time = start_time
        failures = 0
        if args.prs:
            for i, num in enumerate(args.prs, start=1):
                wait_for_slot(next_time, f"for PR #{num} ({i}/{len(args.prs)})", now_fn, sleep_fn, tz)
                if not trigger_pr(num, f"{i}/{len(args.prs)}", post_comment, now_fn, tz):
                    failures += 1
                if i < len(args.prs):
                    next_time = now_fn().astimezone(timezone.utc) + interval
            return 1 if failures else 0

        attempted: set[int] = set()
        while eligible:
            waited = wait_for_slot(next_time, "before next auto-discovered review", now_fn, sleep_fn, tz)
            if waited:
                try:
                    eligible, _ = find_unreviewed(get_open(), exclude=attempted)
                except RuntimeError as exc:
                    print(
                        f"[{fmt_local(now_fn(), tz)}] Warning: could not refresh open PRs ({exc}); using previous queue.",
                        file=sys.stderr,
                        flush=True,
                    )
                if not eligible:
                    print("No remaining open PRs need an initial CodeRabbit review.", flush=True)
                    break
            pr = eligible.pop(0)
            done_count = len(attempted) + 1
            if not trigger_pr(pr["number"], f"{done_count}/{done_count + len(eligible)}", post_comment, now_fn, tz):
                failures += 1
            attempted.add(pr["number"])
            if eligible:
                next_time = now_fn().astimezone(timezone.utc) + interval
        return 1 if failures else 0
    except KeyboardInterrupt:
        print("\nCancelled.", file=sys.stderr, flush=True)
        return 130
    except RuntimeError as exc:
        print(f"Error: {exc}", file=sys.stderr, flush=True)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
