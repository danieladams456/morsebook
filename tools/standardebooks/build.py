"""Publish all editions grouped by work for the Android app."""

import argparse
from collections import defaultdict
import json
from pathlib import Path
import shutil
from urllib.request import urlopen

import catalog
from morsebook.v1.book_pb2 import CatalogEntry
from grouping import group_key, gutenberg, preference

HERE = Path(__file__).resolve().parent
BUILD = HERE.parents[1] / "app/build"
PUBLISH_CACHE = BUILD / "standardebooks"
SNAPSHOT = HERE / catalog.SNAPSHOT
GUTENBERG = BUILD / "gutenberg/pg_catalog.csv.gz"
ASSET = BUILD / "generated/offlineCatalog/catalog.index"
MIRROR = "https://www.gutenberg.org/cache/epub/feeds/pg_catalog.csv.gz"


def publish(snapshot, inputs, output):
    pg, excluded = inputs
    se = list(catalog.snapshot_books(snapshot))
    groups = defaultdict(list)
    for book in [*pg.values(), *se]:
        groups[group_key(book) or book.id].append(book)
    for group in groups.values():
        group.sort(key=preference)
    ordered = sorted(groups.values(), key=lambda group: (group[0].title.casefold(), group[0].id))
    catalog.write_records(output, (CatalogEntry(editions=group) for group in ordered))
    return dict(csv_rows=len(pg) + len(excluded), gutenberg=len(pg), standard_ebooks=len(se),
                editions=len(pg) + len(se), groups=len(groups),
                multi_edition_groups=sum(len(g) > 1 for g in groups.values()),
                compressed_bytes=output.stat().st_size)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--offline", action="store_true", help="use both local snapshots")
    mode.add_argument("--skip-se-refresh", action="store_true", help="use the tracked SE snapshot")
    mode.add_argument("--force", action="store_true", help="refresh even known SE URLs")
    parser.add_argument("--allow-removals", action="store_true", help="accept missing SE URLs")
    parser.add_argument("--gutenberg", type=Path, default=GUTENBERG)
    parser.add_argument("--output", type=Path, default=ASSET)
    args = parser.parse_args()
    if args.offline:
        inputs = gutenberg(args.gutenberg)
    else:
        if not args.skip_se_refresh:
            catalog.refresh(PUBLISH_CACHE, output=SNAPSHOT, force=args.force,
                            allow_removals=args.allow_removals)
        with urlopen(MIRROR, timeout=60) as response, catalog.atomic_write(args.gutenberg) as tmp:
            shutil.copyfileobj(response, tmp)
            tmp.flush()
            inputs = gutenberg(Path(tmp.name))  # Keep the last usable CSV if the mirror returns bad data.
    print(json.dumps(publish(SNAPSHOT, inputs, args.output), indent=2))


if __name__ == "__main__":
    main()
