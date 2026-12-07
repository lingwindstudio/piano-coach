# Matching rules

Detailed rules behind the invariants in [`docs/domain.md`](../docs/domain.md) (cited as
**D1**–**D11**). Every platform implements them independently and must produce exactly the
expected JSON in [`fixtures/`](../fixtures/README.md) (D6). A rule change edits domain.md and
this file first, then the fixtures, then each platform.

## R1. Expected events (Score context)

A score becomes an ordered list of expected events. Input: Verovio's timemap
(`includeRests: false`, `includeMeasures: true`) and MEI export, both with `xmlIdSeed: 1`.

1. Each timemap entry with an `on` list is a candidate onset (`qstamp`, in quarter notes).
2. A note belongs to a hand by its MEI ancestor `<staff n>`: right = 1, left = 2.
   Keep only notes of the selected hands (right, left or both).
3. Drop notes that end a tie (the `endid` of an MEI `<tie>`): they sound but are not struck.
4. One expected event = the distinct MIDI pitches of the remaining notes at one onset
   (`getMIDIValuesForElement`). With both hands selected, both hands' notes at the same onset
   form one event. Onsets with no remaining notes are skipped.
5. `measure` is the MEI `<measure n>`; `beat` = onset − the measure's first `qstamp` + 1, in quarters.
   The event keeps its note ids so the UI can highlight them.

Fixtures: `fixtures/expected/*.expected-events.json`, generated from the score source
independently of Verovio, checked against `fixtures/verovio/*`.

## R2. Played notes (Input context)

1. A MIDI 1.0 or MIDI 2.0 (UMP) note-on with velocity > 0 is a played note. Note-off and
   velocity-0 note-on only end a note and are not graded. Channels are ignored.
2. The on-screen keyboard produces the same played notes through the same path (D1).
3. Only notes from the connection the user opened are played notes (D5). Each connect starts a new
   connection. After a disconnect, a switch to another device or a lost device, notes still queued
   from an older connection are dropped, even if they arrive later. Reconnecting the same device is a
   new connection.

Fixtures: `fixtures/practice/chord-and-wrong-notes.json` (velocity-0 note-on at t=1600);
`fixtures/input/connection-switch.json` (R2.3: `connect`, `disconnect` and `lost` steps; each `note`
names the connection it arrived on, numbered from 1 in connect order, and whether it is delivered).

## R3. Grading a played note (Practice context, D1–D3)

Checked in this order:

| Situation | Result |
| --- | --- |
| Session finished or paused | `ignored` |
| Pitch not in the current event | `wrong`: recorded, cursor does not move (D3) |
| Pitch already matched in this event | `ignored` (D2) |
| Last missing pitch of an event that is not the section's last | `eventCompleted`: cursor moves on (D2) |
| Last missing pitch of the section's last event | ends the pass, see R4 |
| Otherwise | `match`: the event keeps waiting (D2) |

- Chord pitches may be matched in any order (D2).
- Keys held from the previous event are not carried over; each event needs new presses.
- A wrong-note record holds `pass` (1-based), `event` (index in the section), `measure`, `beat`,
  `expected` (all pitches of the event) and `played` (D3). At most 1000 records are kept.

Fixtures: `chord-and-wrong-notes.json` (any order, repeat, wrong), `pause-and-partial-report.json`
(two wrong notes on one event).

## R4. Sections, passes and goal (D4)

1. A section is measures `from`–`to` inclusive (default: the whole score). Its expected events are
   the R1 events in those measures. For scores with repeats or jumps, sections follow performance order (R8.10).
2. Completing the section's last event ends a pass. The pass is clean if it had zero wrong notes.
   A clean pass adds 1 to the streak; any other pass resets the streak to 0.
3. If the streak reaches the goal (default 3), the result is `goalReached` and the session finishes.
   Else, if this was pass 100, the result is `passLimitReached` and the session finishes.
   Otherwise the result is `passCompleted` and the cursor returns to the section's first event.
4. Finished practice reports may be saved to app-private local storage. A wait-mode practice the player stops (restart,
   another score or setting, another profile, closing the app) after at least one completed pass (R4.2) is also saved, as
   a partial report with its stars under R9.1; one stopped before any pass was completed is not saved, and neither is an
   unfinished tempo-mode run. Saved reports are never uploaded or synced and never included in CI artifacts. The user can delete one saved entry or clear all of them. The live in-session report is unchanged. This applies to all platforms (Android first; Windows and Apple adopt it later).

Fixtures: `section-streak.json` (section, reset, goal 2), `chord-and-wrong-notes.json` (goal 1).
The pass limit is covered by platform unit tests.

## R5. Time and report

- The clock starts at the first graded played note. Pause stops it, resume restarts it, and finishing
  stops it.
- `report(at t)` returns:
  - `totalEvents` (in the section)
  - `completedEvents` and `firstTryEvents` (completed with zero wrong notes), summed over passes
  - `accuracy = firstTryEvents / completedEvents` (1 when nothing is completed; compare within 1e-6)
  - `wrongNoteCount`, `elapsedMs` (active time only), `streak`, `goalReached`, `finished`
  - `passes`: `{wrongNotes, clean}` for each completed pass
  - `wrongNotes`: the R3 records in order
  - `measureErrors`: `{measure, errors}` for measures with at least one wrong note, ascending
