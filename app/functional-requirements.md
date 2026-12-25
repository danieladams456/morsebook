# App Screens

## MVP

### Screens
1. Library: shows the books stored on device. Library and Find Books rows show the edition’s embedded portrait thumbnail at 32 × 48 dp when available. Missing or invalid artwork leaves a text-only row. Neither list downloads images. New installations start empty and direct listeners to Find Books. A Now Playing icon marks the book containing the last chapter played. Tapping a book opens its Book view.
2. Book: always shows the full chapter list in book order. Unread chapters have no progress indicator, partially read chapters have a progress bar, and read chapters have a checkmark. A separate Now Playing icon marks the last chapter played. Both the book and chapter icons remain visible while paused. Opening the list leaves playback uninterrupted. Tapping a chapter opens Now Playing for that chapter.
3. Now Playing shows the selected chapter title, tappable chapter text, Play/Pause, Restart chapter, and app-wide controls for CW speed and tone frequency. Android’s system media controls also support Play and Pause. Playback continues when the listener navigates away, switches apps, or locks the device.

### Playback model

A chapter can be unread, partially read, or read. During playback, highlighting and progress track the word the listener is hearing. The Book screen computes progress from that word’s starting offset divided by the chapter text length. Playback inserts one word gap for each run of separators between words. For example, `don’t` has one highlight and plays as `DONT`. In `one-two`, the highlight moves to `two` when the second word becomes audible.

### Playback timing and persistence

All MVP state stays on the device.

- **WPM or tone change.** Update the controls immediately and start saving the latest speed and tone together, even while paused or during the final word. If a save is underway, save the latest pending pair next. Pending saves continue through pause or playback service shutdown. Report save failures. Apply the latest pair to the first word whose first audio frame Android’s `AudioTrack` has yet to accept. A word already rendered in the app’s buffer can still qualify. Once `AudioTrack` accepts one frame, the word and its trailing gap keep their original settings. Editing settings preserves playback mode, reading history, and the checkpoint interval.
- **Play.** Resume a partially read chapter at its bookmarked word. Start an unread or read chapter at its first playable word. When the first frame plays, save the starting word, mark the chapter partially read, and record the book and chapter as Last Played. This also applies to automatic continuation.
- **Pause.** Pause immediately and save the start of the audible word. During a trailing gap, save the preceding word. Resume replays the saved word from its beginning. If playback pauses before the first frame plays, keep the existing bookmark.
- **While playing.** Save the audible word’s start every 10 seconds of played audio, including while the app is in the background or the screen is locked.
- **Unsaved progress.** Keep playing after a failed periodic save. Keep the latest position in memory and show a warning in Now Playing until each affected chapter saves successfully or its progress is cleared. Pause, focus loss and chapter changes still release audio. Retry at the next normal save for that chapter. A failed start or completion transaction stops playback.
- **Seek: tap a word or restart the chapter.** A tap selects the tapped word. Restart selects the first playable word. During playback, discard queued audio and resume at the destination immediately. While paused, show the destination and stay paused. A tap immediately attempts to save the destination and marks the chapter partially read. If saving fails, show a warning and keep the selected word as the in-memory bookmark. Restart updates the bookmark for a partially read chapter. A seek preserves Last Played until audio plays. Start a fresh checkpoint interval after a playing seek or when resuming after a paused seek.
- **Change chapters manually.** We plan to drop the Next control. To change chapters before the current one finishes, use the chapter list. Opening the list or reopening the playing chapter keeps playback running. Selecting a different chapter pauses active playback, saves the outgoing audible position, and opens the destination paused. Both chapters retain their reading status.
- **Finish a chapter.** When the final audio frame plays, mark the chapter read, clear its bookmark, and automatically play the first later unread or partially read chapter in the same book at its usual starting position. If none follows, keep the finished chapter selected and paused. Play then replays it from the beginning.
- **Mark read or unread.** Long-press an unread or partially read chapter to mark it read, or a read chapter to mark it unread. Save the chosen status and clear the bookmark immediately. Changing the playing chapter’s status pauses it and keeps it selected. Changing another chapter’s status leaves playback running.
- **Startup recovery.** Use the default for each out-of-range setting and preserve the other setting if valid. If the library cannot open, show an error with Retry. Only show an empty library after a successful load.
- **Cold start.** Restore the saved settings, chapter statuses, and bookmarks. If Last Played exists, open Now Playing for that chapter and restore its book and chapter icons. Otherwise open Library. Wait for the listener to press Play. After an unexpected stop, resume at the beginning of the most recently saved word.

## Long Term Vision
1. A Now Playing bar at the bottom is persistent across all other screens except for the full-screen Now Playing view.  Tapping it navigates to the Now Playing screen.
2. A content search screen allows searching for and downloading new books from Project Gutenberg

## Library
The long term vision is to have a full-featured ebook experience with a content catalog.  Project Gutenberg has copyright-free books.

### Library: User-Facing
- The main library screen is the view of installed books (Local Library, but maybe we keep calling it Library?).  There is a new screen Add Content/Content Search/Store (but it's free so I'm not sure that is the word.)  Come up with a good name and record all canonical screen names in GLOSSARY.md.
- From the Book screen, listeners can delete an installed book after confirming. Deletion clears its reading progress and stops playback if that book is selected. Deleted books stay removed across restarts and can be added again from Find Books.
- Users should be able to click a "plus" icon on the library screen and add new content.
- Users should get instant results (short debounce if needed) without needing to hit enter or search.  Terms should be ANDed together.  If the data is available, sort results by popularity.
- Once the user sees the book they want in the results view, they should be able to click it to view more information.  This navigates to a Book View screen.
- There is an "Add to Library" button on the Book View screen, which starts the ingest process.  Once the book is added (show a spinner?), navigate to either the library screen or the "book within library" screen, whatever is better for UX.  I like giving the user immediate access to start listening, the only challenge is if they think of the screens as a "stack" they are navigating through, they might not realize they have gone "back" a couple of levels from remote content browsing back to local library.

### Library: Code Architecture
- I think there is a Gutenberg compressed content index file instead of a live search API.  Download that index and .gitignore it.  Don't worry about refreshing it from the app yet, we wil deal with that later.
- Use an interface between the app and core, similar to the synthesizer.  The interface should be constructed with a file object and expose a content search method.
- Figure the best way to do the search, balancing performance with simplicity.
  - Linear scan
  - Trie (multiple terms would have to "and" results from multiple passes?)
  - Open source library like Lucene or something similar but lighter weight
- You will need a GutenbergBookNormalizer class that processes the incoming plain text to chapters.  The best way is going to be pulling 10 or so book texts and finding consistent patterns.
  - splitting chapters
  - substituting characters for ones that are playable or just for standardization (like slanty quotes to straight quotes)
  - Removing extra newlines from line wrapping.  Maybe write some type of heuristic based on max line length and percentage of lines that hit that exactly.


### Library: Execution
- Only write/run unit tests for now for token efficiency during this exploration phase.  The real test will be me using the app on a real device for feedback.
- Make all decisions yourself considering the UX that a user would expect from an audiobook library+listening app.  Write them down in library-decisions.md for me to review and iterate on.