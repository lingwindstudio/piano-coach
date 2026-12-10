# Apple app (iPhone, iPad, Mac)

Swift 6 + SwiftUI, iOS 17+, one universal app (iPad first, iPhone adaptive), also built for Apple silicon Macs with Mac Catalyst.
Status: see the [Backlog](../../docs/backlog.md).

## Layout

| Folder | Context ([domain](../../docs/domain.md)) | Notes |
| --- | --- | --- |
| `Practice/` | Practice | Pure Swift, no platform imports. Wait mode and tempo mode (`TempoSession`); runs the shared fixtures. |
| `Score/Core`, `Score/App` | Score | Timemap → expected events, SVG → display list; `ScoreEngine` wraps Verovio. |
| `Input/Core`, `Input/App` | Input | UMP / MIDI 1.0 decoding; `MIDIManager` (CoreMIDI), Bluetooth pairing screen. |
| `Playback/Core`, `Playback/App` | Playback | Schedule from the timemap; `DemoPlayer`, `NoteOutput` (speaker sampler or piano). |
| `UI/`, `App/` | UI | Score list, score screen, keyboard, report, devices, About (licences). |
| `Verovio/` | — | Script that builds `Verovio.framework` (dynamic) from upstream source. |

`Package.swift` builds the four core modules for tests on any OS; `project.yml` (XcodeGen) builds the
same folders as frameworks plus the app. The `.xcodeproj` is generated, not committed.

## Build and test

- Core tests, any OS: `cd apps/apple && swift test`. On Windows, run it inside a VS x64 developer
  prompt with `SDKROOT` set (Swift 6.2+ toolchain).
- Format and lint (CI gate, config in `.swift-format` and `fixtures/tools/ruff.toml`):
  `swift format --in-place --recursive App Input Playback Practice Score Tests UI UITests Package.swift`
  (CI runs `swift format lint --strict` with Swift 6.4.3), and `ruff format fixtures/tools && ruff check fixtures/tools`.
- iOS app (macOS + Xcode 16.4): `Verovio/build-framework.sh Verovio/build`,
  `SoundFont/fetch-soundfont.sh SoundFont/build`, then `xcodegen generate` and open `PianoCoach.xcodeproj`.
- CI: `.github/workflows/apple.yml` on `ios-native` and `apple-*` pushes runs lint and the core tests on
  Linux, then builds an unsigned `PianoCoach.ipa` on macOS (Verovio, SoundFont and XcodeGen cached) and
  uploads it as an artifact. A second macOS job builds the Mac Catalyst app (`PLATFORM=maccatalyst`
  Verovio build, arm64), ad-hoc signs it and uploads `PianoCoach-mac.zip`. A third runs the XCUITest
  end-to-end test on the iOS Simulator (`PLATFORM=iossim` Verovio build) with the fake piano and uploads
  its screenshots as `PianoCoach-e2e-<sha>`. Pull requests to `main` run lint and core tests only.

## Fake piano (testing without hardware)