- Restart clears all progress and keeps the expected events, section and goal.
- **Shown durations.** A practice duration shown in a report or in History is stored in milliseconds and shown
  in whole seconds, rounded down. Under one hour it is `m:ss` (0:07, 9:05,
  59:59); from exactly one hour it is `h:mm:ss` (1:00:00, 1:07:22, 12:03:04), with no upper limit on the hours.
  Minutes and seconds after the leading field always have two digits. Only the display changes; stored values,
  sums and comparisons keep milliseconds.
  Home is the exception: today's practice time and the daily goal stay in whole minutes (for example
  "12 / 20 min"), and the goal and its progress are calculated as before.

Fixture: `pause-and-partial-report.json` (pause, mid-pass report), plus every practice fixture's `report`.

## R6. Tempo mode (D7)

R1–R5 describe wait mode, which tempo mode does not change. Tempo mode is a separate session over
the same section events (R4.1). It has no streak or goal and plays the section once.

1. **Tempo.** `bpm = markedBpm × tempoPercent / 100`, in quarter notes per minute. `markedBpm` is the
   score's first marked tempo (120 if none). `tempoPercent` is a whole number clamped to 50–120.
   `beatMs = 60000 / bpm`.
2. **Song time.** `start` sets song time to 0. Song time runs only while not paused and stops when the
   session finishes. Played notes before `start`, while paused or after finishing are `ignored`.
3. **Count-in and schedule.** The count-in is `countInBeats` quarter clicks at song time
   `k × beatMs` (k = 0…countInBeats−1; default: the quarters in the section's first measure; the
   first click is accented). Event *i* is due at
   `due(i) = (countInBeats + quarter(i) − quarter(first)) × beatMs`, where `quarter` is the R1 onset.
   The metronome may keep clicking every `beatMs`; it never affects grading.
4. **Windows.** Event *i* is open while `due(i) − 250 ≤ songTime ≤ due(i) + 250` (inclusive) and
   it is not graded yet.
5. **Grading a played note,** at song time `now`, after step 6 has closed expired windows. Checked in order:

   | Situation | Result |
   | --- | --- |
   | Ignored by R6.2 | `ignored` |
   | The earliest open event that still needs the pitch | the pitch is matched; `match` if the event still needs other pitches, otherwise the event is graded and the result is its grade |
   | The pitch belongs to an event whose window contains `now` (already matched or graded) | `ignored` |
   | Otherwise | `wrong` |

   - Grade = from `offset = now − due(i)` of the note that completes the event (its latest note):
     `|offset| ≤ 100` → `onTime`; `offset < −100` → `early`; `offset > 100` → `late`.
   - A wrong note is counted against the event whose `due` is nearest to `now` (the earlier event on
     a tie) and that event's measure. A record with the same fields as R3 except `pass` is kept for the
     first 1000 wrong notes only; the counts include every wrong note.
6. **Missed.** Whenever song time passes `due(i) + 250` (strictly) while event *i* is ungraded, it is
   graded `missed` (`offsetMs: null`) at song time `due(i) + 250`. This is checked before each played
   note and each report.
7. **Finish.** The session finishes when every event is graded, at the song time of the last grade.
8. **Report** (`report(at t)`, allowed at any time; before `start` song time is 0 and nothing is graded):
   - `totalEvents`, `completedEvents` (graded other than `missed`), `firstTryEvents` (completed with no
     wrong note counted against it), `accuracy` as in R5, `elapsedMs` (song time),
     `finished`, `wrongNotes` (the kept records)
   - `wrongNoteCount` and `measureErrors` (`{measure, errors}`, ascending) count all wrong notes,
     including those beyond the record cap
   - `grades`: `{event, measure, beat, grade, offsetMs}` for each graded event, in event order
   - `timing`: `{onTime, early, late, missed, meanOffsetMs, meanAbsOffsetMs}`; the means are over
     non-missed grades (0 when none)
   - Times and means compare within 1e-6.

Fixtures: `fixtures/tempo/*.json` — `basic-grades` (each grade, +250 and −100 edges, a note after its
window), `window-edges` (1 ms before the window is wrong, exactly −250 is early, 1 ms after +250 is
already missed, notes after the finish are ignored and song time stops), `not-started` (report before
start), `wrong-note-cap` (1003 wrong notes, 1000 records, counts and measureErrors complete), `chord-latest-note` (chord by latest note, ignored repeat, missed chord, nearest-event wrong
note, 120 %), `slow-tempo-pause` (75 %, before-start and paused notes, pause shifts song time, mid-run
report), `overlapping-windows` (144 BPM eighths, earliest-open assignment, wrong note before any window).
Each step is `start`, `pause`, `resume`, `on` or `off` with the expected `result` for `on`/`off`.

## R7. Demo output (D8)

Demo playback is not graded and has no fixtures; this section fixes where it sounds so every platform behaves the same.

