"""Publish all editions grouped by work for the Android app."""

import argparse
from contextlib import contextmanager
from datetime import datetime, UTC
import json
from pathlib import Path
import shutil
import tempfile
from urllib.request import urlopen

import artwork
import catalog
import grouping
import manifest
from gutenberg import gutenberg
from morsebook.v1.book_pb2 import CatalogEntry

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
    sources = [*pg.values(), *se]
    ordered = grouping.generate_groups(sources)
    scores = {book.id: grouping.book_quality(has_cover=book.has_cover) for book in sources}
    catalog.write_records(output, (CatalogEntry(editions=group) for group in ordered), compressed=True)
    verify_generated(output, scores)
    return dict(csv_rows=len(pg) + len(excluded), gutenberg=len(pg), standard_ebooks=len(se),
                editions=len(pg) + len(se), groups=len(ordered),
                multi_edition_groups=sum(len(g) > 1 for g in ordered),
                compressed_bytes=output.stat().st_size)


def verify_generated(asset, scores):
    """Check generation policy on the encoded candidate, never against an older pin."""
    previous = None
    for entry in catalog.read_records(asset, CatalogEntry, compressed=True):
        group = entry.editions
        if not group:
            raise ValueError("Empty catalog entry")
        order = grouping.result_order(group)
        if previous is not None and order <= previous:
            raise ValueError(f"Result out of order: {group[0].id}")
        previous = order
        last = None
        for book in group:
            catalog.validate_metadata(book)
            if not book.HasField("quality") or book.quality != scores.pop(book.id, None):
                raise ValueError(f"Incorrect quality: {book.id}")
            rank = grouping.preference(book)
            if last is not None and rank <= last:
                raise ValueError(f"Edition out of order: {book.id}")
            last = rank
    if scores:
        raise ValueError(f"Missing generated edition: {next(iter(scores))}")


def provider_facts(book):
    return (book.source.type, book.source.external_id, book.title, book.subtitle,
            tuple(book.authors), tuple(book.subjects), book.cover_art.thumbnail_webp)


def verify_snapshot(snapshot, asset):
    expected = {book.id: provider_facts(book) for book in catalog.snapshot_books(snapshot)}
    for entry in catalog.read_records(asset, CatalogEntry, compressed=True):
        for book in entry.editions:
            catalog.validate_metadata(book)
            if book.source.type == catalog.STANDARD_EBOOKS and expected.pop(book.id, None) != provider_facts(book):
                raise ValueError(f"Standard Ebooks snapshot mismatch for {book.id}")
    if expected:
        raise ValueError(f"Missing snapshot edition in catalog: {next(iter(expected))}")


@contextmanager
def candidates(paths):
    """Only a successful build may leave candidate files behind."""
    for path in paths:
        path.unlink(missing_ok=True)
    try:
        yield
    except BaseException:
        for path in paths:
            path.unlink(missing_ok=True)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--offline", action="store_true", help="use the SE baseline and cached Gutenberg CSV")
    mode.add_argument("--skip-se-refresh", action="store_true", help="use the tracked SE snapshot")
    mode.add_argument("--force-se-refresh", action="store_true", help="refresh even known SE slugs")
    parser.add_argument("--allow-removals", action="store_true", help="accept missing SE slugs")
    parser.add_argument("--gutenberg", type=Path, default=GUTENBERG)
    parser.add_argument("--output", type=Path, default=ASSET)
    parser.add_argument("--version", default=datetime.now(UTC).strftime("%Y.%m.%d.1"))
    parser.add_argument("--snapshot", type=Path, help="Standard Ebooks baseline")
    args = parser.parse_args()
    source = (args.snapshot or SNAPSHOT).resolve()
    args.gutenberg = args.gutenberg.resolve()
    # Resolve directory aliases, but never follow an output file link during cleanup.
    directory = BUILD.resolve()
    asset = directory / ASSET.name
    refreshed = directory / catalog.SNAPSHOT
    metadata = directory / "manifest.json"
    outputs = {asset, refreshed, metadata}
    if any(path.is_symlink() for path in outputs | {args.output}):
        parser.error("Output files must not be symlinks")
    args.output = args.output.resolve()
    cache = PUBLISH_CACHE.resolve()
    inputs = {source, SNAPSHOT.resolve()}
    destinations = outputs | {args.output}
    if (args.output in (refreshed, metadata)
            or destinations.intersection(inputs | {args.gutenberg, GUTENBERG.resolve()})
            or args.gutenberg in inputs
            or any(path.is_relative_to(cache) for path in destinations | {args.gutenberg})):
        parser.error("Catalog inputs, caches and candidate outputs must be separate")
    with candidates(outputs):
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=args.output.parent) as work:
            stats = build_candidate(args, source, Path(work), publish_default=args.output == asset)
    print(json.dumps(stats, indent=2))


def build_candidate(args, source, work, *, publish_default):
    snapshot = work / catalog.SNAPSHOT
    shutil.copyfile(source, snapshot)
    if not args.offline and not args.skip_se_refresh:
        catalog.refresh(PUBLISH_CACHE, output=snapshot, force=args.force_se_refresh,
                        allow_removals=args.allow_removals)
        books = list(catalog.snapshot_books(snapshot))
        artwork.refresh(books, PUBLISH_CACHE / "covers", args.force_se_refresh)
        catalog.write_records(snapshot, books)
    if args.offline:
        inputs = gutenberg(args.gutenberg)
    else:
        with urlopen(MIRROR, timeout=60) as response, catalog.atomic_write(args.gutenberg) as tmp:
            shutil.copyfileobj(response, tmp)
            tmp.flush()
            inputs = gutenberg(Path(tmp.name))
    asset = work / "catalog.pb.gz"
    stats = publish(snapshot, inputs, asset)
    if publish_default:
        pin = manifest.create(args.version, asset, stats)
        (BUILD / "manifest.json").write_text(json.dumps(pin, indent=2) + "\n")
        snapshot.replace(BUILD / catalog.SNAPSHOT)
    asset.replace(args.output)
    return stats


if __name__ == "__main__":
    main()
