# Notes: house rules

Notes is a personal notes app (Keep's replacement) for one person on one Android phone (Pixel, Android 13+),
sideloaded. It is Bloom's (TheProbyte/kade-launcher) and Vault's (TheProbyte/vault) sibling: same look, same
code habits. Read this before changing anything.

## Build

- GitHub Actions is the only compiler that ships. Every push runs `testReleaseUnitTest` and builds; pushes to
  the default branch are also signed and published as `build-N` (versionCode = run number, versionName `0.1.N`).
- Gradle never sees the signing key. The `build` job makes an unsigned APK with no secrets; the `release` job
  signs it with `apksigner` (key from repo secrets `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`),
  deletes the key, and publishes with `gh`. Never commit a keystore, never add a fallback key, never add
  signing to Gradle.
- No third-party actions. GitHub's own actions are pinned to commit SHAs (keep the `# vX` comment).
- Every dependency is checked against `gradle/verification-metadata.xml`. After changing dependencies,
  regenerate it: `./gradlew --write-verification-metadata sha256 testReleaseUnitTest assembleRelease assembleDebug`.
- Fonts (Fraunces, Outfit, Space Mono, Righteous, Space Grotesk; all OFL) live in `app/src/main/assets/fonts/`.
- CI can boot an emulator and screenshot every screen over made-up notes (job `screens`, artifact `screens`,
  plus `crashes.txt` and `frames.txt`). It's paused on pushes: it runs only when started by hand (workflow_dispatch), with no build job or release (the push did those); its emulator boots while it builds the debug app. Give it `shots` (names from screens.sh, `swipe_video` for a recorded card swipe) to photograph only those: about 4 minutes instead of 12. The hooks live only in `app/src/debug` (`DebugHooks`); release builds
  get the no-op in `app/src/release`. Add new screens to `.github/screens.sh`.
- Local check (if an Android SDK is around): `./gradlew testReleaseUnitTest assembleRelease`.

## Code

- Plain Kotlin, one module, package `com.theprobyte.notes`. No Jetpack Compose, no AndroidX, no XML layouts,
  except RemoteViews (`res/layout/widget*.xml` and `notify_*.xml`: they must be XML). No dependencies at all.
- Custom Views drawn on Canvas. Paints, RectFs and Paths are made once and reused. Redraw only while
  something is moving (`Spring` + `Motion.run`).
- Comments say what the person sees. Text lives inline (no strings.xml beyond what Android reads), in a short,
  warm, plain voice: sentence case, no exclamation marks, numbers as digits. No dialogs: use the undo pill.
- Commits: small, one change each, message says what changed for the person using it.
- Haptics are `Buzz` kinds (NotesApp.kt: SOFT, TICK, LONG, CONFIRM, REJECT, RISE); numbers that change in place use tabular figures (`fontFeatureSettings = "tnum"`).

## Rules

- Internet is for updates (`Updater`: this repo's GitHub releases) and for a YouTube video you press play on
  (`VideoCard`: only the video's id goes to YouTube, through youtube-nocookie; nothing loads before you press
  play). Notes never sends a note anywhere. Search's "search the web" hands the typed words to Kite (the sibling
  browser) when it's on the phone, else the phone's browser or search app; Notes itself sends nothing.
  Voice notes are written out on the phone (`Transcribe`: the offline recognizer only).
- A locked note (`Locks`) shows nothing but its title on the board and in search, and nothing at all in the widget,
  a notification or the shade (`Shade` never pins one). A time capsule (`Capsule`) is a locked note with an `opensAt`:
  it won't open before then (only Open early, held, with your fingerprint), and its day's notification names nothing in it.
- Never lose a note: every change is written by `Store`'s one background writer, in order, to SQLite (WAL).
  Deleting goes to the trash first (7 days), and everything destructive can be undone. The first time a new
  version opens, before it reads anything, it keeps a copy of every note as stored (`Safety`, the last 3, locked
  notes sealed; Settings › Backups › Notes from before an update brings back any missing). Parts of a note a
  version doesn't know are kept and written back (`Kept` in Model.kt); a note it can't read is left in the file
  untouched (`Store.unreadable`). Old formats are read, never thrown away.
- `allowBackup="false"`. Backups are Notes' own zip (`Backup`), to a folder you picked.
- A locked note's words, items and files are never kept readable on the disk: notes.db and history hold them
  sealed (`Seal`), and backups too once a backup password is set (Settings › Backups says so until then).
  A note still sealed with a password not yet typed (`Note.sealed`) is never opened, edited or written over.
- The quick note (`QuickNoteActivity`, the notes-app role) shows only a fresh note, even over the lock screen.

## Where things are

| File | What it does |
|---|---|
| `Model.kt` | Notes as a title, `Block`s (words with formatting spans and a style: plain, heading, quote; a list; a divider) and a `page` (a canvas `Block` over the words: photos, `Drawing`s and `Caption`s, and in `floats` videos (kept as their link) and voice notes, each with `x`, `y`, `w` as parts of the width, `y` down from the top of the words; written as "page" only when something's on it, and sealed with the rest of a locked note). Older notes (and merges) still have canvas, video and voice blocks: the editor moves them onto the page (`pageBlocks` turns a page back into such blocks for cards, PDFs, Markdown and merging). Items, attachments (voice transcripts), colours, repeats, a lock and a hand-made order, as JSON (older notes are turned into blocks on reading); `Arrange` places photos on a canvas |
| `Store.kt` | Every note in memory, written to SQLite in the background (read back in chunks, so one huge note can't stop the rest loading; a damaged notes.db is renamed aside, never deleted); labels; the trash; `changedAt` (any change, so the daily backup is due) |
| `Titles.kt` | A title for a note with none, made on the phone from its first words or items (Short titles: shown on its card only, never saved) |
| `Search.kt`, `Smart.kt` | Places (all, a label, photos, drawings, voice, lists, links, reminders, archive, trash), forgiving search (canvas words too, a typo forgiven, ranked, with the matching line for the card), kinds, `Sort` and `Order` (by hand); links, numbers, places and times in a note's words (a slash date needs a year, "on"/"by"/"due" or a time, so "1/2 cup" stays a half) |
| `NoteLinks.kt`, `Calc.kt` | `[[` links to other notes (`TitlePills` over the dock while one is typed); sums: a line ending in "=" works itself out (and with `Answers.inLine`, conversions and word sums too: "70f to c ="; typed without "=", the smart row over the dock offers the answer), and a list's prices add up to a total |
| `BoardScreen.kt` | The board: `Masonry` of `NoteCard`s (`Card.kt`: cards or compact lines, list progress rings); the title sits low so the first cards are in thumb reach; the dock's menu button (three lines; tap or hold: places with counts in three groups (all, reminders and kinds; labels; archive, trash and the pile), Cards (2 across, 1 across or lines; full, short or titles-only previews; short titles), Sort and Settings in a `MenuPop`), a big + (hold it for its menu: kinds, Reminder, Today, New from… a template; in Reminders a tap makes a reminder) and a search circle that opens into the field (the title goes small at the top, kind pills and colour dots in one row over the dock); hold a card for its menu beside it (pin, colour, labels, archive; a reminder, the shade, the lock; send, rename, copy, select; held trash: the board's side of a note, the panel is the inside's), or hold and move it to order by hand, over another card to merge (`Merge`); selecting: the same four tools in the bar, More for Clean up, Merge into one, copies and the rest; swipe to archive; hold search for the 5 notes opened last; an `EmptyMark` (Bits.kt) when a place is empty |
| `SettingsScreen.kt` | Settings as in Vault: the hub (status cards, a glass tile per page, `SettingsIndex` search in the dock) and `SettingsPageScreen` per `SettingsPage` |
| `NoteScreen.kt` | A note, grown out of its card (a snapshot of the card fades into the page as it widens) as glass over the board, opening where you left it; a faint back at the top; the dock: undo and redo, what you can add always there (list, photos, camera, draw, voice) and the panel button (tap or pull up: `NotePanel`, kept short: colours, a reminder and labels saying how they're set only once they are, round Send (saving a PDF or Markdown is in its menu), Find, Jump to, Clean up, History, Lock, held trash, the capsule line); rows above it while they matter (formatting, End list, a link or time to act on, find); photo and drawing tools; undo and redo for everything; formatting (`Format.kt`) |
| `Blocks.kt`, `Page.kt`, `RuleView.kt`, `CanvasView.kt`, `Ink.kt`, `Shapes.kt`, `CaptionSheet.kt` | `BlockEditor`: a note's words and lists as views, moving between them (Enter on an empty item leaves a list, a list at the end keeps a line under it), typed shortcuts ("- ", "[] ", "# ", "## ", "> ", "---"), turning lines into a list, merging, finding; a tap anywhere under the words (or in the room under them) gives lines down to there, however far; the cursor glides (`NoteEdit` draws its own); parts glide when something above them changes, parts made from a line glide from it, parts and list items taken out fade (`Motion.fadeAway`). `PageLayer` (Page.kt): the page over the words, free of the lines: its `CanvasView` (on the page: as tall as what's on it, a touch where nothing is goes through to the words; while drawing it reaches past the words and a second finger scrolls) and `Afloat`s (a video or voice note: hold for its menu, hold and move to drag it anywhere, Select to frame it and drag or size it by a corner, snapping; a tap elsewhere lets it go). Things on the page move with the words they sit by: the editor's layout sees lines added or taken away at the cursor (`editing`, `onLayout`) and `PageLayer.shift`s what's below. `BlockEditor.room` makes empty lines at the cursor for something new (photos, a voice note); `absorb` (before the first draw) moves canvas, video and voice blocks onto the page where they showed, empty lines in their place. A canvas: tap a photo, drawing or words to pick it, drag to move, corners to size (caught from 40dp), all snapping, pinch, turning (the knob above a picked thing, or two fingers; snaps square; `r` on `Pic`, `Drawing`, `Caption`), drawing, erasing, the lasso; pens (thinner when fast), colours (the wallpaper's too), smoothing, held strokes tidied into lines, ovals and boxes; words on a canvas |
| `ChecklistView.kt`, `Sheets.kt`, `ImageScreen.kt` | Lists (no handle, cross or add line: hold the tick circle to drag and tuck, Enter for the next item, backspace an empty one away; tick, swipe right to tick and left to take out, drag into another list, numbered, a total of prices; NoteScreen's list row: Numbered, Tick all (Untick all once all are ticked), hold to remove ticked; select words in an item and drag across others to pick rows, then NoteScreen's rows bar: a cross to stop, "N picked", Copy, Cut, Tick, Clean up, held Remove; items suggested from what was ticked or used before); colour, labels and reminder sheets (a month grid, weekdays and every N); a photo, grown out of its canvas (crop and turn it, trim a GIF: a new file is saved, the old one is kept for undo and swept a day later; Crop on a picked photo opens straight into cropping and goes back to the note after) |
| `Gif.kt`, `RangeStrip.kt`, `VideoGifScreen.kt` | Notes' own GIF reader and writer; the frame strip with two handles; a video made into a GIF |
| `Video.kt` | YouTube links (`YouTube.find`: the id and where to start; `pieces`: where words are cut for them): a link pasted or typed into words becomes a video on the page where it was (BlockEditor's `lift`, then `absorb`; hold the card for Open in YouTube, Copy link, Select, Full width, held Take it out; hold and move to drag it). A `VideoCard`: dark glass with a play button, nothing loaded until play, then youtube-nocookie's player in a WebView in the card (full screen, Back leaves it; links out open the YouTube app), gone when the note closes |
| `Transcribe.kt` | Voice notes written out by the phone's offline recognizer, with word times (tap a word to play from it) |
| `Locks.kt`, `Seal.kt`, `History.kt`, `HistorySheet.kt`, `Export.kt` | Fingerprint locks; locked notes sealed on the disk (`Seal`: AES-256-GCM with the phone's Keystore key, `DeviceKey`; a backup password through PBKDF2); a note's versions for 7 days (kept in Store's `history` table; a locked note's told apart by a keyed fingerprint) and the slider to bring one back; a note as Markdown or a PDF, and `Send` (as words, a PDF, with voice notes) |
| `Smoothness.kt` | Settings › Help › Show smoothness: slow frames, counted over the screen (Help also lists the gestures nothing shows; add new ones there) |
| `Reminders.kt`, `Voice.kt`, `Media.kt` | Exact alarms and notifications (Done, Snooze as Settings says, Tomorrow, items to tick; a repeating list can untick itself), repeats every N days or weeks or on picked weekdays, overdue in one brick (`Reminders.PAST`), `Calendars` (Add to calendar, through the calendar app); recording and playing (`RecordService`: recording carries on with Notes in the background, with pause, from the shade); photos and the file provider |
| `Capture.kt` | `Shared` (whatever is shared in: words, photos, audio, .txt and .md, PDFs; anything else says so), `PutIn` (a share moved into a note you pick), `Markdown` (reading it into blocks), `Today` (the day's note), `Templates` (notes labelled Template, copied fresh), `AddTextActivity` (Add to Notes on selected words) |
| `Backup.kt`, `Importer.kt`, `Docs.kt`, `Storage.kt`, `Updater.kt` | Backups and restore (daily zips of words, settings and history, each photo and voice note written once into `media/` beside them; the pill when backups stop); Google Takeout (Keep) import; Markdown out (every note) and Markdown or text in; Settings › Storage (what takes room, the biggest notes, clearing old history); in-app updates |
| `Pdf.kt`, `PdfNotes.kt`, `PdfImport.kt` | PDFs in (Settings › Import › PDFs, or shared to Notes): `Pdf` reads just enough of a PDF on the phone (objects, Flate, fonts with their ToUnicode or encoding, text with where it sits, bold as Samsung draws it, boxes, photos, Samsung's `SPenSDK_PAGE_BACKGROUND`); `PdfNotes` puts a note back together (wrapped lines joined, empty lines kept, bullets as a list, big or centred bold lines as headings, bold, italic, highlight, underline, strike, photos where they were, a photo split over two pages once, the page colour as the note's, a Samsung file name's title and date); `PdfImport` keeps the photos and draws a page with no words, or with drawing on it, as a picture (Android's `PdfRenderer`) |
| `Tidy.kt` | Clean up (the board's selection menu, the note panel, selected words or rows): capitals where sentences start, a lone "i", tidy spaces, and spelling the phone's own spell checker (`Speller`: sentence suggestions, then word by word; an answer for words since changed is dropped) is sure of; links, emails and code left alone, formatting kept on its words |
| `Answers.kt` | Search's answers, as Bloom's app drawer gives them, all on the phone: sums (Bloom's calculator: percent, tip, off, squared, roots), conversions, timers (the clock app starts them), dates ("days until christmas", "90 days from now", "what day is 25 dec"), the time somewhere else (`zoneFor`), coins, dice and numbers. BoardScreen's `AnswerCard` shows one above what's found (tap: copy, start, roll again); with nothing found, it offers the web |
| `Shade.kt` | Notes pinned to the shade (the card's hold menu: Pin to shade): a quiet card that follows the note (once, 350 ms after it settles), ticks a list's items, comes back after restarts (`showAll`), goes with Take off, a swipe, a lock or the trash |
| `PileScreen.kt` | Sort the pile (the board's menu, once there is one): `Pile` (a month untouched, no label, pin, reminder or lock, oldest first) as a stack of cards; swipe right keep, left trash, up archive, the dock's buttons lighting as you go; Undo; a kept note never comes back (`Prefs.pileKept`) |
| `QuickReminder.kt` | Reminders as their own kind (`Note.isReminder`): a short sheet (what to remember; once, every day, weekdays or every week; a few times; More times opens the whole reminder sheet; As a note opens it whole), kept in Reminders, off the board and the pile while it has a time; its card is its words, a circle and when; tapping the circle or the notification's Done ticks it off (`done`: a one-off to the trash, a repeating one on to its next time) |
| `Capsule.kt` | Time capsules (a quiet line at the foot of the note panel): sealed until a month to 10 years off, an alarm on the day (`CapsuleReceiver`), opened for good the first time after |
| `Safety.kt` | The copy of every note made before an update first reads them |
| `Widget.kt` | The home screen widget and the quick settings tile |
| `UndoPill.kt` | The pill above the dock (`Screen.dockHeight`); flick it away; a thin line drains while it waits |
| `Theme.kt`, `Ui.kt`, `Motion.kt` (`Motion.show`: spring fades for bars and rows), `Spring.kt`, `Sheet.kt`, `Glyphs.kt`, `UndoPill.kt`, `Bits.kt` | The house kit, from Vault. Every `Page`'s `SpringScroll` can be pulled down to rest lower (`rest`, `restAt`: 30% of the height; a push up, a tap above, the keyboard or Back (`Screen.raise`) puts it back) and reaches its end above the dock (`fills`, its scroll extent above the padding), as in Files. Menus are `MenuPop` (Sheet.kt): nearly solid, dimming what's behind, kept above the phone's bar; tiles across the top, rows under (`gap` starts a group); opened by a tap, or by a hold (`Hold.attach`) where the same finger can slide onto a choice. No thumb ring in Notes |

## Kotlin traps (each one broke Bloom at least once)

- In a class with `init {}`, properties declared below the block are still null/0 while it runs. Declare above.
- An EditText reports its selection while it's still being built: listeners are set after.
- `ViewPropertyAnimator` keeps `startDelay`: always `setStartDelay(0)`. A replaced animation never runs `withEndAction`.
