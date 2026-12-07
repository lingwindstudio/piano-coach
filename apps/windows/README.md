# Windows app

Native Windows 10/11 app: C# 14 / .NET 10, WinUI 3 (Windows App SDK 2.7), Win2D for drawing.
It passes the shared [fixtures](../../fixtures/README.md) for the [matching rules](../../spec/matching-rules.md).

## Layout (one project per domain context)

| Project | Context | Depends on |
| --- | --- | --- |
| `src/PianoCoach.Score` | R8 expected events read from the original MusicXML (`PerformanceScore`: performance order, piano part, graces, ornaments, arpeggios, tempo map); Verovio (P/Invoke to `verovio.dll`) only draws and supplies note ids; tie-merged playback notes; SVG and measure boxes for Direct2D | — |
| `src/PianoCoach.Input` | MIDI 1.0 / UMP decoding to played notes (R2), BLE-MIDI packet decoder, `ConnectionGate` (R2.3: notes from an old, switched or lost connection are dropped), `ComputerKeyboard` (QWERTY keys to MIDI bytes) | — |
| `src/PianoCoach.Practice` | Wait mode, sections, passes, goal, report (R3–R5); tempo mode (`TempoSession`, R6/D7). The only judge (D1); plain .NET, no WinUI/WinRT | — |
| `src/PianoCoach.Playback` | Demo schedule (`DemoPlan`) and `DemoPlayer` (lifetime: a pending start can be cancelled, a new run starts only after the old one released its notes) behind `IDemoOutput` | Score |
| `src/PianoCoach.App` | WinUI 3 UI, device connection (`MidiInputService`), demo audio (`SynthOutput`, Windows GS synth), score and keyboard views | all |
| `tests/PianoCoach.Tests` | xUnit: every shared fixture, unit tests, and real-Verovio tests (when `VEROVIO_DIR` is set) | Score, Input, Practice, Playback |

## Build, test, run

Needs the .NET 10 SDK and Visual Studio 2022 Build Tools (MSVC, CMake) for Verovio.

```powershell
cd apps\windows
.\native\build-verovio.ps1                        # once: builds native\out\verovio.dll (about 10 min)
$env:VEROVIO_DIR = (Resolve-Path native\out).Path # optional: also run the real-Verovio tests
dotnet test tests\PianoCoach.Tests
dotnet build src\PianoCoach.App -p:Platform=x64
.\src\PianoCoach.App\bin\x64\Debug\net10.0-windows10.0.26100.0\win-x64\PianoCoach.exe
```

CI (`.github/workflows/windows.yml`) builds Verovio (cached), checks `dotnet format --verify-no-changes` and builds with
code-style and recommended analyzers as errors (`.editorconfig`: braces required, file-scoped namespaces), runs all tests with the real DLL, publishes
the app and uploads it as the `PianoCoach-win-x64` artifact: unzip and run `PianoCoach.exe`
(unpackaged, self-contained; no installer yet, MSIX later).

## Use

The window (W24, [docs/ux.md](../../docs/ux.md)) is a NavigationView with **首页** (continue the current piece in
one click, today's minutes against the daily goal, recent and suggested pieces), **曲库** (the song library), **记录**
(this profile's totals, best stars per piece and sessions) and **设置** (piano, profiles, score import, display: theme System/Light/Dark kept for the app and the profile's score
zoom, about). The top
bar shows the piano status pill (click: a popover with the status, **Connect** for the last chosen piano and **Choose
device…**) and the profile (click: switch). Opening a piece from 首页 or 曲库 shows its **detail page**: both titles,
composer, level, key, metre and length, best stars, attribution, a preview of the score's first two systems (laid out
for the page width), the practice settings card (the same settings as
the practice chip), **开始练习 · Start**, **听示范 · Listen** (practice with the demo playing; tapped while the piece loads, it plays once the piece has loaded unless practice was left first) and **⋯** (quick fix,
MuseScore, Audiveris, save as, delete). Back from practice or its report returns to the detail page. 曲库's **+**
imports a MusicXML score or one from an image/PDF. Practice takes the whole window with a
back arrow; a practice left running stays as **回到练习** in the top bar. Fluent styling with Mica, no emoji in labels.
The computer keyboard plays notes only on the practice screen.

