# Piano Coach UX

How the apps look and talk to the player, on every platform. The rules behind it are D11 and D12 in
[domain.md](domain.md) (profiles, stars, library) and R9 in [matching rules](../spec/matching-rules.md);
this page covers layout and wording only. Each platform follows its own system conventions within it.

## Principle

Piano Coach is for adult and general learners, not designed for children. **Beautiful, simple and easy to use
matter most.**

- Calm, modern, native look: restrained colour (one accent plus neutrals), clear typography, generous whitespace.
- No cartoon art, playful copy or emoji in labels. Wording is short, plain and neutral.
- Platform-standard controls and touch targets (44 pt iOS, 48 dp Android, WinUI defaults); no oversized buttons
  as a rule.
- One task per screen. A control the player does not need right now is not on screen; it lives one tap away
  (popover, sheet, menu) or in Settings.

## Navigation

Top level: **Home**, **Library**, **History**, with **Settings** at the bottom of the navigation. Every screen shows,
top right, a piano status pill (tap: reconnect popover), the profile avatar (tap: switch profile) and Settings.

| Screen | Contents |
| --- | --- |
| Home | Continue the last piece (one tap to practise), today's practice time against the daily goal, recent pieces |
| Library | Search, level and filter chips, piece list or cards (see Library); "+" menu for import (MusicXML, PDF via OMR) |
| Piece detail | Titles, composer, level, length, best stars; score preview; practice settings card; **Start** and **Listen**; ⋯ menu for quick fix, open in MuseScore/Audiveris, save as, delete |
| Practice | Focused practice screen (below) |
| Report | Stars, best-ever note, time, accuracy, **Most mistakes** (up to three measures, "m. 7 · 3", lightly tinted on the score); **Again**, **Practise these measures** (only when there are mistakes), **Back** |
| History | Per-profile sessions, practice days, progress per piece; per piece, **Most mistakes** over all its saved sessions with **Practise these measures** |
| Settings | Piano (input, output, demo output), profiles, score tools, display (theme, zoom default), about and attributions |

Flow: Home or Library → Piece detail → Practice → Report → Detail or Home. Continuing the last piece takes at most
2 taps from launch.

## Practice settings

The settings card on the detail screen holds: hands (left, right, both), section (all or measure range), mode (wait or
tempo), tempo presets 50/75/90/100 % and **More** (custom tempo, tempo ladder, practise in chunks, hands in turn, goal and metronome). The same settings open
from the practice screen's summary chip, which pauses practice first. Changes apply to the next pass.

## Practice screen

- **Top bar** (≤ 48 px/pt/dp): back, title, settings summary chip (e.g. "Right · 75 % · m. 5–12"), piano status dot, ⋯.
- **Score** fills the rest: at least 75 % of a 1280×800 window with a piano connected. Without a piano the on-screen
  keyboard may take space (the score keeps at least 60 %), and one click on the keyboard toggle hides it and restores
  75 %. Follow keeps the current measure and the next system visible (D10); after the player scrolls away, a "Back to current" button appears.
- **Bottom transport** (≤ 56): play/pause, restart, progress ("Pass 2/3 · m. 8"), demo, keyboard toggle, ⋯ (zoom).
- At most 8 persistent controls. The on-screen keyboard is hidden by default when a piano is connected.
- Errors and notices are a transient banner, never a permanent panel. When the piano disconnects, practice pauses and
  the banner offers **Reconnect**.
- A finished practice opens the report. Shortcuts where there is a keyboard: Space play/pause, R restart, D demo,
  H hands, [ ] section, Esc back. Animations stay still with the system's reduce-motion setting.

## Platforms

| Platform | Navigation | Secondary controls |
| --- | --- | --- |
| Windows | NavigationView (left), CommandBar on practice | Flyout, ContentDialog only for destructive confirmation |
| iPad | NavigationSplitView sidebar, toolbar | Popover; sheet for import and settings |
| Android phone (< 600 dp) | Bottom NavigationBar; practice is full screen | ModalBottomSheet |
| Android tablet (≥ 600 dp; ≥ 840 dp expanded) | NavigationRail | Bottom sheet or side sheet |

Existing AutomationIds, testTags and accessibility identifiers are kept or renamed in the same change as their tests.

## Profiles

- **Start.** One profile opens straight to Home. Two or more show a picker with avatars and nicknames.
- **Profile.** A nickname and an avatar (initials or a simple abstract picture; no cartoon animals). Never a real name,
  birthday, e-mail or photo. Up to 6 per device.
