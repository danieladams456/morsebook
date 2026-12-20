# Library decision log

## Finding and adding a book

**Find Books** opens from the plus button in **Library**. Typing searches title and author together. Every term must match, in any order, ignoring case and accents. A 150 ms pause between edits avoids scanning on every keystroke. Results show the first 100 matches in title order, with a prompt to refine broader searches. The CSV snapshot has no popularity field.

**Book Details** shows the catalog title, author, subjects, and Gutenberg edition number. Back returns to the same search. **Add to Library** shows progress while the book downloads and opens the local **Book** screen once the chapters are ready. Back from there returns to **Library**. The listener chooses when to play. Revisiting an installed edition offers **Open in Library**.

## Catalog and storage

The JVM catalog builder downloads Gutenberg’s compressed CSV. Gradle keeps the downloaded snapshot and generated search asset under the ignored app build directory. Gradle regenerates the asset when the snapshot changes. A build with the snapshot cached can regenerate the asset offline. A clean build needs network access or a copy of the snapshot at `app/build/gutenberg/pg_catalog.csv.gz`. The app searches its packaged snapshot offline. [Project Gutenberg offline catalogs](https://www.gutenberg.org/ebooks/offline_catalogs.html)

The snapshot used during implementation contained 62,161 English-language text records. Filtering to English text fits the current Morse alphabet and excludes media such as audiobooks. The builder writes length-delimited Protobuf books in a gzip stream named `gutenberg.index`. Android expands assets with a `.gz` suffix during packaging. Core reads the stream directly, folds the searchable fields once, and scans the entries in title order on a background thread. A trie or full-text dependency would add complexity for this catalog size. Device feedback will determine whether cold search latency or memory use warrants a different index.

Only adding a new edition needs a network connection. The app requests Gutenberg’s UTF-8 plain text, with a two-minute download deadline and an 8 MiB input limit for in-memory normalization. Downloads and normalization run outside the library lock so playback can continue. Imported chapters and their manifest become visible together through one directory rename. The catalog assigns `pg-<number>` as the Library ID and directory name. The source external ID supplies the Gutenberg download number. Playback, chapter browsing, and system media controls share the same local library.

## Unavailable books

On startup, the Library checks each installed copy independently. Books with unreadable or invalid metadata or missing or empty chapter files appear as **Unable to load**. The row shows the title when it can be recovered safely and the folder ID otherwise. Startup continues without a prompt. Playback and reading history restoration skip these books.

Tapping the row explains the problem and offers **Cancel** or **Remove book**. The app keeps the files and reading history until removal and checks the copy again on the next startup. Find Books requires removal before downloading the same edition again.

## Deleting a book

**Delete book** on the Book screen asks for confirmation and returns the listener to Library. It clears that edition’s bookmarks, read status, and Last Played entry. Playback of another book continues. Adding the deleted edition again from Find Books downloads a fresh copy.

Deletion completes when the library entry and reading history are gone. If files remain, the app retries cleanup at startup and when adding that edition again. Cleanup of an old copy cannot clear a new copy’s reading history. If history removal fails, the app restores the book when possible. Otherwise it keeps the book unavailable until startup recovery completes.

## Turning text into chapters

The sample set covered Alice’s Adventures in Wonderland (11), Frankenstein (84), A Tale of Two Cities (98), Pride and Prejudice (1342), The Adventures of Sherlock Holmes (1661), Moby-Dick (2701), Dracula (345), Tom Sawyer (74), Huckleberry Finn (76), and Treasure Island (120).

The normalizer strips Gutenberg’s outer markers and boilerplate, recognizes numbered chapters and letters, and falls back to standalone Roman-numeral headings. Listeners can skip a table of contents. Keep it and other opening material as **Opening pages** when they precede the first playable chapter. A repeated heading never justifies dropping earlier text or inferring a new book. Keep the original title and append a count to later occurrences, such as **Chapter I (2)** and **Chapter I (3)**. Editions with no recognized headings use the book title for a single chapter.

Normalization folds accented letters, standardizes quotes and dashes, and keeps paragraph boundaries. A nonfinal line of at least 55 characters indicates likely hard-wrapped prose. Short-lined paragraphs retain their line breaks. Heading detection and the distinction between verse and wrapped prose are heuristics, particularly for illustrated editions and anthologies. Chapter lengths and bookmarks use offsets in the saved, normalized text.
