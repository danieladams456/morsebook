# App Screens

## MVP

### Screens
1. Library: shows the books stored on device. MVP will have 2–3 statically bundled books. A Now Playing icon marks the book containing the last chapter played. Tapping a book opens its Book view.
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
- **Seek: tap a word or restart the chapter.** A tap selects the tapped word. Restart selects the first playable word. During playback, discard queued audio and resume at the destination immediately. While paused, show the destination and stay paused. A tap immediately attempts to save the destination and marks the chapter partially read. If saving fails, show a warning and keep the selected word as the in-memory bookmark. Restart updates the bookmark for a partially read chapter. A seek preserves Last Played until audio plays. Start a fresh checkpoint interval after a playing seek or when resuming after a paused seek.
- **Change chapters manually.** We plan to drop the Next control. To change chapters before the current one finishes, use the chapter list. Opening the list or reopening the playing chapter keeps playback running. Selecting a different chapter pauses active playback, saves the outgoing audible position, and opens the destination paused. Both chapters retain their reading status.
- **Finish a chapter.** When the final audio frame plays, mark the chapter read, clear its bookmark, and automatically play the first later unread or partially read chapter in the same book at its usual starting position. If none follows, keep the finished chapter selected and paused. Play then replays it from the beginning.
- **Mark read or unread.** Long-press an unread or partially read chapter to mark it read, or a read chapter to mark it unread. Save the chosen status and clear the bookmark immediately. Changing the playing chapter’s status pauses it and keeps it selected. Changing another chapter’s status leaves playback running.
- **Cold start.** Restore the saved settings, chapter statuses, and bookmarks. If Last Played exists, open Now Playing for that chapter and restore its book and chapter icons. Otherwise open Library. Wait for the listener to press Play. After an unexpected stop, resume at the beginning of the most recently saved word.

## Long Term Vision
1. A Now Playing bar at the bottom is persistent across all other screens except for the full-screen Now Playing view.  Tapping it navigates to the Now Playing screen.
2. A content search screen allows searching for and downloading new books from Project Gutenberg