- **Managing profiles** lives in Settings: add, rename, delete (asks again and names what is deleted). Every profile
  sees the same app; there are no kid, adult or parent modes.
- **Switching** from the avatar on any screen; switching never shows another profile's history or stars.

## Library

The catalog and its rules are D12 in [domain.md](domain.md); the data is `fixtures/library/catalog.json`.

- **Titles.** Every card and list row shows both titles: the title in the app's language large, the other one
  smaller underneath (for example "茉莉花" over "Jasmine Flower"). Composer the same way.
- **Browse.** A level picker 1–6 with the level names, plus filter chips for each tag facet (period,
  type, origin, skill) and for length (short, medium, long). Filters within a facet are OR, across facets AND. Sort
  by level (default), title or recently practised. Each row shows the level badge, key, metre and length.
- **Search.** One box matches Chinese title, English title, composer and pinyin (whole syllables, or the initials:
  "mlh" finds 茉莉花), ignoring case, spaces and accents.
- **Imported and private pieces.** MusicXML import asks for both titles, composer, level and tags,
  prefilled from the file; they then appear in the library like built-in pieces, with "未分级 Unrated" when no level
  is set. Pieces from the private `lingshf/scores` repo appear only when it is available and never ship in public
  builds.
- **Attribution.** Each piece's `attribution` line shows on its detail screen and on the About screen.

## Note reading drill

Backlog P3. A one-minute set of single notes and chords to read and play; it never touches a piece's history or stars.

- **Entry.** A **Note reading** card on Home shows the last set ("92 % · 1.4 s · Bass") and **Start a set**. It is not a
  top-level destination.
- **Screen.** Like the practice screen, full screen: top bar with back, "Note reading", the level name and the piano
  status dot; one staff in the middle, a single clef with one whole note or chord and no time signature, engraved by
  Verovio and large; underneath, a quiet line "12 · 92 %" and a thin bar for the time left; the keyboard toggle.
- **Levels.** Each level adds to the notes of the levels before it:
  1. *Treble*: naturals C4–G5, treble clef.
  2. *Bass*: naturals F2–C4, bass clef (C4 is shown on either clef).
  3. *Ledger lines*: naturals A5–C6 (treble) and C2–E2 (bass).
  4. *Accidentals*: any of those notes a semitone up with a sharp or down with a flat, when that is a black key.
  5. *Chords*: two- or three-note chords on one clef from the naturals of levels 1–3, spanning at most an octave.
  Key signatures come later.
- **Prompts.** Half of the prompts, on average, come from the current level's new notes, the rest from the whole range.
  A prompt is never the same as the one before. A missed prompt comes back once within the next three.
- **Adapting.** Five prompts in a row right at the first try raise the level (up to 5). Two misses among the last four
  prompts lower it (down to 1). Either change starts the count again. A set starts at the level the profile's last set
  ended on, else level 1.
- **Answering.** A note is right when its exact pitch (octave included) is played. The first key pressed answers a single
  note. A chord is right when all its notes are down together. A key that is not in the prompt is a miss: the
  prompt's notes tint the error colour for a moment, a small label names what was played ("You played E4"), and the
  prompt stays until it is played right. Each prompt counts at most one miss. A right answer tints the notes in the
  accent colour briefly and the next prompt follows. Response time runs from the prompt appearing to the right answer.
- **The set.** The minute starts with the first prompt. A prompt still open when it ends does not count. Leaving early
  keeps nothing. The summary shows prompts answered, accuracy (right at the first try / answered), median response
  time, the level reached and up to three notes missed most ("F2 · 2"), with **Again** and **Back**. There are no stars.
- **Saved per profile.** Each finished set: when, answered, right at the first try, median response time, the level at
  the start and the end, and the misses per note. History lists the sets under **Note reading**, newest first. Deleting
  a profile deletes its sets.
- **Acceptance.** Unit tests for the level contents, prompt choice, adapting, answering and the summary; an E2E with the
  fake piano that plays right and wrong answers, sees the level rise, finishes a set and finds it on Home and in
  History for that profile only.

## Keyboard geography drill

Backlog P4. A one-minute set that names keys to find on the piano, with no score at all. It works like the
note reading drill and shares its rules unless stated here; it never touches a piece's history or stars.

