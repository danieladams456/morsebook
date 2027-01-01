# Library decision log

## Finding and adding a book

**Find Books** opens from the plus button in **Library**. Typing searches title, subtitle and author together. Every term must match, in any order, ignoring case and accents. A 150 ms pause between edits avoids scanning on every keystroke. Matching is binary. The builder sorts the catalog by descending quality of the first edition, then accent- and case-folded title and edition ID. Android filters the results in file order. Return up to 100 matches and prompt for refinement if more exist. The builder assigns `Book.quality`. Missing scores read as zero.

**Book Details** shows the catalog cover (on-demand preview or procedural fallback over the shared cover-tinted backdrop), title, subtitle, author, and unboxed subjects below a single hairline rule (omitting source/provider badges on the details screen while keeping provider disclosure in edition-fallback and history-reset confirmation dialogs). Back returns to the same search. **Add to Library** shows progress while the book downloads and opens the local **Book** screen once the chapters are ready. Back from there returns to **Library**. The listener chooses when to play. Revisiting an installed edition offers **Open in Library**.

### Offline search measurements

Pixel 6 API 34 emulator, three fresh Android runtime processes per catalog.
The baseline used the #57 reader and the same 62,161 Gutenberg records,
one edition per entry. The combined catalog held 63,717 editions across
62,430 entries. Values are medians of three runs.

| Catalog | Open and first search | Median query | 95th percentile query | Retained Java heap |
| --- | ---: | ---: | ---: | ---: |
| Gutenberg | 14.32 s | 60.0 ms | 81.3 ms | 64.6 MiB |
| Combined | 14.58 s | 64.8 ms | 87.0 ms | 60.9 MiB |

The harness ran the dexed core with Android's app_process. Open includes
reading the index and searching for “pride prejudice”. The heap estimate
is the change in used Java heap after requesting GC. Each process ran ten
cycles of “a”, “pride prejudice”, “dickens”, “carroll alice” and “xxxxxx”
with limit 101, excluding UI and debounce. Cold times varied from 12.9 to
16.0 seconds and heap estimates overlapped. Treat these as emulator
measurements under variable host load. Cold loading remains expensive.

## Catalog and storage

