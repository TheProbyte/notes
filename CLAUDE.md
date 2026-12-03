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
- CI boots an emulator and screenshots every screen over made-up notes (job `screens`, artifact `screens`,
  plus `crashes.txt` and `frames.txt`). The hooks live only in `app/src/debug` (`DebugHooks`); release builds
  get the no-op in `app/src/release`. Add new screens to `.github/screens.sh`.
- Local check (if an Android SDK is around): `./gradlew testReleaseUnitTest assembleRelease`.

## Code

- Plain Kotlin, one module, package `com.theprobyte.notes`. No Jetpack Compose, no AndroidX, no XML layouts,
  except the widget's (`res/layout/widget*.xml`: RemoteViews must be XML). No dependencies at all.
- Custom Views drawn on Canvas. Paints, RectFs and Paths are made once and reused. Redraw only while
  something is moving (`Spring` + `Motion.run`).
- Comments say what the person sees. Text lives inline (no strings.xml beyond what Android reads), in a short,
  warm, plain voice: sentence case, no exclamation marks, numbers as digits. No dialogs: use the undo pill.
- Commits: small, one change each, message says what changed for the person using it.

## Rules

- Internet is for updates only (`Updater`: this repo's GitHub releases). Notes never sends a note anywhere.
- Never lose a note: every change is written by `Store`'s one background writer, in order, to SQLite (WAL).
  Deleting goes to the trash first (7 days), and everything destructive can be undone.
- `allowBackup="false"`. Backups are Notes' own zip (`Backup`), to a folder you picked.
- The quick note (`QuickNoteActivity`, the notes-app role) shows only a fresh note, even over the lock screen.

## Where things are

| File | What it does |
|---|---|
| `Model.kt` | Notes (text with formatting spans, or a checklist), items, attachments, colours, repeats, as JSON |
| `Store.kt` | Every note in memory, written to SQLite in the background; labels; the trash |
| `Search.kt` | Places (all, a label, reminders, archive, trash), forgiving search, kinds |
| `BoardScreen.kt` | The board: `Masonry` of `NoteCard`s (`Card.kt`), places in the dock; gear, a big + (hold it for the ring) and a search circle that opens into the field; selecting, swipe to archive |
| `ThumbRing.kt` | Hold-and-slide bubbles around the thumb (Bloom's arc, from Vault), with `Hold.attach` |
| `SettingsScreen.kt` | Settings as in Vault: the hub (status cards, a glass tile per page, `SettingsIndex` search in the dock) and `SettingsPageScreen` per `SettingsPage` |
| `NoteScreen.kt` | A note, grown from its card as glass over the board; the dock's tools; undo and redo for typing; formatting (`Format.kt`); `PhotoGrid` (hold to move a photo, pinch to make it wide or small) |
| `ChecklistView.kt`, `Sheets.kt`, `ImageScreen.kt` | Lists (drag, tuck, tick); colour, labels and reminder sheets; a photo (crop and turn it: `Media.edit` saves a new file, the old one is kept for undo and swept a day later) |
| `Reminders.kt`, `Voice.kt`, `Media.kt` | Exact alarms and notifications; recording and playing; photos and the file provider |
| `Backup.kt`, `Importer.kt`, `Updater.kt` | Backups and restore; Google Takeout (Keep) import; in-app updates |
| `Widget.kt` | The home screen widget and the quick settings tile |
| `UndoPill.kt` | The pill above the dock (`Screen.dockHeight`); flick it away |
| `Theme.kt`, `Ui.kt`, `Motion.kt` (`Motion.show`: spring fades for bars and rows), `Spring.kt`, `Sheet.kt`, `Glyphs.kt`, `UndoPill.kt`, `Bits.kt` | The house kit, from Vault |

## Kotlin traps (each one broke Bloom at least once)

- In a class with `init {}`, properties declared below the block are still null/0 while it runs. Declare above.
- An EditText reports its selection while it's still being built: listeners are set after.
- `ViewPropertyAnimator` keeps `startDelay`: always `setStartDelay(0)`. A replaced animation never runs `withEndAction`.