- **Entry.** A **Finding keys** card on Home, under Note reading, shows the last set ("95 % · 1.1 s · Naturals") and
  **Start a set**.
- **Screen.** The note reading screen with the staff replaced by the prompt in large type: "D4", "F♯3", "B♭2",
  "Two black keys · octave 3", "Every E♭". Top bar title "Finding keys". Sharps and flats are shown as ♯ and ♭. Octaves
  are numbered from middle C = C4. The on-screen keyboard never shows names and never gives the answer away.
- **Levels.** Each level adds to the prompts of the levels before it:
  1. *Middle octave*: the naturals C4–B4.
  2. *Black-key groups*: the group of two (C♯ D♯) or of three (F♯ G♯ A♯) black keys of octave 2, 3, 4 or 5, named
     "Two black keys · octave 3"; both or all three keys are played down together.
  3. *Naturals*: the naturals C2–C6.
  4. *Sharps and flats*: the black keys from C♯2 to A♯5, each named as a sharp or as a flat (C♯3 or D♭3).
  5. *Every octave*: "Every F♯" (or "Every G♭"): every key of that name from C2 to C6, in any order, one at a time
     or together; a quiet "2 of 4" counts the keys found so far.
- **Answering.** A named note is right when that exact key (octave included) is played. A key that is not in the prompt
  is a miss, named as in note reading ("You played E4", with sharps). A key of an "Every" prompt found already is
  neither right nor a miss again. Prompts, recall of missed prompts, adapting, response time and the minute follow the
  note reading drill; the minute starts once the first prompt is on screen.
- **Saved per profile.** Kept apart from note reading sets, with the same fields; misses are counted per prompt
  ("Every F♯ · 2"). History lists them under **Finding keys**. Deleting a profile deletes them.
- **Acceptance.** Unit tests for the level contents, prompt names, answering the groups and "Every" prompts, and that
  the sets are kept apart from note reading; an E2E with the fake piano that plays right and wrong answers, finishes a
  set and finds it on Home and in History for that profile only.

## Play it back

Backlog P7. An ear drill: the app plays a short phrase and the player plays it back on the piano. It works like the
note reading drill and shares its rules unless stated here; it never touches a piece's history or stars.

- **Entry.** A **Play it back** card on Home, under Finding keys, shows the last set ("8/10 · Level 3") and
  **Start a set**.
- **Screen.** The note reading screen with the staff replaced by a large status line: "Listen…" while the phrase plays,
  then "Your turn" with "Starts on E4" under it and a quiet "2 of 4" counting the notes played right so far. Buttons
  **Replay** and **Show notes**. The top bar title is "Play it back".
- **The phrase.** 2 to 5 naturals in quarter notes at 90 bpm, played through the demo output (D8): the connected piano
  when usable, else this device. The first note is always named ("Starts on E4"). Levels add range and leaps:
  1. *Two notes*: C4–G4, the second a step from the first or the same.
  2. *Three notes*: C4–G4, steps and thirds.
  3. *Three notes*: C4–C5, any interval up to a fifth.
  4. *Four notes*: C4–C5, any interval up to an octave.
  5. *Five notes*: A3–E5, any interval up to an octave.
  A phrase is never the same as the one before. A missed phrase comes back once within the next three.
- **Answering.** Graded by pitch sequence, octave included; timing, velocity and releases are not graded. Each key
  pressed must be the phrase's next note. A wrong key is a miss: its key tints the error colour for a moment, a label
  names it ("You played F4"), the count goes back to 0 and the player starts again from the first note. Keys pressed
  while the phrase plays are ignored. **Replay** plays the phrase again and starts the answer again; it is not a miss.
  **Show notes** engraves the phrase with Verovio on one treble or bass staff, no time signature, and counts as a miss;
  the notes stay shown until the phrase is played right. Each phrase counts at most one miss. When every note has been
  played in order, the notes tint the accent colour briefly and the next phrase follows. Response time runs from the
  end of the phrase to the last right note.
- **Adapting.** Three phrases in a row right at the first try raise the level (up to 5); two misses among the last
  four lower it (down to 1). A set starts at the level the profile's last set ended on, else level 1.
- **The set.** Ten phrases, not a minute. Leaving early keeps nothing. The summary shows the phrases right at the first
  try ("8/10"), replays used, median response time and the level at the start and end, with **Again** and **Back**.
  There are no stars.
