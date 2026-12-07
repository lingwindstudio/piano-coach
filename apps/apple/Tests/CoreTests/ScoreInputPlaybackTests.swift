import Foundation
import InputCore
import PlaybackCore
import ScoreCore
import Testing

@testable import Practice

@Suite("MIDI decoding")
struct MIDIDecoderTests {
    @Test func midi1ChannelVoiceUMP() {
        let on = MIDIEncoder.noteOn(pitch: 60, velocity: 100, channel: 3, group: 1)
        #expect(MIDIDecoder.decode(words: [on]) == [.on(pitch: 60, velocity: 100)])
        #expect(MIDIDecoder.decode(words: [MIDIEncoder.noteOff(pitch: 60)]) == [.off(pitch: 60)])
        #expect(MIDIDecoder.decode(words: [MIDIEncoder.noteOn(pitch: 60, velocity: 0)]) == [.off(pitch: 60)])
    }

    @Test func midi2NoteOnWithMixedPackets() {
        // Utility (1 word), MIDI 2.0 note on (2 words), SysEx7 (2 words), MIDI 2.0 note on with velocity 0.
        let words: [UInt32] = [
            0x0000_0000,
            0x4091_4000, 0xFFFF_0000,
            0x3016_0102, 0x0304_0506,
            0x4090_4100, 0x0000_0000,
            0x4081_4000, 0x8000_0000,
        ]
        #expect(
            MIDIDecoder.decode(words: words) == [
                .on(pitch: 64, velocity: 127),
                .off(pitch: 65),
                .off(pitch: 64),
            ])
        #expect(MIDIDecoder.decode(packet: [0x4090_3C00, 0x0001_0000]) == .on(pitch: 60, velocity: 1))
    }

    @Test func midi1BytesWithRunningStatusAndRealtime() {
        let bytes: [UInt8] = [0x90, 60, 90, 0xF8, 62, 80, 64, 0, 0xC0, 5, 0x83, 60, 10]
        #expect(
            MIDIDecoder.decode(bytes: bytes) == [
                .on(pitch: 60, velocity: 90),
                .on(pitch: 62, velocity: 80),
                .off(pitch: 64),
                .off(pitch: 60),
            ])
    }

    /// The fake piano's demo-out log shows the all-notes-off the demo sends on release.
    @Test func describesWhatAPianoWasSent() {
        let words: [UInt32] = [
            MIDIEncoder.noteOn(pitch: 60, velocity: 80), MIDIEncoder.noteOff(pitch: 60),
            0x3016_0102, 0x0304_0506,
            MIDIEncoder.allNotesOff(channel: 2),
        ]
        #expect(MIDIDecoder.describe(words: words) == ["+60", "-60", "cc123"])
    }
}

@Suite("Verovio SVG")
struct SVGTests {
    @Test func parsesTwinklePage() throws {
        let page = try ScorePage(svg: Fixtures.data("verovio/twinkle.page1.svg"))
        let (timemap, _, _) = try Fixtures.verovio("twinkle")
        #expect(page.viewBox.width == 1600)
        #expect(page.items.count > 100)
        let onsets = Set(timemap.flatMap { $0.on ?? [] })
        #expect(!onsets.isEmpty)
        for id in onsets {
            let box = try #require(page.noteBounds[id], "missing bounds for \(id)")
            #expect(box.minX >= 0 && box.maxX <= page.viewBox.width && box.minY >= 0 && box.maxY <= page.viewBox.height)
            #expect(box.width > 5 && box.width < 200, "\(id) \(box)")
        }
        let texts = page.items.compactMap { item -> String? in
            if case .text(let text, _, _, _, _, _) = item.content { return text }
            return nil
        }
        #expect(texts.contains("Piano"))
    }