1. **Routing is automatic.** When the demo starts with a piano connected (a device the user opened under D5 that has
   MIDI in: USB MIDI out or a BLE-MIDI characteristic write), the demo plays on that piano as MIDI note-on/note-off
   messages and nothing sounds on the device running the app. With no piano connected, it plays on the device's own
   audio (built-in sampler or synth). There is no output choice to make.
   **Output not usable.** The piano's output counts as usable only if it opens and, where the platform checks it at
   connect (for example one acknowledged BLE-MIDI write), the check succeeds or reports explicitly that acknowledged
   writes are not supported. If the output cannot be opened or the check is refused or fails for any other reason,
   the input stays connected, the demo plays on the device's own audio, and a notice keeps the failure cause.
   **Output fault mid-demo.** If writes to the piano fail while a demo plays on it, the app releases notes best
   effort (2), stops that demo with a notice, and does not continue it by itself; the next demo plays on the device's
   own audio until the piano is reconnected. The demo is never silent.
2. **Releasing notes.** Whenever the demo stops (end, Stop, pause, switching or disconnecting the device, app exit),
   every note the app is still holding on the piano gets a note-off, then on each channel used Sustain Off (CC 64,
   value 0) is sent, then All Notes Off (CC 123, value 0), so a held pedal is lifted before all notes are released.
   The same happens when the device is disconnected or the app exits without a demo running.
3. **Lost piano.** If the piano is lost during a demo, the app first sends note-offs, Sustain Off and All Notes Off best effort,
   then either stops the demo or continues it on the device's own audio; each platform chooses one and documents it.
   The loss is reported under D5.
4. **Tests.** Platforms test this with their fake piano's recorder of received MIDI: a demo with the fake piano
   connected sends only to it and ends with Sustain Off then All Notes Off; disconnecting mid-demo releases held
   notes and sends Sustain Off then All Notes Off.

## R8. Complex scores (D9)

R8 reads expected events straight from the MusicXML (`score-partwise`), independently of Verovio, so repeats and
jumps can be expanded. For a score without repeats, jumps, graces, ornaments, arpeggios or tempo changes it gives
exactly the R1 events (checked against every `fixtures/expected` file); R8 adds the fields below.

1. **Piano part.** The first part that declares `<staves>2</staves>` anywhere (its largest `<staves>` value is 2, so a
   part may change from one staff to two later): staff 1 is the right hand, staff 2 the left. If no part
   has two staves, the first part whose `part-name` contains "piano" or whose `instrument-sound` contains
   `keyboard.piano`, else the first part; all its notes are the right hand. Other parts are ignored for notes.
   Pedal marks are never graded.