- **Saved per profile.** Kept apart from the other drills: when, right at the first try, replays, median response
  time, the level at the start and end. History lists the sets under **Play it back**. Deleting a profile deletes them.
- **Acceptance.** Unit tests for the level contents, phrase choice, answering (wrong key restarts, keys during
  playback ignored, replay and show notes), adapting and the summary; an E2E with the fake piano that hears the phrase
  on the demo output, plays right and wrong answers, finishes a set and finds it on Home and in History for that
  profile only.

## Intervals and chords

Backlog P15, part 1. An ear drill: the app plays an interval or a triad and the player answers by playing it on the
piano. It works like Play it back and shares its rules unless stated here; it never touches a piece's history or
stars. Naming answers, functional degrees in a key, other triads, inversions and seventh chords are later parts.

- **Entry.** An **Intervals and chords** card on Home, under Play it back, shows the last set ("8/10 · Level 3") and
  **Start a set**.
- **Saved sets read first.** Start is off until the profile's saved sets have been read. If the read fails, the card
  shows a calm notice ("Your sets could not be read.") with **Try again**, never an enabled Start, and the screen, if
  open, shows the same notice with **Try again** and **Back**. A failed read is never treated as no sets, and the file
  is never written after one. After a successful read the set starts at the saved level.
- **Screen.** The Play it back screen: "Listen…" while the sound plays, then "Your turn" with the given note under it
  ("Starts on E4" for an interval or triad played up or down, "Lowest note C4" for one played together) and a quiet
  "1 of 2" counting the notes played right so far. **Replay** and **Show notes**. The top bar title is "Intervals and
  chords". Nothing on screen names the interval or chord while it is asked.
- **The sound.** Through the demo output (D8), as Play it back. Up and down: quarter notes at 90 bpm. Together: all
  notes struck at once and held for two beats. The given note is any key, black or white: the lowest note of an
  interval from C3 to C5, of a triad from C3 to G4.
- **Levels.** Each level adds to the prompts of the levels before it:
  1. *Up*: major 2nd, major 3rd, perfect 5th, octave, played up.
  2. *Up and down*: adds minor 3rd, perfect 4th, major 6th; every interval so far also played down.
  3. *All intervals*: adds minor 2nd, tritone, minor 6th, minor 7th, major 7th, up and down.
  4. *Together*: every interval also played together.
  5. *Triads*: major and minor triads in root position, played up, down or together.
  Half of the prompts, on average, come from the current level's new prompts, the rest from the whole level. A prompt
  (its interval or triad, direction and given note) is never the same as the one before. A missed prompt comes back
  once within the next three.
- **Answering.** Exact pitches, octave included; timing, velocity and releases are not graded. Up and down: each key
  must be the next note, as in Play it back; a wrong key is a miss and the answer starts again from the first note.
  Together: right when all the notes are down at the same time, pressed in any order; a key that is not one of them is
  a miss, and the player lifts and tries again. Keys pressed while the sound plays are ignored. **Replay** plays it
  again and starts the answer again; it is not a miss. **Show notes** engraves the notes with Verovio on one treble or
  bass staff (a chord when played together, no time signature) and counts as a miss. Each prompt counts at most one
  miss. A right answer tints the notes in the accent colour briefly and the next prompt follows. Response time runs
  from the end of the sound to the answer.
- **Adapting.** As Play it back: three right at the first try in a row raise the level (up to 5); two misses among
  the last four lower it (down to 1).
- **The set.** Ten prompts. Leaving early keeps nothing. The summary shows the prompts right at the first try
  ("8/10"), replays used, median response time, the level at the start and end, and up to three missed most, named
  only here ("Minor 6th, down · 2"), with **Again** and **Back**. There are no stars.
- **Saved per profile.** Kept apart from the other drills: when, right at the first try, replays, median response
  time, the level at the start and end, and for each interval or triad and direction heard, how often it was heard and
  how often right at the first try. History lists the sets under **Intervals and chords**, and above them the
  profile's accuracy per interval or triad over all its sets, for those heard at least three times, lowest first.
  Deleting a profile deletes them.
- **Acceptance.** Unit tests for the level contents, prompt choice, the given note's range, answering (up, down,
  together, wrong key, keys during the sound ignored, replay and show notes), adapting, the summary and per-item
  accuracy; app tests that a failed read keeps Start off, offers Try again and writes nothing; an E2E with the fake
  piano that hears the prompt on the demo output, answers right and wrong, finishes a set and finds it on Home and in
  History for that profile only.