    @Test func followsMeasuresAndKeepsTheNextSystemInView() throws {
        let page = try ScorePage(svg: Fixtures.data("verovio/fur-elise.page1.svg"))
        let (timemap, mei, _) = try Fixtures.verovio("fur-elise")
        #expect(page.systems.count == 7 && page.staves.count == 7)
        for (k, system) in page.systems.enumerated() {
            let staff = page.staves[k]
            #expect(system.minY <= staff.minY && staff.maxY <= system.maxY)
            #expect(k == 0 || system.minY >= page.staves[k - 1].maxY)
            #expect(k + 1 == page.systems.count || system.maxY <= page.staves[k + 1].minY)
        }
        let onsets = timemap.compactMap { $0.on }.filter { !$0.isEmpty }
        for notes in onsets {
            let follow = try #require(page.follow(Set(notes)))
            #expect(follow.measureIDs.count == 1, "\(notes)")
            let measure = follow.measureIDs[0]
            #expect(follow.measureIDs.map { mei.measureNumberByID[$0] } == [mei.measureOfNote[notes[0]]])
            for note in notes {
                let box = try #require(page.noteBounds[note])
                #expect(follow.highlight.minX <= box.minX && box.maxX <= follow.highlight.maxX)
            }
            let system = try #require(page.systemOfMeasure[measure])
            let next = system + 1 < page.systems.count ? page.systems[system + 1] : page.systems[system]
            #expect(follow.view.minY <= page.systems[system].minY && follow.view.maxY >= next.maxY)
            #expect(follow.view.maxY <= (system + 2 < page.systems.count ? page.systems[system + 2].maxY : .infinity))
            #expect(follow.system == page.systems[system].union(follow.highlight))
        }
        let last = try #require(onsets.last)
        #expect(page.follow(Set(last))?.view.maxY == page.systems.last?.maxY)
        #expect(page.follow(["not-a-note"]) == nil)
        let sectionStart = try #require(mei.measureNumberByID.first { $0.value == 18 }?.key)
        #expect(page.follow(measures: [sectionStart, "elsewhere"])?.highlight == page.measureBounds[sectionStart])
    }