The **practice screen** gives the score at least 75 % of a 1280×800 window with at most 8 persistent controls. The
slim top bar has the back arrow, the title, a **settings chip** ("右手 · 第 5–12 小节 · 等待"; opening it pauses the
practice and Done resumes it), the piano dot and **⋯** (import, from image/PDF, quick fix, delete). The bottom
transport has Start/Pause, Restart, the progress line, Listen, the keyboard toggle and **⋯** (zoom). The on-screen
keyboard folds away when a piano connects and comes back when it disconnects; a lost piano pauses the practice and
the notice offers **重新连接 · Reconnect**. At the end a report overlays the score (stars, errors by measure,
**Most mistakes**: up to 3 measures as "m. 7 · 3", tinted on the score until practice starts). **Practise these
measures** (spec R10) practises them with the neighbouring measure that has notes for the hands on each side, or the
worst one when that spans more than 8, at the current tempo and settings (both hands when a hotspot has no notes for the chosen hands). 记录 · History lists the current piece's
most-missed measures summed over the profile's sessions, with the same button. Shortcuts: Space start/pause, R restart,
D listen, H hands, [ and ] section start/end at the current measure, Esc back (letters are left to the computer
keyboard while it is the input). Settings changed mid-pass keep the pass: the goal changes in place, other settings
start with the next pass (the flyout says so). A demo that ends while the settings are open keeps the practice paused
until they close. Without a piano the on-screen keyboard takes some space (score ≥ 60 % at 1280×800); one click on
its toggle hides it (≥ 75 %).

1. Pick a score (a song-library piece or one you import), hands, optional section and the clean-pass goal.
   A section starts at measure **From** on its **Time**-th playing and runs in performance order (repeats and jumps
   expanded, R8) until measure **To**, so it may run on through a repeat; the progress line names the playing, e.g.
   "measure 5 (2nd time)".
   Changing any of these starts a new practice.
2. **Piano** (设置): press **Find devices** (lists USB/OS MIDI inputs and scans 5 s for Bluetooth LE MIDI), pick one, press
   **Connect**. Nothing is opened automatically. If the piano disconnects, the app says so and waits for you to pick
   and connect again; it never switches device by itself (D5). The on-screen keyboard always works. While the picked
   device is connected, Connect is disabled and reads **Connected ✓** (its tooltip names the device); pick another device
   to switch, or use Disconnect.
   **No MIDI piano?** Pick **Computer keyboard (QWERTY)** (always in the list) and Connect: A W S E D F T G Y H U J K
   play C to the next C with the sharps on the top row, Z/X shift the octave (C1–C8), velocity is fixed at 80. The
   keys send MIDI through the same input path as a piano, so practice rules are unchanged. The letters are drawn on
   the on-screen keys, and the map is shown under Piano. Keys are ignored while typing in a
   box or holding Ctrl/Alt; held keys are released when the window loses focus. While the keys play notes the
   window's input method (e.g. Chinese Pinyin) is switched off, and back on when you type in a box or leave practice;
   letters are never written to the log, only the notes played.