## Rhythm practice

Backlog P6. Tempo mode with the pitches taken away: the player taps the rhythm of the selected hands on any one key,
and only the timing is graded.

- **Entry.** **Rhythm only** in the settings' **More**, next to the metronome. Turning it on selects tempo mode and turns
  off the tempo ladder, chunks and hands in turn; choosing wait mode or the ladder turns it off. Like choosing the mode,
  turning it on or off starts practice again, even mid-run, so a run is graded wholly one way. The summary chip reads
  "Rhythm · 75 % · m. 5–12".
- **Screen.** The practice screen as in tempo mode, with the score, cursor, count-in and metronome (R14). A quiet line
  under the top bar says "Tap the rhythm on any key". The on-screen keyboard works the same: any key is a tap.
- **Grading.** R6 as written, with every expected event of the selected hands (R1: one onset, a chord included)
  needing one pitch, the same for all events, and every key pressed counted as that pitch. So a tap goes to the
  earliest open event and grades it on time, early or late by its offset; an event with no tap is missed; a tap while
  no ungraded event is open is a wrong note, shown as an "extra tap", and a tap that no ungraded open event takes but
  that falls inside the window of an event already graded is ignored (when windows overlap, the next event takes it). Releases, velocity and the pedal are not graded.
- **Report.** The tempo-mode timing line (on time, early, late, missed, mean offset) and, per measure, one row of its
  beats: each event a mark at its beat, above the line when early, below when late, on it when on time, hollow when
  missed, with its offset in ms on hover or long press. Extra taps are counted per measure like wrong notes.
- **Saved.** History keeps the session with the mode "Rhythm"; it gives no stars, does not count toward the goal or
  ladder and is not recorded as a take.
- **Acceptance.** Unit tests for the mapping to R6 (any pitch taps, chords as one tap, extra and ignored taps, missed
  events) and the per-beat report; an E2E with the fake piano tapping one key early, late, on time, missing one event
  and adding an extra tap, then checking the report and the History entry.

## Record and compare

Backlog P17. Every pass the player plays is kept as a take, so they can hear themselves, compare with the demo and keep
their best. Takes never change grading, stars or history; they only add listening.

- **What is recorded.** Each pass of a practice session (wait or tempo mode, ladder, chunks and hotspot practice
  included) from the first expected event to the end of the pass: every note on and off with its velocity, and the
  sustain pedal (CC64), timed in milliseconds from the start of the pass, plus the times the cursor moved on. Demo
  playback, count-in clicks and drills are not recorded. A pass with no note played is not kept.
- **Kept per profile and piece.** The 10 most recent takes, plus any the player kept with **Keep** (★, up to 20 per
  piece). Each take shows its date, section, hands, mode, tempo, accuracy and length. Deleting a profile deletes its
  takes; **Delete** removes one take.
- **Report.** Under the result, a quiet row: **Play my take** (the last pass), **Compare** and ★ **Keep**.
- **Piece detail.** A **Takes** list, newest first, kept takes marked ★, each with **Play**, **Compare**, **Keep**,
  **Export** and **Delete**. Empty state: "Your passes will appear here."
- **Playback.** Through the demo output (D8): the connected piano over MIDI out when usable, else the device sound. The
  score cursor follows the recorded cursor times. In wait mode a gap of more than 3 s with no key down plays as 1 s;
  tempo-mode takes play exactly as recorded. **Stop** ends playback; keys played meanwhile are not graded.
- **Compare.** Plays the take, a short pause, then the demo of the same section and hands at the take's tempo; a quiet
  label shows which one is playing ("Your take" / "Demo").
- **Export.** A Standard MIDI File (format 0, 1000 ticks per quarter at 60 bpm, so one tick is one millisecond), the
  take as recorded without shortened gaps, named "<piece> <yyyy-mm-dd hh.mm>.mid", offered through the platform share
  or save sheet.
- **Acceptance.** Unit tests for capturing a pass (notes, velocities, pedal, cursor times, pass boundaries), keeping
  the 10 latest plus kept takes, the wait-mode gap rule and the MIDI file bytes; an E2E with the fake piano that plays
  a pass, plays the take back from the report to the output, keeps it, finds it under Takes and exports it.

## Scales

Backlog P11, first part: major and harmonic minor scales in every key with standard fingering, practised through the
tempo ladder. Arpeggios and chords follow as a later part with their own fingering table. Each scale is a generated
score practised exactly like a piece (R6, R9, R11, R14 unchanged); only what is listed here is new.

