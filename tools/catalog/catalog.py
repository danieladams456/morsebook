"""Build and inspect a local Standard Ebooks catalog."""

import argparse
from contextlib import contextmanager
import gzip
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from urllib.request import urlopen
import xml.etree.ElementTree as ET

from google.protobuf.json_format import MessageToDict
from google.protobuf.proto import parse_length_prefixed, serialize_length_prefixed
from google.protobuf.message import DecodeError

import github
from morsebook.v1.snapshot_pb2 import SourceEdition
from morsebook.v1.book_pb2 import STANDARD_EBOOKS

SOURCE = re.compile(r"https?://(?:www\.)?gutenberg\.org/ebooks/([0-9]+)/?")
SLUG = re.compile(r"[a-z0-9_-]+(?:/[a-z0-9_-]+)+")
SITEMAP = "https://standardebooks.org/sitemap"
BASE = "https://standardebooks.org/ebooks/"
DATA = Path(__file__).resolve().parent / "data"
SNAPSHOT = "standardebooks.pb"


def normalize_slug(value, *, allow_url=False):
    slug = value.removeprefix(BASE) if allow_url else value
    if not SLUG.fullmatch(slug):
        raise ValueError(f"Invalid Standard Ebooks slug: {value}")
    return slug


def listing(xml):
    locations = [node.text for node in ET.fromstring(xml).findall("{*}url/{*}loc")]
    urls = set(locations)
    text_pages = {u.removesuffix("/text") for u in urls if u and u.startswith(BASE) and u.endswith("/text")}
    slugs = []
    for url in locations:
        if url and url.startswith(BASE) and url.endswith("/text/single-page"):
            page = url.removesuffix("/text/single-page")
            slug = page[len(BASE):]
            if page not in urls or not SLUG.fullmatch(slug):
                raise ValueError(f"Invalid sitemap entry: {url}")
            slugs.append(slug)
    if text_pages != {BASE + s for s in slugs}:
        raise ValueError("Incomplete sitemap: text and single-page listings disagree")
    if not slugs or len(slugs) != len(set(slugs)):
        raise ValueError("Empty or duplicate sitemap listing")
    if len({github.repository(s) for s in slugs}) != len(slugs):
        raise ValueError("Ambiguous repository name in sitemap")
    return sorted(slugs)


def edition_id(url):
    return "se-" + hashlib.sha256(url.encode()).hexdigest()[:32]


def parse_book(slug, xml):
    slug = normalize_slug(slug)
    package = ET.fromstring(xml)
    metadata = package.find("{http://www.idpf.org/2007/opf}metadata")
    if metadata is None:
        raise ValueError(f"Missing metadata for {slug}")

    def values(tag):
        nodes = metadata.findall("{http://purl.org/dc/elements/1.1/}" + tag)
        return [" ".join(n.text.split()) for n in nodes if n.text and n.text.strip()]

    def parse_titles():
        nodes = metadata.findall("{http://purl.org/dc/elements/1.1/}title")
        types = {}
        for meta in metadata.findall("{http://www.idpf.org/2007/opf}meta"):
            if meta.get("property") == "title-type":
                ref = (meta.get("refines") or "").lstrip("#")
                if ref and meta.text:
                    types[ref] = meta.text.strip()
        entries = [
            (" ".join(node.text.split()), types.get(node.get("id", "")))
            for node in nodes
            if node.text and node.text.strip()
        ]
        if not entries:
            return "", ""
        main = next((text for text, kind in entries if kind == "main"), entries[0][0])
        subtitle = next((text for text, kind in entries if kind == "subtitle"), "")
        return main, subtitle

    url = BASE + slug
    title, subtitle = parse_titles()
    if values("identifier") != [url] or not title:
        raise ValueError(f"Invalid identifier or title for {slug}: {values('identifier')}")
    book = SourceEdition(id=edition_id(url), title=title,
                         authors=values("creator"), subjects=values("subject"))
    if subtitle:
        book.subtitle = subtitle
    book.source.type = STANDARD_EBOOKS
    book.source.external_id = slug
    items = package.findall("{http://www.idpf.org/2007/opf}manifest/{http://www.idpf.org/2007/opf}item")
    book.has_cover = any("cover-image" in item.get("properties", "").split() for item in items)
    return book


