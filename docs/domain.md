# Piano Coach domain

This document defines what the app's words mean and which rules every platform must keep. The Apple, Windows and Android apps share no code, so this document, `spec/matching-rules.md` and the `fixtures/` dataset are what keeps their behaviour the same.

- **Product decisions:** the user (the domain decision owner), represented by the Project's Product/Design role.
- **Technical owner per platform:** the developer of that platform.

## Glossary

| Term | Meaning | Avoid |
| --- | --- | --- |
| Score | A piece of music in MusicXML, engraved by Verovio. | "sheet" for the data model |
| Part / hand | The right-hand (treble) or left-hand (bass) staff of a piano score. | "track" |
| Expected event | All notes the player must play at one onset in the selected hand(s), with their pitches, measure and beat. Beat is counted in quarter notes from 1. When both hands are selected, both hands' notes at the same onset form one expected event. | |
| Chord | An expected event with more than one pitch. | |
| Played note | One MIDI note-on (velocity > 0) from the piano or the on-screen keyboard. Note-off and velocity-0 note-on only end a note. | "input" for both |
| Match | A played note that equals a pitch the current expected event still needs. | |
| Wrong note | A played note that matches no pitch the current expected event still needs. | "mistake" |
| Wait mode | The score does not advance until the current expected event is fully matched. | |
| Tempo mode | The score advances on its own at a chosen tempo after a count-in, and each expected event is graded by timing. | "play-along" for this mode |
| Tempo percent | The chosen tempo as a whole percentage of the score's marked tempo, 50–120. | |
| Tempo ladder | An optional tempo-mode practice that starts at 60 % of the chosen tempo, or on the step the last ladder session of the piece ended on, and moves up one 10 % step after 2 clean passes, or down one after 2 passes with mistakes, until 2 clean passes at the chosen tempo (R11). | |
| Chunk | Two played measures of a section (three for the last when the count is odd). Practising in chunks plays chunk 1, then each next chunk alone and joined to all before it, until the whole section reaches the goal (R12). | |
| Hands in turn | An optional wait-mode practice of a section with the right hand, then the left, then both; each one-hand stage moves on after 2 clean passes and both hands play to the goal (R13). | |
| Count-in | One bar of clicks before the first expected event: before every run in tempo mode, and in wait mode with the metronome on (R14). | |
| Metronome | Clicks on every quarter note of each played measure, the first accented, following the tempo map (R14). It is Playback and never grades. | |
| Timing grade | How a tempo-mode event was played: `onTime`, `early`, `late` or `missed`. | "score" |
| Section | A continuous range of measures chosen for practice, in performance order (D9). | |
| Pass | One play-through of a section from its first to its last expected event. A pass ends when the last event is completed, and the cursor then returns to the section's start automatically. | |
| Clean pass | A pass with zero wrong notes. | |
| Take | One recorded pass of a piece by a profile: its notes, velocities and sustain pedal as played, with the cursor's moves. It is sealed once every key and the pedal are up after the pass ends, or 4 s after the pass ends if something is still held. The user keeps or deletes takes; the newest unkept ones are kept automatically (docs/ux.md "Record and compare"). | "recording" for the data |
| Demo playback | The app plays the score itself and highlights along: on the connected piano over MIDI out when its output is usable, or on the device's own audio when no piano is connected or its output is not usable (D8). Demo playback never counts as a pass. | |
| Input source | The selected MIDI device (USB or Bluetooth) or the on-screen keyboard. | |
| Performance order | The order in which measures are played after expanding repeats, voltas, D.C., D.S., Fine and Coda (D9). Expected events, sections and tempo mode use it. | "written order" for this |
| Occurrence | Which time a written measure is played in performance order, from 1. The UI shows it as "m5 (2nd time)". | "pass" (a pass is a play-through of a section) |
| Grace note | A small ornamental note without its own time value. It is optional: playing it is neither a match nor a wrong note. | |
| Ornament | A trill, mordent or turn on a note. Only its written main note is required; neighbouring notes within 2 semitones are ignored. | |
| Profile | One player on this device: a nickname and a preset picture. Each profile has its own history, stars, practice days and daily goal (D11). | "account", "user" for this |
| Stars | 0–3 for one finished practice, from its accuracy (R9). A profile's best stars for a score is the highest it has earned on that score. | "score" for this |
| Library | The shared catalog of pieces with bilingual titles, level and tags (D12). | "song list" for the data |
| Level | A piece's difficulty, 1–6 (启蒙 Starter … 高级 Advanced), from the library catalog (D12). | "grade" (grades are ABRSM/中国音协 exams) |
| Tag | A controlled-vocabulary label on a piece in one facet: period, type, origin or skill (D12). | free-text labels |
| Mistake hotspot | One of the 1–3 written measures with the most wrong notes, in one session (report) or summed over a profile's saved sessions on a piece (History). The UI labels the list "Most mistakes"; **Practise these measures** practises them with one measure of context on each side (R10). | |
| Current measure | The measure (and occurrence) of the current expected event, or of the demo's position. The UI highlights it and keeps it and the next system visible (D10). | |