- **Entry.** A **Scales** card on Home, under Play it back, shows the last scale practised ("D major · reached 68 %")
  and **Choose a scale**. It opens the Scales screen (top bar title "Scales"): an **Octaves** choice (1 or 2, default
  1) and a grid of the 24 keys in two rows in circle-of-fifths order, majors C G D A E B F♯ D♭ A♭ E♭ B♭ F, minors
  a e b f♯ c♯ g♯ e♭ b♭ f c g d. Tapping a key opens that scale's piece detail (settings card, **Start**, **Listen**).
  Keys are 48 dp touch targets and the columns keep that size; where the 12 columns do not fit (phones), the grid
  scrolls horizontally rather than shrinking.
- **Progress.** Each key in the grid, for the chosen octaves, shows nothing when never practised, a ring when
  practised, and a filled dot once a tempo ladder (R11) on it was completed on the whole scale (every measure, not a
  section) with both hands together at a target of 100 % or more.
- **The score.** Grand staff, the key's signature (sharps for G D A E B F♯ and e b f♯ c♯ g♯; flats for F B♭ E♭ A♭ D♭
  and d g c f b♭ e♭), 4/4, quarter = 60, title "D major scale" or "F♯ minor scale (harmonic)" with "· 2 octaves" when
  two. The right hand starts on the tonic from C4 to B4 on the treble staff, the left hand one octave lower on the
  bass staff, in parallel motion. Each hand goes up the given octaves and back down in eighth notes; the last note
  lasts to the end of its measure (1 octave: 2 measures, 2 octaves: 4). Harmonic minor raises the 7th by an
  accidental (G♯ in a minor, F𝄪 in g♯ minor, D♮ in e♭ minor). Every note shows its finger, above for the right hand,
  below for the left.
- **Fingering.** From the table below. Going up, each hand uses its fingers for scale degrees 1–7 in turn, except the
  right hand's top tonic and the left hand's bottom tonic, which use the extra finger; coming down uses the same
  finger on each note as going up.

  | Keys | Right hand, degrees 1–7 · top | Left hand, bottom · degrees 1–7 |
  | --- | --- | --- |
  | C G D A E, a e d g c | 1231234 · 5 | 5 · 1432132 |
  | F, f | 1234123 · 4 | 5 · 1432132 |
  | B, b | 1231234 · 5 | 4 · 1321432 |
  | F♯ | 2341231 · 2 | 4 · 4321321 |
  | D♭ | 2312341 · 2 | 3 · 3214321 |
  | A♭, E♭, B♭ (major) | A♭ 3412312, E♭ 3123412, B♭ 4123123; top as degree 1 | 3 · 3214321 |
  | f♯ | 3412312 · 3 | 4 · 4321321 |
  | c♯, g♯ | 3412312 · 3 | 3 · 3214321 |
  | e♭ | 3123412 · 3 | 2 · 2143213 |
  | b♭ | 4123123 · 4 | 2 · 2132143 |

  Fingering is shown, not graded: MIDI cannot tell fingers apart.
- **Practice.** A scale never practised starts in tempo mode with the tempo ladder on, both hands and the whole
  score; after that the profile's last settings for it apply, as for any piece. Everything else (hands, tempo, wait
  mode, metronome, Listen) works as for a piece.
- **Evenness.** The report of a tempo-mode session on a scale adds "Evenness ±18 ms": the population standard
  deviation of the R6 offsets (ms) of all events graded on time, early or late in its finished passes together,
  rounded half up to whole ms; it is not shown with fewer than two such events. History keeps it with the session.
  This is the onset-evenness subset of P18; the rest of P18 (inter-onset analysis, graphs, hand synchronisation) is
  not part of Scales.
- **Saved.** Sessions are saved per profile like a piece's, under the scale's title, with stars (R9) and ladder
  records (R11); they show in History, not in the Library, and Home's Continue and recent pieces list only library
  pieces.
- **Acceptance.** Unit tests generating all 24 keys for 1 and 2 octaves: pitches and spelling, rhythm and measures,
  the fingering of every note for both hands, the key signatures; evenness (none, one and several events, rounding);
  the grid marks. An E2E with the fake piano: open Scales, pick D major, play two clean passes so the ladder moves up,
  stop, and find the evenness in the report, the session in History and a ring on D in the grid.