@contextmanager
def atomic_write(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        try:
            yield tmp
            tmp.close()
            os.replace(tmp.name, path)
        finally:
            Path(tmp.name).unlink(missing_ok=True)


def read_records(path, message_type=SourceEdition, *, compressed=False):
    opener = gzip.open if compressed else open
    with opener(path, "rb") as stream:
        while (book := parse_length_prefixed(message_type, stream)) is not None:
            yield book


def write_records(output, records, *, manifest=None, compressed=False):
    with atomic_write(output) as stream:
        if compressed:
            with gzip.GzipFile(filename="", fileobj=stream, mode="wb", mtime=0) as gz:
                for record in records:
                    serialize_length_prefixed(record, gz)
        else:
            for record in records:
                serialize_length_prefixed(record, stream)
        # Keep the previous snapshot if saving the replay manifest fails.
        if manifest is not None:
            path, xml = manifest
            with atomic_write(path) as dest:
                dest.write(xml)


def validate_metadata(book):
    if book.chapters or book.HasField("revision"):
        raise ValueError(f"Installed content in catalog metadata: {book.id}")


def snapshot_books(path):
    seen = set()
    for book in read_records(path):
        # Protobuf otherwise preserves legacy scores and installed fields on refresh.
        size = book.ByteSize()
        book.DiscardUnknownFields()
        if book.ByteSize() != size or not book.HasField("has_cover"):
            raise ValueError(f"Invalid source fields or missing cover flag: {book.id}")
        slug = book.source.external_id.removeprefix(BASE)
        if (book.source.type != STANDARD_EBOOKS or not SLUG.fullmatch(slug)
                or not book.title.strip() or book.id != edition_id(BASE + slug) or book.id in seen):
            raise ValueError(f"Invalid or duplicate Standard Ebooks record: {book.source.external_id}")
        seen.add(book.id)
        yield book
    if not seen:
        raise ValueError("Empty Standard Ebooks snapshot")


def refresh(data, offline=False, force=False, allow_removals=False, batch_size=25, delay=5,
            *, output=None):
    reuse_snapshot = output is not None
    sitemap = data / "sitemap.xml"
    output = output or data / SNAPSHOT
    if offline:
        xml = sitemap.read_bytes()
    else:
        with urlopen(SITEMAP, timeout=60) as response:
            xml = response.read()
    slugs = listing(xml)
    previous = {}
    if output.exists() and reuse_snapshot:
        previous = {normalize_slug(b.source.external_id, allow_url=True): b for b in snapshot_books(output)}
    elif output.exists():
        previous = {normalize_slug(b.source.external_id, allow_url=True): b
                    for b in read_records(output) if b.source.type == STANDARD_EBOOKS}
    removed = previous.keys() - set(slugs)
    if removed:
        print("Removed:", *sorted(removed), sep="\n")
        if not allow_removals:
            raise ValueError("Review removals before using --allow-removals")

    def cache(slug):
        return data / "opf" / (slug.replace("/", "_") + ".opf")

    retained = previous if reuse_snapshot and not force else {}
    missing = [s for s in slugs if s not in retained and (force or not cache(s).exists())]
    print(f"Listed {len(slugs)}, cached {len(slugs)-len(missing)}, to fetch {len(missing)}", flush=True)
    if offline and missing:
        raise ValueError(f"Missing cached OPF for {missing[0]}")
    for start in range(0, len(missing), batch_size):
        if start:
            time.sleep(delay)
        batch = missing[start:start + batch_size]
        for slug, raw in github.fetch(batch):
            parse_book(slug, raw)
            with atomic_write(cache(slug)) as stream:
                stream.write(raw)
        print(f"Fetched {start + len(batch)}/{len(missing)}", flush=True)

    books = []
    for slug in slugs:
        try:
            book = retained.get(slug)
            if book is not None:
                book.source.external_id = slug
            else:
                book = parse_book(slug, cache(slug).read_bytes())
            books.append(book)
        except (ValueError, ET.ParseError) as exc:
            raise ValueError(f"Invalid cache file {cache(slug)}: {exc}") from exc
    if len({b.id for b in books}) != len(slugs):
        raise ValueError("Duplicate book IDs")
    print(f"Books {len(books)}, missing authors {sum(not b.authors for b in books)}, "
          f"missing subjects {sum(not b.subjects for b in books)}")

    manifest = None if offline or reuse_snapshot else (sitemap, xml)
    write_records(output, books, manifest=manifest)

    print(f"{output}: {output.stat().st_size} bytes")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=DATA, help="cache and snapshot directory")
    commands = parser.add_subparsers(dest="command", required=True)
    build = commands.add_parser("refresh", help="build the local compressed catalog")
    mode = build.add_mutually_exclusive_group()
    mode.add_argument("--offline", action="store_true", help="replay cached inputs only")
    mode.add_argument("--force", action="store_true", help="download all OPFs again")
    build.add_argument("--allow-removals", action="store_true", help="accept missing editions")
    build.add_argument("--batch-size", type=int, default=25, help="books per query (1–50, default 25)")
    build.add_argument("--delay", type=float, default=5, help="seconds between queries (min 1, default 5)")
    commands.add_parser("cat", help="print one JSON object per book")
    args = parser.parse_args()
    if args.command == "cat":
        for book in read_records(args.data / SNAPSHOT):
            print(json.dumps(MessageToDict(book, preserving_proto_field_name=True), ensure_ascii=False))
    else:
        if not 1 <= args.batch_size <= 50 or not math.isfinite(args.delay) or args.delay < 1:
            parser.error("Use --batch-size 1..50 and --delay of at least 1 second")
        refresh(args.data, args.offline, args.force, args.allow_removals, args.batch_size, args.delay)


if __name__ == "__main__":
    try:
        main()
    except BrokenPipeError:
        pass
    except (ValueError, OSError, RuntimeError, ET.ParseError, DecodeError, EOFError, subprocess.TimeoutExpired) as exc:
        sys.exit(str(exc))
