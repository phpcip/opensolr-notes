# Opensolr Notes

A very simple notes app for Android, like a plain Google Keep, with every note kept in your own Opensolr Index.

[Google Play](https://play.google.com/store/apps/details?id=com.opensolr.notes) ·
[Download the APK](https://github.com/phpcip/opensolr-notes/releases/latest/download/opensolr-notes.apk) ·
[Documentation](https://opensolr.com/opensolr-notes-docs) ·
[Notes on the web](https://notes.opensolr.com)

## What it does

- **Write** text with bold, italic, underline and links. The title is optional: without one, the first sentence is the title.
- **Checklists.** A ticked item is struck through and goes to the end of its list; unticked, it goes back to its place. Drag a line by the grip at its right.
- **Pictures** from the gallery or the camera, cropped, resized by their corner, side by side, kept at 720p.
- **Every way out saves**: the back arrow, the back button or swipe, and leaving the app with the note open.
- **Find in a note**, by words or a regular expression.
- **A notepad for text files.** Open or share a text file (up to 4 MB) from another app, change it and save it back, or keep it as a note.
- **Share** notes as PDF, Word, HTML or text files, or one note with a link that opens it in any browser, read only or editable, with an end date if you want one.
- **Search** by words, and by meaning too with the sparkle on, filter by date, and AI Hints that answer the search from the notes it found.
- **The same notes on every phone** of your account, in the order you drag them into. Deleting a note deletes it everywhere.
- **Several notes at once.** Long press a note, keep the finger down and drag to pick more, then delete or share them together.
- **Notes on the web.** [notes.opensolr.com](https://notes.opensolr.com) opens them in a browser, where you read, write, order and delete them, signed in with your account's address and its two-factor code.
- **Seven languages**: English, Deutsch, Français, Español, Română, 日本語, 中文.

## What it needs and what it costs

Android 8.0 or newer and an [Opensolr](https://opensolr.com/register) account. The app is free, and the free account is enough. The parts that use AI count against the AI requests of your plan.

## Install

From [Google Play](https://play.google.com/store/apps/details?id=com.opensolr.notes), or download [opensolr-notes.apk](https://github.com/phpcip/opensolr-notes/releases/latest/download/opensolr-notes.apk) on your phone and allow the install when Android asks. Then sign in with your Opensolr account. A copy from GitHub updates from GitHub releases; a copy from a store updates through that store.

## Your data

- Your notes are kept on the phone and in your own Opensolr Index, which you can see, back up or delete from the control panel. Their pictures are kept on Opensolr too.
- Opensolr AI reads the text of a note for search by meaning, which you can turn off in **Settings → AI**, and the notes found by a search when you use AI Hints.
- A note shared with a link can be opened by anyone who has the link.
- No ads, no analytics, no tracking. Your password is only typed into the browser.

## Build from source

```
./gradlew assembleGithubRelease bundlePlayRelease
```

JDK 17 or newer and the Android SDK platform 36 are needed. A `signing.properties` next to `build.gradle.kts` signs the builds (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Never commit it.

## License

[MIT](LICENSE) © Opensolr SRL. JetBrains Mono font: SIL Open Font License, see [third_party/jetbrains-mono/OFL.txt](third_party/jetbrains-mono/OFL.txt).
