# Offline catalog

## Setup

Use Python 3.11+, [protoc 37.1](https://github.com/protocolbuffers/protobuf/releases/tag/v37.1)
and the official Python protobuf runtime. Only fetching new OPFs requires an authenticated [GitHub CLI](https://cli.github.com/). Run from the repository root.

```sh
cd tools/catalog
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements.txt
protoc -I../../core/src/main/proto -Iproto --python_out=. morsebook/v1/book.proto morsebook/v1/snapshot.proto
python -m unittest
```

If the JVM build already cached the matching compiler, the following can
replace the protoc command on Linux x86-64.

```sh
~/.gradle/caches/modules-2/files-2.1/com.google.protobuf/protoc/4.37.1/*/protoc-4.37.1-linux-x86_64.exe \
  -I../../core/src/main/proto -Iproto --python_out=. morsebook/v1/book.proto morsebook/v1/snapshot.proto
```

Regenerate the ignored Python bindings after changing either schema.
Neither code generation nor refresh runs in the Android build.

## Publish the Android catalog

Run from this directory after setup. Choose one command.

```sh
python build.py                    # maintainer refresh
python build.py --skip-se-refresh  # refresh only Gutenberg
python build.py --offline          # use the committed SE baseline and cached CSV
```

The maintainer command checks the sitemap and reuses records from the tracked
`standardebooks.pb`. Only new slugs need an OPF from the local cache or
GitHub. The publisher caches OPFs under `build/standardebooks/`.

For editions without a thumbnail, the publisher fetches the textless portrait
from `images/cover.jpg` in the edition's Standard Ebooks repository. It caches
JPEGs in `build/standardebooks/covers/` and encodes 48 × 72 px lossy WebP
at quality 20 without metadata. A 404, an unreadable image, or a JPEG larger
than 4 MiB leaves the edition text-only. The limit applies to downloads and
cached files. Transport failures stop the refresh after retries. Use `--force-se-refresh`
to refresh existing artwork and OPFs. The candidate snapshot carries the
encoded thumbnails, so offline replay from that snapshot needs no JPEG cache.
Older snapshots replay without artwork. Neither `--offline` nor
`--skip-se-refresh` fetches covers.

Only the diagnostic CLI writes the sitemap and OPFs in `data/`.
The tracked snapshot stays unchanged. Use `--allow-removals` after reviewing
disappearing slugs. CI needs no GitHub credentials.

The online modes download the [Gutenberg CSV](https://www.gutenberg.org/cache/epub/feeds/pg_catalog.csv.gz)
to `build/gutenberg/pg_catalog.csv.gz`. Use `--gutenberg FILE` to
change that cache location. Offline mode reads it without updating it.
Only English Text records qualify. Python normalizes Gutenberg LCNAF author
credits and splits raw CSV titles/subtitles in `gutenberg_splitting.py`, splits
subjects on semicolons, applies the [#55 rules](../../app/library-decisions.md#edition-grouping-study-55)
and emits a gzip stream of length-delimited `CatalogEntry` messages. Each
entry contains every matching `Book` in non-increasing quality order.
Provider, slug and numeric ID break ties. The builder sorts entries by the
first edition’s descending quality, then by its accent- and case-folded title
and ID. Android preserves that order. No text or chapters are bundled.

Every build discards the previous candidate in `build/` before reading
inputs. The default outputs are `catalog.pb.gz`, `standardebooks.pb` and
`manifest.json`. The manifest records the compressed digest and length,
counts and prospective release URL. Only publication creates that URL.
An alternate `--output FILE` still clears the default candidate. It replaces
FILE only after the combined stream passes verification. A failed build
discards partial outputs and preserves any previous export. Use one writer
at a time. Directory symlinks are resolved before checking for collisions
with inputs and caches. Output files themselves cannot be symlinks.

The committed snapshot and download caches survive. A successfully parsed
CSV can be reused even if a later step fails. Offline builds always start
from the committed snapshot unless you supply `--snapshot FILE` outside the
candidate paths. To replay a refresh with newly discovered editions, save
its source snapshot elsewhere before the next build and pass it explicitly.

Gradle ignores builder outputs during ordinary builds. It stages the pinned release under `catalog/build/generated/offlineCatalog/` and adds
it after Android asset merging, which would otherwise expand gzip files.
Only the combined catalog enters the app. APK assembly verifies its stored
ZIP entry against the manifest. To check reproducibility with the same
Python, protobuf and zlib versions, run

```sh
python build.py --offline --output /tmp/repeat.pb.gz
python build.py --offline
cmp /tmp/repeat.pb.gz build/catalog.pb.gz
```

## Catalog verification

After Python setup, run these commands from the repository root. Only the
first command may need the network. The comparison reads the committed
snapshot directly, even when a newer candidate or OPF cache exists.

```sh
./gradlew :catalog:resolveCatalog
python tools/catalog/verify_pin.py catalog/build/generated/offlineCatalog/catalog.pb.gz
```

| Gate | Responsibility |
| --- | --- |
| Gradle resolution | Validate the v1 manifest, stage the selected release and check compressed length and SHA-256. Python and Gradle require counts and byte length in 1–2,147,483,647. |
| Python in PR CI and release validation | Require one complete gzip member for `catalog.pb.gz` with no trailing bytes. Match the exact Standard Ebooks ID set, provider, source external ID (slug), title, subtitle, ordered author and subject lists, and thumbnail bytes. Reject duplicate Standard Ebooks IDs and installed fields. |
| Python generation | Read the encoded candidate back and compare scores with the builder inputs. Verify every edition and result tie-break using the producer sort keys. |
| Kotlin reader and audit | Decode complete frames and reject empty entries and installed fields. The audit checks that edition IDs are unique across both providers and verifies supported identities, counts and non-increasing scores. Run the named search and preference examples separately. |
| Android packaging | Check the exact compressed bytes in APKs and bundles against the pin. APKs must store the asset without recompression. |

The source snapshot requires an explicit OPF cover flag and rejects legacy
fields. The pair check compares shared metadata and thumbnail bytes. Cover declarations
exist only in the snapshot and quality exists only in the catalog, so a policy
change can precede the next release. For the one-time migration, all 1,557
original OPFs from the study and publisher caches matched the shared fields
of the previous snapshot and the 2026.12.23.1 pin. Each declared a cover.
Ordinary verification needs neither OPFs nor provider access.

## Catalog publication

**Publish catalog** runs at 09:17 UTC on alternate Mondays, counting whole
weeks from 2026-12-21. Off weeks stop before setup. Manual runs bypass the
calendar. Only a manual run can approve removals. Both modes refresh from
the tracked snapshot and compare each provider with the pin on main. More than 100 missing Gutenberg IDs or any missing Standard Ebooks ID blocks publication.
Additions never offset removals. Check the Actions summary and download the
catalog-removals JSON artifact for provider, ID, title, author and source.
A manual rerun with allow_removals enabled applies to its fresh inputs.
Enable `force_se_refresh` on a manual run to re-fetch all Standard Ebooks OPFs
and covers instead of reusing records from the tracked snapshot.
Scheduled and manual runs publish eligible changes by default. Disable publish for a dry run.

Ordinary CI runs offline Python fixtures and checks the committed pair after Gradle resolution.
PRs that change the proto directory, Buf configuration or CI workflow download
the pinned Buf CLI and run `buf breaking` against the
PR base. The rules protect field names, numbers, types, cardinality, oneof
membership, enum values and reservations. Retiring a field requires reserving
its number.

1. Install the `morsebook-catalog-publication` GitHub App only on this repository
   with Contents and Pull requests
   read/write permissions. Create the `catalog-publication` Actions environment,
   restrict deployment to `main`, and set environment variable
   `CATALOG_APP_CLIENT_ID` to the app's **Client ID** from its General settings.
   Set environment secret `CATALOG_APP_PRIVATE_KEY` to the PEM. Enable release
   immutability where available. The installation token lets the promotion
   trigger ordinary PR CI. Never supply it to the validation job.
2. Dispatch **Publish catalog** on `main` with all inputs off.
   The refresh uses the job's read-only GitHub token for `gh api graphql`
   access to public Standard Ebooks OPFs. It fetches both providers, compares
   all Standard Ebooks records in the two assets and checks for duplicates.
   For a new candidate it runs the production reader
   and eight searches, checks the normal and fixture
   APKs, and runs `.maestro/offline-catalog.yaml` alone on an offline Pixel 6.
   Review any missing editions before explicitly allowing removals. The override
   cannot waive empty inputs or integrity checks.
3. Dispatch with **publish** enabled to rebuild and repeat all gates. The
   publisher checks the tested commit, artifact fingerprints and draft asset
   digests, then publishes `catalog-YYYY.MM.DD.N` without selecting Latest.
   Keep published assets indefinitely. Publication alone leaves Android builds unchanged.
4. Review the latest commit on `automation/catalog-update`. Check the release
   link, digest, removal override and count changes against main. Only
   `catalog/manifest.json` and, when changed, `tools/catalog/standardebooks.pb`
   should appear. Squash-merge after full CI passes. There is no automatic merge.

Compare SHA-256 of the uncompressed framed catalog with main. Compressed
size and digest still protect the release, cache and archive. An identical
stream clears the automation branch if present. For changes, reuse a published
release newer than the main pin with matching catalog and snapshot streams
after verifying all three assets. The publisher logs invalid pending releases
and continues looking for a verified match.
A closed PR allows a fresh proposal. Dry runs leave releases, branches and PRs untouched.

Reserve `automation/catalog-update` for the publication App and allow it to
force-push and delete that branch. Each promotion replaces the branch with
one signed data commit based on the tested main, then updates the open PR or
creates one. The publisher checks the existing commit and paths and uses
an explicit Git lease to guard against concurrent edits. If main changes
during publication or a branch check fails, inspect the run before retrying.
Keep manual recovery changes on a separate branch.

Before validation, the workflow compares the candidate to the committed baseline.
It then runs the following from the root of a **disposable checkout** with a
job-local Gradle home. The future URL need not exist. Seeding verifies the exact
candidate before the regular resolver runs. Publication uses a clean checkout
of the tested commit and verifies the fingerprint covering the candidate files,
removal override and validation decision.

```sh
cp tools/catalog/build/manifest.json catalog/manifest.json
./gradlew :catalog:seedCatalogCache -PcatalogFile=tools/catalog/build/catalog.pb.gz
./gradlew :core:validateCatalog :app:assembleDebug
```

If promotion fails, inspect the release URL in Actions and rerun the workflow.
Each retry fetches fresh provider inputs. Changes since publication can produce
a different candidate and a new release. Leave failed drafts and occupied tags
for maintainer review.

### Recover a specific published release

1. Check the release URL and original validation run. Inspect any existing
   automation branch and proposal. Start a separate recovery branch from current
   main and download all three assets into a fresh directory outside the checkout.
   Check each file's SHA-256 and size against the GitHub release asset metadata.
   Confirm the manifest version and URL match the release tag and verify the
   compressed catalog digest and length against the manifest.
2. With the Python bindings and dependencies installed, resolve the main pin
   with `./gradlew :catalog:resolveCatalog`. From the repository root, run
   `PYTHONPATH=tools/catalog python -c 'import release, sys; from pathlib import Path; release.validate_candidate(Path(sys.argv[1]), Path("catalog/build/generated/offlineCatalog/catalog.pb.gz"), False)' /path/to/downloads`.
   Review the removal summary and any `removals.json` against current main.
   If the removal limit blocks recovery, obtain explicit maintainer approval
   for those removals before repeating the check with `True`. Resolve all
   other validation failures before proceeding.
3. Copy only the verified manifest to `catalog/manifest.json` and the snapshot
   to `tools/catalog/standardebooks.pb`. Open a PR linking the release and
   validation run. Disclose actual removals and any override. Resolve stale
   proposals and repeat the comparison if main changes. Require full CI and
   human review before merging.

### Roll back a promotion

First identify a compatible source snapshot for the target release. For
`2026.12.23.1`, use the migrated snapshot from #77 with its unchanged pin.
Earlier `Book` snapshots lack the explicit cover flag and fail current CI.
If no migrated snapshot exists, rebuild the target edition set from its
original OPFs, preserving the canonical slug order. Never infer cover flags
from scores. If those OPFs are unavailable, restore the matching historical
tooling, verifier and snapshot together on a recovery branch and run that
revision's checks.

For a data-only promotion between compatible snapshots, revert the squash
commit on a branch from main. Use the actual promotion commit in place of
`SHA`. For a mixed commit, restore only the target manifest and compatible
snapshot instead of running `git revert`. Then verify the pair and rebuilt APK.

```sh
git revert SHA
./gradlew :core:validateCatalog :app:assembleDebug
python tools/catalog/verify_pin.py catalog/build/generated/offlineCatalog/catalog.pb.gz
unzip -p app/build/outputs/apk/debug/app-debug.apk assets/catalog.pb.gz | sha256sum
```

Compare with the restored manifest, then submit the rollback for full CI and
review. Keep both releases.
Installed apps retain their bundled catalog until the app is updated.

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
- If an edition disappears, review the reported slugs before rerunning with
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

`standardebooks.pb` contains uncompressed length-delimited
[SourceEdition](proto/morsebook/v1/snapshot.proto) messages in canonical
slug order. Each record contains

- an ID of `se-` followed by the first 32 hex digits of the canonical URL's
  (`https://standardebooks.org/ebooks/<slug>`) SHA-256 digest, suitable for the
  app's filesystem-safe ID rules
- the main Dublin Core title (plus optional `title-type="subtitle"` subtitle),
  ordered creators as authors, and subjects. Missing authors or subjects produce
  empty lists and are counted in the log
- a single source with the STANDARD_EBOOKS provider and bare slug (e.g.
  `jane-austen/pride-and-prejudice`) in `source.external_id`
- `has_cover`, true when a manifest item declares `cover-image`
- optional `cover_art.thumbnail_webp` in publisher snapshots, copied to the
  matching catalog edition and preserved in the installed `book.pb`

Generation scores every edition from scratch. A declared cover scores 60.
All other editions, including Gutenberg CSV records, score 40. Thumbnail availability
does not affect ranking. The resulting `Book.quality` travels in the published catalog.
The app reads an absent score as zero. Scoring changes apply to retained and
new records together without a forced refresh. Only the diagnostic analysis
reads Gutenberg citations from the raw OPFs. They do not determine membership.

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

After the Python setup above, run from `tools/catalog` with the
virtual environment active. The default inputs are `data/standardebooks.pb`,
the matching `data/opf/` cache and `build/gutenberg/pg_catalog.csv.gz`.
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
`shared` maps reused Gutenberg numbers to Standard Ebooks slugs.
`groups` lists every non-singleton group in publisher result order with the
preferred edition first. See the [decision log](../../app/library-decisions.md#edition-grouping-study-55)
for examples and limitations.