2. **Measures.** Measure *k* is the *k*-th `<measure>` element (all parts have the same count). Its `number` is the
   integer `number` attribute (a non-integer one takes the previous measure's number, 0 for the first). Its length,
   in quarters, is the furthest position any part reaches in it (`<duration>` ÷ `<divisions>`, moved by `<backup>`
   and `<forward>`; `<chord/>` notes share the previous note's onset, grace notes included; grace notes take no time). A pickup is therefore short.
   Structure is read from every part: `<repeat>` and `<ending>` in `<barline>`, and the `<sound>` attributes
   `segno`, `coda`, `tocoda`, `dacapo`, `dalsegno`, `fine` (value `no` means absent), wherever the `<sound>` is in
   the measure. Words such as "D.S. al Coda" without a `<sound>` are not read.
3. **Performance order.** Repeats nest and expand fully; a score whose structure cannot be expanded unambiguously
   is rejected (step 4) and never imported silently.
   1. *Endings and volta groups.* An ending runs from `<ending type="start">` to the measure with `type="stop"` or
      `"discontinue"` (or up to the measure before the next ending start). Its numbers are the integers in `number`
      ("1, 2"). Endings that follow each other directly form a *volta group*; the last one is *final*.
   2. *Repeats.* Scan the measures in order with a stack of forward repeats. A backward repeat pairs with the most
      recent unpaired forward repeat (inner repeats close first, so repeats nest); with none open, its start is the
      measure after the previous outermost repeat (including that repeat's volta group), else measure 0. A backward
      repeat inside a volta group belongs to that group's repeat when its start is before the group; the group is
      then part of the repeat, and a later backward repeat in the same group repeats the same region. `times` = the
      backward repeat's `times` attribute, else (in an ending) the ending's largest number + 1, else 2.
   3. *Walk.* Start at measure 0 and repeat until past the last measure. Each repeat has a pass counter that starts at
      1 whenever the walk enters its first measure without already being inside it, and is dropped when the walk
      leaves its measures; so an inner repeat is played in full again on every pass of the outer one.
      - At a volta group's first measure before any D.C./D.S. jump, its repeat's pass *k* must appear in one of the
        group's endings. At an ending's first measure, play it only if *k* is one of its numbers before a jump, or
        only if it is final after a jump; otherwise skip past it.
      - Play the measure, then check in order:
        - a backward repeat, unless a D.C./D.S. jump was taken: if its repeat's pass < `times`, add 1 to the pass and
          go to the repeat's start;
        - `fine`, after a D.C./D.S. jump: stop;
        - `tocoda`, after a D.C./D.S. jump: go to the `coda` mark (step 4);
        - `dacapo`, the first time this measure reaches it: mark the jump and go to measure 0;
        - `dalsegno`, the first time this measure reaches it: mark the jump and go to the `segno` mark (step 4);
        - otherwise go to the next measure.
      After a jump, repeats are not taken again and no pass counters start.
   4. *Jump targets and rejected scores.* A jump goes to the measure whose `segno`/`coda` has the jump's value, else to
      the only such mark. The score is rejected with an import error naming the measure when:
      - a volta group contains no backward repeat that belongs to it (it cannot tell which pass plays which ending);
      - a pass reaches a volta group that has no ending for that pass number;
      - a D.S. or a taken To Coda has no single target: not exactly one mark with its value, and not exactly one
        such mark in the score;
      - the order passes 100 000 played measures.
      A forward repeat that is never closed has no effect.
   - Each played measure has an *occurrence*: 1 + the times that `<measure>` element was played before.
   - Performance quarter = the sum of the lengths of the measures played before, plus the position in the measure.
4. **Expected events.** Notes of the selected hands with a `<pitch>` (no rests, `<unpitched>` or `<cue/>`) that are
   not grace notes and do not have `<tie type="stop"/>` are struck. One expected event = the distinct MIDI pitches
   struck at one performance quarter (`(octave + 1) × 12 + step + round(alter)`). Fields:
   - `quarter` (performance quarter), `measure` (number), `occurrence`, `beat` (= quarter − the measure's start + 1),
     `pitches` (ascending);
   - `graces`: the pitches of the selected hands' grace notes whose onset is at or before this event and after the
     previous event (a grace note takes the onset of the note it precedes); omitted when empty;
   - `ornaments`: the struck pitches carrying `trill-mark`, `mordent`, `inverted-mordent`, `turn`, `delayed-turn`,
     `inverted-turn`, `delayed-inverted-turn`, `vertical-turn`, `inverted-vertical-turn`, `shake` or `haydn`;
     omitted when empty;
   - `arpeggio: true` if any struck note has `<arpeggiate>`; omitted otherwise.

   *Shared tie ends.* A held note can share its notehead with another voice. When a note with `<tie type="stop"/>`
   sounds at a performance quarter, a note of another voice on the same staff, at the same quarter and the same MIDI
   pitch, is part of the held note and not struck when either:
   - it has `print-object="no"` or `<notehead>none</notehead>`; or
   - it is drawn on the tie end's notehead: its effective x, `default-x` + `relative-x` (each 0 when absent), is
     within 0.5 tenths of the tie end's.

   When neither note has `default-x`, the same comparison applies: with equal `relative-x` (or none) the note is not
   struck, and an explicit `relative-x` displacement over 0.5 tenths makes it struck. Treating equal positions as one
   head here is a product fallback, not layout evidence: when the layout is unknown, wait mode should not block on
   re-striking a held key.

   Otherwise it is a separate notehead and is struck, for example when `relative-x` moves either head more than
   0.5 tenths from the other. The rule only removes that note: the onset's other notes still form the event.
5. **Measures list.** `measures` lists the played measures in performance order: `{measure, occurrence, quarter,
   length}`. Platforms use it for following and page turning (R8.11).
6. Quarters and beats compare within 1e-6.
7. **Tempo map.** Each `<sound tempo>` (any part, at its position in the measure; `<offset>` is ignored) takes effect
   at its performance quarter each time the measure is played. `tempo` is the first one (120 if none, which is
   R6's `markedBpm`). `tempoMap` = `{quarter, bpm}` from quarter 0 with `tempo`, then each change of bpm in
   performance order; time between quarters is summed piecewise at `60000 / bpm` ms per quarter.
8. **Wait mode** (R3 with these additions). After the R3 checks for a pitch in the current event (match, completion,
   `ignored` repeat), and before `wrong`:
   - a pitch in the current event's `graces` is `ignored`;
   - a pitch within 2 semitones of an *active ornament pitch* is `ignored`. Active = the current event's `ornaments`,
     plus the `ornaments` of the last completed event that had some, until a later event matches a pitch more than
     2 semitones from all of them. A new pass clears them.
   - A required pitch always matches first, even within an ornament's range.
9. **Tempo mode** (R6 with these changes).
   - `due(i) = countInBeats × beatMs(start) + (T(quarter(i)) − T(quarter(first))) × 100 / tempoPercent`, where *T*
     is the tempo-map time at 100 % (R8.7) and `beatMs(start) = 60000 × 100 / (bpm at quarter(first) × tempoPercent)`.
     Count-in clicks are `k × beatMs(start)`.
   - An `arpeggio` event is graded by the offset of its earliest matched note (others: latest, R6.5). It is still
     graded only when its last pitch is matched inside its window.
   - After the R6.5 `ignored` check and before `wrong`: a pitch in event *i*'s `graces` is `ignored` while
     `due(i) − 500 ≤ now ≤ due(i) + 250`; a pitch within 2 semitones of event *i*'s `ornaments` is `ignored` while
     `due(i) − 250 ≤ now ≤ max(due(i) + 250, due(i + 1))`.
10. **Sections.** A section is given as `from` (measure number), `fromOccurrence` (default 1) and `to`. It runs from
    the first expected event in measure `from`, occurrence `fromOccurrence`, to the last event of the first run of
    consecutive events in measure `to` at or after it, in performance order. Wrong-note records, `measureErrors`
    and timing grades keep the written measure number; `event` is the index in the section.
11. **Following** (D10, UI only, no fixtures). The current measure is the R8.5 entry containing the current event's
    quarter (or the demo position). Platforms highlight it and its notes, keep it and the next system visible,
    pause following on manual scrolling until "跟随" is tapped, and jump to a section's start when practice starts.

Fixtures: `fixtures/complex/` (see its README). `expected/` from the hand-written scores in `scores/`
(`synthetic-ds-coda`: three parts, piano with two staves, repeat with voltas, D.S. al Coda, tempo changes mid-measure,
trill, grace note, tie, arpeggio, left-hand mordent, pedal; `synthetic-single-staff`: one-staff piano among three
parts, pickup, `times="3"` repeat, D.C. al Fine) and public-domain scores; `synthetic-nested-repeats`: a repeat nested in a repeat with a volta, a repeat
with no forward mark, a grace chord, a piano part that changes from one staff to two before a two-staff organ part)
and public-domain scores; `ties/` (R8.4 shared tie ends: hidden, same `default-x`, no `default-x`, and separate noteheads that stay struck, including one moved by `relative-x`); `rejected/` (R8.3 step 4: each score must be rejected; `rejected.json` lists the
reference reason, wording not compared); `practice/` (R8.8, R8.10) and `tempo/` (R8.9). Each practice and tempo file names its `score` and `hands`; `expected` is the full event list for that
selection and the optional `section` selects from it.

## R9. Stars (D11)

Stars rate one saved practice (R4.4) of the whole score or a section. They never change grading, and demo playback
never earns them.

1. **When.** A wait-mode practice earns stars when at least one pass was completed (R4.2), whether it ended by
   goal, pass limit or the player stopping. A tempo-mode practice earns stars only when it finished (R6.7). Any other
   saved practice has 0 stars.
2. **Accuracy.** Wait mode uses the R5 report: `firstTryEvents / completedEvents`, summed over the passes.
   Tempo mode uses `firstTryEvents / totalEvents` from the R6.8 report, so a `missed` event counts against the
   player (the R6.8 `accuracy` leaves missed events out and is not used here).
3. **Stars.** With `f` the first-try events and `n` the denominator above, compared in whole numbers with no
   rounding: `100·f ≥ 95·n` is 3 stars, else `100·f ≥ 80·n` is 2, else `100·f ≥ 60·n` is 1, else 0.
   So 59.9 % is 0 stars and 94.999 % is 2.
4. **Best.** A profile's best stars for a score is the highest of its saved practices on that score, with any hands,
   section or mode; 0 when it has none. It belongs to that profile only (D11).

Fixture: `fixtures/stars/stars.json`. Each case gives `mode`, the report counts (`totalEvents`, `completedEvents`,
`firstTryEvents`), `passes` (wait) or `finished` (tempo), and the expected `stars`.

## R10. Mistake hotspots (Practice)

Mistake hotspots are the measures where most wrong notes fall. The report shows them for the session just played,
History shows them across all of a profile's saved sessions on a piece, and **Practise these measures** turns them
into a section. They are read from wrong-note counts only and never change grading, stars or a saved report
(D1, D11, R9).

1. **Counts.** A session's counts are its `measureErrors` (R5 in wait mode, R6.8 in tempo mode): one
   `{measure, count}` per written measure with at least one wrong note, where `count` includes wrong notes beyond the
   record cap. Missed, early and late events are not mistakes here. Every occurrence of a measure (R8) adds to the
   same written measure.
2. **Saved counts.** A saved session (R4.4) stores all of its counts, as `measureMistakes: [{measure, count}]` in
   ascending measure order, never only the top three. A session with no wrong note stores an empty list. A session
   saved without this field contributes nothing.
3. **Views.**
   - *Latest:* the report uses the counts of the session it describes.
   - *Cumulative:* History sums, per written measure, the counts of every saved session of the active profile on
     that piece, with any hands, section or mode. Deleting a saved session removes its counts; clearing History
     leaves none. Another profile's sessions are never included (D11).
4. **Measures of the piece.** The piece's measures are the distinct written measure numbers of its expected events
   with both hands (R1, R8.4), in ascending order. Counts for any other measure number (for example after the score
   was edited) are ignored.
5. **Hotspots.** Rank the measures with a count of at least 1 by count, highest first; equal counts go to the
   lower measure number first. The hotspots are the first three, or fewer when fewer measures have mistakes. The
   *worst* measure is the first hotspot. No mistakes means no hotspots: the list is not shown and neither is
   **Practise these measures**.
6. **Display.** The list reads in rank order, each line a measure and its count ("m. 7 · 3"). Where the score is
   visible with the list, every occurrence of each hotspot measure gets a light tint, distinct from the
   current-measure highlight. The tint clears when practice starts.
7. **Practise these measures.** The hands are the reported session's hands (from the report) or the piece's current
   hands setting (from History). If any hotspot measure has no expected event for those hands (possible in History,
   whose counts come from all hands), the hands become both hands instead, so the hands always play every hotspot
   measure the section is built from (all hotspots, or only the worst under the long-range fallback below). *M* is the list of distinct written measure numbers among the expected events of those hands,
   ascending. For a range of written measures *lo*–*hi*:
   - `from` is the largest measure in *M* below *lo*, or the smallest measure in *M* when there is none;
   - `to` is the smallest measure in *M* above *hi*, or the largest measure in *M* when there is none;
   - its *length* is the number of measures in *M* from `from` to `to` inclusive.

   First take *lo* and *hi* as the smallest and largest hotspot. If the length is more than **8**, take *lo* = *hi* =
   the worst measure instead. The section is `Section(from, to, fromOccurrence: 1)` and its events are selected by
   R8.10 from the whole score's events for those hands. If *M* is empty or R8.10 selects no event, the button is not
   shown.
   - One measure of context is added on each side, clamped to the first and last measure of the piece, not of the
     section that was practised: the context may lie outside it.
   - The length counts written measures. With repeats or jumps the section can contain more played measures, since
     R8.10 runs from `from`'s first occurrence through the first run of `to` in performance order.
8. **Starting.** **Practise these measures** stores the section and the hands of step 7 in the piece's settings for
   the active profile and starts a new session at the section's first event (pass 1, streak 0; D10 jumps there).
   Mode, tempo, goal and metronome are the current settings; the action never lowers the tempo by itself.
   A setting changed during the run applies to this new session, as for any next start. The new session is graded
   as usual and saved under R4.4.

Fixture: `fixtures/hotspots/hotspots.json`. Each case names a `score` (a path under `fixtures/`) and `hands`, and
gives `sessions` (one list of `{measure, count}` per saved session; one list is the latest view). `expected` holds
the `hotspots` (`{measure, count}` in rank order) and the `section` (the `hands` it uses, `from`, `fromOccurrence`,
`to`, and the whole-score event indices `firstEvent` and `lastEvent` for those hands) or `null`.

## R11. Tempo ladder (Practice)

The tempo ladder builds a section up to the chosen tempo in steps. It is one setting, **Tempo ladder** (on or off,
default off), under **More** in the practice settings. It applies in tempo mode only; in wait mode it has no effect
and nothing about it is shown.

1. **Steps.** The *target* is the tempo percent the player chose (R6.1, 50–120). The ladder has five steps at 60, 70,
   80, 90 and 100 % of the target. Step *k*'s tempo percent is `(target × p + 50) div 100` for its *p*, a whole
   number rounded half up (target 75 gives 45, 53, 60, 68, 75). It may be below 50; R6.1's lower clamp does not
   apply to ladder steps. All other R6 and R8.9 rules use the step's tempo percent unchanged.
2. **Passes.** A ladder session is a series of tempo-mode runs (R6) over the same section, each called a pass. When
   a run finishes (R6.7), the next one starts at once with its own count-in, at the current step's tempo. A pass is
   *clean* when it had no wrong note and no `missed` event; early and late grades do not count against it.
3. **Moving.** The session keeps two counts, consecutive clean passes and consecutive passes that were not clean;
   a clean pass resets the second, any other pass resets the first. After each pass, in this order:
   - 2 consecutive clean passes on the last step: the ladder is *complete* and the session finishes.
   - 2 consecutive clean passes on another step: go **up** one step.
   - 2 consecutive passes that were not clean, above the first step: go **down** one step.
   - Otherwise stay.

   Moving resets both counts. On the first step, unclean passes never move down; the counts keep running.
4. **Limits.** The session also finishes after 100 passes. When the player stops it, a run in progress is
   discarded; the passes already finished are kept.
5. **Start.** A ladder session starts on the `endStep` (7) of the latest saved ladder session of the piece for the
   active profile, or on the first step when there is none; **Practise these measures** (R10) starts the same way.
   Both consecutive counts start at 0 in every session; they are not saved. Tempo, target, section, hands and the
   ladder setting itself, when changed during a session, apply to the next start as every setting does.
6. **Display.** The progress text shows the current step quietly, for example "Pass 4 · 68 % · step 4 of 5". After a
   move the current step is already the new one. Moving between steps shows no banner or sound; the count-in of the
   next pass is at the new tempo.
7. **Report and History.** A ladder session is saved (R4.4) when at least one pass finished, with
   `ladder: {target, steps, reached, complete, endStep}`:
   - `steps`: one entry per visit to a step, in order, `{step, percent, passes, cleanPasses}` (`step` from 1);
   - `reached`: the tempo percent of the highest step on which 2 consecutive clean passes were played, or `null`;
   - `complete`: whether the ladder was completed (then `reached` is the target);
   - `endStep`: the current step after the last finished pass and its move, from 1: the step the next session
     starts on. A move on the final pass (including the 100th) counts; a completed ladder ends on the last step.
     Visits alone cannot give it: clean, clean, clean, unclean, unclean ends on step 1, while clean, clean,
     unclean, clean, unclean ends on step 2, with the same `steps`.

   The report shows "Reached 68 % of 75 %" (or "Not yet reached the first step" when `reached` is `null`).
   Stars follow R9 tempo mode over the finished passes together: `f` and `n` are the sums of `firstTryEvents` and
   `totalEvents`. Mistake hotspots (R10) use the session's `measureErrors` summed over its passes.
8. **Profiles.** Ladder sessions belong to the active profile like any other (D11); nothing carries over to
   another profile.

Fixture: `fixtures/ladder/ladder.json`. Each case gives the `target` and one `{wrongNotes, missed}` per finished
pass, and expects, per pass, `step`, `percent`, `clean` and the `move` after it (`stay`, `up`, `down`, `complete`),
then the saved `ladder` record (with `endStep`) and whether the session `finished`. Each case starts on the first
step.

## R12. Practise in chunks (Practice)

Practising in chunks learns a section two measures at a time and joins the pieces as it goes. It is one setting,
**Practise in chunks** (on or off, default off), under **More** in the practice settings. It applies in wait mode
only; in tempo mode it has no effect and nothing about it is shown. It and **Hands in turn** (R13) are never on
together: turning one on turns the other off.

1. **Played measures.** The section's events (R4.1, R8.10) are read in performance order. A *played measure* is a
   run of consecutive events with the same written measure and occurrence. A measure played twice in a row is two
   played measures; a measure with no event for the chosen hands is not one.
2. **Chunks.** With three played measures or fewer, the whole section is one chunk. Otherwise the played measures
   are taken two at a time from the start; an odd one left at the end joins the last chunk, which then has three.
   Each chunk is a contiguous range of the section's events.
3. **Steps.** With chunks 1…*n*, the steps are chunk 1, then for each *k* from 2 to *n*: chunk *k* alone, followed by
   chunks 1…*k* together. That is 2*n* − 1 steps; the last one is the whole section. Each step is played as a
   section of its own (R4): its first event to its last, the cursor returning to its first event after each pass.
4. **Moving on.** A pass is clean as in R4.2. A step other than the last moves on after min(2, goal) consecutive
   clean passes; the last step needs the goal and then the result is `goalReached`. Moving on resets the streak to
   0, and a pass that is not clean resets it as usual. Steps never move back.
5. **Limits.** The 100-pass limit (R4.3) counts every pass in the session, across all steps. When the 100th pass
   reaches the goal on the last step the result is `goalReached`; otherwise the session ends with
   `passLimitReached`, even when that pass would have moved on. Restart returns to step 1. Stopping saves a partial
   report under R4.4.
6. **Settings.** The section, hands, goal and the setting itself apply to the next start, as every setting does.
   Practise these measures (R10) uses the section it sets; with chunks on, that section is chunked like any other.
7. **Display.** The progress text shows the step quietly, for example "Chunk 3 of 7 · m. 1–4 · Pass 2", where the
   measures are the written measures of the step's first and last event. "Pass *N*" counts the passes of the
   current step only: it is 1 for the step's first pass and starts again at 1 on each new step; it is not the
   session's pass count (which R12.5 limits). Moving on shows no banner and plays no
   sound; the cursor and the score view go to the new step's first event (R8.11).
8. **Report and History.** The report (R5) covers every pass of the session: `totalEvents` is the section's,
   the other counts and `measureErrors` are summed over all passes of all steps, so stars (R9, wait mode) and
   mistake hotspots (R10) need nothing extra. A saved session adds
   `chunks: {steps: [{step, from, to, passes, cleanPasses}], completed}`, one entry per step reached, with `from`
   and `to` as in the display; `completed` is whether the goal was reached on the last step.
9. **Profiles.** Chunked sessions belong to the active profile like any other (D11).

Fixture: `fixtures/chunks/chunks.json`. Each case names a `score` (a path under `fixtures/`), `hands`, an optional
`section` (`from`, `to`, occurrence 1) and the `goal`, and gives one `{wrongNotes}` per finished pass. `expected`
holds the number of `sectionEvents` and `playedMeasures`, the `chunks` and `steps` (event indices within the
section; `needed` is the clean passes a step needs), per pass the `step`, `clean` and the `move` after it (`stay`,
`next`, `goalReached`, `passLimitReached`), the session `result`, and the saved `record`.

## R13. Hands in turn (Practice)

Hands in turn learns a section with the right hand, then the left, then both. It is one setting, **Hands in turn**
(on or off, default off), under **More** in the practice settings. It applies in wait mode only; in tempo mode it has
no effect and nothing about it is shown. It and **Practise in chunks** (R12) are never on together: turning one on
turns the other off.

1. **Stages.** The section is selected with both hands (R4.1, R8.10); its first and last events give a span of
   performance quarters. Each hand's stage is that hand's expected events (R8.4) whose quarter lies in the span. The
   stages are right hand, left hand, then both hands. When either hand has no event in the span, there are no
   one-hand stages and the session is plain practice with both hands.
2. **Hands setting.** While the setting is on, the hands choice does not apply to the session and is shown as
   "In turn". The choice is kept and applies again when the setting is turned off.
3. **Moving on.** Each stage is played as a section of its own (R4), the cursor returning to its first event after
   each pass; a pass is clean as in R4.2. A one-hand stage moves on after min(2, goal) consecutive clean passes; the
   both-hands stage needs the goal and then the result is `goalReached`. Moving on resets the streak to 0. Stages
   never move back. The hand that is not being practised is not played (no accompaniment).
4. **Limits.** The 100-pass limit (R4.3) counts every pass in the session, across all stages. When the 100th pass
   reaches the goal on the last stage the result is `goalReached`; otherwise the session ends with
   `passLimitReached`, even when that pass would have moved on. Restart returns to the first stage. Stopping saves a
   partial report under R4.4.
5. **Settings.** The section, goal and the setting itself apply to the next start, as every setting does.
6. **Display.** The progress text names the stage quietly, for example "Right hand · 1 of 3 · Pass 2". "Pass *N*"
   counts the passes of the current stage only: it is 1 for the stage's first pass and starts again at 1 on each new
   stage, as in R12.7. It is not the session's pass count; the 100-pass limit (R13.4) and the report (R13.7) still
   count every pass of the session. Moving on shows no banner and plays no sound; the cursor and score view go to the new stage's first event (R8.11).
7. **Report and History.** The session is saved with both hands. The report (R5) covers every pass: `totalEvents` is
   the both-hands section's, and the other counts and `measureErrors` are summed over all passes of all stages, so
   stars (R9, wait mode) and mistake hotspots (R10) need nothing extra; Practise these measures from this report uses
   both hands. A saved session adds `handsInTurn: {stages: [{stage, hands, passes, cleanPasses}], completed}`, one
   entry per stage reached; `completed` is whether the goal was reached with both hands.
8. **Profiles.** These sessions belong to the active profile like any other (D11).

Fixture: `fixtures/hands/hands.json`. Each case names a `score` (a path under `fixtures/`), an optional `section`
(`from`, `to`, occurrence 1) and the `goal`, and gives one `{wrongNotes}` per finished pass. `expected` holds the
`stages` (`hands`, the whole-score event indices `firstEvent` and `lastEvent` in that hand's list, the number of
`events`, and the clean passes `needed`), per pass the `stage`, `clean` and the `move` after it (`stay`, `next`,
`goalReached`, `passLimitReached`), the session `result`, and the saved `record`.

## R14. Count-in and metronome (Practice)

Tempo mode always counts in one bar; the metronome adds a quiet click through the music. There is one setting,
**Metronome** (on or off, default off), under **More** in the practice settings. The count-in has no setting of its
own; an app that offered a count-in choice removes it and ignores a stored value. Clicks are never graded and never
change a grade, a report or stars.

1. **Played measures.** The section's measures are the R8.5 entries in performance order from the one containing
   the first expected event's quarter to the one containing the last expected event's quarter, for the chosen hands
   (R8.4, R8.10). Plain scores are read the same way with one occurrence per measure.
2. **Count-in length.** `countInBeats` is the first played measure's length in quarters, rounded up; when that
   measure is shorter than the next played measure (a pickup), the next one's length is used instead. Only played
   measures count: a measure outside the section is never borrowed, so a section that is a single short measure uses
   its own length. It is at least 2. This replaces the default in R6.3. A 4/4 section counts 4, 3/4 counts 3, 6/8
   counts 3, 3/8 counts 2, a one-quarter pickup before 3/4 counts 3, and a section of just that pickup counts 2.
3. **Count-in.** In tempo mode, the count-in plays before every run, as R6.3 and R8.9 describe: `countInBeats`
   quarter clicks at `k × beatMs(start)`, the first accented, and the first event is due at
   `countInBeats × beatMs(start)`. With the tempo ladder (R11), each pass counts in at its step's tempo.
4. **Metronome in tempo mode.** With the metronome on, each played measure clicks on its quarters: at the measure's
   start quarter plus *k* for *k* = 0 … ⌈length⌉ − 1, the click at *k* = 0 accented. A click before the first event's
   quarter is left out. A click at quarter *q* sounds at song time
   `countInBeats × beatMs(start) + (T(q) − T(quarter(first))) × 100 / tempoPercent`, the R8.9 `due` formula, so it
   follows every tempo change. Clicks stop when the run finishes (R6.7) and are silent while paused.
5. **Metronome in wait mode.** Wait mode has no beat, so the metronome only counts in: one bar of `countInBeats`
   clicks at the tempo setting (`beatMs(start)` as above) before the session's first pass and after a restart, not
   before later passes. The cursor is ready during the count-in; a note played during it ends the count-in and is
   graded as usual. With the metronome off, wait mode starts at once.
6. **Sound.** Clicks are short and quiet, a woodblock or similar, clearly softer than the piano; the accent is a
   little louder or higher. They go to the app's own audio output, never to a connected MIDI instrument (R7).
7. **Settings and profiles.** The setting belongs to the piece's practice settings for the active profile and, like
   every setting, a change applies to the next start (or the next count-in in a running tempo ladder).

Fixture: `fixtures/metronome/metronome.json`. Each case names a `score` (a path under `fixtures/`, with `measures`
and `tempoMap`), `hands`, an optional `section` (`from`, `to`, occurrence 1) and the `tempoPercent`. `expected` holds
`countInBeats`, `beatMs`, `firstEventMs`, the `countIn` clicks (`timeMs`, `accent`) and the metronome `clicks`
(`measure`, `occurrence`, `quarter`, song time `timeMs`, `accent`). Times compare within 1e-6.
