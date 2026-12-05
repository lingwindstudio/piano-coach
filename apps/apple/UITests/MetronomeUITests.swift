import XCTest

/// The metronome (spec/matching-rules.md R14): one on/off setting under More, off by default; with it on, wait
/// mode counts in one bar before the first pass, and a note played during the count-in ends it and is graded.
@MainActor
final class MetronomeUITests: XCTestCase {
    private var app: XCUIApplication!

    func testMetronomeCountsInWaitModeAndANoteEndsTheCountIn() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        // The right hand at 50 %: the count-in is one 4/4 bar at 40 beats per minute, six seconds.
        tapOnDetail(app.buttons["Right"])
        tapOnDetail(app.buttons["Tempo"])
        tapOnDetail(app.buttons["50 %"])
        tapOnDetail(app.buttons["Wait"])
        let more = app.buttons["practiceMore"]
        app.reveal(more)
        XCTAssertTrue(more.label.contains("Metronome off"), more.label)

        // More holds the one Metronome switch, off by default.
        tap(more)
        let metronome = app.switches["metronomeToggle"]
        XCTAssertTrue(metronome.waitForExistence(timeout: 10), "no Metronome switch under More")
        let sheetBar = app.navigationBars["More settings"]
        for _ in 0..<3 where !metronome.isHittable && sheetBar.exists {
            sheetBar.swipeUp()
        }
        XCTAssertEqual(metronome.value as? String, "0", "the metronome is not off by default")
        let inner = metronome.switches.firstMatch
        tap(inner.exists ? inner : metronome)
        let on = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == '1'"), object: metronome)
        XCTAssertEqual(XCTWaiter.wait(for: [on], timeout: 5), .completed, "the metronome did not switch on")
        snapshot("70-metronome-setting")
        tap(app.buttons["practiceMoreDone"])
        app.reveal(more)
        XCTAssertTrue(more.label.contains("Metronome on"), more.label)

