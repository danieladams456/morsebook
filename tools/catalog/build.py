"""Publish all editions grouped by work for the Android app."""

import argparse
from collections import defaultdict
from datetime import datetime, UTC
import json
from pathlib import Path
import shutil
import tempfile
from urllib.request import urlopen

import catalog
import manifest
from morsebook.v1.book_pb2 import CatalogEntry
from grouping import group_key, gutenberg, preference, result_order

HERE = Path(__file__).resolve().parent
BUILD = HERE / "build"
PUBLISH_CACHE = BUILD / "standardebooks"
SNAPSHOT = HERE / catalog.SNAPSHOT
GUTENBERG = BUILD / "gutenberg/pg_catalog.csv.gz"
ASSET = BUILD / "catalog.pb.gz"
MIRROR = "https://www.gutenberg.org/cache/epub/feeds/pg_catalog.csv.gz"


def publish(snapshot, inputs, output):
    pg, excluded = inputs
    se = list(catalog.snapshot_books(snapshot))
    books = [*pg.values(), *se]
    scores = {book.id: book.quality for book in books}
    groups = defaultdict(list)
    for book in books:
        groups[group_key(book) or book.id].append(book)
    for group in groups.values():
        group.sort(key=preference)
    ordered = sorted(groups.values(), key=result_order)
    catalog.write_records(output, (CatalogEntry(editions=group) for group in ordered))
    verify_generated(output, scores)
    return dict(csv_rows=len(pg) + len(excluded), gutenberg=len(pg), standard_ebooks=len(se),
                editions=len(pg) + len(se), groups=len(groups),
                multi_edition_groups=sum(len(g) > 1 for g in groups.values()),
                compressed_bytes=output.stat().st_size)


def verify_generated(asset, scores):
    """Check generation policy on the encoded candidate, never against an older pin."""
    previous = None
    for entry in catalog.read_records(asset, CatalogEntry):
        group = entry.editions
        if not group:
            raise ValueError("Empty catalog entry")
        order = result_order(group)
        if previous is not None and order <= previous:
            raise ValueError(f"Result out of order: {group[0].id}")
        previous = order
        last = None
        for book in group:
            catalog.validate_metadata(book)
            if not book.HasField("quality") or book.quality != scores.pop(book.id, None):
                raise ValueError(f"Incorrect quality: {book.id}")
            rank = preference(book)
            if last is not None and rank <= last:
                raise ValueError(f"Edition out of order: {book.id}")
            last = rank
    if scores:
        raise ValueError(f"Missing generated edition: {next(iter(scores))}")


def provider_facts(book):
    return (book.source.type, book.source.external_id, book.title,
            tuple(book.authors), tuple(book.subjects))


def verify_snapshot(snapshot, asset):
    expected = {book.id: provider_facts(book) for book in catalog.snapshot_books(snapshot)}
    for entry in catalog.read_records(asset, CatalogEntry):
        for book in entry.editions:
            catalog.validate_metadata(book)
            if book.source.type == catalog.STANDARD_EBOOKS and expected.pop(book.id, None) != provider_facts(book):
                raise ValueError(f"Standard Ebooks snapshot mismatch for {book.id}")
    if expected:
        raise ValueError(f"Missing snapshot edition in catalog: {next(iter(expected))}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--offline", action="store_true", help="use both local snapshots")
    mode.add_argument("--skip-se-refresh", action="store_true", help="use the tracked SE snapshot")
    mode.add_argument("--force", action="store_true", help="refresh even known SE URLs")
    parser.add_argument("--allow-removals", action="store_true", help="accept missing SE URLs")
    parser.add_argument("--gutenberg", type=Path, default=GUTENBERG)
    parser.add_argument("--output", type=Path, default=ASSET)
    parser.add_argument("--version", default=datetime.now(UTC).strftime("%Y.%m.%d.1"))
    parser.add_argument("--snapshot", type=Path, help="Standard Ebooks baseline")
    args = parser.parse_args()
    args.output = args.output.resolve()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as directory:
        work = Path(directory)
        snapshot = work / catalog.SNAPSHOT
        refreshed = BUILD / catalog.SNAPSHOT
        source = args.snapshot or (refreshed if args.offline and refreshed.exists() else SNAPSHOT)
        shutil.copyfile(source, snapshot)
        if not args.offline and not args.skip_se_refresh:
            catalog.refresh(PUBLISH_CACHE, output=snapshot, force=args.force,
                            allow_removals=args.allow_removals)
        if args.offline:
            inputs = gutenberg(args.gutenberg)
        else:
            with urlopen(MIRROR, timeout=60) as response, catalog.atomic_write(args.gutenberg) as tmp:
                shutil.copyfileobj(response, tmp)
                tmp.flush()
                inputs = gutenberg(Path(tmp.name))
        asset = work / "catalog.pb.gz"
        stats = publish(snapshot, inputs, asset)
        if args.output == ASSET:
            pin = manifest.create(args.version, asset, stats)
            metadata = work / "manifest.json"
            metadata.write_text(json.dumps(pin, indent=2) + "\n")
            # Keep the last candidate until all three files are complete.
            snapshot.replace(refreshed)
            asset.replace(args.output)
            metadata.replace(BUILD / metadata.name)
        else:
            asset.replace(args.output)
    print(json.dumps(stats, indent=2))


if __name__ == "__main__":
    main()
