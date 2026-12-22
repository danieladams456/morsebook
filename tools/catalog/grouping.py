"""Shared #55 matching and ordering for the study and the published catalog."""

import csv
import gzip
import re
import unicodedata

from morsebook.v1.book_pb2 import Book, PROJECT_GUTENBERG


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


def key(book):
    authors = pg_authors(book.authors) if book.source.type == PROJECT_GUTENBERG else book.authors
    names = tuple(sorted(filter(None, map(fold, authors))))
    return fold(book.title), names


def book_quality(*, has_cover):
    return 60 if has_cover else 40


def result_order(group):
    book = group[0]
    title = unicodedata.normalize("NFD", book.title)
    title = "".join(c for c in title if not unicodedata.category(c).startswith("M"))
    return -book.quality, title.lower(), book.id


def preference(book):
    if book.source.type == PROJECT_GUTENBERG:
        return (-book.quality, 1, -int(book.source.external_id))
    return (-book.quality, 0, book.source.external_id)


def group_key(book):
    title, names = key(book)
    if title and names and names not in {("anonymous",), ("various",)}:
        return title, names
    return None


def credits(value):
    return [" ".join(a.split()) for a in value.split(";") if a.strip()]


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
            book = Book(id=f"pg-{number}", title=title, authors=credits(row["Authors"]),
                        subjects=credits(row["Subjects"]))
            book.quality = book_quality(has_cover=False)
            book.source.type = PROJECT_GUTENBERG
            book.source.external_id = str(number)
            books[number] = book
    if not books:
        raise ValueError("No English texts")
    return books, excluded
