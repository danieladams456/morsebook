"""Build the app's offline search asset from Project Gutenberg metadata.

The build caches Gutenberg's gzip-compressed UTF-8 CSV with its header.
The app ships the filtered catalog as gzip-compressed UTF-8 TSV with one
edition per line and no header. Book text is downloaded when a user adds it.
"""
import csv
import gzip
from pathlib import Path
import shutil
import sys
import urllib.request

cache, output = map(Path, sys.argv[1:])
cache.parent.mkdir(parents=True, exist_ok=True)
if not cache.exists():
    url = "https://www.gutenberg.org/cache/epub/feeds/pg_catalog.csv.gz"
    with urllib.request.urlopen(url, timeout=60) as source, cache.with_suffix(".part").open("wb") as dest:
        shutil.copyfileobj(source, dest)
    cache.with_suffix(".part").replace(cache)

rows = []
with gzip.open(cache, "rt", encoding="utf-8-sig", newline="") as stream:
    for row in csv.DictReader(stream):
        # Keep text editions that list English, including multilingual editions.
        if row["Type"] != "Text" or "en" not in row["Language"].replace(" ", "").split(";"):
            continue
        # Core reads these fields in order. The ID identifies the download, title
        # and authors support search, and subjects appear on the details screen.
        fields = [row[key] for key in ("Text#", "Title", "Authors", "Subjects")]
        # Flatten embedded tabs and newlines so they cannot split a field or row.
        rows.append([" ".join(field.split()) for field in fields])
rows.sort(key=lambda row: (row[1].casefold(), int(row[0])))
if not rows:
    raise ValueError("Gutenberg catalog contains no English texts")
output.parent.mkdir(parents=True, exist_ok=True)
with gzip.open(output.with_suffix(".part"), "wt", encoding="utf-8", newline="\n") as dest:
    for fields in rows:
        dest.write("\t".join(fields) + "\n")
output.with_suffix(".part").replace(output)
