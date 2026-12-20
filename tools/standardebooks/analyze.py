"""Estimate Find Books result groups from local metadata only."""

import argparse
from collections import Counter, defaultdict
import csv
from dataclasses import asdict, dataclass
import gzip
import json
from pathlib import Path
import re
import sys
import unicodedata
import xml.etree.ElementTree as ET

import catalog

GUTENBERG = catalog.DATA.parents[2] / "app/build/gutenberg/pg_catalog.csv.gz"
SOURCE = re.compile(r"https?://(?:www\.)?gutenberg\.org/ebooks/([0-9]+)/?")
RISKS = {
    "periodical": r"\b(periodicals?|magazine|weekly|monthly)\b",
    "volume": r"\b(vols?|volumes?|parts?|books?)\s+([0-9]+|[ivxlcdm]+)\b",
    "collection": r"\b(anthology|collections?|stories|poems|tales|short fiction|works)\b",
}


def fold(value):
    value = unicodedata.normalize("NFKD", value.casefold())
    value = "".join(c for c in value if not unicodedata.combining(c))
    return " ".join(re.findall(r"[^\W_]+", value))


def given_names(value):
    """Keep the short form only when the parenthesis expands its initials."""
    match = re.fullmatch(r"([^(),]+)\s+\(([^()]+)\)", value)
    if not match:
        return value
    short, expanded = match.groups()
    parts = fold(short).split()
    full = fold(expanded).split()
    if len(parts) != len(full):
        return value
    if not all(a == b or a == b[0] for a, b in zip(parts, full)):
        return value
    return short if parts != full else value


def pg_authors(credits):
    for credit in credits:
        if re.search(r"\[[^]]+\]$", credit):
            continue  # Separate editor, illustrator, translator, etc. credits.
        name = re.sub(r",\s*\d{3,4}\??-\d{0,4}\??$|,\s*-\d{3,4}\??$", "", credit)
        family, comma, given = name.partition(",")
        yield given_names(given.strip()) + " " + family if comma else name


@dataclass
class Edition:
    id: str
    title: str
    authors: list[str]
    flags: list[str]


def edition(identifier, title, authors, subjects, translated):
    title_key = fold(title)
    flags = [flag for flag, pattern in RISKS.items() if re.search(pattern, title_key)]
    if "periodicals" in subjects.casefold() and "periodical" not in flags:
        flags.append("periodical")
    if translated:
        flags.append("translation")
    return Edition(identifier, title, authors, flags)


def key(book):
    authors = pg_authors(book.authors) if book.id.startswith("pg-") else book.authors
    names = tuple(sorted(filter(None, map(fold, authors))))
    return fold(book.title), names


def preference(book):
    if book.id.startswith("pg-"):
        return (1, -int(book.id[3:]))
    return (0, book.id)


def gutenberg(path):
    books = {}
    excluded = set()
    with gzip.open(path, "rt", encoding="utf-8-sig", newline="") as stream:
        for row in csv.DictReader(stream):
            number = int(row["Text#"])
            if number in books or number in excluded:
                raise ValueError(f"Duplicate Gutenberg ID {number}")
            if row["Type"] != "Text" or "en" not in map(str.strip, row["Language"].split(";")):
                excluded.add(number)
                continue
            title = " ".join(row["Title"].split())
            if number <= 0 or not title:
                raise ValueError(f"Invalid Gutenberg record {number}")
            credits = [" ".join(a.split()) for a in row["Authors"].split(";") if a.strip()]
            books[number] = edition(f"pg-{number}", title, credits, row["Subjects"],
                                    "[Translator]" in row["Authors"])
    if not books:
        raise ValueError("No English texts")
    return books, excluded


def standard_ebooks(data):
    for book in catalog.read_books(data / catalog.SNAPSHOT):
        url = book.sources[0].external_id
        slug = url.removeprefix(catalog.BASE)
        raw = (data / "opf" / (slug.replace("/", "_") + ".opf")).read_bytes()
        if catalog.parse_book(slug, raw) != book:
            raise ValueError(f"OPF disagrees with snapshot for {url}")
        metadata = ET.fromstring(raw).find("{*}metadata")
        ids = {int(match[1]) for node in metadata.findall("{*}source")
               if (match := SOURCE.fullmatch((node.text or "").strip()))}
        translated = any(node.text == "trl" for node in metadata.findall("{*}meta"))
        yield edition(url, book.title, list(book.authors), " ".join(book.subjects), translated), sorted(ids)


def analyze(data, csv_path):
    pg, excluded = gutenberg(csv_path)
    se = list(standard_ebooks(data))
    buckets = defaultdict(list)
    if not se:
        raise ValueError("Empty Standard Ebooks snapshot")
    for book in list(pg.values()) + [book for book, _ in se]:
        title, names = key(book)
        if title and names and names not in {("anonymous",), ("various",)}:
            buckets[title, names].append(book)

    groups = []
    savings = Counter()
    origins = Counter()
    for (title, names), members in sorted(buckets.items()):
        if len(members) < 2:
            continue
        members.sort(key=preference)
        if members[0].id.startswith("pg-"):
            origins["pg_only"] += 1
        elif members[-1].id.startswith("pg-"):
            origins["mixed"] += 1
        else:
            origins["se_only"] += 1
        flags = sorted({flag for book in members for flag in book.flags})
        savings["flagged" if flags else "unflagged"] += len(members) - 1
        groups.append(dict(title=title, authors=names, flags=flags, preferred=members[0].id,
                           editions=[asdict(book) for book in members]))

    sources = defaultdict(list)
    records = []
    links = Counter()
    counts = Counter()
    for book, ids in se:
        counts[min(len(ids), 2)] += 1
        title, names = key(book)
        matches = {int(b.id[3:]) for b in buckets.get((title, names), []) if b.id.startswith("pg-")}
        citations = []
        for number in ids:
            sources[number].append(book.id)
            if number in pg:
                status = "matched" if number in matches else "different"
            else:
                status = "excluded" if number in excluded else "missing"
            links[status] += 1
            citations.append(dict(number=number, status=status,
                                  edition=asdict(pg[number]) if number in pg else None))
        uncited = sorted(matches - set(ids))
        links["uncited_matches"] += len(uncited)
        records.append(dict(edition=asdict(book), citations=citations, uncited_matches=uncited))

    shared = {number: urls for number, urls in sorted(sources.items()) if len(urls) > 1}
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
