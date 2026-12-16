# Opensolr Notes

A very simple notes app for Android, like a plain Google Keep, with every note kept in your own Opensolr Index.

[Google Play](https://play.google.com/store/apps/details?id=com.opensolr.notes) ·
[Download the APK](https://github.com/phpcip/opensolr-notes/releases/latest/download/opensolr-notes.apk) ·
[Documentation](https://opensolr.com/opensolr-notes-docs) ·
[Notes on the web](https://notes.opensolr.com)

## What it does

- **Sign in with your Opensolr account.** The account has one notes index (web crawler schema): the first phone makes it, every other phone signed in to the account uses the same one. Its hosted search page, `https://search.opensolr.com/<index>` (and `https://notes.opensolr.com`), opens with the account's address and its two-factor code, sent by SMS when the account keeps a phone number for it. The index's own HTTP user and password can be turned on as an extra step from the index's security settings.
- **A note is text** with bold, italic, underline and links (and, from the web editor, what a pasted web page brings: headings, lists, tables). The title is optional: without one, the first sentence is the title (at most 250 characters) and the first two sentences the description (at most 1200), as the index gets them.
- **Checklists.** A ticked item is struck through and goes to the end of its list with all that is under it; unticked, it goes back to its place. A line is dragged up or down by the grip at its right.
- **Pictures** from the gallery or the camera, cropped, resized by their corner, side by side, kept at 720p with the notes index.
- **Every way out saves**: the back arrow, the back button or swipe, and leaving the app with the note open.
- **Find in a note**, by words or a regular expression.
- **A notepad for text files.** Open or share a text file (up to 4 MB) from another app: it shows as plain text, is saved back to the same file in its own encoding, or kept as a note.
- **Share** notes as PDF, Word, HTML or text files, or one note with a link that opens it in any browser, read only or editable, with an end date if you want one.
- **Search** by words, and by meaning too with the sparkle on (`{!hybrid}`), filter by date, and AI Hints that answer the search from the notes it found.
- **Sync in one call** to every phone of the account: a refresh with nothing new is almost free. Deleting a note deletes it from the index and from the other phones; a deleted note stays deleted even when another phone still had an unsent edit of it.
- **Your own order.** The order you drag notes into reaches every phone and the hosted search page; the last device to order them wins. The list keeps its place behind a note, the settings and a search.
- **Several notes at once.** Long press a note to pick it, keep the finger down and drag to pick every note in between (the list scrolls at the edges), then delete or share the picked notes together. Works in search results too.
- **On the hosted search page** notes are read, written, edited, ordered and deleted from a browser, with the same checklists and pictures (owner only).
- The app keeps the notes index on the current configuration by itself, keeping the notes safe while it changes.
- **Seven languages**: English, Deutsch, Français, Español, Română, 日本語, 中文.
- Updates from GitHub releases; a copy installed from a store updates through that store.

Android 8.0 or newer and an [Opensolr](https://opensolr.com/register) account; the free one is enough.

## Build

```
./gradlew assembleGithubRelease bundlePlayRelease
```

A `signing.properties` next to `build.gradle.kts` signs the builds, debug included (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). It is never committed. JDK 17 or newer and the Android SDK platform 36 are needed.

## License

[MIT](LICENSE) © Opensolr SRL. JetBrains Mono font: SIL Open Font License, see [third_party/jetbrains-mono/OFL.txt](third_party/jetbrains-mono/OFL.txt).
