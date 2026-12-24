"""Extract provider metadata from the Gutenberg CSV feed."""

import csv
import gzip

from morsebook.v1.book_pb2 import PROJECT_GUTENBERG
from morsebook.v1.snapshot_pb2 import SourceEdition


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
            book = SourceEdition(id=f"pg-{number}", title=title, authors=credits(row["Authors"]),
                                 subjects=credits(row["Subjects"]))
            book.source.type = PROJECT_GUTENBERG
            book.source.external_id = str(number)
            books[number] = book
    if not books:
        raise ValueError("No English texts")
    return books, excluded