## Contexts

| Context | Owns | Must not |
| --- | --- | --- |
| Score | Loading MusicXML, the Verovio layout, the ordered list of expected events, and the link from an event to its drawn element. | Know about MIDI devices. |
| Input | Device discovery, explicit connection and reconnection, and turning raw MIDI or UMP into played notes with timestamps. | Judge right or wrong. |
| Practice | Matching, wait mode, sections, passes, the error report, its stars (R9) and mistake hotspots (R10). It is the only place that decides right or wrong. | Talk to devices or draw. |
| Profile | The local profiles, the active profile, and keeping each profile's saved history, stars and practice days apart. | Grade notes, upload or sync anything, or ask for personal data. |
| Playback | Demo audio and the metronome. | Change practice state. |
| UI | Showing state and sending user commands. | Hold its own copy of a matching rule. |

Data flows one way only: Score and Input feed Practice, and Practice feeds the UI.

## Rules (invariants)

1. **Single judge.** Only Practice decides whether a played note is a match or a wrong note. The MIDI keyboard and the on-screen keyboard go through the same path.
2. **Wait mode advances only on completion.** The cursor moves to the next expected event only after every pitch of the current event has been matched. The order within a chord does not matter, and repeating an already-matched pitch is neither a match nor a wrong note.
3. **Wrong notes are recorded, not skipped.** A wrong note never advances the cursor. It is recorded with its measure, beat, the expected pitches and the played pitch.
4. **Clean pass and goal.** A section's goal is N consecutive clean passes (default 3). A pass with a wrong note resets the streak to 0. Practice stops at 100 passes. Finished practice reports may be saved to app-private local storage, never uploaded, synced or included in CI artifacts; the user can delete one entry or clear all (R4.4, all platforms).
5. **Explicit devices.** The app never opens a MIDI device by itself. The user picks it, and a lost device is reported and is never silently swapped.
6. **Same results everywhere.** For the same score and the same input, every platform must produce exactly the expected JSON in `fixtures/`. A rule change edits this document and `spec/matching-rules.md` first, then the fixtures, then each platform.

7. **Tempo mode grades timing.** In tempo mode the score advances at the chosen tempo whether or not the player keeps up. Each expected event gets one timing grade from the time of its latest matched note (a chord is graded by its last note): within ±100 ms is `onTime`, up to 250 ms early or late is `early` or `late`, and an event not completed within 250 ms after its time is `missed`. Wrong notes are still recorded (D3). The report adds timing counts and offsets. Wait mode (D2) is unchanged.

