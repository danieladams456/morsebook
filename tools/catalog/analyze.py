"""Estimate Find Books result groups from local metadata only."""

import argparse
from collections import Counter, defaultdict
import json
import csv
import gzip
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

import catalog
from grouping import fold, full_title, generate_groups, key
from gutenberg import gutenberg

GUTENBERG = catalog.DATA.parent / "build/gutenberg/pg_catalog.csv.gz"
RISKS = {
    "periodical": r"\b(periodicals?|magazine|weekly|monthly)\b",
    "volume": r"\b(vols?|volumes?|parts?|books?)\s+([0-9]+|[ivxlcdm]+)\b",
    "collection": r"\b(anthology|collections?|stories|poems|tales|short fiction|works)\b",
}


def edition(book, translated=False):
    identifier = book.id if book.id.startswith("pg-") else catalog.normalize_slug(book.source.external_id, allow_url=True)
    title = full_title(book)
    subjects = " ".join(book.subjects)
    title_key = fold(title)
    flags = [flag for flag, pattern in RISKS.items() if re.search(pattern, title_key)]
    if "periodicals" in subjects.casefold() and "periodical" not in flags:
        flags.append("periodical")
    if translated:
        flags.append("translation")
    return dict(id=identifier, title=title, authors=list(book.authors), flags=flags)


def pg_translations(csv_path):
    translated = set()
    with gzip.open(csv_path, "rt", encoding="utf-8-sig", newline="") as stream:
        for row in csv.DictReader(stream):
            if "[Translator]" in row["Authors"]:
                translated.add(f"pg-{int(row['Text#'])}")
    return translated


def standard_ebooks(data):
    for book in catalog.snapshot_books(data / catalog.SNAPSHOT):
        slug = catalog.normalize_slug(book.source.external_id, allow_url=True)
        raw = (data / "opf" / (slug.replace("/", "_") + ".opf")).read_bytes()
        if catalog.parse_book(slug, raw) != book:
            raise ValueError(f"OPF disagrees with snapshot for {slug}")
        metadata = ET.fromstring(raw).find("{*}metadata")
        ids = sorted({int(match[1]) for node in metadata.findall("{*}source")
                      if (match := catalog.SOURCE.fullmatch((node.text or "").strip()))})
        translated = any(node.text == "trl" for node in metadata.findall("{*}meta"))
        yield book, ids, translated


def analyze(data, csv_path):
    pg, excluded = gutenberg(csv_path)
    se = list(standard_ebooks(data))
    ordered = generate_groups([*pg.values(), *(book for book, _, _ in se)])
    buckets = {}
    translations = {book.id for book, _, translated in se if translated} | pg_translations(csv_path)

    def describe(book):
        return edition(book, book.id in translations)

    groups = []
    savings = Counter()
    origins = Counter()
    for members in ordered:
        if len(members) < 2:
            continue
        title, names = key(members[0])
        buckets[title, names] = members
        providers = {book.source.type for book in members}
        if len(providers) > 1:
            origins["mixed"] += 1
        elif catalog.STANDARD_EBOOKS in providers:
            origins["se_only"] += 1
        else:
            origins["pg_only"] += 1
        editions = [describe(book) for book in members]
        flags = sorted({flag for e in editions for flag in e["flags"]})
        savings["flagged" if flags else "unflagged"] += len(members) - 1
        groups.append(dict(title=title, authors=names, flags=flags, preferred=editions[0]["id"],
                           editions=editions))

    sources = defaultdict(list)
    records = []
    links = Counter()
    counts = Counter()
    for book, ids, _ in se:
        counts[min(len(ids), 2)] += 1
        title, names = key(book)
        matches = {int(b.id[3:]) for b in buckets.get((title, names), []) if b.id.startswith("pg-")}
        citations = []
        for number in ids:
            sources[number].append(book.source.external_id)
            if number in pg:
                status = "matched" if number in matches else "different"
            else:
                status = "excluded" if number in excluded else "missing"
            links[status] += 1
            citations.append(dict(number=number, status=status,
                                  edition=describe(pg[number]) if number in pg else None))
        uncited = sorted(matches - set(ids))
        links["uncited_matches"] += len(uncited)
        records.append(dict(edition=describe(book), citations=citations, uncited_matches=uncited))

    shared = {number: slugs for number, slugs in sorted(sources.items()) if len(slugs) > 1}
    total = len(pg) + len(se)
    summary = dict(gutenberg=len(pg), standard_ebooks=len(se), zero=counts[0], one=counts[1],
                   multiple=counts[2], distinct_sources=len(sources), shared_sources=len(shared),
                   matched=links["matched"], different=links["different"], missing=links["missing"],
                   excluded=links["excluded"], uncited_matches=links["uncited_matches"],
                   groups=len(groups), mixed=origins["mixed"], pg_only=origins["pg_only"],
                   se_only=origins["se_only"], flagged_groups=sum(bool(g["flags"]) for g in groups),
                   before=total, after=total - savings.total(), flagged_reduction=savings["flagged"],
                   unflagged_reduction=savings["unflagged"])
    return dict(summary=summary, shared=shared, records=records, groups=groups)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=catalog.DATA)
    parser.add_argument("--gutenberg", type=Path, default=GUTENBERG)
    args = parser.parse_args()
    report = analyze(args.data, args.gutenberg)
    print(json.dumps(report["summary"], indent=2), file=sys.stderr)
    print(json.dumps(report, ensure_ascii=False, indent=2))