    @Test func systemsIncludeWhatIsDrawnAboveAndBelowTheStaff() throws {
        // System 1: staff lines at y 100..140, a slur arching to y 60, a dynamic under it at y 180.
        // System 2: staff lines at y 300..340, a slur whose control point overshoots into system 1's staff.
        let svg = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1000 500">
              <g class="system"><g class="measure" id="m1">
                <g class="staff"><path d="M0 100 L1000 100"/><path d="M0 140 L1000 140"/>
                  <g class="layer"><g class="note" id="n1"><ellipse cx="50" cy="150" rx="5" ry="4"/></g></g>
                </g>
                <g class="slur"><path d="M40 95 C60 60 90 60 110 95"/></g>
                <g class="dynam"><text x="50" y="180" font-size="20">p</text></g>
              </g></g>
              <g class="system"><g class="measure" id="m2">
                <g class="staff"><path d="M0 300 L1000 300"/><path d="M0 340 L1000 340"/></g>
                <g class="slur"><path d="M40 295 C60 120 90 120 110 295"/></g>
              </g></g>
            </svg>
            """
        let page = try ScorePage(svg: Data(svg.utf8))
        #expect(page.staves.map(\.minY) == [100, 300] && page.staves.map(\.maxY) == [140, 340])
        #expect(page.systems[0].minY == 60 && page.systems[0].maxY >= 180)
        #expect(page.systems[1].minY == 140 && page.systems[1].maxY == 340)
        let follow = try #require(page.follow(measures: ["m1"]))
        #expect(follow.system == page.systems[0].union(follow.highlight))
    }

    /// iPad portrait leaves about 1000 points for the score (toolbar, controls and keyboard take the
    /// rest), iPad landscape about 650, an iPhone about 450. 100% zoom draws two layout units a point.
    @Test(arguments: [50, 100, 200])
    func followShowsTheWholeCurrentSystemAtEveryZoom(percent: Int) throws {
        let page = try ScorePage(svg: Fixtures.data("verovio/fur-elise.page1.svg"))
        let (timemap, _, _) = try Fixtures.verovio("fur-elise")
        let scale = Double(percent) / 200
        let pageHeight = page.viewBox.height * scale
        for visibleHeight in [1000.0, 650, 450] {
            for notes in timemap.compactMap(\.on).filter({ !$0.isEmpty }) {
                let follow = try #require(page.follow(Set(notes)))
                let top = FollowViewport.top(
                    for: follow, scale: scale, pageHeight: pageHeight, visibleHeight: visibleHeight)
                let system = follow.system
                guard system.height * scale + 2 * FollowViewport.margin <= visibleHeight else { continue }
                #expect(
                    system.minY * scale >= top && system.maxY * scale <= top + visibleHeight,
                    "\(percent)% \(visibleHeight)pt \(notes)")
                if visibleHeight == 1000, percent <= 100 {
                    let shown = FollowViewport.visibleSystems(
                        on: page, top: top, scale: scale, visibleHeight: visibleHeight)
                    #expect(shown.count >= 2, "\(percent)% \(notes): \(shown)")
                }
            }
        }
    }

    @Test func zoomStepsAndLayoutWidth() {
        #expect(ScoreZoom.zoomIn(100) == 110 && ScoreZoom.zoomOut(100) == 90)
        #expect(ScoreZoom.zoomIn(200) == 200 && ScoreZoom.zoomOut(50) == 50)
        #expect(ScoreZoom.zoomIn(80) == 90 && ScoreZoom.zoomOut(80) == 75)
        #expect(ScoreZoom.clamp(10) == 50 && ScoreZoom.clamp(999) == 200 && ScoreZoom.clamp(.nan) == 100)
        #expect(ScoreZoom.layoutWidth(forViewWidth: 1000, percent: 100) == 2000)
        #expect(ScoreZoom.layoutWidth(forViewWidth: 1000, percent: 50) == 4000)
        #expect(ScoreZoom.layoutWidth(forViewWidth: 1000, percent: 200) == 1000)
    }

    @Test func pathDataCommands() {
        let path = PathDataParser.parse("M10 20l5-5h10v10Q1 2 3 4t5 6C1 1 2 2 3 3s4 4 5 5z")
        #expect(path.first == .move(Point(10, 20)))
        #expect(path[1] == .line(Point(15, 15)))
        #expect(path[2] == .line(Point(25, 15)))
        #expect(path[3] == .line(Point(25, 25)))
        #expect(path[5] == .quad(Point(8, 10), control: Point(5, 6)))
        #expect(path[7] == .cubic(Point(8, 8), control1: Point(4, 4), control2: Point(7, 7)))
        #expect(path.last == .close)
        #expect(
            PathDataParser.parse("M0,0 10,10 1e1-5") == [
                .move(Point(0, 0)), .line(Point(10, 10)), .line(Point(10, -5)),
            ])
    }

    @Test func nestedViewBoxAndUse() throws {
        let svg = """
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 100 50">
              <defs><g id="glyph"><path d="M0 0 L10 0 L10 10 Z"/></g></defs>
              <svg viewBox="0 0 1000 500">
                <g transform="translate(100,200)">
                  <g class="note" id="n1"><use xlink:href="#glyph" transform="translate(10,0) scale(2)"/></g>
                  <path d="M0 0 L100 0" stroke-width="20"/>
                  <g class="placeholder"><ellipse cx="1" cy="1" rx="1" ry="1"/></g>
                </g>
              </svg>
            </svg>
            """
        let page = try ScorePage(svg: Data(svg.utf8))
        #expect(page.items.count == 2)
        let box = try #require(page.noteBounds["n1"])
        #expect(
            abs(box.minX - 11) < 1e-9 && abs(box.minY - 20) < 1e-9 && abs(box.width - 2) < 1e-9
                && abs(box.height - 2) < 1e-9)
        guard case .shape(_, _, let width) = page.items[1].content else {
            Issue.record("expected shape")
            return
        }
        #expect(abs(width - 2) < 1e-9)
    }
}

@Suite("Demo playback")
struct PlaybackTests {
    @Test(arguments: Fixtures.scores)
    func tiesSoundOnceAndFramesAreOrdered(score: String) throws {
        let (timemap, mei, pitches) = try Fixtures.verovio(score)
        let schedule = PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches)
        let events = ExpectedEventBuilder.build(timemap: timemap, mei: mei, pitches: pitches, hands: .both)
        #expect(schedule.notes.count == events.reduce(0) { $0 + $1.noteIDs.count })
        #expect(schedule.notes.allSatisfy { $0.endMs > $0.startMs })
        #expect(schedule.notes.allSatisfy { !mei.tieEnds.contains($0.noteID) })
        #expect(zip(schedule.frames, schedule.frames.dropFirst()).allSatisfy { $0.timeMs < $1.timeMs })
        #expect(schedule.durationMs >= schedule.notes.map(\.endMs).max() ?? 0)
        for (start, end) in mei.tieTargets {
            let note = try #require(schedule.notes.first { $0.noteID == start })
            let tieEndOff = timemap.first { ($0.off ?? []).contains(end) }?.tstamp
            #expect(note.endMs == tieEndOff)
        }
        if let first = schedule.frames.first {
            #expect(schedule.frameIndex(at: first.timeMs - 1) == nil)
            #expect(schedule.frameIndex(at: first.timeMs) == 0)
            #expect(schedule.frameIndex(at: .infinity) == schedule.frames.count - 1)
        }
    }

    /// Clair de lune has two ties ending on one note (`goma0gm`, the Windows demo crash): each tied note sounds
    /// once until that note ends, the shared end never sounds itself, and practice reads the score too.
    @Test func twoTiesEndingOnOneNoteInClairDeLune() throws {
        let score = "debussy-clair-de-lune"
        let (timemap, mei, pitches) = try Fixtures.verovio(score)
        let starts = mei.tieTargets.filter { $0.value == "goma0gm" }.map(\.key)
        #expect(starts.count == 2)
        let endOff = try #require(timemap.first { ($0.off ?? []).contains("goma0gm") }?.tstamp)
        let performance = try #require(
            try PerformanceScore.parse(
                String(decoding: try Fixtures.data("library/scores/\(score).musicxml"), as: UTF8.self)))
        for hands in HandSelection.allCases {
            let schedule = PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches, hands: hands)
            #expect(Set(schedule.notes.map(\.noteID)).count == schedule.notes.count, "\(hands)")
            #expect(!schedule.notes.contains { $0.noteID == "goma0gm" }, "\(hands)")
            for start in starts where mei.staffOfNote[start].map(hands.staves.contains) == true {
                let note = try #require(schedule.notes.first { $0.noteID == start }, "\(hands)")
                #expect(note.endMs == endOff, "\(hands)")
            }
            let events = ExpectedEventBuilder.build(timemap: timemap, mei: mei, pitches: pitches, hands: hands)
            #expect(schedule.notes.count == events.reduce(0) { $0 + $1.noteIDs.count }, "\(hands)")
            let resolved = PerformanceNoteIDs.resolve(
                performance.events(hands), score: performance, timemap: timemap, mei: mei, pitches: pitches)
            #expect(!resolved.isEmpty, "\(hands)")
        }
    }

    @Test func handSelectionFiltersNotes() throws {
        let (timemap, mei, pitches) = try Fixtures.verovio("minuet-in-g")
        let right = PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches, hands: .right)
        #expect(!right.notes.isEmpty)
        #expect(right.notes.allSatisfy { mei.staffOfNote[$0.noteID] == 1 })
    }

    @Test func soundingNotesForResume() throws {
        let (timemap, mei, pitches) = try Fixtures.verovio("minuet-in-g")
        let schedule = PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches)
        let note = try #require(schedule.notes.first { $0.endMs - $0.startMs > 2 })
        let middle = (note.startMs + note.endMs) / 2
        #expect(schedule.notesSounding(at: middle).contains(note))
        #expect(!schedule.notesSounding(at: note.startMs).contains(note))
        #expect(!schedule.notesSounding(at: note.endMs).contains(note))
        #expect(schedule.notesSounding(at: middle).allSatisfy { $0.startMs < middle && $0.endMs > middle })
    }

    /// One system of three measures with the given ids; the middle measure holds only a rest.
    private static func page(_ ids: [String]) throws -> ScorePage {
        try ScorePage(
            svg: Data(
                """
                <svg viewBox="0 0 300 100"><g class="system">
                <g class="measure" id="\(ids[0])"><g class="note" id="n-\(ids[0])"><rect x="10" y="10" width="10" height="10"/></g></g>
                <g class="measure" id="\(ids[1])"><rect x="100" y="10" width="10" height="10"/></g>
                <g class="measure" id="\(ids[2])"><g class="note" id="n-\(ids[2])"><rect x="200" y="10" width="10" height="10"/></g></g>
                </g></svg>
                """.utf8))
    }

    @Test func theDemoMeasureFollowsThePositionThroughASilentMeasure() throws {
        let mei = try MEIIndex(
            mei: Data(
                """
                <mei><music><measure xml:id="m1" n="1"><staff n="1"><note xml:id="n-m1"/></staff></measure>
                <measure xml:id="m2" n="2"><staff n="1"><rest/></staff></measure>
                <measure xml:id="m3" n="3"><staff n="1"><note xml:id="n-m3"/></staff></measure></music></mei>
                """.utf8))
        let timemap = try TimemapEntry.decode(
            Data(
                """
                [{"tstamp":0,"qstamp":0,"measureOn":"m1","on":["n-m1"]},
                {"tstamp":1000,"qstamp":4,"measureOn":"m2","off":["n-m1"]},
                {"tstamp":2000,"qstamp":8,"measureOn":"m3","on":["n-m3"]},
                {"tstamp":3000,"qstamp":12,"off":["n-m3"]}]
                """.utf8))
        let schedule = PlaybackSchedule(timemap: timemap, mei: mei, pitches: ["n-m1": 60, "n-m3": 62])
        let pages = [try Self.page(["m1", "m2", "m3"])]
        #expect(schedule.notesSounding(at: 1500).isEmpty)
        #expect(schedule.measureID(at: -1) == nil)
        #expect(schedule.measureID(at: 999) == "m1")
        #expect(schedule.measureID(at: 1500) == "m2")
        #expect(schedule.measureID(at: 2000) == "m3")
        let target = ScoreFollowTarget.find(in: pages, measure: schedule.measureID(at: 1500), notes: ["n-m1"])
        #expect(target?.follow.measureIDs == ["m2"])
    }

    @Test func theDemoMeasureCoversTheOpeningRest() throws {
        let (timemap, mei, pitches) = try Fixtures.verovio("fur-elise")
        let schedule = PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches)
        let page = try ScorePage(svg: Fixtures.data("verovio/fur-elise.page1.svg"))
        let firstNote = try #require(schedule.frames.first?.timeMs)
        #expect(firstNote > 200)
        #expect(schedule.frameIndex(at: 200) == nil)
        let measure = try #require(schedule.measureID(at: 200))
        #expect(mei.measureNumberByID[measure] == 1)
        let target = ScoreFollowTarget.find(in: [page], measure: measure)
        #expect(target?.follow.measureIDs == [measure])
    }

    @Test func theSameRegionOnAnotherPageIsAnotherTarget() throws {
        let pages = [try Self.page(["a1", "a2", "a3"]), try Self.page(["b1", "b2", "b3"])]
        let old = try #require(ScoreFollowTarget.find(in: pages, resting: ["a1"]))
        let new = try #require(ScoreFollowTarget.find(in: pages, resting: ["b1"]))
        #expect(old.follow.view == new.follow.view)
        #expect((old.page, new.page) == (0, 1))
        #expect(old != new)
        #expect(ScoreFollowTarget.find(in: pages, notes: ["n-b3"])?.page == 1)
        #expect(ScoreFollowTarget.find(in: pages, measure: "a2", notes: ["n-b3"])?.follow.measureIDs == ["a2"])
        #expect(ScoreFollowTarget.find(in: pages) == nil)
    }

    @Test func notesNoPageDrawsFallBackToTheRestingMeasure() throws {
        let pages = [try Self.page(["a1", "a2", "a3"]), try Self.page(["b1", "b2", "b3"])]
        let target = ScoreFollowTarget.find(in: pages, notes: ["n-gone"], resting: ["b2"])
        #expect(target?.page == 1)
        #expect(target?.follow.measureIDs == ["b2"])
        #expect(ScoreFollowTarget.find(in: pages, notes: ["n-a3"], resting: ["b2"])?.follow.measureIDs == ["a3"])
        #expect(ScoreFollowTarget.find(in: pages, measure: "gone", resting: ["b2"]) == nil)
    }
}