## Performance

Backlog P20. The player plays the whole piece once, as on stage: no pause, no retries, at the target tempo, recorded
and scored. Grading is R6 tempo mode with stars by R9; only what is listed here is new.

- **Entry.** **Perform** on a library piece's detail screen, next to **Start** and **Listen** (not on scales). It opens
  the performance screen in its ready state: the score at its first page, one quiet line "Whole piece · both hands ·
  90 % (♩ = 108)" and **Begin**. Back leaves without anything saved. Begin stays off until the profile's settings of
  the piece (which hold its target tempo) have been read; if the read fails, the line says "Your settings for this
  piece could not be read." with **Try again** and **Back**, and it is never taken for no settings. The performance
  setup (whole piece, both hands, target tempo, no ladder or metronome) is fixed once read: settings read later never
  change it or a performance under way, and it is never saved as the piece's settings.
- **What is played.** Every measure in performance order (R8.10), both hands, tempo mode (R6) at the piece's target
  tempo: the ladder's target when the tempo ladder is on, else its tempo percent (100 % for a piece never practised).
  Chunks, hands in turn, rhythm only and the section are not used, and the piece's settings are not changed. The
  count-in is played as set for the piece (R14); the metronome does not click after it.
- **Screen.** Distraction-free: the score fills the screen and follows the cursor (D10); the top bar shows only the
  title, the piano status dot and **End**. There is no transport, settings chip, demo or tempo control, and no grade,
  wrong-note or timing marks while playing. The on-screen keyboard shows only when no piano is connected. On phones
  the screen is full screen like practice.
- **No pause.** Nothing pauses a performance. **End** asks "End the performance? It will not be saved." with **End**
  and **Keep playing** (playing goes on while it shows). Ending, going back, the app going to the background or the
  piano disconnecting stops the performance; an unfinished performance is discarded (no History entry, no take) and,
  unless the player ended it, a banner says "The performance stopped. Nothing was saved."
- **Report.** When every event is graded (R6.7) the report opens with the title "Performance": stars (R9, tempo),
  accuracy, the timing line, **Most mistakes**, and the takes row (**Play my take**, **Compare**, ★ **Keep**).
  Buttons: **Perform again**, **Practise these measures** (only when there are mistakes) and **Back**.
- **Saved.** A History entry marked "Performance", with its tempo, stars, timing and measure mistakes. It counts
  toward best stars, Most mistakes (R10), practice time and the daily goal, and is never a ladder record. Nothing is
  saved when the profile's history could not be read (the existing notice applies); the file is not overwritten.
- **Take.** The performance is recorded as one take (P17, the whole piece from the first event) labelled
  "Performance" in Takes, and kept automatically (★) when the piece has fewer than 20 kept takes, else saved like any
  recent take. The History entry shows **Play** for its take while that take exists.
- **Acceptance.** Unit tests for the performance settings (target tempo from the ladder or the tempo, whole piece,
  both hands), the History entry (Performance mark, stars, timing, take id, never a ladder record) and the take kept
  automatically or not when 20 are kept. An E2E with the fake piano: Perform, Begin, play the piece with one wrong
  note, see the report with its stars and timing, find the Performance entry in History and its ★ take under Takes;
  then a second performance ended with **End** leaves no entry and no take.

## Visual style

- One palette and type scale for every platform, in light and dark themes, following the Principle.
- Empty, loading and error states each have one short sentence that says what to do next.
- Built-in pieces from PDMX show their attribution line (`fixtures/complex/SOURCES.md`) on the detail and About
  screens.

## Acceptance

- **Unit tests:** create, rename and delete profiles; data isolated between profiles; the `fixtures/stars/stars.json`
  cases (R9).
- **E2E with the fake piano:** launch → continue the last piece in ≤ 2 taps; pick a piece, change hands and tempo on
  the detail screen, practise, open the settings chip (practice pauses), finish, see the report and its stars; switch
  profile and see none of the first profile's history.
- **Layout checks:** at most 8 persistent practice controls; with a piano connected the score covers ≥ 75 % of a
  1280×800 window (Windows, iPad landscape) and of an Android phone in landscape. Without a piano, with the on-screen
  keyboard shown, it covers ≥ 60 %, and hiding the keyboard (one click) restores ≥ 75 %.
- **Screenshots in CI:** Home, Library, Detail, Practice, Report and Settings on every platform, light and dark, for
  review and QA.