8. **Demo plays on the piano when one is connected and its output is usable.** With a piano connected and its MIDI out usable the demo is sent to it (USB or BLE) and nothing sounds locally; with none it plays on the device's own audio. Routing is automatic. If the piano's output cannot be opened, or its check at connect is refused or fails (anything other than an explicit "acknowledged writes not supported"), the demo plays on the device's audio with a notice that keeps the cause; the input stays connected. If the output faults during a demo, that demo stops with a notice and the next demo plays on the device's audio until the piano is reconnected; the demo is never silent. When the demo stops, pauses, or the piano is switched, disconnected or lost, or the app exits, every held note is released and All Notes Off (CC 123) is sent; a piano lost mid-demo gets All Notes Off first, then the demo either stops or falls back to local audio, as the platform chooses (R7).

9. **Complex scores are practised in performance order.** Repeats, voltas, D.C., D.S., Fine and Coda are expanded into the order they are played; each expected event keeps its written measure number plus its occurrence. Grace notes are optional. For a trill, mordent or turn only the written main note is required, and extra notes within 2 semitones of it are ignored. An arpeggiated chord may be played in any order and in tempo mode is graded by its earliest note. Tempo mode follows the score's tempo changes, scaled by the tempo percent; the count-in uses the tempo at the start point. The piano is the first part with two staves (staff 1 right hand, staff 2 left hand); a one-staff piano part is the right hand; other parts are ignored. Pedal is never graded. A score whose repeats or jumps cannot be expanded unambiguously is rejected at import with a clear error, never practised in a guessed order (R8).

10. **The score follows the player.** In wait mode, tempo mode and the demo, the UI highlights the current notes and the current measure and keeps the current measure and the next system visible, scrolling or turning the page by itself. When the user scrolls by hand, following pauses until they tap "跟随" (Follow). Starting section practice jumps to the section start. This is UI behaviour with no fixtures (R8.11).

11. **Profiles are local and separate; stars come from accuracy.** A device holds 1–6 profiles, stored only in app-private storage and never uploaded or synced. A profile has a nickname and a preset picture, and nothing else about the person (no real name, birthday or e-mail). Saved practice history, stars, practice days and the daily goal (default 20 minutes) belong to one profile, and one profile never sees another's. With one profile the app opens it directly; with more it shows a picker. Every profile sees the same app (there are no kid, adult or parent modes and no gate); deleting a profile asks again first; the last profile cannot be deleted. When profiles arrive on a device that already has saved history, that history moves into a default profile and none is lost. A finished practice earns 0–3 stars from its accuracy: at least 60 % is 1, 80 % is 2 and 95 % is 3, with no rounding; each score keeps the profile's best (R9). UI layout and wording are in `docs/ux.md`.

12. **The library is one shared catalog, graded on one 6-level scale.** `fixtures/library/catalog.json` (schema `fixtures/library/catalog.schema.json`) lists every built-in piece. Each piece has an id, a title and a composer in Chinese and English (with toneless pinyin for search), a level, tags, key, metre, tempo, measures, duration, source, file and licence. Levels are fixed: 1 启蒙 Starter, 2 初级 Elementary, 3 初中级 Late Elementary, 4 中级 Intermediate, 5 中高级 Upper Intermediate, 6 高级 Advanced; the catalog maps each to approximate ABRSM, 中国音协 and Henle grades as a guide only. Tags come only from the catalog's controlled vocabulary, grouped into facets (period, type, origin, skill); length (short < 1 min, medium 1–3 min, long > 3 min) is derived from the duration, never stored. `source` is `bundled` (file in `fixtures/`, shipped with the app), `private` (file in the private `lingshf/scores` repo, loaded only when available) or `imported` (a user's own MusicXML import). Bundled pieces must be public domain or CC0 in both composition and engraving; anything else is never bundled. An imported score gets the same record, entered at import, and with no level it sits on an "未分级 Unrated" shelf. Level and tags never change matching (D1–D9). The catalog is validated in CI by `fixtures/tools/validate_library.py`, and every bundled file must load in the reference loader and render in Verovio. UI rules are in `docs/ux.md` ("Library").

## Where it lives in code

- **Apple:** each context is one folder under `apps/apple/` (Score, Input, Practice, Playback, UI). Practice has no imports from CoreMIDI, AVFoundation or SwiftUI.
- **Windows and Android:** the same split, added when those apps start.