3. Play. The current event is blue in the score and on the keyboard; matched keys turn green, a wrong note red.
   The score waits until the whole event is played. The report (accuracy, passes, errors by measure, last wrong
   notes) updates as you play. **Pause**/**Resume** stops the clock; **Restart** starts the section again.
4. **Tempo mode** (Practice panel, Mode: Tempo) plays along instead of waiting: pick 50–120% of the score's marked tempo, press
   **Start**, and after a count-in of one bar (spec R14: the first played measure's beats, the next measure's after a
   pickup, at least 2) each event is graded on time (±100 ms), early or late (up to ±250 ms) or missed. A chord counts at its last note,
   an arpeggiated chord at its first matched note; due times follow the score's tempo changes scaled by your percent,
   and the count-in uses the tempo at the start.
   **Metronome** (spec R14, off by default, in the practice settings) adds a quiet woodblock click on every quarter of
   the played measures, accented on each measure's first, following the tempo changes; it is silent while paused and
   stops when the run ends. In wait mode it gives a one-bar count-in at the Tempo % before the first pass and after a
   **Restart** only; the cursor is ready and a note played during it ends it. Clicks sound through the computer's
   built-in synthesizer, never through the piano, and are never graded. A change applies at the next start.
   The report adds the timing line (on time, early, late, missed; mean offset) and lists the events that were not
   on time. **Pause** freezes the song clock.
   **Tempo ladder** (spec R11, tempo mode only) plays passes one after another at 60, 70, 80, 90 and 100 % of the chosen
   tempo, each with its own count-in: two clean passes in a row (no wrong note, no missed event) move up a step, two
   with mistakes move down, two clean at the top complete it (100 passes at most). The progress text shows
   "Pass 4 · 68 % · step 4 of 5"; the report says "Reached 68 % of 75 %". The session is saved as one History entry
   (its finished passes; stopping drops the pass in progress), and the next ladder session on the piece starts on the
   step this one ended on.
   **Practise in chunks** (spec R12, wait mode only) learns the section two played measures at a time: chunk 1, then
   each next chunk alone and joined to all before it, the last step being the whole section. A step moves on quietly
   after min(2, goal) clean passes in a row; the whole section needs the goal. The progress text shows
   "Chunk 3 of 5 · m. 1–4 · Pass 6 …"; the report, stars and hotspots cover every pass, and History saves the steps reached.
   **Hands in turn** (spec R13, wait mode only; it turns Practise in chunks off and vice versa) learns the section with
   the right hand, then the left, then both. A one-hand stage moves on quietly after min(2, goal) clean passes in a row
   and the other hand is not played; both hands need the goal. While it is on, Hands shows "In turn" and keeps the choice.
   The progress text shows "Right hand · 1 of 3 · Pass 2 …"; the session is saved with both hands and the stages reached.
5. **Listen** (the demo; P2, W34) plays the selected hands at the chosen speed and highlights notes in orange; with a
   section chosen it plays only that section, from its first to its last played measure with a note of those hands,
   and **Stop listening** stops it. It never counts as a pass;
   practice input is ignored while it plays. With a piano connected the demo plays on the piano itself
   (USB MIDI out, or a write to the Bluetooth MIDI characteristic) and the PC stays silent; with none it plays on the
   PC (D8, spec R7). Stop, switching or disconnecting the device, losing it and closing the app release held notes
   and send All Notes Off (CC 123). When the piano is lost or disconnected mid-demo, Windows stops the demo (it does
   not continue on the PC; R7 lets each platform choose). The demo is never silent: if the piano's MIDI out cannot be
   opened or the piano refuses MIDI from this PC when you connect, the app says so and the demo plays on the PC. If
   writes start failing while a demo plays on the piano, that demo stops with a notice and the next **Listen** plays on
   the PC; it does not continue by itself. Either way the PC plays the demo until you reconnect the piano (D8, R7.1). If releasing the notes cannot be confirmed, a warning says so. There is no demo pause on Windows.
   The demo plays in performance order (repeats and jumps expanded). A tie whose start was skipped by a repeat or
   jump sounds its tied note at its own onset.
   **Following** (R8.11): in wait mode, tempo mode and the demo the current measure is shaded and the score scrolls
   so the current and next system stay in view; choosing a section jumps to its start. The whole current system —
   with its slurs, ornaments, dynamics, ledger lines and pedal marks — goes to the top of the view, and a tall window
   shows the following systems below it. Verovio lays the score out for the view's width, so resizing reflows the
   systems and returns to the current one.
   **Zoom**: − / % / + under the score, Ctrl + mouse wheel, Ctrl +/−, or a trackpad pinch, from
   50% to 200%; Ctrl+0 or the % button goes back to 100%, which fits the width. Verovio re-renders at the new size and
   reflows the systems (no bitmap stretching), the current measure stays in view, and each profile remembers its zoom (`zoom.json` next to the history; a file
   that cannot be read is never overwritten, and one that is not a zoom map is kept as `zoom.json.unreadable`; a zoom that cannot be
   saved shows a warning and is saved with the next change). Scrolling the score yourself pauses following and shows
   **跟随 · Follow**, also in the middle of a zoom or re-layout (the view tells its own scrolls apart by where they land, not
   by time) and you keep your place; press it to return to the current measure. If Verovio cannot lay the score out for a
   new width or zoom, an error says so and the previous layout stays.
   **Song library** (D12, `fixtures/library/catalog.json`): the score list holds the catalog's pieces in level order,
   each shown as "English · 中文". **曲库** browses them by level (or all levels), with tag and length chips
   (OR within a group, AND across groups), a search that matches Chinese, English, pinyin or pinyin initials
   (`mlh` → 茉莉花) and sorting by level, title or last practised; clicking a piece (or **练习**) opens it for practice. Imported scores
   with no level are listed as "未分级 Unrated". While a
   piece is loaded a line under the score names the work, the source and the licence; About lists every piece's
   attribution. The short test examples (e.g. `c-major-scale`) are listed only in test mode. Imported scores browse,
   filter and search like built-in pieces (see Import… below).
   **Private scores** (docs/ux.md Library): pieces from a local checkout of the private `lingshf/scores` repo join
   the library like built-in ones (marked "private"), read in place and never copied into the app or its builds. The
   app uses the folder in `PIANOCOACH_PRIVATE_SCORES`, else a `scores` folder with a `catalog.json` beside the
   folder it runs from or one of its parents (e.g. `C:\Github\lingshf\scores` next to a `piano-coach` checkout;
   not in test mode). The checkout's catalog must use the app's levels and tags and only `"private"` pieces with
   their own ids and files inside it, otherwise a warning says why none were added; pieces whose file is missing are
   skipped. History keys them as `private:<id>`.
6. **Import…** adds your own MusicXML (`.musicxml`, `.xml`) or compressed `.mxl` score, up to 20 MB. The app checks
   it strictly (UTF-8 or UTF-16 with a BOM, a `score-partwise`/`score-timewise` root, the `.mxl` rootfile from
   `META-INF/container.xml`, at most 1000 ZIP entries and 20 MB unpacked), test-loads it with Verovio and keeps a copy
   in `%LOCALAPPDATA%\PianoCoach\Scores` (written to a temporary file and renamed into place, so a failed write leaves
   nothing behind). Before it is added, an **Add score** dialog asks for both titles, the composer, the level (or
   "未分级 Unrated") and tags, prefilled from the file's work title ("小星星 / Twinkle" fills both) and composer; they are
   kept next to the copy as `<name>.meta.json`. The import is all or nothing: the details are saved first and the score only after them, a failure of either keeps neither, and leftovers of an interrupted import are removed at the next start. The key, metre, tempo, measures and length (short under 1 minute,
   medium to 3, long over) are read from the file in performance order, as for the catalog. **Delete** removes an imported copy; the original file is never touched. While a score loads
   (file read and Verovio run off the UI thread, one at a time), the current score stays, notes are not graded and the
   practice settings wait; if it fails, the previous score stays selected.
7. **History** (记录) lists every finished session, and every wait-mode practice stopped (Restart, another
   score or setting, another profile, closing the app) after at least one completed pass (R4.4): date, score and part, Wait or Tempo %, the result
   (goal reached with clean passes, or the timing counts), accuracy, wrong notes and time. A stopped practice is never
   lost silently: a failed save says whose history it was for, and closing the app ends the practice (notes played
   after that do not count) and waits up to 3 s for every practice not yet written (also ones left earlier by Restart
   or a switch), then offers **Retry** or **Close anyway** ("Practice not saved"). It is kept only on this PC
   in `%LOCALAPPDATA%\PianoCoach\history-<profile id>.json` (one file per profile) and never uploaded. **Delete** removes the selected session, **Clear
   all…** every one; deleting an imported score also removes its sessions. Saves go to a temporary file that is
   renamed into place. Each change reads the file afresh under a lock for that file, so two windows or app instances
   never undo each other's changes. A file that cannot be read, or holds impossible values, is kept as
   `….unreadable` with a warning and a new history starts.
8. **Profiles** (W16; up to 6, only on this PC, no account): each has a nickname, shown with its initials,
   its own history, stars, practice days and daily goal (20 minutes for a new profile; an older profile keeps its saved goal); every profile sees the same app (W23: no kid or
   parent modes; `mode` and `hiddenLevels` in an older `profiles.json` are ignored and dropped on the next save). With
   one profile the app opens it; with more it starts on **Who's practising?**. Today's minutes against the goal and the
   streak are shown on 首页. **Manage profiles…** (设置 › Profiles and the picker) adds, renames and deletes
   them (a second click confirms a delete); a new name does not interrupt the practice.
   Choosing a profile there also shows its **Progress**: sessions, time practised, today against the daily goal, days
   this week, streak, total stars, each song's best stars with its session count and last date, and the latest 10
   sessions. It reads that profile's own history file only.
   Each profile also keeps its practice settings per piece (W33, R10.8, R14.7): hands, section, tempo %, metronome,
   tempo ladder, chunks and hands in turn are saved in `piece-settings.json` whenever they change (also by
   **Practise these measures**) and put back when the piece opens or the profile changes; a piece never practised
   opens with the defaults. The practice mode and the goal stay global, as on Android. While a piece loads its settings
   cannot be changed, so the ones it opens with never replace an edit; once it is open nothing replaces them. A file that
   cannot be read now is never overwritten: changes wait in memory and are written by the next read or change that
   reaches it. One that is not a settings file is kept as `….unreadable`, and deleting a profile forgets its settings.
   Upgrading moves an existing `history.json` into the default profile **Me**; nothing is lost. The move
   holds the old file's lock (a save already running is copied too) and retires the old name before the profile list
   is written, so a later save to it from an old window fails instead of being lost; if any step fails (or the app
   stops) before the list is written, nothing counts as migrated and the next start copies the old file again.
   Deleting a profile holds its history's lock and retires its name first (so a save still on its way cannot bring it
   back), then moves the history aside and writes the list; if any step fails the profile, its history and its name are
   put back and the error is shown, and a delete cut short by a stop is undone on the next start (also when the profile
   list itself has to be rebuilt; a finished delete is marked as such and stays deleted).
   **Stars** for a finished session (R9): first-try events ≥ 60% one, ≥ 80% two, ≥ 95% three, compared in whole numbers.
   Wait mode counts the completed events of all passes; tempo mode counts every event, so a missed one counts against
   you. Each piece shows the profile's best. The stars follow the result line ("New best!" when they beat it) and
   show in the history rows. The page colour comes from one light/dark/high-contrast palette (`App.xaml`).

### Roland FP-10

- **USB:** connect the piano's USB-B (computer) port to the PC; it appears in the list as a USB device (named like `FP-10`).
- **Bluetooth:** make sure the piano's Bluetooth is on (see Roland's FP-10 manual), then **Find devices**.
  The app connects over GATT directly (BLE-MIDI service `03B80E5A-…`); no step in Windows Settings is needed. The
  FP-10 sends notes to any PC but plays MIDI only from a PC it is paired with (it silently drops other writes), so on
  the first connect the app pairs it itself ("Just Works", no PIN) and checks with one acknowledged All Notes Off; it
  then shows as a paired device in Windows. If pairing fails, the demo plays on the PC and the app says why.

### Fake piano (testing without hardware)

Start the app with `PIANOCOACH_FAKE_PIANO=1` set for a silent test mode: **Find devices** lists only **Fake piano
(test)**, **Fake piano, drops after playing (test)** and **Fake piano, refuses MIDI from this PC (test)** (no
USB/Bluetooth scan), and the demo makes no sound. On
Connect the fake piano plays the current section as raw MIDI through the same input path as a real piano: the first
pass has one wrong note, then clean passes up to the goal; the second one then drops the connection. In wait mode the first one
waits while the practice is paused (Space, the settings, a demo) or another score loads instead of playing on ahead of the cursor; the log
names what paused and resumed the practice and what started or stopped a demo (Demo button, D key, Listen); a held D, R or Space does not repeat. A demo while it
is connected plays on it, and the activity line shows how many note messages and All Notes Off it received.
In tempo mode Connect starts a run and the fake piano plays it in time with one early, one late and one missed event, a wrong note and a chord
pressed note by note; the metronome only counts its clicks.

- `TempoTests` run every `fixtures/tempo` case through `TempoSession`, plus the tempo clamp, count-in and due times,
  and the fake piano playing a score in tempo with each kind of grade, also when its worker starts 254 or 900 ms
  after the tempo start (the fake schedules from the shared `FakeOrigin`, not its own clock). InputInbox tests check that input waiting for
  the UI thread is graded before a timer tick or report closes its window, and that concurrent input is never older
  than a drain's time.
- `ClickTrackTests` run every `fixtures/metronome` case (R14) through `ClickTrack.Plan`: count-in length, count-in
  and metronome click times within 1e-6, and the tempo session's first due time after the same count-in.
- `FakePianoTests` (CI) drive the same `InputConnections`/`FakePianoLink` code the app uses: the practice fixtures,
  a score to the goal with a drop, a reconnect where a late note of the old connection is not graded, demo routing to the piano with All Notes Off at
  the end, on Stop, on Disconnect and on loss, held-note tracking, and BLE-MIDI packet encoding.
- `PianoOutTests` check releasing notes when a write fails (every held note and All Notes Off is still tried, a
  failed note-off stays held for the next try, closing never throws but keeps the error), the queued Bluetooth
  output (order, a refused write faults it and later sends fail, closing waits a bounded time and reports an
  undrained queue), and choosing and opening the USB out port (same device container, no same-name port of another
  device, a port that cannot be opened is a problem rather than "no MIDI in").
- `HistoryTests` check which reports become history entries, order, cap, delete and clear, strict JSON decoding, and
  the store: atomic save with no partial left, a delete before the first read applied to the saved file, concurrent
  saves all kept, an unreadable file set aside without overwriting an earlier one, a failed save keeping the old file,
  unsafe values (such as a huge time) rejected when read and refused when saved (the history stays readable), and two stores on one file (another window or instance) keeping each
  other's saves and deletes, waiting for the lock and leaving the other's partial file alone.
- `tests/ui/FakePianoE2E.ps1` drives the published app with UI Automation (find, practise to the goal, demo-out
  count from the score, lost notice, reconnect, Import… of a bad file and of an `.mxl` through the real file picker,
  Delete, About with the Verovio notices, tempo mode at 80% with one early/late/missed event, history: the three sessions
  listed and saved, delete one and restart, clear all; W16/W23: add a plain profile in Settings › Profiles,
  picker, the same app for it, its practice and stars on the fake piano, today and streak, history only in its file,
  switching back shows none of it, Profiles' progress shows its session and stars and none for Me, rename and delete
  with a second click;
  5b: the right hand of the scale played with real key presses on the computer keyboard only,
  restart on the picker in the dark theme; W24: each control is reached through its page — 首页, 曲库, 记录, 设置 or
  practice — the way a user navigates; 曲库 → detail (attribution, settings card) → Start → Back to the detail; home,
  library, detail and settings in both themes) and saves screenshots (12–17 are the profile
  screens, each taken after its scene is drawn); CI runs it after publishing and uploads `ui-screenshots`. The picker is hosted by
  `PickerHost.exe`, which UI Automation cannot drive across processes, so the script types into it with window messages;
  it only touches a dialog owned by the app's window (in-process or from a PickerHost started after the click). In test
  mode `PIANOCOACH_SCORES_DIR` redirects imported scores and `PIANOCOACH_HISTORY_DIR` the history, so the script uses
  a scratch folder and never the user's scores or history; `PIANOCOACH_THEME=Dark` forces the dark theme.
  `PIANOCOACH_DATA_DIR` (honoured in real mode too) moves the whole data folder — history, settings, logs and imported
  scores — away from `%LOCALAPPDATA%\PianoCoach`, so an acceptance run can use the real MIDI/synth output without
  touching the user's data. Everything the app writes is under that folder: `DataIsolationTests` allows no other per-user
  location in the code, and `tests/ui/DataDirIsolationE2E.ps1` (also in CI) starts the published app in real mode with
  it, presses Home › Continue, closes it and checks that nothing under the real `%LOCALAPPDATA%\PianoCoach` or
  `%APPDATA%\PianoCoach` changed. The log's startup line names the build, process id, data folder and exe, e.g.
  `Piano Coach 1.0.0+b612.<commit> starting: pid 1234, data D:\scratch\data, exe C:\PianoCoach-Test\windows\PianoCoach.exe`.
  The demo is retried once, with a printed note, only when test mode reports it was stopped by a Stop demo click the
  script did not send (seen rarely locally, never in CI); it must then play to its end with the exact message count.
  Locally: `pwsh tests/ui/FakePianoE2E.ps1 -App <publish dir>\PianoCoach.exe -Shots <dir>`.

## Design notes

- **Score drawing.** Verovio renders SVG; `SvgForDirect2D` rewrites it to what Direct2D draws (no CSS, no
  `<text>`, one root `<svg>`), keeping element ids. Win2D `CanvasSvgDocument` draws it, and notes are highlighted
  by setting `fill`/`stroke` on the note's element. Text (titles, measure numbers, tempo) is dropped for now.
- **Demo audio** uses the built-in Microsoft GS Wavetable Synth via WinRT `MidiSynthesizer`, which needs no samples
  (chosen over NAudio for slice 1). It takes a few seconds to open, so the app opens it at start-up. With a piano
  connected it is not used: PianoOut (Input) sends the demo to the piano, tracks held notes and releases them with
  All Notes Off when the demo or the connection ends; a note counts as released only once its note-off was written.
  The USB out port is the one in the input's device container (or the only one with its name, unless that port is
  known to be in another container). Bluetooth pairs an unpaired piano in the app (`DeviceInformationCustomPairing`, ConfirmOnly),
  checks the output with one write with response (`BleMidiOutCheck`: ATT 0x05/0x0F means it refuses MIDI from this
  PC; a piano without acknowledged writes is trusted), then writes BLE-MIDI packets to the same characteristic, without
  response when supported, from one queue: a write the piano does not accept faults the output (reported, the demo stops, and the next demo plays on the PC),
  and closing waits at most 500 ms for the queue to drain.
- **USB MIDI** uses WinRT `Windows.Devices.Midi`; Windows MIDI Services (MIDI 2.0) comes later.
  A device watcher reports removal of the connected port.
- Expected events (pitches, measures, occurrences, quarters) come from the original MusicXML via `PerformanceScore`,
  checked against `fixtures/complex`. Verovio (MEI with `xmlIdSeed: 1`, timemap) only draws: each written note is
  matched to its drawn note by measure, offset, staff and pitch (an on-beat grace can delay a principal by up to half
  a quarter; each written note keeps its own drawn note across repeats). A copy with staff counts moved up front is
  given to Verovio, since a staff count that grows mid-part crashes it.

## Verovio and LGPL-3.0

Verovio is LGPL-3.0-or-later. The app meets the dynamic-linking terms this way:

- `verovio.dll` is built from **unmodified** upstream source (tag `version-6.4.1`,
  <https://github.com/rism-digital/verovio>) by `native/build-verovio.ps1`, and shipped as a **separate DLL** in the
  `verovio\` folder next to `PianoCoach.exe`. The app calls it only through Verovio's public C API
  (`tools/c_wrapper.h`) and loads it at run time.
- The LGPL and GPL texts (`verovio-COPYING.LESSER`, `verovio-COPYING`) and the source location
  (`verovio-source.txt`) ship in the same folder, with `verovio-third-party-notices.txt`
  (from `native/verovio-third-party-notices.txt`): the notices of the code compiled into this build of
  `verovio.dll` — midifile, pugixml, jsonxx, miniz-cpp, tuning-library, CRC routines, dirent — and of its SIL OFL
  font data. Humdrum support (humlib) is switched off and not included. The list follows the version-6.4.1
  `cmake/CMakeLists.txt` with `NO_HUMDRUM_SUPPORT` plus the headers its sources include; update it when the tag or
  build options change. This is our reading of the notices, not a legal review.
- **Replacing it:** build any compatible Verovio (e.g. `.\native\build-verovio.ps1 -Repo <your fork> -Tag <branch>`)
  and copy `native\out\*` over the app's `verovio\` folder. No app rebuild is needed.
- **Publisher and icon:** Piano Coach is proprietary (not open source), by `lingshf`. About shows the app name,
  version and `© 2026 lingshf. All rights reserved.`; the exe carries the same Company, Product and Copyright. The
  icon (`Assets\PianoCoach.ico`: 16/24/32 from `assets/brand/icon-small.svg`, 48/256 from `icon.svg`, plus the
  title-bar `TitleIcon.png`) is built by `python apps/windows/tools/make-icon.py` from the brand PNGs. The
  same teal tile is used in light and dark themes (not `icon-dark`).
- **About and open-source licenses** (设置 → 关于) lists each component the app uses directly with
  its version, license and source link (`ThirdPartyNotices.cs`). For Verovio it shows the source-tag link, the
  replacement steps, `verovio-source.txt`, the shipped notices of the components inside Verovio (expandable), and
  opens the bundled license files. `NoticesTests` checks the listed versions against the csproj package references,
  the Verovio tag against `build-verovio.ps1`, the license files in the built `verovio\` folder, that the notices
  file covers each bundled component (and no humlib) and is shipped by the app project, and — where
  `native\build\verovio-src` exists — that it quotes the upstream license texts verbatim. CI compares the published
  copy with the committed file, and the UIA run reads it in About.
