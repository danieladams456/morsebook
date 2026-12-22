# Offline catalog

## Setup

Use Python 3.11+, [protoc 37.1](https://github.com/protocolbuffers/protobuf/releases/tag/v37.1)
and the official Python protobuf runtime. Only fetching new OPFs requires an authenticated [GitHub CLI](https://cli.github.com/). Run from the repository root.

```sh
cd tools/standardebooks
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements.txt
protoc -I../../core/src/main/proto --python_out=. morsebook/v1/book.proto
python -m unittest
```

If the JVM build already cached the matching compiler, the following can
replace the protoc command on Linux x86-64.

```sh
~/.gradle/caches/modules-2/files-2.1/com.google.protobuf/protoc/4.37.1/*/protoc-4.37.1-linux-x86_64.exe \
  -I../../core/src/main/proto --python_out=. morsebook/v1/book.proto
```

Regenerate the ignored Python bindings after changing the shared schema.
Neither code generation nor refresh runs in the Android build.

## Publish the Android catalog

Run from this directory after setup. Choose one command.

```sh
python build.py                    # maintainer refresh
python build.py --skip-se-refresh  # clean checkout or CI, only download Gutenberg
python build.py --offline          # replay the two snapshots without network access
```

The maintainer command checks the sitemap and reuses records from the tracked
`standardebooks.pb.gz`. Only new URLs need an OPF from the local cache or
GitHub. The publisher caches OPFs under `../../app/build/standardebooks/`.
Only the diagnostic CLI writes the sitemap and OPFs in `data/`.
Commit the updated snapshot with any catalog refresh. Use `--force`
to fetch corrections to existing OPFs and `--allow-removals` after reviewing
disappearing URLs. CI needs no GitHub credentials.

The online modes download the [Gutenberg CSV](https://www.gutenberg.org/cache/epub/feeds/pg_catalog.csv.gz)
to `../../app/build/gutenberg/pg_catalog.csv.gz`. Use `--gutenberg FILE` to
change that cache location. Offline mode reads it without updating it.
Only English Text records qualify. Python splits author and subject credits
on semicolons, collapses whitespace, applies the [#55 rules](../../app/library-decisions.md#edition-grouping-study-55)
and emits a gzip stream of length-delimited `CatalogEntry` messages. Each
entry contains every matching `Book` in preference order. Entries sort by
the preferred title (case-insensitive), breaking ties by preferred edition
ID. No text or chapters are bundled. Regenerate any older flat index with
`python build.py --offline` after regenerating the Python bindings.

The output is `../../app/build/generated/offlineCatalog/catalog.index`.
Gradle packages this file unchanged. Android expands filenames ending in
`.gz`, so keep the `.index` extension. Regenerate after cleaning the app.
To verify repeatability with the same Python, protobuf and zlib versions, run

```sh
python build.py --offline
python build.py --offline --output /tmp/repeat.index
cmp /tmp/repeat.index ../../app/build/generated/offlineCatalog/catalog.index
```

## Full OPF cache for analysis

The original `catalog.py` commands below maintain a separate ignored snapshot
in `data/` for #55 diagnostics. They require the individual OPFs to check
translator roles. Skip this step for normal Android builds. Regenerate old
local snapshots with `refresh --offline` after the schema or cover metadata changes.


From this directory with the virtual environment active, run

```sh
python catalog.py refresh > refresh.log 2>&1
python catalog.py cat | grep -i 'frankenstein'
python catalog.py refresh --offline
```

Use `--data DIR` **before** the subcommand to select another cache and snapshot.
The default `data/` directory is ignored by Git. Run one writer per directory.

- `refresh` downloads the public sitemap and compares its published editions
  with the previous snapshot and the OPF cache. A cache hit never contacts
  GitHub. Interrupted downloads resume with the first missing OPF. Refresh
  manually when new releases are needed.
- `refresh --batch-size 10 --delay 10` slows down GitHub requests. Defaults
  are 25 books per request and five seconds between requests. Bounds are
  1–50 books and at least one second. Requests are serial. The client
  observes [GitHub's rate limits](https://docs.github.com/en/graphql/overview/rate-limits-and-query-limits-for-the-graphql-api),
  backs off on throttling and server errors, and stops when quota runs out.
  Resume after the reported reset time. Authentication stays with gh.
- `refresh --offline` needs only the saved sitemap and OPFs. It rebuilds
  the same bytes with the same inputs and toolchain, without gh or a network.
- `refresh --force` refetches every OPF. Ordinary refreshes intentionally
  miss upstream corrections to existing books. To refresh just one, move its
  OPF out of the cache and run a normal refresh.
- If an edition disappears, review the reported URLs before rerunning with
  `--allow-removals`. Removed OPFs stay cached. Invalid XML, missing titles,
  inconsistent identifiers, incomplete downloads and duplicate IDs prevent
  replacement of the snapshot. The cache updates as each OPF passes validation,
  so a failed forced refresh can leave a mix of old and new OPFs.

## Inputs and output

The [sitemap](https://standardebooks.org/sitemap) contains author pages and
book URLs that are absent from the published catalog. Select book pages
with matching `/text` and `/text/single-page` entries. No book text is fetched.
The two sets must agree, and each listed book must have one valid record.
This detects missing metadata and inconsistent listings. If both listings
omit a new release, the script cannot detect it. Compare the total with the
[public catalog](https://standardebooks.org/ebooks) when auditing a refresh.

The [metadata specification](https://standardebooks.org/manual/1.9.1/9-metadata)
describes the relationship between canonical URLs and public GitHub
repositories. Replace path separators after `/ebooks/` with underscores,
truncate repository names to 100 characters and request only
`HEAD:src/epub/content.opf` via GraphQL. Validate the full canonical URL
against the OPF. The cached `sitemap.xml` and `opf/*.opf` are the inputs
for replay and later analysis, including zero or more Gutenberg citations.

`standardebooks.pb.gz` contains length-delimited
[Book](../../core/src/main/proto/morsebook/v1/book.proto) messages in canonical
URL order with no gzip timestamp. Each record contains

- an ID of `se-` followed by the first 32 hex digits of the canonical URL's
  SHA-256 digest, suitable for the app's filesystem-safe ID rules
- the first Dublin Core title, ordered creators as authors, and subjects.
  Missing authors or subjects produce empty lists and are counted in the log
- a single source with the STANDARD_EBOOKS provider and canonical URL.
  The publisher sets `Book.quality` to `KNOWN_COVER` when an OPF manifest
  item declares the `cover-image` property. Missing declarations and Gutenberg
  CSV records leave quality unset. No artwork is downloaded for ranking.
  Chapters and revision are unset. Only the diagnostic analysis reads
  Gutenberg citations from the raw OPFs. They do not determine membership.

`cat` emits one protobuf JSON object per line, omitting unset fields.
Both SE snapshots use this format. The combined Android stream additionally
contains Gutenberg books with `pg-<number>` IDs and the decimal download
number in `source.external_id`.

## Access and redistribution

For individual reading, use the download links on each book page or the
public source repository. The [new releases feed](https://standardebooks.org/feeds)
is public but partial. Full feeds require access through membership,
contribution or sponsorship. [Bulk downloads](https://standardebooks.org/bulk-downloads)
are a membership benefit. Don't share credentials or redistribute authenticated
feed responses. This tool needs neither of those services.

Standard Ebooks [describes its public-domain dedication](https://standardebooks.org/about/standard-ebooks-and-the-public-domain)
for its own work and assesses underlying works under US law. Check the
rights for the relevant jurisdiction before distributing text or artwork.

## Offline grouping analysis (#55)

After the Python setup above, run from `tools/standardebooks` with the
virtual environment active. The default inputs are `data/standardebooks.pb.gz`,
the matching `data/opf/` cache and `../../app/build/gutenberg/pg_catalog.csv.gz`.
Use `--data DIR` and `--gutenberg FILE` for other snapshots.

```sh
python -m unittest
python analyze.py > data/groups.json
```

The summary goes to stderr and the JSON report to stdout. Each entry in
`records` shows one Standard Ebooks edition, its distinct Gutenberg citations
and IDs that matched without a citation. Only OPF sources of the form
`gutenberg.org/ebooks/<number>` count. A citation can match the group key
(`matched`), fall outside the group (`different`), be filtered out of Find Books
(`excluded`) or be absent from the CSV (`missing`). A missing OPF stops the run.
`shared` maps reused Gutenberg numbers to Standard Ebooks URLs.
`groups` lists every non-singleton group in normalized key order with the
preferred edition first. See the [decision log](../../app/library-decisions.md#edition-grouping-study-55)
for examples and limitations.
