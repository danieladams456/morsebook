#!/usr/bin/env python3
"""Analyze local Codex rollout traces without an API or third-party packages."""
import argparse
from contextlib import closing, contextmanager
import json
from pathlib import Path
import re
import tempfile

from analysis import Analysis, load_labels
from commands import ProcessTracker
from database import create
from report import Report
from ledger import Ledger


HERE = Path(__file__).resolve().parent
PROJECT = "danieladams456/morsebook"


def parser():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--sessions", type=Path, default=Path.home() / ".codex/sessions",
                   help="rollout file or directory to scan recursively")
    p.add_argument("--project", default=PROJECT,
                   help="GitHub OWNER/REPO from session metadata (default: %(default)s)")
    p.add_argument("--all-projects", action="store_true", help="include every trace under --sessions")
    p.add_argument("--before", metavar="UTC_TIMESTAMP",
                   help="exclusive cutoff in rollout timestamp form, e.g. 2026-11-29T20:39:05Z")
    p.add_argument("--out", type=Path, default=HERE.parent.parent / "build/token-usage",
                   help="directory for usage.sqlite3, report.md and review.jsonl")
    p.add_argument("--catalog", type=Path, help="issue-to-PR, commit and outcome mappings")
    p.add_argument("--overrides", type=Path, action="append", default=[],
                   help="version 1 JSONL labels, applied in order after any bundled labels")
    p.add_argument("--no-reviewed-labels", action="store_true", help="skip bundled Morsebook trace labels")
    p.add_argument("--issue", action="append", default=[], type=int, help="limit feature rows to this issue")
    p.add_argument("--filter", action="append", default=[],
                   choices=("failed", "failed-tests", "reruns", "polling", "delegation", "delivery"),
                   help="include features meeting every supplied filter, preserving full feature totals")
    return p


def selected_files(args):
    location = args.sessions.expanduser()
    paths = [location] if location.is_file() else sorted(location.rglob("*.jsonl"))
    for path in paths:
        if args.all_projects:
            yield path
            continue
        with path.open(encoding="utf-8") as stream:
            try:
                meta = json.loads(stream.readline()).get("payload") or {}
            except (ValueError, AttributeError):
                continue
        remote = (meta.get("git") or {}).get("repository_url") or ""
        if remote:
            if re.search(r"(?i)github\.com[:/]" + re.escape(args.project) + r"(?:\.git)?/?$", remote):
                yield path
        elif args.project == PROJECT and "morsebook" in Path(meta.get("cwd") or "").parts:
            yield path


@contextmanager
def temporary_target(target):
    with tempfile.NamedTemporaryFile(dir=target.parent, prefix=f".{target.name}.", delete=False) as f:
        tmp = Path(f.name)
    try:
        yield tmp
        tmp.replace(target)
    finally:
        tmp.unlink(missing_ok=True)


def run(args):
    if args.before and not re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{3})?Z", args.before):
        raise ValueError("--before requires a UTC rollout timestamp, e.g. 2026-11-29T20:39:05Z")
    cutoff = args.before
    if cutoff and len(cutoff) == 20:
        cutoff = cutoff[:-1] + ".000Z"
    paths = list(selected_files(args))
    if not paths:
        raise ValueError(f"No matching rollout files in {args.sessions}")
    ledger = Ledger().read(paths, cutoff)
    if not ledger.chats:
        raise ValueError("No session metadata in the selected trace window")
    catalog_path = args.catalog or (HERE / "features.json" if args.project == PROJECT else None)
    catalog = json.loads(catalog_path.read_text(encoding="utf-8")) if catalog_path else {}
    labels = load_labels(HERE / "reviewed.jsonl") if args.project == PROJECT and not args.no_reviewed_labels else {}
    for path in args.overrides:
        labels.update(load_labels(path))
    tracker = ProcessTracker(ledger).analyze()
    analysis = Analysis(ledger, tracker, catalog, labels).analyze()
    out = args.out.expanduser().resolve()
    out.mkdir(parents=True, exist_ok=True)
    targets = [out / name for name in ("usage.sqlite3", "report.md", "review.jsonl")]
    if any(target.resolve() in {p.resolve() for p in paths} for target in targets):
        raise ValueError("--out would overwrite a source trace")
    with temporary_target(targets[0]) as db, temporary_target(targets[1]) as report, temporary_target(targets[2]) as queue:
        with closing(create(db, analysis)) as connection:
            html_repo = f"https://github.com/{args.project}" if not args.all_projects else ""
            report.write_text(Report(connection, catalog, html_repo, {f"#{n}" for n in args.issue},
                                     args.filter, ledger.warnings, args.before).render(), encoding="utf-8")
        queue.write_text("".join(json.dumps(value, sort_keys=True) + "\n"
                                 for _, value in sorted(analysis.queue.items())), encoding="utf-8")
    return targets


def main():
    p = parser()
    try:
        targets = run(p.parse_args())
    except (OSError, ValueError) as error:
        p.exit(1, f"Error: {error}\n")
    for target in targets:
        print(target)


if __name__ == "__main__":
    main()