The [standalone Python build](../tools/catalog/README.md#publish-the-android-catalog)
combines the tracked Standard Ebooks snapshot and the cached English texts
from the [Gutenberg catalog](https://www.gutenberg.org/ebooks/offline_catalogs.html).
It applies the #55 rules below and keeps every edition in preference order.
The cached run for #56 grouped 63,717 editions into 62,430 entries in
4,285,600 compressed bytes. Android packages the gzip stream of
length-delimited `CatalogEntry` messages as `catalog.pb.gz`. Core searches only
the title, subtitle and authors of the first supported edition in each entry. Find Books
displays that edition. The index retains the ordered editions for fallback and
exact-ID repair. Entries without a supported edition are skipped before the
result limit.

A search result (`CatalogBook`) retains the ordered editions. An exact lookup
returns a `CatalogEdition` for repair. Only acquisition I/O errors and declared
conversion failures allow the coordinator to try remaining supported editions in file
order, even across editions from the same provider. Disclose a switch before
opening the alternative with its own ID, installed text and progress. Cancellation,
storage failures, programming errors and explicit repairs never switch editions.
If a damaged copy turns up among the alternatives and its download fails, keep
trying the remaining editions. Choosing **Repair book** targets only that copy.

The source identifies the provider and its download identifier.
Only the offline study reads Gutenberg citations. Standard Ebooks
stores its bare slug (e.g. `jane-austen/pride-and-prejudice`) in
`source.external_id` and uses `se-` plus the first 32 hex digits of the
canonical URL’s (`https://standardebooks.org/ebooks/<slug>`) SHA-256 hash.
Duplicate IDs fail generation. The v1 catalog and source snapshot omit
chapters and revision, including an explicitly empty revision. Installation
and repair use only the downloaded text’s revision when known. PR CI checks
the [pin and snapshot together](../tools/catalog/README.md#catalog-verification)
using provider facts so scoring changes can precede a catalog update. A different edition
can become preferred on refresh. Installed metadata, bookmarks and Last
Played stay under the original edition ID even if it leaves Find Books.

Adding a Gutenberg edition needs a network connection. The app requests Gutenberg’s UTF-8 plain text, with a two-minute download deadline and an 8 MiB input limit for in-memory normalization. Downloads and normalization run outside the library lock so playback can continue. Imported chapters and their manifest become visible together through one directory rename. The catalog assigns `pg-<number>` as the Library ID and directory name. The source’s external ID supplies the Gutenberg download number. Playback, chapter browsing, and system media controls share the same local library.

## Standard Ebooks

Because `standardebooks.org/ebooks/<slug>/downloads/*.epub` requires interactive
human verification (hCaptcha) for unauthenticated clients, the app fetches
Standard Ebooks source directly from the public GitHub repository
(`https://github.com/standardebooks/<repo>.git`, deriving `<repo>` by replacing
`/` with `_` and taking the first 100 characters, matching `CoverRepository` and
`tools/catalog/github.py`).

Instead of downloading full GitHub repository archives (which bundle hundreds of
megabytes of raw `images/cover.source.*` and `images/illustration-*.jpg` artwork
before `src/`), `app.git.GitPartialClient` performs an in-memory Git Smart HTTP
v2 partial clone against `git-upload-pack` (HTTPS-only, redirects disabled) in
three requests: `ls-refs` for `HEAD`, a shallow `filter blob:none` tree fetch,
and a single blob packfile fetch restricted to `src/META-INF/container.xml`,
`src/epub/*.opf`, and `src/epub/**/*.xhtml` (skipping symlinks and submodules).
Each request has a two-minute HTTP deadline. Limits are 64 KiB for
`ls-refs`, 1 MiB / 256 objects / 16,384 tree entries for the tree pack, 16 MiB
compressed / 16 MiB total text / 4 MiB per document / 4,096 files / 64 delta
depth for the blob pack, and 96 levels of XML nesting, with SHA-1 verification
of packfile trailers and resolved objects. The reader matches the OPF identifier
to `https://standardebooks.org/ebooks/<slug>` and stores the 40-character Git
`HEAD` commit SHA as `Book.revision` (since `dcterms:modified` in source
`content.opf` stays fixed at the initial release date until `se build` runs).

Each playable linear spine document becomes one chapter. Its XHTML title
labels the chapter. Nested headings, literary introductions, letters,
paragraphs and verse stay in the text; `<math>` elements emit their `alttext`
attribute when present. Navigation, publisher pages, notes,
note references and images are excluded. Both providers share Morse
character normalization.

### Conversion checks

The ten comparison books below yielded 14, 33, 50, 61, 12, 140, 31, 38,
46 and 43 playable chapters respectively. Further checks covered Whitman’s
*Leaves of Grass* (39), Shakespeare’s *Hamlet* (7), Chekhov’s *Short Fiction*
translated by Constance Garnett (192), and Homer’s *Odyssey* translated by
William Cullen Bryant (26). All 14 compatible EPUBs yielded text. Checks
covered extraction, chapter counts and opening and closing chapter titles.
A full editorial review remains outside this sample.

## Unavailable books

On startup, the Library checks each installed copy independently. Books with unreadable or invalid metadata or missing or empty chapter files appear as **Unable to load**. The row shows the title when it can be recovered safely and the folder ID otherwise. Startup continues without a prompt. Playback and reading history restoration skip these books.

Tapping the row offers **Repair book**, **Remove book** or **Cancel**. Repair looks up the exact edition in the offline catalog, including editions grouped behind another provider. Adding a damaged edition through Find Books or edition fallback also repairs it. Healthy copies open immediately. Pending deletions block repair.

Repair downloads and validates a replacement before changing the old files or history. When chapter counts and ordered titles match and the old chapter IDs are usable, repair keeps those IDs, read status and Last Played. For every partial chapter, repair uses core’s `seekToWord` on the staged text and saves the latest playable word start at or before the old UTF-16 offset, falling back to the first playable word. Room, the progress bar and the paused highlight then use the same position. Changes within a chapter can still shift the saved passage. If the chapter lists cannot be matched, the listener must confirm resetting that edition’s history. Canceling leaves the original copy untouched.

Confirmed replacements wait in `books/.repairs/<id>` while Room updates history. The Library moves the old directory to trash and publishes the replacement by rename. Startup retries unfinished repairs before restoring playback. Repeating a reset or word lookup is safe because the replacement cannot be played until publication.

## Deleting a book

**Delete book** on the Book screen asks for confirmation and returns the listener to Library. It clears that edition’s bookmarks, read status, and Last Played entry. Playback of another book continues. Adding the deleted edition again from Find Books downloads a fresh copy.

Before moving files, the coordinator reserves the edition on the playback worker. If selected, the worker invalidates pending Play requests and pauses at the audible word. The selection and bookmark remain intact during quarantine. Commands targeting the reserved edition cannot restart playback or alter history. Successful rollback leaves the selection paused until explicit Play. A committed deletion or failed rollback removes that edition from live playback state before releasing the reservation.

Deletion completes when the library entry and reading history are gone. If files remain, the app retries cleanup at startup and when adding that edition again. Cleanup of an old copy cannot clear a new copy’s reading history. If history removal fails, the app restores the book when possible. Otherwise it keeps the book unavailable until startup recovery completes.

## Cover art

Full-resolution covers are downloaded on demand and stored outside `book.pb` so the v1 protobuf schema stays untouched and installed manifests remain immutable after publication. List screens (**Library** and **Find Books**) rely solely on catalog thumbnails and never initiate cover network requests.

### Sources and normalization

Cover URLs are derived deterministically from `Book.source`:

- **Standard Ebooks**: take the bare slug from `Book.standardEbooksSlug()`, replace `/` with `_`, take the first 100 characters (matching `tools/catalog/github.py`), and fetch `https://raw.githubusercontent.com/standardebooks/<repo>/master/images/cover.jpg`. Titled EPUB covers are never extracted.
- **Project Gutenberg**: fetch `https://www.gutenberg.org/cache/epub/<number>/images/cover.jpg`.

`NetworkCoverFetcher` derives a per-caller client from `MorseApplication.httpClient` via `newBuilder()` (sharing OkHttp’s connection pool and dispatcher) and enforces a 4 MiB wire cap, 15 s connect and 30 s read timeouts, a 60 s OkHttp `callTimeout`, status-code and `Content-Type` inspection before reading the body (non-image 200 responses such as HTML error pages fail transiently; unsupported `image/*` types classify as unavailable), and HTTPS-only redirects (`followSslRedirects(false)`, rejecting HTTP downgrades). Downloaded bytes are checked with `inJustDecodeBounds` before decoding: only JPEG, PNG and WebP portraits with `width >= 240`, aspect ratio `height / width` in `1.15..1.9`, and bounded source dimensions/pixels are accepted. Valid images are decoded with power-of-two `inSampleSize`, scaled preserving aspect ratio to fit within `600 × 900` px without upscaling, and encoded as lossy WebP (quality 82) before touching disk.

### Two-layer cache and install ordering

- **Layer 1 (`CoverLoader` over `CoverCache` in `cacheDir/covers/` and `CoverFetcher`)**: `CoverCache` is a pure disk store storing transcoded covers under lowercase hex `SHA-256(url)` using temp-file + atomic rename; each hit checks expiry and updates `lastModified`, and each write removes stray `.tmp` files and entries older than 14 days, then evicts oldest-`lastModified` entries until total size is at most 20 MiB. `CoverLoader` orchestrates URL fetches over `CoverCache` and `CoverFetcher`: distinct-URL fetches/transcodes are capped at 3 concurrent permits to bound peak memory and sockets, while concurrent callers for the same URL share one fetch via ref-counted cancellation—leaving **Book Details** cancels a sole preview waiter, while adding the book hands off a second waiter before the catalog browser closes so the in-flight fetch finishes once and promotes into the book directory. Definitive misses are cached in memory (capped at 500 URLs) for the session; transient failures enter a 15-second cooldown.
- **Layer 2 (`books/<id>/` via `CoverRepository` + `LibraryCoordinator`)**: **Add to Library** and **Repair book** download and publish chapter text and `book.pb` only—cover failures or latency never block or fail installation. Post-install promotion and **Book** / **Now Playing** navigation persist the cover atomically to format-neutral `books/<id>/cover.img` (or 0-byte `books/<id>/.cover-unavailable` on HTTP 404/410, oversize > 4 MiB, or invalid/non-portrait images) through `LibraryCoordinator`'s mutation lock without pausing playback. Transient errors (offline, DNS, timeout, HTTP 429/5xx, bad redirects) persist nothing and retry once on a subsequent navigation after the cooldown. Missing, empty or corrupt cover files never fail `LocalLibrary` validation or mark a book **Unable to load**. Deleting a book removes its cover state with its directory; repairing replaces the directory atomically and re-promotes or re-fetches post-repair.
- **Offline test hook**: `MorseApplication.createCoverFetcher()` returns `null` in `FixtureApplication` (device/Maestro journeys) and unit-test applications, and `FixtureRunner` disables the fetcher via `MorseApplication.disableCoverFetcher()` before app creation during instrumentation tests. When disabled, `CoverLoader.peek()` and `CoverLoader.load()` still serve/promote any existing local cache hit with zero network calls, returning `Disabled` on a cache miss, and `CoverRepository` never writes `.cover-unavailable`.

### Display treatment and in-memory bitmap cache

- **In-memory LRU cache and off-thread downsampling (`CoverBitmapCache`)**: `MorseApplication` owns a lazy `CoverBitmapCache` backed by `android.util.LruCache` bounded by bitmap `allocationByteCount` (`min(maxMemory / 8, 24 MiB)`, floor `4 MiB`) and hooks `onTrimMemory` / `onLowMemory`. Entries are keyed by source identity (file path or immutable `ByteString`) plus target pixel dimensions `(targetWidthPx, targetHeightPx)` so list thumbnails decode with power-of-two `inSampleSize` without colliding with hero sizes. Bitmaps are always software `ARGB_8888` (compatible with AndroidX Palette in `CoverTint.kt`) and are never recycled on LRU eviction because Compose / RenderThread may still draw an evicted bitmap on the current frame. Synchronous `peek*` lookups touch only memory (zero disk I/O on the main thread); off-thread loads on `Dispatchers.IO` coalesce concurrent decodes per key with a cancellation-safe gate, verify `(length, lastModifiedMillis)` stamps—falling back to a SHA-256 content-digest check when `mtime` advances on a same-length file so `CoverCache.peek()` access-time touches do not invalidate unchanged Layer 1 covers—and automatically re-decode or evict genuinely changed or removed files.
- **Settled display treatment (`BookCoverArt`)**: Both Standard Ebooks paintings and Project Gutenberg covers render clean and full-bleed (`ContentScale.Crop`) inside a consistent 2:3 rounded frame (`Mini` 24×36, `Thumbnail` 32×48, `Compact` 48×72, `Hero` 160×240, or arbitrary 2:3 widths)—with no text overlay, no scrim or Morse motif over paintings, and no left-edge spine sheen. A subtle size-scaled ambient drop shadow and a whisper-thin 1 px translucent edge highlight (`rgba(255, 255, 255, 0.09)`) keep dark covers distinct on both `#0F131A` canvas and `#151B25` card surfaces. Sources resolve off-thread without network requests in priority order (installed `cover.img` → Layer 1 disk cache → embedded `thumbnail_webp` → consistent 2:3 tonal fallback slot pluggable via `LocalCoverFallback`), falling through automatically if a higher-priority source is missing or corrupt.

### Procedural generated album art (`#95`)

- **Pure vector Canvas rendering (zero cache pressure)**: Rather than rasterizing and caching bitmaps in `CoverBitmapCache` or on disk, procedural covers draw directly on Compose `Canvas` from a lightweight deterministic `ProceduralCoverSpec` (backed by a shared Android `Canvas` helper `drawProceduralCover` + `renderProceduralCoverBitmap` ready for `#103` lock-screen/MediaSession artwork). This stays vector-sharp at any DPI with zero LRU memory pressure and zero scroll jank.
- **Deterministic dark literary bookcloth palette & backdrop synergy**: Each book hashes `book.id` (falling back to `book.title`) via SHA-256 into 7 curated dark muted cloth tones (Navy, Forest, Oxblood, Umber, SlateTeal, Plum, Olive), paired with Antique Gilt (`#DDA85B`, ≥ 4.5:1 contrast across every tone). Coverless books feed their tone's `seedColor` directly into `calibrateCoverTint` via `LocalCoverFallbackTint`, giving single-book atmospheric backdrops rich, deterministic color washes without running Palette quantization.
- **Monogram & tier styling**: Leading quotes/punctuation and English articles (`The`, `A`, `An` followed by whitespace) are skipped when a playable letter or digit follows, with NFKD accent folding and Latin ligature expansion (`Æ`/`Œ`/`ß`/`Ł`/`Ø`/`Đ`/`Þ`) mapped to ITU Morse dots/dashes matching `:core` (falling back to a symmetrical gilt ornament + `· − ·` for non-Latin/symbol-only titles). Sizes `< 96 dp` (`Mini`, `Thumbnail`, `Compact`) render a crisp single-rule gilt frame, centered serif initial, and Morse mark; sizes `>= 96 dp` (`Hero`, Book Details, Now Playing Hidden mode) render a refined title-less monogram edition with double-rule gilt border, corner diamonds, filigree dividers, serif initial, and Morse mark—matching full-res textless artwork cleanly without duplicating adjacent titles or authors.

### Now Playing spatial layout & atmospheric backdrop (`#94`)

- **Compact cover-above-prose layout (no full-bleed cover behind text)**: Placing full-bleed cover art behind synchronized serif prose degrades contrast and clutters reading. Instead, Now Playing uses a compact 48×72 dp (`CoverArtSize.Compact`) 2:3 cover at top-left paired with serif book/chapter titles and quiet sans author to the right (~76–88 dp header below a bare 48 dp Back bar, dropping the `"Now Playing"` heading text and any top-bar WPM/Hz pill). This reserves the primary vertical viewport budget (~470–580 dp on standard phones) for the open borderless reading surface above the bottom progress and transport dock.
- **Shared cover-tinted atmospheric backdrop (`CoverBackdrop`)**: Single-book screens share `CoverBackdrop` + `rememberCoverTint` (adopted first by Now Playing in `#94`, ready for Book `#100` and Book Details `#101`). Active cover bitmaps extract a dark-calibrated tint off-thread via `extractCoverTint` (while coverless editions plug into `LocalCoverFallbackTint`), fading vertically into `#0F131A` by 56% screen height so every stop maintains ≥ 4.5:1 WCAG AA contrast for all text tokens, and smoothly crossfading over 400 ms on Book changes.
- **Subtle playback state cues**: The solid `#DDA85B` circular Play/Pause hero button adds a thin concentric circular loading ring during `Phase.Starting` (absent while paused or playing), paired with a gentle non-bouncy cover scale spring between paused/starting (`0.94×`) and playing (`1.0×`).

### Now Playing transport controls, progress metadata & playback settings drawer (`#96`)

- **3-slot transport row**: Manual `Next` and `Restart` buttons are retired from Now Playing (listeners switch chapters from the Book screen while automatic chapter continuation stays active). The bottom dock centers on three balanced slots: bare `Back 15s` (`playback.seekBy(-15.seconds)`), solid `#DDA85B` circular Play/Pause hero button, and a bare CW settings trigger pairing `MorsebookIcons.PlaybackSettings` with stacked live bold `WPM` and regular `Hz` tabular-numeral readouts.
- **Character-weighted progress percentages (no time durations)**: A single `#DDA85B` chapter progress bar pairs bare chapter `%` (left, `#DDA85B`) with full-book `Book N%` (right, muted `#76859C`). Full-book progress weights chapters by UTF-16 character length (read = 100%, partial/active = audible or saved word offset, unread = 0), rounding to the nearest integer while capping unfinished chapters and unfinished books at `99%` so `100%` displays only once marked read.
- **Playback settings modal bottom sheet (`#222C3D`)**: Houses single-row controls separated by `#263144` hairlines with `#1A222F` recessed control wells: `CW speed` (`±1 WPM`), `Sidetone` (`±10 Hz`)—both supporting tap and press-and-hold auto-repeat (400 ms initial delay, 80 ms repeat interval) with 48 dp touch targets—and a compact 3-way `Reading text` selector (`Full` | `Completed` | `Hidden`) wired directly to live persisted state.

### Now Playing reading surface & three text modes (`#97`)

- **Open borderless reading surface**: Prose sits directly over `#0F131A` (no card box around reading text) in built-in `FontFamily.Serif` (`#ECEFF5`), dynamically scaling its visible line count to the remaining viewport height between the header and transport dock. The active word highlights with a rounded `#3D2D16` (`primaryContainer`) pill, `#F9DFA8` (`onPrimaryContainer`) glyph color, and subtle `#DDA85B` bottom accent bar without re-measuring the full chapter layout on word ticks. Manual scrolling surfaces a floating `#222C3D` / `#DDA85B` `↓ sync to audio` pill.
- **Default text mode (`Full`)**: First-launch default (`DEFAULT_TEXT_MODE = PlaybackTextMode.FullText`) displays the full synchronized chapter text so listeners immediately see live highlighting, tap-to-seek, and manual scroll + sync to audio.
- **Completed mode (`PlaybackTextMode.CompletedWords`)**: Conceals upcoming prose and the currently transmitting word until its final dit/dah finishes (`ChapterPassage.completedWord`), attaching immediate trailing closing/sentence punctuation so punctuation lands naturally with its word. Displays a subtle gilt listening caret (`|`) after the latest completed word (gently pulsing while playing, steady while paused mid-chapter, hidden upon chapter completion), shows a quiet muted prompt (`"Words appear as you hear them."`) only when paused before any word has finished, supports manual scroll + `sync to audio` without interrupting scrolling as new words arrive, and restricts tap-to-seek strictly to revealed words.
- **Hidden mode (`PlaybackTextMode.Hidden`)**: Omits the compact header and reading surface cleanly (without preview disk I/O or a `"Reading text hidden"` pill), centering larger 2:3 cover art (`CoverArtSize.Hero`, scaling down proportionally on short screens with the same paused/playing scale spring) above centered serif book/chapter titles and quiet sans author.

## Turning text into chapters

The sample set covered Alice’s Adventures in Wonderland (11), Frankenstein (84), A Tale of Two Cities (98), Pride and Prejudice (1342), The Adventures of Sherlock Holmes (1661), Moby-Dick (2701), Dracula (345), Tom Sawyer (74), Huckleberry Finn (76), and Treasure Island (120).

Both providers share HTTP deadline and byte-limit enforcement. A Gutenberg download requires a recognized start marker. Validation and chapter extraction use the same marker rules, including an initial BOM, horizontal indentation and CRLF line endings. An HTML error response fails even with HTTP 200.

The normalizer strips Gutenberg’s outer markers and boilerplate, recognizes numbered chapters and letters, and falls back to standalone Roman-numeral headings. Listeners can skip a table of contents. Keep it and other opening material as **Opening pages** when they precede the first playable chapter. A repeated heading never justifies dropping earlier text or inferring a new book. Keep the original title and append a count to later occurrences, such as **Chapter I (2)** and **Chapter I (3)**. Editions with no recognized headings use the book title for a single chapter.

Normalization folds accented letters, standardizes quotes and dashes, and keeps paragraph boundaries. A nonfinal line of at least 55 characters indicates likely hard-wrapped prose. Short-lined paragraphs retain their line breaks. Heading detection and the distinction between verse and wrapped prose are heuristics, particularly for illustrated editions and anthologies. Chapter lengths and bookmarks use offsets in the saved, normalized text.

## Edition grouping study (#55)

The study evaluated grouping by exact normalized title and author list.
The catalog keeps all editions of each work. Apply the
same rule within and across catalogs. Citations describe source material
and never join groups. No manual decisions or per-book exceptions are needed.

- Keep every word and number in the catalog title, including subtitles,
  dates and volumes. Case-fold, apply Unicode NFKD, remove combining marks
  and split on punctuation and whitespace. Apply the same folding to names.
- Use Standard Ebooks creators and Gutenberg credits without trailing
  bracketed roles. Remove simple trailing life dates from Gutenberg names,
  move the family name before the first comma to the end, then sort the
  normalized names in both catalogs. Leave empty keys and sole authors
  “Various” or “Anonymous” separate.
- For Gutenberg given names such as “F. Scott (Francis Scott)”, omit the
  parenthetical expansion from the key only when both forms have the same
  number of words, at least one initial expands and every other word agrees
  or expands from its initial. Keep the original credits for display.
  Preserve middle names and coauthors. Aliases can still prevent matches.
- Order editions by non-increasing book quality score. For equal scores,
  prefer Standard Ebooks in ascending slug order, followed by
  Gutenberg editions in descending numeric ID order. This is deterministic
  for a snapshot. A new ID can change the default, and the metadata gives
  no evidence that higher numbers mean better texts.
- Flag possible translations, periodicals, collections and numbered parts
  using contributor roles, subject and title cues. These diagnostics have
  no effect on grouping. They can miss differences in contents or wording.

### Local results

The [offline report](../tools/catalog/README.md#offline-grouping-analysis-55)
used compressed snapshots with SHA-256 prefixes `f9bb7c0e5548` (Standard
Ebooks) and `66847ed72335` (Gutenberg), plus the corresponding cached OPFs.

Of 1,556 Standard Ebooks editions, 299 cited zero Gutenberg IDs, 1,140 cited
one and 117 cited several. All 1,851 distinct IDs were present among the
62,161 English texts. Fourteen IDs were reused. Of 1,866 edition-to-source
pairs, 673 grouped together and 1,193 stayed separate. Another 264 pairs
grouped without a citation. Checking parenthetical expansions recovered
150 of the 246 cited pairs with matching titles and different author keys,
plus 30 uncited pairs. Dropping middle names also merged different presidents
with the same title, so we kept them.

The combined catalog falls from **63,717 to 62,430** results before any
query or display limit. The 1,088 groups include 798 mixed groups and 290
Gutenberg-only groups. The 157 flagged groups account for 177 of the 1,287
rows saved. The other groups account for 1,110. These counts estimate the
change in catalog size. Accuracy depends on the underlying metadata.

### Examples

| Case | Automatic outcome |
| --- | --- |
| The Great Gatsby | F. Scott Fitzgerald matches Gutenberg’s “Fitzgerald, F. Scott (Francis Scott), 1896-1940” without a citation. |
| State of the Union Addresses | Gutenberg 5047 and 5049 remain separate because George Bush and George W. Bush have distinct author keys. |
| Frankenstein | Gutenberg 84, 41445 and 42324 group under 42324. Standard Ebooks cites 42324 but stays separate. Its shorter title omits “or, The modern Prometheus” and Mary Shelley lacks the middle name Wollstonecraft. |
| Pride and Prejudice | Standard Ebooks leads 42671 (cited, with an editor) and 1342 (uncited). The play 37431 stays separate. |
| Punch | 8643 and 10143 share volume 153 but retain July 4 and July 11, 1917. Both also credit Various. |
| Another Study of Woman | 78270 (Milburn) leads 1714 (Bell and Marriage). The higher ID picks a different translation. The study report retains both translations. |
| Chekhov | Short Fiction and The Duel both cite 13505, The Duel and Other Stories. All three stay separate. Merging on citations would conflate a story with collections. |
| Gibbon | Volume 1 groups 890 and 731. Volume 2 groups 891 and 732 separately. |

After generating the report, run from `tools/catalog` in the same
environment to inspect the original credits, group membership and citations.

```sh
python - <<'PY'
import json
import analyze

with open("data/groups.json") as stream:
    report = json.load(stream)
pg, _ = analyze.gutenberg(analyze.GUTENBERG)
for number in (5047, 5049, 8643, 10143, 37431):
    print(pg[number])
for group in report["groups"]:
    if (group["preferred"] in {"pg-42324", "pg-78270", "pg-890", "pg-891"}
            or group["title"] in {"pride and prejudice", "the great gatsby"}):
        print(group)
for record in report["records"]:
    for link in record["citations"]:
        if link["number"] in {42324, 42671, 13505}:
            print(record["edition"], link, record["uncited_matches"])
PY
```