Devices ▸ Testing ▸ **Fake piano** (or launch with `-fakePiano YES`) adds a simulated piano: CoreMIDI
virtual endpoints, both named "Fake Piano" (input and output, like a real piano), connected through the same
path as a real device. A yellow bar on the score screen plays the current piece (optionally with one wrong
note), or the raw MIDI input of a bundled `fixtures/practice` case into the open score (not a fixture
replay: the score's own notes are expected), unplugs and plugs it back in, and records what the demo
sends to it (`+60` note-on, `-60` note-off, `cc123` all notes off). A script stops when its score screen closes, the input connection changes or the app goes to
the background. iOS allows virtual MIDI endpoints only for apps with the `audio` background mode, so the
app declares it; it is not used to play in the background: on backgrounding the app pauses the demo and
practice, releases all notes and stops audio. `UITests/FakePianoUITests.swift` drives practice,
disconnect and reconnect, the exact demo note-on/off sequence through the fake piano, stop and background
release, demo-mode input exclusion, the final report, and scripts stopping on navigation; with
*In tempo* on, "Play this piece in time" plays every note at its due time (also with one wrong note) to drive the
tempo-mode and tempo-ladder tests; in a running ladder session it plays the current pass at the step's tempo.

## Built-in scores and following

The bundled scores are original, simplified project arrangements of public-domain music, written in
`fixtures/tools/gen_scores.py` (including the longer Für Elise and Canon in D); see
[score provenance](../../fixtures/README.md#score-provenance). Copyrighted pieces such as
Castle in the Sky or Mariage d'Amour are not bundled; import your own MusicXML copy instead.
Three full public-domain pieces are also bundled unchanged from `fixtures/complex` (PDMX / MuseScore.com):
Für Elise (CC0 1.0), Chopin's Nocturne Op. 9 No. 2 (Public Domain Mark 1.0) and Satie's Gymnopédie No. 1
(CC0 1.0). Their credit line shows under the score and in About; see
[SOURCES.md](../../fixtures/complex/SOURCES.md). The other `fixtures/complex` scores are test-only. While
practising or during the demo, the current measure is outlined and the score scrolls so its whole system
(slurs, ornaments, dynamics and ledger lines included) sits at the top of the score area, under the
top bar; a tall view (iPad, Mac) shows the next systems below it. The score re-lays out on rotation or
resize. Zoom with − / % / + in the transport's ⋯ (% goes back to 100 %), a pinch, or ⌘− / ⌘+ / ⌘0 with a
keyboard: 50–200 %, drawn again by Verovio, kept on the current measure, remembered for each profile.
If a zoom can't be drawn, the previous layout stays and a banner says why. During a pass the current
measure is found from the highlighted notes; if a new layout draws none of them, it falls back to the
current event's measure (`ScoreFollowTarget.find`). Dragging the score stops following until you tap
**Back to current**; with Reduce Motion the score jumps instead of gliding.
In the demo the outline follows the playback position, so a silent measure or an opening rest is still
the current measure. `UITests/ScoreFollowUITests.swift` checks this on Für Elise split into short pages
(`-scorePageHeight`), so the demo turns a real engraved page, and that the whole current system is in
view at 50 %, 100 % and 200 % during a pass, on an iPhone and an iPad simulator.

### Navigation

The app opens on **Home**. A sidebar (`UI/AppShell.swift`) lists **Home**, **Library** and **History**, with
**Settings** at its bottom; on iPhone it collapses to a stack that opens on Home, with the list one step
back. Every top-level screen has, top right, the piano status (tap it for the connection state and
Connect/Reconnect/Choose piano, which opens the piano list), the profile's initials (tap to switch profile)
and Settings. A Library row or a recent piece on Home opens the piece's **detail**; Start or Listen there pushes
the practice screen on top, which gets the whole width. `AppNavigation` holds the destination and the
`PieceRoute` path (detail, then practice).

- **Home** (`UI/HomeView.swift`): **Continue** opens the most recently practised piece straight in practice,
  in one tap; below it are today's practice time against the profile's daily goal and the other recent
  pieces. With no history it says to pick a piece in the Library. The rules are `Practice/HomeSummary.swift`
  (`HomeSummaryTests`).
- **Library** (`UI/LibraryView.swift`): filters, search and importing your own scores (below).
- **Piece detail** (`UI/PieceDetailView.swift`): both titles, composer, level, key · metre · length, the best
  stars for this profile, a preview of the first system (`ScorePreview` in `Score/App/ScoreView.swift`), the
  attribution, the practice settings card, **Listen** (opens practice playing the demo) and **Start** (opens
  practice and starts the first pass). The ⋯ menu holds Delete for imported pieces.
- **Practice settings card** (`UI/PracticeSettingsCard.swift`): hands, section (whole piece or a measure range),
  wait or tempo mode, tempo presets 50/75/90/100 % and **More** (custom tempo and, in tempo mode, the
  **Tempo ladder**; goal and, in wait mode, **Practise in chunks**; the **Metronome** switch for both; all three
  off by default; there is no count-in setting, R14). The settings and their summary text ("Right · 75 % · m. 5–12", also the practice screen's settings chip) are
  `Practice/PracticeSettings.swift` (`PracticeSettingsTests`).
  `UI/PracticeSettingsStore.swift` keeps them per profile and piece across launches (A32, R10.8, R14.7) in
  `settings-<id>.json` (`Practice/PracticeSettingsFile.swift`, `PracticeSettingsFileTests`); mode and goal are not kept
  per piece (as Android AN31) but shared while the app runs. The piece opens with them, History's *Practise these measures* keeps the rest, and the practice screen reads them when it opens and writes back changes made there, so they apply to the next pass.
- **Practice screen** (`UI/ScoreScreen.swift`, docs/ux.md "Practice screen"): a top bar (back, title, the
  settings chip, the piano dot), the score, the optional on-screen keyboard and a transport (play/pause,
  restart, progress such as "Pass 2 · Clean 1/3 · m. 8", Demo, keyboard, ⋯ with zoom, the demo speed and
  End practice): eight persistent controls. The chip pauses practice (or the demo) and opens the same card in a
  popover (a sheet on iPhone); changes apply to the next pass: a running wait session starts again with them when
  its pass completes, and Restart uses them at once. Errors and notices are banners above the score, never over it (the demo
  notice hides itself after 12 s). The on-screen keyboard starts hidden when a piano is connected. With a
  hardware keyboard: Space play/pause, R restart (Stop in the demo), D demo, H hands, [ and ] previous/next
  section, Esc back. The progress text and the shortcut keys are `Practice/PracticeScreen.swift`
  (`PracticeScreenTests`).
- **History** (`UI/HistoryView.swift`): see History below.
- **Settings** (`UI/SettingsView.swift`): Piano (input, output and demo output, each opening the connection
  sheet; the outputs follow the connected piano), Profiles (add, rename and delete inline; the editor is
  `ProfileEditor`, presented from `RootView` through `ProfileModel.editing`), Score tools (import from Files),
  the private scores folder, Display (theme System/Light/Dark under the `appearance` key, `UI/Appearance.swift`,
  and the score zoom per profile, `ScoreZoomPreference`, and finger numbers Off / Key notes / All under the
  `fingering.display` key, `UI/FingerNumbersToggle.swift`, migrated from the old `fingering.show` switch) and About.
- **Report** top (`UI/ReportSummary.swift`): stars, the best-ever note (`Practice/ReportBest.swift`,
  `ReportBestTests`), time and accuracy.

`UITests/ScreenshotUITests.swift` captures Home, Library, Detail, Practice, Report and Settings with the launch
argument `-appearance light` and `-appearance dark`; the attachments are named `light-<n>-<screen>` and
`dark-<n>-<screen>` in the E2E screenshot artifact.

`UITests/HomeUITests.swift` checks that a launch continues the last piece in one tap (the launch argument
`-uiTestLastPiece <score id>` saves one five-minute session of that piece first) and that the piano status
connects the fake piano. `UITests/PieceDetailUITests.swift` changes the hands, mode and tempo on the detail,
starts, plays with the fake piano and checks the practice screen, the report and History used them; it also
checks Listen. `UITests/AppNavigation.swift` has the helpers the UI tests use to reach each destination and to
open a piece and start it from its detail.

The library is the D12 song catalog (`fixtures/library/catalog.json`, 43 pieces in levels 1–6, plus the C
major scale as a level 1 warm-up), bundled as `library/` with its scores; each piece's `attribution` shows
under the score and in About. The library has a level picker, chips for each tag facet (OR within a facet,
AND across) and for length, sorting by level, title or recently practised, and one search box for the
Chinese and English titles, composer and pinyin ("mlh" finds 茉莉花). Rows show both titles. Sorted by
level, the list has a section per level; imported scores without a level sit under "未分级 Unrated". The earlier built-in scores keep their ids (`twinkle`, `pdmx/fur-elise`,
…), so their history and stars carry over. The filter logic is `Score/Core/Library.swift`, tested in
`LibraryCatalogTests`.

Private scores: "Choose private scores folder…" in Settings picks a local checkout of the private
`lingshf/scores` repo in Files (for example iCloud Drive or a Git client's folder). The app remembers it with a
security-scoped bookmark and reads its `catalog.json` and scores in place; nothing is copied or bundled. The
catalog must use the app's levels and tags, and every piece must be `"private"`, have its own id and a file
inside the checkout; pieces whose file is missing are skipped. Their history id is `private:<id>`
(`Score/Core/PrivateLibrary.swift`, `PrivateLibraryTests`).

## Piano sound

The speaker plays a trimmed Salamander Grand Piano V3 by Alexander Holm (CC BY 3.0, commit `3382bf9`), the
same source as Android's AN37. `SoundFont/salamander_sf2.py` downloads 120 of its FLAC recordings (4 velocity
layers × 30 notes, one every 3rd key; each also plays the semitone on either side) and writes one 16-bit
SoundFont 2, `GrandPiano/GrandPiano.sf2` (about 35 MB, about 22 MB zipped in the IPA), with its NOTICE (the list
of changes) and the CC BY 3.0 text. It is not committed: CI builds it on a cache miss (`pip install numpy scipy
soundfile`). Velocities up to 48, 72, 100 and 127 pick layers v4, v8, v12 and v16, as on Android.
Attribution is in About and `Resources/ThirdPartyNotices.txt`.

IPA size budget: 45 MB (45,000,000 bytes) for the unsigned IPA. It was 40 MB; the Salamander grand adds about
22 MB zipped, and the IPA reached 40,010,373 bytes with the note reading drill (A36, run 48288872458), so the
Team Leader raised it.

The fallback is FreePats "Upright Piano KW" (small SF2, 2019-07-03, about 9 MB), dedicated to the public
domain under CC0 1.0: `SoundFont/fetch-soundfont.sh` downloads it, checks a pinned SHA-256 and puts
`Piano.sf2` with its CC0 text and readme in `PianoSound/` inside the app. If the grand is missing or fails to
load the upright plays, and if that fails too the sampler's default tone plays; the score screen says so.
`PianoCoachTests/PianoSoundRenderTests` render the bundled grand offline (pitch, release envelope, sustain
pedal, velocity layers) and check the fallback.

## Verovio and the LGPL

Piano Coach is © 2026 lingshf, all rights reserved (proprietary; About shows this line from
`NSHumanReadableCopyright`). The app icon (`Resources/Assets.xcassets/AppIcon`, light and dark) is rendered from
`assets/brand/icon.svg` and `icon-dark.svg` at 1024 px.

Verovio 6.4.1 (LGPL-3.0) renders the notation. To meet LGPL §4(d)(1) it ships as a separate dynamic
`Verovio.framework`, built from the unmodified upstream release by `Verovio/build-framework.sh`;
the app talks to it only through Verovio's C API (`tools/c_wrapper.h`). To use a modified Verovio:
run `build-framework.sh <out> <your-verovio-source>`, replace `Payload/PianoCoach.app/Frameworks/Verovio.framework`
in the IPA with your build, and re-sign (Sideloadly does this). Notices are in the app under About; all third-party notices (Verovio components, OFL fonts, CC0 piano) are in `Resources/ThirdPartyNotices.txt`.

For the Mac app, build with `PLATFORM=maccatalyst Verovio/build-framework.sh <out> <your-verovio-source>`
(on a Mac with Xcode), then replace the framework and re-sign ad hoc, framework first:

```sh
rm -rf PianoCoach.app/Contents/Frameworks/Verovio.framework
cp -R <out>/Verovio.framework PianoCoach.app/Contents/Frameworks/   # cp -R keeps the Versions symlinks
codesign --force --sign - PianoCoach.app/Contents/Frameworks/Verovio.framework
codesign --force --sign - PianoCoach.app
codesign --verify --deep --strict PianoCoach.app
```
Fallback if this were ever not acceptable: our own drawing of the simple built-in scores, with the
same display-list interface.

## Install with Sideloadly

No Mac needed; the IPA is unsigned and Sideloadly signs it with your free Apple ID.

1. On Windows, install iTunes and iCloud from apple.com (not the Microsoft Store), then
   [Sideloadly](https://sideloadly.io).
2. Download the `PianoCoach-<sha>` artifact of the latest green run for the last merged pull request
   from the [Apple workflow runs](https://github.com/lingwindstudio/piano-coach/actions/workflows/apple.yml?query=branch%3Amain+is%3Asuccess)
   and unzip it to get `PianoCoach.ipa`.
3. Connect the iPad/iPhone by USB, tap *Trust*. In Sideloadly pick the device, enter your Apple ID,
   drag in the IPA and press *Start*.
4. On the device: Settings → Privacy & Security → *Developer Mode* on (restart), then
   Settings → General → VPN & Device Management → trust your Apple ID.

Free Apple ID limits: the app expires after **7 days** (rerun Sideloadly to refresh; data is kept),
at most **3 sideloaded apps** per device and **10 App IDs per 7 days**.

## Install on a Mac (Apple silicon, macOS 14+)

The Mac build is Mac Catalyst, arm64 only (no Intel Macs), and needs macOS 14 Sonoma or later. It is ad-hoc signed (no Apple ID or
certificate) and not notarized, so macOS warns the first time.

1. Download the latest `PianoCoach-mac-<sha>` artifact from the
   [Apple workflow runs](https://github.com/lingwindstudio/piano-coach/actions/workflows/apple.yml?query=branch%3Amain+is%3Asuccess) and unzip it
   (GitHub zips the zip) until you have `PianoCoach.app`; move it to *Applications*.
2. Open it once; when macOS blocks it, go to System Settings → Privacy & Security and choose
   *Open Anyway* (or run `xattr -dr com.apple.quarantine /Applications/PianoCoach.app`).
3. Connect the FP-10 by USB, or pair it in the app's *Connect piano* screen as on iPad.

## Connect the piano

The app never connects by itself; you choose the device.

- **Bluetooth (FP-10):** turn the piano on (Bluetooth MIDI is on by default; the Bluetooth light is
  on). In the app tap *Connect piano* → *Pair a Bluetooth MIDI device*, tap *FP-10* until it says
  *Connected*, then *Done*, and tap *FP-10* in the *Play from* list. Do not pair it in the iOS
  Bluetooth settings.
- **USB:** connect the FP-10's USB *to Host* port to the iPad (USB-C cable, or the Lightning to USB
  Camera Adapter), then tap the piano in *Play from*.
- If the piano disconnects, practice pauses and a banner above the score offers *Reconnect*, which opens the
  piano list; choose it again, then tap *Resume*.
- **Demo output follows the piano:** while a piano is connected, the demo plays on the piano itself
  (MIDI out to the same device, no sound from the phone, iPad or Mac); with no piano connected it
  plays on this device. If the piano disconnects mid-demo, or one is connected, the demo pauses;
  *Play* continues where it now plays. Pause, stop, the end of the piece, leaving the score and going
  to the background release the demo's notes, then send the piano Sustain Off (CC64 0) and all notes
  off (CC123), even for a score without pedal marks. Before each
  demo the piano's output is checked (an all notes off); if it is refused or can't be opened, the demo
  plays on this device and says why. If sending fails mid-demo, that demo stops with a notice and later
  demos play on this device until the piano is reconnected (D8, R7). Lost piano mid-demo: paused.

## Practise

Choose a piece; on its detail pick hands, an optional measure section and (under More) the clean-pass goal,
then tap *Start*: practice opens and the first pass begins. The settings chip at the top changes them during
practice; they apply from the next pass. Play the highlighted notes. The cursor waits for each right note (wait mode); wrong notes are
recorded. Each pass restarts from the section start; the report shows passes, errors by measure and
wrong notes. The on-screen keyboard works without a piano. *Demo* plays the piece with the cursor
following, at 50–125 % speed (in ⋯).

Choose *Tempo* mode on the detail (or in the practice screen's settings chip) for tempo mode (rule R6):
choose 50–120 % of the marked tempo, optionally the
metronome, and tap *Start*. After a one-bar count-in (rule R14: the first played measure's quarters rounded
up, the next measure's after a shorter pickup, at least 2; one click per quarter, the first accented)
the cursor moves on by itself; each note is graded at the moment it reached the app (stamped in the MIDI
callback, so a busy screen does not make it late; notes from MIDI and the on-screen keyboard are graded
in the order they arrived) as on time (±100 ms), early or late (±250 ms) or
missed, a chord by its latest note. With the metronome on, every played measure clicks on its quarters,
accenting its first, following the score's tempo changes, until the run finishes; nothing clicks while
paused. In wait mode the metronome only counts in, before the first pass and after Restart; a note played
during the count-in ends it and is graded. Clicks are short, quiet high notes on this device's sound (never
sent to a MIDI piano) and are never graded. `Practice/MetronomePlan.swift` computes the count-in and click
times from the played measures and tempo map (`Tests/CoreTests/MetronomeTests.swift` runs `fixtures/metronome/metronome.json`);
`Practice/MetronomeClicks.swift` sounds them, driven by `UI/TempoController.swift` (tempo mode) and
`UI/PracticeController.swift` (wait mode's count-in). A click whose 60 ms is already over when the clock
gets to it (a stalled screen) is skipped, never played late, so a count-in click can't sound in the music.
If this device's sound can't start, a red banner says why (also when the demo plays on a piano); tempo mode
keeps its silent count-in and wait mode starts at once. `Practice/ClickTrack.swift` holds this (`ClickTrack`,
`WaitCountIn`, tested with a failing `ClickOutput` in `Tests/CoreTests/ClickTrackTests.swift`); launching with
`-uiTestFailClickAudio YES` makes the clicks' output always fail, for `UITests/MetronomeUITests.swift`. The report adds the grade counts and your mean
(signed and absolute) timing offset.

With **Tempo ladder** on (More, tempo mode only; rule R11, `Practice/TempoLadder.swift`, `Practice/LadderSession.swift`)
a session is a series of tempo-mode passes on the same section, each with its own one-bar count-in at its step's
tempo (with the metronome on, its clicks follow that tempo). It starts at 60 % of the
chosen tempo, goes up a step (70, 80, 90, 100 %) after 2 clean passes (no wrong note, no missed event) and down
after 2 with mistakes, and finishes after 2 clean passes at the target or 100 passes. The progress line shows the
step ("Pass 4 · 68 % · step 4 of 5"); the report counts all finished passes together and says how far it got
("Reached 68 % of 75 %"). History saves the steps, and the next ladder session of the piece starts on the step
the last one ended on.

### Profiles and stars

Everyone who plays on the device can have a profile (up to 6; nickname and picture), each with their own
history and stars; tap the initials at the top right to switch, and add, rename or delete profiles under
**Profiles** in Settings (deleting asks again and names the profile's history and stars). Every user gets the same library and practice screen. Every saved session earns
0–3 stars (shared rule R9; best stars show on each piece). Each profile keeps its practice days and a daily goal
(20 minutes for new profiles). Profiles saved by earlier versions with a kid or adult mode or hidden levels
still load; those settings are dropped.

### History

Every finished session is saved per profile (wait mode: goal or pass limit reached, or ended after at
least one pass; tempo mode: every event graded) with its date, score, mode, hands, section, results and
stars. Open it from History in the sidebar: swipe left to delete one entry, or *Clear All*. The profiles and
histories live only in the app's private `Application Support/History/` (`profiles.json` and one
`history-<id>.json` and `settings-<id>.json` (practice settings per piece) per profile, written atomically, excluded from iCloud and device backups) and are
never uploaded or synced. An existing single `history.json` moves to the first profile "Me" (kept as
`history.json.migrated`). A file that is not valid is renamed `….unreadable` (or `-1`, `-2`, …) and a
new one starts; a file that cannot be read at all is left alone and reported. Deleting an imported score
deletes its history in every profile (any profile it could not be cleared from is named); deleting a
profile deletes its history and settings, and if that file cannot be removed it is reported and removed at the next
launch, never brought back as a profile.

Each saved session also keeps its wrong notes per measure (`measureMistakes`, R10; older entries count none). A
piece's detail sums them over the profile's saved sessions as **Most mistakes** (tinted on its score preview) with
**Practise these measures** (`ReportFocus`, `Practice/Hotspots.swift`); the report tints its own hotspots too.

## Your own scores

Under *My scores*, tap *Import from Files…* and pick MusicXML (`.musicxml`, `.xml`) or compressed
`.mxl` files from iCloud Drive or any file provider. The app checks the content and keeps a copy in
its own storage on the device; swipe left to delete. Imported scores never go into this public repo,
CI or the IPA, so keep your own transcriptions in a private folder or repo and import them here.

Each picked file opens *Add score*, prefilled from the file: both titles, composer, its key, metre,
tempo, measures and length (read from the score, `Score/Core/ScoreFacts.swift`), level *Unrated* and
free comma-separated tags. Edit and tap *Add to my scores*; the composer is then searchable like the
bundled pieces. `.mxl` is unpacked and kept as `.musicxml` with a `<name>.meta.json` sidecar. An import
is all or nothing: the score is written to a temp file, the sidecar is committed, then the score is
moved into place; any failure removes both. A same name gets the next free number (`Name-1`, …), and a
sweep at launch removes leftover temp files and sidecars without a score (`ScoreImportStore.swift`).

Practice (wait and tempo modes) follows MusicXML scores in performance order (shared rule R8):
repeats, first and second endings, D.C./D.S./Coda/Fine, optional grace notes, trills and other
ornaments (only the main note counts) and tempo changes. A section can start at a chosen pass of a
repeated measure. A score whose repeats are ambiguous, or whose durations or tempos cannot be timed
exactly, is refused with the measure to fix. The demo still plays in written order (repeats are not
expanded), and compressed `.mxl` files are still practised in written order.

## Known gaps

- Not yet tried on a real device or with the FP-10 (Backlog A7).
- Mac build not yet run on a Mac (Backlog A11); no Intel Mac build; the layout is the iPad one.