        // Start counts in; the first note, played during the count-in, ends it and is graded.
        app.startFromDetail()
        let countIn = app.staticTexts["waitCountIn"]
        XCTAssertTrue(countIn.waitForExistence(timeout: 10), "wait mode did not count in with the metronome on")
        snapshot("71-wait-count-in")
        tap(app.buttons["C4"])
        let right = app.staticTexts.matching(NSPredicate(format: "label == 'Right'")).firstMatch
        XCTAssertTrue(right.waitForExistence(timeout: 10), "the note played during the count-in was not graded")
        XCTAssertFalse(countIn.exists, "the note did not end the count-in")
    }

    /// The clicks can't sound (`-uiTestFailClickAudio YES`) while the demo plays on a MIDI piano: the click
    /// output's own banner still says why. Wait mode starts at once, tempo mode keeps its count-in, and a new start
    /// that needs no clicks clears the banner (review R3).
    func testAClickAudioFailureIsShownAndPracticeGoesOn() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES", "-uiTestFailClickAudio", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        // The demo plays on the connected piano, not on this device.
        tapOnDetail(app.buttons["Connect piano"])
        tap(app.buttons["source.Fake Piano"])
        tap(app.buttons["Done"])
        tapOnDetail(app.buttons["Right"])
        tapOnDetail(app.buttons["Tempo"])
        tapOnDetail(app.buttons["50 %"])
        tapOnDetail(app.buttons["Wait"])
        setMetronome(on: true)

        // Wait mode: no count-in, the banner says why, and the first note is graded at once.
        app.startFromDetail()
        let piano = app.buttons.matching(
            NSPredicate(format: "identifier == 'practicePiano' AND label CONTAINS 'Fake Piano'")
        ).firstMatch
        XCTAssertTrue(piano.waitForExistence(timeout: 10), "the fake piano is not the connected piano")
        let banner = app.staticTexts["clickAudioError"]
        XCTAssertTrue(banner.waitForExistence(timeout: 10), "no click-audio banner with the demo on the piano")
        XCTAssertTrue(banner.label.contains("test audio failure"), banner.label)
        XCTAssertFalse(app.staticTexts["waitCountIn"].exists, "wait mode counted in without sound")
        // The banner sits above the score and never covers the current system's notation, also after a rotation
        // lays the score out again (A24/D10).
        assertBannerClearsTheCurrentSystem(banner)
        XCUIDevice.shared.orientation = .landscapeLeft
        assertBannerClearsTheCurrentSystem(banner)
        XCUIDevice.shared.orientation = .portrait
        assertBannerClearsTheCurrentSystem(banner)
        snapshot("72-click-audio-failure-wait")
        // The connected piano hides the on-screen keyboard; show it to play.
        tap(app.buttons["keyboardToggle"])
        tap(app.buttons["C4"])
        let right = app.staticTexts.matching(NSPredicate(format: "label == 'Right'")).firstMatch
        XCTAssertTrue(right.waitForExistence(timeout: 10), "the first note was not graded")
        XCTAssertFalse(app.staticTexts["waitCountIn"].exists, "wait mode counted in without sound")

        // Tempo mode (a new run retries the click output and fails again): the silent count-in keeps its beats,
        // and the banner is back.
        app.goBack()
        tapOnDetail(app.buttons["Tempo"])
        app.startFromDetail()
        let countIn = app.staticTexts["tempoCountIn"]
        XCTAssertTrue(countIn.waitForExistence(timeout: 10), "tempo mode lost its count-in without sound")
        let firstBeat = countIn.label
        XCTAssertTrue(firstBeat.hasPrefix("Count-in "), firstBeat)
        // One 4/4 bar at 40 beats per minute: a beat every 1.5 s, so the whole count-in lasts 6 s. Check the next beat
        // before anything slow (the banner wait, the snapshot) lets the count-in end.
        let nextBeat = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "label BEGINSWITH 'Count-in ' AND label != %@", firstBeat), object: countIn)
        XCTAssertEqual(XCTWaiter.wait(for: [nextBeat], timeout: 5), .completed, "the count-in did not keep its beats")
        XCTAssertTrue(app.staticTexts["clickAudioError"].waitForExistence(timeout: 5), "no banner in tempo mode")
        snapshot("73-click-audio-failure-tempo")

        // Wait mode with the metronome off needs no clicks: a new start clears the banner.
        app.goBack()
        tapOnDetail(app.buttons["Wait"])
        setMetronome(on: false)
        app.startFromDetail()
        XCTAssertTrue(app.buttons["practicePiano"].waitForExistence(timeout: 10))
        sleep(1)
        XCTAssertFalse(app.staticTexts["clickAudioError"].exists, "the banner outlived the failed run")
        XCTAssertFalse(app.staticTexts["waitCountIn"].exists, "wait mode counted in with the metronome off")
    }

    /// A32 (R10.8, R14.7): the profile's settings for a piece, metronome included, are still there after a restart.
    func testPieceSettingsAreKeptAcrossARestart() {
        continueAfterFailure = false
        // The data folder is kept across the relaunch.
        let dataFolder = "uitest-settings-\(UUID().uuidString)"
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES", "-uiTestDataDir", dataFolder]
        app.launch()

        app.openPiece("C Major Scale")
        tapOnDetail(app.buttons["Left"])
        tapOnDetail(app.buttons["Tempo"])
        tapOnDetail(app.buttons["75 %"])
        setMetronome(on: true)
        let summary = app.staticTexts["detailSummary"]
        app.reveal(summary)
        let chosen = summary.label
        XCTAssertTrue(chosen.contains("75 %"), chosen)
        // Saves are written in the background; give the last one a moment before the app is stopped.
        sleep(2)

        app.terminate()
        app.launch()
        app.openPiece("C Major Scale")
        let restored = app.staticTexts["detailSummary"]
        app.reveal(restored)
        XCTAssertEqual(restored.label, chosen, "the piece's settings were not kept")
        let more = app.buttons["practiceMore"]
        app.reveal(more)
        XCTAssertTrue(more.label.contains("Metronome on"), more.label)
        snapshot("74-settings-restored")
    }

    /// The drawn current system (clef, time signature, stems and the current note) starts below the banner and
    /// inside the score's view, once the layout settles.
    private func assertBannerClearsTheCurrentSystem(
        _ banner: XCUIElement, file: StaticString = #filePath, line: UInt = #line
    ) {
        let system = app.descendants(matching: .any)["currentSystem"].firstMatch
        XCTAssertTrue(system.waitForExistence(timeout: 10), "no current system", file: file, line: line)
        let score = app.scrollViews["scoreScroll"].firstMatch
        var clear = false
        for _ in 0..<20 where !clear {
            clear = banner.exists && system.frame.minY >= banner.frame.maxY && system.frame.minY >= score.frame.minY - 1
            if !clear { usleep(500_000) }
        }
        XCTAssertTrue(
            clear, "the banner \(banner.frame) covers the current system \(system.frame) in \(score.frame)",
            file: file, line: line)
    }

    /// Opens More on the detail, sets the Metronome switch and closes it.
    private func setMetronome(on: Bool) {
        let more = app.buttons["practiceMore"]
        app.reveal(more)
        tap(more)
        let metronome = app.switches["metronomeToggle"]
        XCTAssertTrue(metronome.waitForExistence(timeout: 10), "no Metronome switch under More")
        let sheetBar = app.navigationBars["More settings"]
        for _ in 0..<3 where !metronome.isHittable && sheetBar.exists {
            sheetBar.swipeUp()
        }
        let value = on ? "1" : "0"
        if metronome.value as? String != value {
            let inner = metronome.switches.firstMatch
            tap(inner.exists ? inner : metronome)
        }
        let set = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", value), object: metronome)
        XCTAssertEqual(XCTWaiter.wait(for: [set], timeout: 5), .completed, "the metronome did not switch")
        tap(app.buttons["practiceMoreDone"])
    }

    private func tapOnDetail(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        app.reveal(element)
        tap(element, file: file, line: line)
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 15), "missing \(element)", file: file, line: line)
        let frame = element.frame
        if !frame.isEmpty, app.windows.firstMatch.frame.contains(CGPoint(x: frame.midX, y: frame.midY)) {
            element.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        } else {
            element.tap()
        }
    }

    private func snapshot(_ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
