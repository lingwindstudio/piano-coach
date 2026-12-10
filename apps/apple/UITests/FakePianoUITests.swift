import XCTest

/// End-to-end practice, disconnect/reconnect and demo-out, driven by the fake piano (no hardware).
/// Screenshots are kept as test attachments; CI exports them as an artifact.
@MainActor
final class FakePianoUITests: XCTestCase {
    private var app: XCUIApplication!

    func testPracticeDisconnectAndDemoWithFakePiano() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")

        // Connect the fake piano the way a player connects a real one.
        connectOnDetail()

        // Start on the detail starts the first pass with the hands chosen there.
        tapOnDetail(app.buttons["Right"])
        app.startFromDetail()
        XCTAssertTrue(progress("Pass 1 · Clean 0/3").waitForExistence(timeout: 10))

        // One pass with a wrong note: the streak stays at 0 and pass 2 begins.
        playFromMenu("Play this piece (1 wrong note)")
        XCTAssertTrue(progress("Pass 2 · Clean 0/3").waitForExistence(timeout: 30))
        snapshot("1-practice-after-wrong-note")
        // A piano is connected, so the on-screen keyboard starts hidden and the score has the room.
        XCTAssertEqual(app.buttons["keyboardToggle"].label, "Show keyboard")
        snapshot("46-practice")

        // The settings chip pauses practice first, then shows the detail's settings; Done leaves it paused.
        let chip = app.buttons["settingsChip"]
        XCTAssertTrue(chip.label.hasPrefix("Right"), chip.label)
        tap(chip)
        XCTAssertTrue(app.buttons["practiceSettingsDone"].waitForExistence(timeout: 10), "the settings did not open")
        snapshot("47-practice-settings-chip")
        tap(app.buttons["practiceSettingsDone"])
        XCTAssertTrue(app.buttons["Resume"].waitForExistence(timeout: 10), "the chip did not pause practice")
        XCTAssertTrue(progress("Pass 2 · Clean 0/3").exists, "the chip moved practice on")
        tap(app.buttons["Resume"])

        // Pull the cable: practice pauses.
        tap(app.buttons["fakePianoUnplug"])
        let banner = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS 'Piano disconnected'")).firstMatch
        XCTAssertTrue(banner.waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Resume"].exists, "practice did not pause on disconnect")
        XCTAssertTrue(app.buttons["reconnectButton"].exists, "the banner offers no Reconnect")
        snapshot("2-disconnected")

        // Plug back in, reconnect by hand (never automatic); the demo now plays on it too. Resume.
        tap(app.buttons["fakePianoPlugIn"])
        tap(app.buttons["reconnectButton"])
        tap(app.buttons["source.Fake Piano"])
        snapshot("3a-devices-fake-piano-selected")
        tap(app.buttons["Done"])
        XCTAssertTrue(pianoDot("Fake Piano").waitForExistence(timeout: 5))
        tap(app.buttons["Resume"])

        // A clean pass after reconnecting counts.
        playFromMenu("Play this piece")
        XCTAssertTrue(progress("Pass 3 · Clean 1/3").waitForExistence(timeout: 30))
        snapshot("3-practice-clean-pass")

        // The whole demo reaches the fake piano: the output check (CC123), exactly the right-hand notes,
        // each released, then Sustain Off (CC64 0) and CC123 (R7.2).
        setDemo(true)
        playFromMenu("Clear demo-out log")
        tap(app.buttons["Play"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 40), "the demo did not finish")
        let fullDemo = waitForLog(timeout: 5) { $0 == "cc123 " + Self.scaleDemoLog + " cc64 cc123" }
        snapshot("4-demo-through-fake-piano")
        XCTAssertEqual(fullDemo, "cc123 " + Self.scaleDemoLog + " cc64 cc123")

        // Playing the fake piano during the demo does not count as practice.
        playFromMenu("Play this piece")
        waitForScriptEnd()
        setDemo(false)
        XCTAssertTrue(progress("Pass 3 · Clean 1/3").exists, "demo-mode input was counted")

        // Stop part-way releases every sounding note.
        setDemo(true)
        playFromMenu("Clear demo-out log")
        tap(app.buttons["Play"])
        sleep(2)
        tap(app.buttons["Stop"])
        let stopped = waitForLog(timeout: 5, Self.isBalanced)
        XCTAssertTrue(Self.isBalanced(stopped), "notes left sounding after Stop: \(stopped)")

        // Going to the background pauses the demo and releases its notes.
        playFromMenu("Clear demo-out log")
        tap(app.buttons["Play"])
        sleep(2)
        XCUIDevice.shared.press(.home)
        sleep(2)
        app.activate()
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 10), "the demo kept playing in the background")
        let backgrounded = waitForLog(timeout: 5, Self.isBalanced)
        snapshot("5-demo-paused-after-background")
        XCTAssertTrue(Self.isBalanced(backgrounded), "notes left sounding in the background: \(backgrounded)")
        tap(app.buttons["Stop"])

        // The report matches the core replay of this journey (FakePianoScriptTests.e2eJourneyExpectations).
        setDemo(false)
        endPractice()
        XCTAssertTrue(app.navigationBars["Practice report"].waitForExistence(timeout: 10))
        snapshot("6-report")
        assertReportRow("Events completed", "32")
        assertReportRow("Right first time", "31")
        assertReportRow("Wrong notes", "1")
        assertReportRow("Clean passes in a row", "1")
        assertReportRow("Pass 1", "1 wrong")
        assertReportRow("Pass 2", "Clean")
    }

    /// A script stops when its input is unplugged and reconnected, and when its score screen closes:
    /// nothing reaches the next practice session.
    func testFakeScriptStopsOnReconnectAndScoreChange() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("Twinkle")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        app.startFromDetail()
        XCTAssertTrue(progress("Pass 1 · Clean 0/3").waitForExistence(timeout: 10))

        // Reconnect the same fake piano mid-script (a slow script, so UI steps land inside it).
        playFromMenu("Play this piece slowly")
        XCTAssertTrue(statusContains("playing"), app.staticTexts["fakePianoStatus"].label)
        tap(app.buttons["fakePianoUnplug"])
        // Progress when the script was cut off; the slow script may already have finished a pass on a
        // slow runner, so compare against this rather than a fixed pass.
        let passLabel = app.staticTexts["practiceProgress"]
        let progressAtUnplug = passLabel.label
        tap(app.buttons["fakePianoPlugIn"])
        tap(app.buttons["reconnectButton"])
        tap(app.buttons["source.Fake Piano"])
        tap(app.buttons["Done"])
        tap(app.buttons["Resume"])
        let afterReconnect = app.staticTexts["fakePianoStatus"].label
        sleep(4)
        snapshot("7-after-reconnect-mid-script")
        XCTAssertFalse(afterReconnect.contains("playing"), afterReconnect)
        XCTAssertEqual(app.staticTexts["fakePianoStatus"].label, afterReconnect, "the old script kept sending")
        XCTAssertEqual(passLabel.label, progressAtUnplug, "practice moved after the reconnect")

        // Leave the score mid-script and practise another one.
        playFromMenu("Play this piece slowly")
        XCTAssertTrue(statusContains("playing"), app.staticTexts["fakePianoStatus"].label)
        tap(app.buttons["practiceBack"])
        app.openPiece("C Major Scale")
        tapOnDetail(app.buttons["Right"])
        app.startFromDetail()
        XCTAssertTrue(progress("Pass 1 · Clean 0/3").waitForExistence(timeout: 10))
        let afterExit = app.staticTexts["fakePianoStatus"].label
        sleep(4)
        snapshot("8-new-score-after-mid-script-exit")
        XCTAssertFalse(afterExit.contains("playing"), afterExit)
        XCTAssertEqual(app.staticTexts["fakePianoStatus"].label, afterExit, "the old script kept sending")
        XCTAssertTrue(app.staticTexts["Play the highlighted notes"].exists, "old script notes reached the new score")
    }

    /// The demo plays on the connected piano and nowhere else; with no piano it plays on this device.
    /// Pause and a disconnect mid-demo release its notes and send CC123 (rule from the product owner).
    func testDemoFollowsTheConnectedPiano() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()
        openInDemo("C Major Scale")

        // No piano connected: the demo plays on this device; the (unconnected) fake piano gets nothing.
        XCTAssertTrue(routeLabel("Plays on this device").waitForExistence(timeout: 5))
        playFromMenu("Clear demo-out log")
        tap(app.buttons["Play"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
        sleep(2)
        tap(app.buttons["Stop"])
        sleep(1)
        XCTAssertFalse(demoLog.contains("+"), "an unconnected piano received the demo: \(demoLog)")

        // Connect the fake piano (from the route button): the demo plays on it.
        tap(app.buttons["practicePiano"])
        tap(app.buttons["source.Fake Piano"])
        XCTAssertTrue(routeLabel("Plays on Fake Piano").waitForExistence(timeout: 5))
        tap(app.buttons["Done"])
        XCTAssertTrue(routeLabel("Plays on Fake Piano").waitForExistence(timeout: 5))
        tap(app.buttons["Play"])
        // Pause as soon as the demo reaches the piano: the scale lasts about 8 s, and a fixed 2 s wait plus
        // a slow runner's taps let it finish first (run 46329417882).
        _ = waitForLog(timeout: 10) { $0.contains("+60") }
        tap(app.buttons["Pause"])
        let paused = waitForLog(timeout: 5, Self.isBalanced)
        XCTAssertTrue(Self.isBalanced(paused), "Pause did not release everything with CC64 0 and CC123: \(paused)")
        XCTAssertTrue(paused.hasPrefix("cc123 +48 +60 "), "the demo did not start on the piano: \(paused)")
        snapshot("11-demo-on-piano-paused")

        // The rest uses Twinkle (about 30 s), so the demo is still playing (and has some left after a
        // pause) when the slow runner's taps get there; the scale demo (about 8 s) reached its last note
        // during the disconnect taps in run 46238236394, leaving too short a tail to see playing resume.
        tap(app.buttons["practiceBack"])
        openInDemo("Twinkle")
        XCTAssertTrue(routeLabel("Plays on Fake Piano").waitForExistence(timeout: 5))

        // Disconnect the piano mid-demo: the demo pauses, its notes are released with CC64 0 and CC123, and
        // nothing more reaches the piano.
        playFromMenu("Clear demo-out log")
        tap(app.buttons["Play"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
        tap(app.buttons["practicePiano"])
        tap(app.buttons["source.Fake Piano"])
        XCTAssertTrue(routeLabel("Plays on this device").waitForExistence(timeout: 5))
        tap(app.buttons["Done"])
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 5), "the demo kept playing")
        XCTAssertTrue(textContaining("The piano disconnected. Demo paused").exists)
        let released = waitForLog(timeout: 5, Self.isBalanced)
        XCTAssertTrue(Self.isBalanced(released), "notes left sounding on the piano: \(released)")
        // Disconnecting retires the run at once: no note-on reaches the piano after its release (the
        // first CC123 is the output check before the demo).
        let afterRelease = released.split(separator: " ").dropFirst().drop { !$0.hasPrefix("cc") }
        XCTAssertFalse(afterRelease.contains { $0.hasPrefix("+") }, "a note-on followed the release: \(released)")
        snapshot("12-demo-paused-on-disconnect")

        // Play continues on this device, and the disconnected piano gets nothing more.
        tap(app.buttons["Play"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
        sleep(2)
        XCTAssertEqual(demoLog, released, "the demo still went to the disconnected piano")
        tap(app.buttons["Stop"])

        // Pulling the cable mid-demo pauses it as well; no wait before the menu step, so the demo is
        // still playing when the slow runner gets there (the scale demo finished first in run 46227763811).
        tap(app.buttons["practicePiano"])
        tap(app.buttons["source.Fake Piano"])
        tap(app.buttons["Done"])
        tap(app.buttons["Play"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
        tap(app.buttons["fakePianoUnplug"])
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 5), "the demo kept playing after unplugging")
        XCTAssertTrue(textContaining("The piano disconnected. Demo paused").exists)
        XCTAssertTrue(routeLabel("Plays on this device").exists)
        snapshot("13-demo-paused-on-unplug")

        // Its all notes off could not reach the unplugged piano: a warning says so and stays while the
        // demo plays on this device (a later successful sound does not hide it).
        let warning = app.descendants(matching: .any)["releaseWarning"].firstMatch
        XCTAssertTrue(warning.waitForExistence(timeout: 5), "no warning that notes may still be sounding")
        XCTAssertTrue(warning.label.contains("Fake Piano"), warning.label)
        tap(app.buttons["Play"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
        sleep(1)
        tap(app.buttons["Stop"])
        XCTAssertTrue(warning.exists, "the release warning disappeared after playing on this device")
        // It is about the piano, not the demo: Practice shows it too.
        setDemo(false)
        XCTAssertTrue(warning.waitForExistence(timeout: 5), "the release warning is hidden in Practice")
        setDemo(true)

        // Plug back in and reconnect: the warning stays until all notes off reaches that piano.
        tap(app.buttons["fakePianoPlugIn"])
        tap(app.buttons["practicePiano"])
        tap(app.buttons["source.Fake Piano"])
        XCTAssertTrue(routeLabel("Plays on Fake Piano").waitForExistence(timeout: 5))
        tap(app.buttons["Done"])
        XCTAssertTrue(warning.exists, "the release warning disappeared without an all notes off")

        // Disconnecting with no demo playing still sends Sustain Off and all notes off (R7.2), which clears
        // the warning.
        playFromMenu("Clear demo-out log")
        tap(app.buttons["practicePiano"])
        tap(app.buttons["source.Fake Piano"])
        XCTAssertTrue(routeLabel("Plays on this device").waitForExistence(timeout: 5))
        tap(app.buttons["Done"])
        XCTAssertEqual(
            waitForLog(timeout: 5) { $0 == "cc64 cc123" }, "cc64 cc123", "idle disconnect sent no CC64 0, CC123")
        XCTAssertFalse(warning.exists, "the warning stayed after all notes off reached the piano")
        snapshot("14-idle-disconnect-released")

        // Leaving the app with the piano connected and no demo playing sends all notes off too.
        tap(app.buttons["practicePiano"])
        tap(app.buttons["source.Fake Piano"])
        XCTAssertTrue(routeLabel("Plays on Fake Piano").waitForExistence(timeout: 5))
        tap(app.buttons["Done"])
        playFromMenu("Clear demo-out log")
        XCUIDevice.shared.press(.home)
        sleep(2)
        app.activate()
        XCTAssertEqual(
            waitForLog(timeout: 5) { $0 == "cc64 cc123" }, "cc64 cc123", "idle background sent no CC64 0, CC123")

        // Unplugging with no demo: all notes off cannot reach it. Nothing was playing, so no notes are
        // said to be sounding, but the failed release is shown in Practice too, until one reaches it.
        tap(app.buttons["fakePianoUnplug"])
        let cleanup = app.descendants(matching: .any)["cleanupWarning"].firstMatch
        XCTAssertTrue(cleanup.waitForExistence(timeout: 5), "a failed idle all notes off was not shown")
        XCTAssertTrue(cleanup.label.contains("Fake Piano"), cleanup.label)
        XCTAssertFalse(warning.exists)
        setDemo(false)
        XCTAssertTrue(cleanup.waitForExistence(timeout: 5), "the cleanup warning is hidden in Practice")
        snapshot("15-idle-release-failed")
        tap(app.buttons["fakePianoPlugIn"])
        setDemo(true)
        tap(app.buttons["practicePiano"])
        tap(app.buttons["source.Fake Piano"])
        XCTAssertTrue(routeLabel("Plays on Fake Piano").waitForExistence(timeout: 5))
        tap(app.buttons["source.Fake Piano"])
        XCTAssertTrue(routeLabel("Plays on this device").waitForExistence(timeout: 5))
        tap(app.buttons["Done"])
        XCTAssertTrue(waitUntilGone(cleanup), "the cleanup warning stayed after all notes off reached the piano")
    }

    /// P2 Listen first: one tap plays the chosen hands and section, with the cursor following. Tapped while the
    /// score loads it is queued, and a second tap cancels it.
    func testListenPlaysTheChosenHandsAndSection() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES", "-uiTestScoreLoadDelay", "8"]
        app.launch()
        app.openPiece("C Major Scale")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        chooseSection(from: 2, to: 3)
        // Into practice without waiting for the score, which loads behind it.
        app.reveal(app.buttons["detailStart"])
        tap(app.buttons["detailStart"])

        // While the score loads: Listen is queued, and tapped again, cancelled; nothing plays once it is loaded.
        let toggle = app.buttons["demoToggle"]
        let score = app.scrollViews["scoreScroll"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        XCTAssertFalse(score.exists, "the score loaded before the taps")
        tap(toggle)
        XCTAssertEqual(toggle.value as? String, "On")
        tap(toggle)
        XCTAssertEqual(toggle.value as? String, "Off")
        XCTAssertFalse(score.exists, "the score loaded before the taps were answered")
        XCTAssertTrue(score.waitForExistence(timeout: 60), "the score did not load")
        sleep(2)
        XCTAssertEqual(toggle.value as? String, "Off", "a cancelled Listen came back")
        let demoProgress = app.staticTexts.matching(
            NSPredicate(format: "identifier == 'practiceProgress' AND label BEGINSWITH 'Demo'")
        ).firstMatch
        XCTAssertFalse(demoProgress.exists, "a cancelled Listen played")

        // One tap plays measures 2–3 of the right hand on the piano, the cursor following them.
        playFromMenu("Clear demo-out log")
        tap(toggle)
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5), "Listen did not play at once")
        let following = app.staticTexts.matching(
            NSPredicate(format: "identifier == 'practiceProgress' AND label BEGINSWITH 'Demo · m. '")
        ).firstMatch
        XCTAssertTrue(following.waitForExistence(timeout: 5), "the cursor did not follow")
        XCTAssertTrue(following.label.hasSuffix("m. 2") || following.label.hasSuffix("m. 3"), following.label)
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 30), "the section did not finish")
        let section = [67, 69, 71, 72, 72, 71, 69, 67].map { "+\($0) -\($0)" }.joined(separator: " ")
        let expected = "cc123 " + section + " cc64 cc123"
        XCTAssertEqual(waitForLog(timeout: 5) { $0 == expected }, expected)
        snapshot("listen-section")
    }

    /// On the piece detail, sets the section to measures `from`–`to` (counted up from 1 and down from the end).
    private func chooseSection(from: Int, to: Int) {
        let section = app.buttons["detailSection"]
        app.reveal(section)
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: section)
        XCTAssertEqual(XCTWaiter.wait(for: [enabled], timeout: 60), .completed, "the score was not read")
        tap(section)
        let start = app.steppers.matching(NSPredicate(format: "label BEGINSWITH 'From measure'")).firstMatch
        XCTAssertTrue(start.waitForExistence(timeout: 10))
        for _ in 1..<from { start.buttons.element(boundBy: 1).tap() }
        let end = app.steppers.matching(NSPredicate(format: "label BEGINSWITH 'To measure'")).firstMatch
        for _ in 0..<20 where !end.label.hasSuffix(" \(to)") {
            end.buttons.element(boundBy: 0).tap()
        }
        XCTAssertTrue(start.label.hasSuffix(" \(from)") && end.label.hasSuffix(" \(to)"), "\(start.label) \(end.label)")
        tap(app.buttons["sectionDone"])
    }

    /// R7.1 (A20): the piano's output is checked before each demo; refused, the demo plays here with a
    /// notice. A fault mid-demo stops that demo, and later demos play here until the piano is reconnected.
    func testDemoPlaysHereWhenThePianoOutputFails() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()
        openInDemo("Twinkle")
        tap(app.buttons["practicePiano"])
        tap(app.buttons["source.Fake Piano"])
        XCTAssertTrue(routeLabel("Plays on Fake Piano").waitForExistence(timeout: 5))
        tap(app.buttons["Done"])
        let failOutput = app.buttons["fakePianoFailOutput"]

        // Refused at the check: the demo plays on this device, saying why; the piano gets nothing.
        tap(failOutput)
        playFromMenu("Clear demo-out log")
        tap(app.buttons["Play"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5), "the demo did not play here")
        XCTAssertTrue(textContaining("output can't be used").waitForExistence(timeout: 5))
        sleep(1)
        XCTAssertFalse(demoLog.contains("+"), "a refused piano received the demo: \(demoLog)")
        snapshot("28-demo-output-refused")
        tap(app.buttons["Stop"])

        // The output works again: the next demo checks it and plays on the piano.
        tap(failOutput)
        tap(app.buttons["Play"])
        XCTAssertTrue(waitForLog(timeout: 5) { $0.contains("+") }.contains("+"), "the demo did not go to the piano")

        // It fails mid-demo: that demo stops with a notice.
        tap(failOutput)
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 5), "the demo kept playing after a fault")
        XCTAssertTrue(textContaining("Demo stopped; the next demo plays on this device").exists)
        XCTAssertTrue(routeLabel("Plays on this device").exists)
        snapshot("29-demo-output-fault")

        // Even with the output working again, the next demo plays here until the piano is reconnected.
        tap(failOutput)
        playFromMenu("Clear demo-out log")
        tap(app.buttons["Play"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
        XCTAssertTrue(textContaining("until you reconnect it").exists)
        sleep(1)
        XCTAssertFalse(demoLog.contains("+"), "a faulted piano received the next demo: \(demoLog)")
        tap(app.buttons["Stop"])

        // Reconnect: the demo goes back to the piano. The route reads "this device" both before and after the
        // disconnect, so wait for the Connected mark to go before connecting again (run 47506946514).
        tap(app.buttons["practicePiano"])
        let source = app.buttons["source.Fake Piano"]
        XCTAssertTrue(source.waitForExistence(timeout: 5))
        XCTAssertTrue(source.label.contains("Connected"), "a faulted piano should still be connected: \(source.label)")
        tap(source)
        let disconnected = NSPredicate(format: "NOT (label CONTAINS 'Connected')")
        XCTAssertEqual(
            XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: disconnected, object: source)], timeout: 5),
            .completed, "the piano did not disconnect")
        tap(source)
        XCTAssertTrue(routeLabel("Plays on Fake Piano").waitForExistence(timeout: 5))
        tap(app.buttons["Done"])
        playFromMenu("Clear demo-out log")
        tap(app.buttons["Play"])
        XCTAssertTrue(
            waitForLog(timeout: 5) { $0.contains("+") }.contains("+"), "the reconnected piano got no demo")
        tap(app.buttons["Stop"])
        XCTAssertTrue(Self.isBalanced(waitForLog(timeout: 5, Self.isBalanced)), "Stop left notes on the piano")
    }

    private func waitUntilGone(_ element: XCUIElement, timeout: TimeInterval = 5) -> Bool {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element)
        return XCTWaiter.wait(for: [gone], timeout: timeout) == .completed
    }

    private var demoLog: String {
        app.descendants(matching: .any)["fakePianoLog"].firstMatch.label
    }

    /// The transport's progress line, e.g. "Pass 2 · Clean 1/3" (then the current measure).
    private func progress(_ prefix: String) -> XCUIElement {
        app.staticTexts.matching(
            NSPredicate(format: "identifier == 'practiceProgress' AND label BEGINSWITH %@", prefix)
        ).firstMatch
    }

    /// The top bar's piano dot once it names `piano`.
    private func pianoDot(_ piano: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "identifier == 'practicePiano' AND label CONTAINS %@", piano))
            .firstMatch
    }

    /// Switches the transport's Listen toggle on or off. Listen plays at once; switched on, its demo is stopped so
    /// the test plays it from the start.
    private func setDemo(_ on: Bool, file: StaticString = #filePath, line: UInt = #line) {
        let toggle = app.buttons["demoToggle"]
        let value = on ? "On" : "Off"
        XCTAssertTrue(toggle.waitForExistence(timeout: 15), "no Listen toggle", file: file, line: line)
        let switching = toggle.value as? String != value
        if switching {
            tap(toggle, file: file, line: line)
        }
        let switched = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", value), object: toggle)
        XCTAssertEqual(
            XCTWaiter.wait(for: [switched], timeout: 5), .completed, "Listen is not \(value)", file: file, line: line)
        if on, switching {
            XCTAssertTrue(
                app.buttons["Pause"].waitForExistence(timeout: 10), "Listen did not play", file: file, line: line)
            tap(app.buttons["Stop"], file: file, line: line)
            XCTAssertTrue(
                app.buttons["Play"].waitForExistence(timeout: 10), "the demo did not stop", file: file, line: line)
        }
    }

    /// Ends the session from the transport's ⋯.
    private func endPractice() {
        let end = app.buttons["practiceEnd"]
        tap(app.buttons["transportMore"])
        // Right after the transport changes (Stop, Demo off) the first tap can land before ⋯ is ready.
        if !end.waitForExistence(timeout: 5) {
            tap(app.buttons["transportMore"])
        }
        tap(end)
    }

    private func routeLabel(_ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", text)).firstMatch
    }

    private func textContaining(_ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    private func statusContains(_ text: String, timeout: TimeInterval = 5) -> Bool {
        let status = app.staticTexts["fakePianoStatus"]
        let predicate = NSPredicate(format: "label CONTAINS %@", text)
        return XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: predicate, object: status)], timeout: timeout)
            == .completed
    }

    /// Kept identical to `FakePianoScriptTests.scaleDemoLog`.
    static let scaleDemoLog = [60, 62, 64, 65, 67, 69, 71, 72, 72, 71, 69, 67, 65, 64, 62, 60]
        .map { "+\($0) -\($0)" }.joined(separator: " ")

    /// Every note-on received has its note-off, followed by Sustain Off (CC64 0) then all notes off (CC123)
    /// at the end.
    static func isBalanced(_ log: String) -> Bool {
        let entries = log.split(separator: " ")
        var sounding: [Substring: Int] = [:]
        for entry in entries where !entry.hasPrefix("cc") {
            sounding[entry.dropFirst(), default: 0] += entry.hasPrefix("+") ? 1 : -1
        }
        // The app may send all notes off more than once (the demo and leaving the piano both do).
        let beforeRelease = entries.reversed().drop { $0.hasPrefix("cc") }
        return entries.count > 1 && sounding.values.allSatisfy { $0 == 0 } && entries.suffix(2) == ["cc64", "cc123"]
            && beforeRelease.first?.hasPrefix("-") == true
    }

    /// Opens a piece with Listen and stops the demo it starts, leaving the practice screen in Demo mode.
    private func openInDemo(_ title: String) {
        app.openPiece(title)
        app.listenFromDetail()
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 10), "Listen did not play the demo")
        tap(app.buttons["Stop"])
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 10), "the demo did not stop")
    }

    /// Connects the fake piano from the piece detail, the way a player connects a real one.
    private func connectOnDetail() {
        tapOnDetail(app.buttons["Connect piano"])
        tap(app.buttons["source.Fake Piano"])
        tap(app.buttons["Done"])
    }

    private func tapOnDetail(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        app.reveal(element)
        tap(element, file: file, line: line)
    }

    private func waitForLog(timeout: TimeInterval, _ done: (String) -> Bool) -> String {
        let log = app.descendants(matching: .any)["fakePianoLog"].firstMatch
        let deadline = Date().addingTimeInterval(timeout)
        var label = log.label
        while !done(label), Date() < deadline {
            usleep(200_000)
            label = log.label
        }
        return label
    }

    private func waitForScriptEnd() {
        let idle = NSPredicate(format: "NOT (label CONTAINS 'playing')")
        let result = XCTWaiter.wait(
            for: [XCTNSPredicateExpectation(predicate: idle, object: app.staticTexts["fakePianoStatus"])],
            timeout: 40)
        XCTAssertEqual(result, .completed, "the fake piano script did not finish")
    }

    private func assertReportRow(_ title: String, _ value: String, line: UInt = #line) {
        // A row far down a report's list may not exist until the sheet's list scrolls to it.
        let row = app.staticTexts[title]
        for _ in 0..<4 where !row.exists || row.frame.maxY > app.frame.maxY - 40 {
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6))
            start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: -200)))
        }
        let cell = app.cells.containing(NSPredicate(format: "label == %@", title)).firstMatch
        let scope: XCUIElement = cell.exists ? cell : app
        let match = scope.descendants(matching: .any).matching(
            NSPredicate(
                format: "label == %@ OR value == %@ OR (label BEGINSWITH %@ AND label ENDSWITH %@)",
                value, value, title, value)
        ).firstMatch
        XCTAssertTrue(match.exists, "report row \(title) is not \(value)", line: line)
    }

    /// Tempo mode (R6): the fake piano starts the session, plays every event on its beat plus one wrong
    /// note, and the report shows the timing stats.
    func testTempoModeWithFakePiano() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        tapOnDetail(app.buttons["Tempo"])
        app.startFromDetail()
        let status = app.staticTexts["tempoStatus"]
        XCTAssertTrue(status.waitForExistence(timeout: 10), "tempo mode from the detail did not carry over")

        // Pause the pass Start began (its count-in redraws close the menu); the script's start replaces it,
        // then plays every event on its beat.
        tap(app.buttons["Pause"])
        playFromMenu("Play this piece in time (1 wrong note)")
        sleep(4)
        snapshot("5-tempo-practice")

        let report = app.navigationBars["Tempo report"]
        XCTAssertTrue(report.waitForExistence(timeout: 60), "tempo practice did not finish: \(status.label)")
        snapshot("6-tempo-report")
        // E6: the tempo report offers the measure with the wrong note too; it sits above the detail rows.
        let practise = app.buttons["reportPractiseMeasures"]
        XCTAssertTrue(practise.waitForExistence(timeout: 5), "the tempo report offers no range")
        XCTAssertTrue(practise.label.contains("m. 1–2"), practise.label)
        XCTAssertTrue(textContaining("Measure 1: 1 wrong").exists, "Most mistakes lacks m. 1")
        // The script plays all 16 events on their due times with one wrong note before event 2 (measure 1).
        // On time vs early depends on simulator scheduling within the ±250 ms window, so only the
        // deterministic rows are asserted: nothing late or missed, and the wrong note counted once.
        assertReportRow("Events played", "16 of 16")
        assertReportRow("Right first time", "15")
        assertReportRow("Wrong notes", "1")
        assertReportRow("Late", "0")
        assertReportRow("Missed", "0")
    }

    /// Tempo ladder (R11): turned on under More in tempo mode, it starts at 60 % of the tempo, goes up a step after
    /// two clean passes, and the report says how far up it got.
    func testTempoLadderWithFakePiano() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        tapOnDetail(app.buttons["Tempo"])
        // One measure keeps each pass short (a count-in and four quarters at 48 bpm).
        let section = app.buttons["detailSection"]
        app.reveal(section)
        let loaded = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: section)
        XCTAssertEqual(XCTWaiter.wait(for: [loaded], timeout: 60), .completed, "the score did not load")
        tap(section)
        let from = app.steppers.matching(NSPredicate(format: "label BEGINSWITH 'From measure'")).firstMatch
        XCTAssertTrue(from.waitForExistence(timeout: 10))
        for _ in 1..<4 {
            from.buttons.element(boundBy: 1).tap()
        }
        XCTAssertTrue(from.label.contains("4"), from.label)
        tap(app.buttons["sectionDone"])
        XCTAssertTrue(waitUntilGone(from), "the section popover stayed open")
        tapOnDetail(app.buttons["practiceMore"])
        let ladder = app.switches["tempoLadderToggle"]
        XCTAssertTrue(ladder.waitForExistence(timeout: 10), "no Tempo ladder in tempo mode")
        if ladder.value as? String != "1" {
            // The switch itself sits at the row's trailing edge; tapping the label does not always flip it.
            ladder.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        }
        let on = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == '1'"), object: ladder)
        XCTAssertEqual(XCTWaiter.wait(for: [on], timeout: 5), .completed, "the ladder did not turn on")
        tap(app.buttons["practiceMoreDone"])
        app.startFromDetail()

        let status = app.staticTexts["tempoStatus"]
        XCTAssertTrue(status.waitForExistence(timeout: 10), "tempo mode from the detail did not carry over")
        XCTAssertTrue(ladderStatus("Pass 1 · 60 % · step 1 of 5"), status.label)
        // Each pass starts at once with its count-in; pause it so the menu stays open, and the script's start
        // restarts the pass and plays it on the beat.
        tap(app.buttons["Pause"])
        playFromMenu("Play this piece in time")
        XCTAssertTrue(ladderStatus("Pass 2 · 60 % · step 1 of 5", timeout: 60), status.label)
        tap(app.buttons["Pause"])
        playFromMenu("Play this piece in time")
        XCTAssertTrue(ladderStatus("Pass 3 · 70 % · step 2 of 5", timeout: 60), status.label)
        // Pause at once: pass 3 is short and would otherwise finish (all missed) before End.
        tap(app.buttons["Pause"])
        snapshot("51-tempo-ladder")

        endPractice()
        XCTAssertTrue(app.navigationBars["Tempo report"].waitForExistence(timeout: 10), "End showed no report")
        let summary = app.staticTexts["ladderSummary"]
        XCTAssertTrue(summary.waitForExistence(timeout: 5), "the report has no ladder summary")
        XCTAssertEqual(summary.label, "Reached 60 % of 100 %")
        snapshot("52-tempo-ladder-report")
        // The report counts both finished passes together (4 events each); the pass ended early is not counted.
        assertReportRow("Events played", "8 of 8")
    }

    private func ladderStatus(_ prefix: String, timeout: TimeInterval = 10) -> Bool {
        let status = app.staticTexts["tempoStatus"]
        let predicate = NSPredicate(format: "label BEGINSWITH %@", prefix)
        return XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: predicate, object: status)], timeout: timeout)
            == .completed
    }

    /// Practise in chunks (R12): the scale's four measures make two chunks and three steps (m. 1–2, m. 3–4, m. 1–4).
    /// With a goal of 1 each step needs one clean pass; a pass with a wrong note stays on its step. The report counts
    /// every pass of every step, and History saves the session as chunked.
    func testPractiseInChunksWithFakePiano() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        setGoalToOne()
        setChunks(true)
        app.startFromDetail()

        XCTAssertTrue(progress("Chunk 1 of 3 · m. 1–2 · Pass 1").waitForExistence(timeout: 10), "no first chunk")
        playFromMenu("Play this piece (1 wrong note)")
        XCTAssertTrue(
            progress("Chunk 1 of 3 · m. 1–2 · Pass 2").waitForExistence(timeout: 30), "a wrong note moved on")
        playFromMenu("Play this piece")
        XCTAssertTrue(progress("Chunk 2 of 3 · m. 3–4 · Pass 1").waitForExistence(timeout: 30), "no second chunk")
        snapshot("53-chunks-second-step")
        playFromMenu("Play this piece")
        XCTAssertTrue(progress("Chunk 3 of 3 · m. 1–4 · Pass 1").waitForExistence(timeout: 30), "no joined step")
        playFromMenu("Play this piece")
        XCTAssertTrue(app.navigationBars["Practice report"].waitForExistence(timeout: 30), "the goal was not reached")
        snapshot("54-chunks-report")
        // Passes of 8, 8 and 8 events on the chunks, then 16 on the whole section; one wrong note in the first.
        assertReportRow("Events completed", "40")
        assertReportRow("Right first time", "39")
        assertReportRow("Wrong notes", "1")

        tap(app.buttons["reportBack"])
        XCTAssertTrue(app.buttons["detailStart"].waitForExistence(timeout: 10), "Back did not return to the detail")
        app.openSection("history")
        let entries = app.descendants(matching: .any).matching(identifier: "historyEntry")
        XCTAssertTrue(waitForCount(entries, 1), "the session was not saved once")
        let newest = entries.element(boundBy: 0)
        XCTAssertTrue(newest.label.contains("Wait mode in chunks"), newest.label)

        // Later journeys on this simulator practise the scale without chunks.
        app.openPiece("C Major Scale")
        setChunks(false)
    }

    /// Hands in turn (R13): the scale's right hand, then its left (five notes), then both, each needing one clean
    /// pass with a goal of 1; a pass with a wrong note stays on its stage. Turning it on turns Practise in chunks
    /// off, and the hands row shows "In turn". With the metronome on it counts in before the first stage only
    /// (R14.5). The report counts every pass of every stage, and History saves the session with both hands as
    /// played in turn.
    func testHandsInTurnWithFakePiano() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        connectOnDetail()
        setGoalToOne()
        setChunks(true)
        setHandsInTurn(true, turnsChunksOff: true)
        XCTAssertTrue(app.descendants(matching: .any)["detailHandsInTurn"].waitForExistence(timeout: 10), "no In turn")
        setMetronome(true)
        app.startFromDetail()

        XCTAssertTrue(app.staticTexts["waitCountIn"].waitForExistence(timeout: 10), "hands in turn did not count in")
        XCTAssertTrue(progress("Right hand · 1 of 3 · Pass 1").waitForExistence(timeout: 10), "no right-hand stage")
        playFromMenu("Play this piece (1 wrong note)")
        XCTAssertTrue(progress("Right hand · 1 of 3 · Pass 2").waitForExistence(timeout: 30), "a wrong note moved on")
        playFromMenu("Play this piece")
        XCTAssertTrue(progress("Left hand · 2 of 3 · Pass 1").waitForExistence(timeout: 30), "no left-hand stage")
        XCTAssertFalse(app.staticTexts["waitCountIn"].exists, "a new stage counted in")
        snapshot("55-hands-in-turn-left")
        playFromMenu("Play this piece")
        XCTAssertTrue(progress("Both hands · 3 of 3 · Pass 1").waitForExistence(timeout: 30), "no both-hands stage")
        playFromMenu("Play this piece")
        XCTAssertTrue(app.navigationBars["Practice report"].waitForExistence(timeout: 30), "the goal was not reached")
        snapshot("56-hands-in-turn-report")
        // Two right-hand passes of 16 events, one left-hand pass of 5 and one both-hands pass of 16; one wrong note.
        assertReportRow("Events completed", "53")
        assertReportRow("Right first time", "52")
        assertReportRow("Wrong notes", "1")

        tap(app.buttons["reportBack"])
        XCTAssertTrue(app.buttons["detailStart"].waitForExistence(timeout: 10), "Back did not return to the detail")
        app.openSection("history")
        let entries = app.descendants(matching: .any).matching(identifier: "historyEntry")
        XCTAssertTrue(waitForCount(entries, 1), "the session was not saved once")
        let newest = entries.element(boundBy: 0)
        XCTAssertTrue(newest.label.contains("Wait mode, hands in turn"), newest.label)
        XCTAssertTrue(newest.label.contains("Both hands"), newest.label)

        // Later journeys on this simulator practise the scale with the hands chosen.
        app.openPiece("C Major Scale")
        setHandsInTurn(false)
        setMetronome(false)
        XCTAssertTrue(app.buttons["Right"].waitForExistence(timeout: 10), "the hands choice is not back")
    }

    /// Turns Practise in chunks on or off in the detail's More settings (wait mode).
    private func setChunks(_ on: Bool, file: StaticString = #filePath, line: UInt = #line) {
        tapOnDetail(app.buttons["practiceMore"], file: file, line: line)
        setSwitch(app.switches["chunksToggle"], on, file: file, line: line)
        tap(app.buttons["practiceMoreDone"], file: file, line: line)
    }

    /// Turns Hands in turn on or off in the detail's More settings (wait mode), checking that turning it on turns
    /// Practise in chunks off when it was on.
    private func setHandsInTurn(
        _ on: Bool, turnsChunksOff: Bool = false, file: StaticString = #filePath, line: UInt = #line
    ) {
        tapOnDetail(app.buttons["practiceMore"], file: file, line: line)
        setSwitch(app.switches["handsInTurnToggle"], on, file: file, line: line)
        if turnsChunksOff {
            let chunks = app.switches["chunksToggle"]
            let off = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", "0"), object: chunks)
            XCTAssertEqual(
                XCTWaiter.wait(for: [off], timeout: 5), .completed, "Hands in turn left chunks on", file: file,
                line: line)
        }
        tap(app.buttons["practiceMoreDone"], file: file, line: line)
    }

    /// Turns the metronome on or off in the detail's More settings.
    private func setMetronome(_ on: Bool, file: StaticString = #filePath, line: UInt = #line) {
        tapOnDetail(app.buttons["practiceMore"], file: file, line: line)
        setSwitch(app.switches["metronomeToggle"], on, file: file, line: line)
        tap(app.buttons["practiceMoreDone"], file: file, line: line)
    }

    /// Sets a switch in More settings, scrolling the sheet to it, and waits for its value.
    private func setSwitch(_ toggle: XCUIElement, _ on: Bool, file: StaticString = #filePath, line: UInt = #line) {
        let value = on ? "1" : "0"
        XCTAssertTrue(
            toggle.waitForExistence(timeout: 10), "no \(toggle) in wait mode", file: file, line: line)
        let sheetBar = app.navigationBars["More settings"]
        for _ in 0..<3 where !toggle.isHittable && sheetBar.exists {
            sheetBar.swipeUp()
        }
        if toggle.value as? String != value {
            // The switch itself sits at the row's trailing edge; tapping the label does not always flip it.
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        }
        let switched = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", value), object: toggle)
        XCTAssertEqual(
            XCTWaiter.wait(for: [switched], timeout: 5), .completed, "\(toggle) did not turn \(value)", file: file,
            line: line)
    }

    /// The report's way out (docs/report-completion.md E1, E4, E5): it has no Close and can't be swiped away, a
    /// clean pass offers no range, and Again starts pass 1 with the same settings without saving the session twice.
    func testReportAgainStartsANewSessionAndSavesOnce() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        setGoalToOne()
        app.startFromDetail()
        let chip = app.buttons["settingsChip"]
        XCTAssertTrue(chip.waitForExistence(timeout: 10))
        let settings = chip.label
        playFromMenu("Play this piece")
        let report = app.navigationBars["Practice report"]
        XCTAssertTrue(report.waitForExistence(timeout: 30), "the goal was not reached")
        XCTAssertTrue(app.buttons["reportBack"].exists && app.buttons["reportAgain"].exists, "Back or Again missing")
        XCTAssertFalse(app.buttons["Close"].exists, "the report still offers Close")
        XCTAssertFalse(app.buttons["reportPractiseMeasures"].exists, "a clean pass offers a range")
        report.swipeDown()
        sleep(1)
        XCTAssertTrue(report.exists, "swiping down dismissed the report")
        snapshot("48-report-actions")

        tap(app.buttons["reportAgain"])
        XCTAssertTrue(waitUntilGone(report), "Again did not close the report")
        XCTAssertTrue(progress("Pass 1 · Clean 0/1").waitForExistence(timeout: 10), "Again did not start pass 1")
        XCTAssertEqual(chip.label, settings, "Again changed the settings")

        tap(app.buttons["practiceBack"])
        let entries = app.descendants(matching: .any).matching(identifier: "historyEntry")
        app.openSection("history")
        XCTAssertTrue(app.navigationBars["History"].waitForExistence(timeout: 10))
        XCTAssertTrue(waitForCount(entries, 1), "the session was not saved exactly once")
    }

    /// Takes (P17, docs/ux.md "Record and compare"): the fake piano plays a pass; the report's take is kept, played back
    /// to the piano with the "Your take" label, and is found under the piece's Takes marked ★, then exported.
    func testTakeIsKeptPlayedBackAndExported() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES", "-uiTestExportTakes", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        app.reveal(app.staticTexts["takesEmpty"])
        XCTAssertTrue(app.staticTexts["takesEmpty"].exists, "no empty Takes list")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        setGoalToOne()
        app.startFromDetail()
        playFromMenu("Clear demo-out log")
        playFromMenu("Play this piece")
        let report = app.navigationBars["Practice report"]
        XCTAssertTrue(report.waitForExistence(timeout: 30), "the goal was not reached")
        let keep = app.buttons["reportKeepTake"]
        XCTAssertTrue(keep.waitForExistence(timeout: 20), "the report offers no take")
        XCTAssertFalse(demoLog.contains("+"), "the pass sent notes to the piano: \(demoLog)")
        tap(keep)
        let kept = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == 'Kept'"), object: keep)
        XCTAssertEqual(XCTWaiter.wait(for: [kept], timeout: 10), .completed, "Keep did not keep the take")
        snapshot("60-report-take")

        tap(app.buttons["reportPlayTake"])
        XCTAssertTrue(waitUntilGone(report), "Play my take did not close the report")
        XCTAssertTrue(routeLabel("Your take").waitForExistence(timeout: 10), "no Your take label")
        let played = waitForLog(timeout: 15) { $0.contains("+60") }
        XCTAssertTrue(played.contains("+60"), "the take did not play on the piano: \(played)")
        snapshot("61-take-playing")
        tap(app.buttons["takePlaybackDone"])
        XCTAssertTrue(waitUntilGone(routeLabel("Your take")), "Done kept the take playing")

        tap(app.buttons["practiceBack"])
        let row = app.descendants(matching: .any)["takeRowKept"].firstMatch
        app.reveal(row)
        XCTAssertTrue(row.waitForExistence(timeout: 10), "the kept take is not under Takes")
        snapshot("62-detail-takes")
        tapOnDetail(app.buttons["takeExport"].firstMatch)
        let exported = app.staticTexts["takeExported"]
        XCTAssertTrue(exported.waitForExistence(timeout: 10), "the take was not exported")
        XCTAssertTrue(exported.label.hasPrefix("C Major Scale ") && exported.label.hasSuffix(".mid"), exported.label)
    }

    /// "Practise these measures" (docs/report-completion.md E3): the report lists the measure with the wrong
    /// note, practises it with one measure either side (R10.7), and the detail keeps that as the section.
    func testReportPractisesTheMeasuresWithMistakes() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        app.startFromDetail()
        XCTAssertTrue(progress("Pass 1 · Clean 0/3").waitForExistence(timeout: 10))
        // The wrong note comes before the second event, in measure 1.
        playFromMenu("Play this piece (1 wrong note)")
        XCTAssertTrue(progress("Pass 2 · Clean 0/3").waitForExistence(timeout: 30))
        endPractice()
        XCTAssertTrue(app.navigationBars["Practice report"].waitForExistence(timeout: 10), "End showed no report")
        XCTAssertTrue(textContaining("Measure 1: 1 wrong").waitForExistence(timeout: 5), "Most mistakes lacks m. 1")
        let practise = app.buttons["reportPractiseMeasures"]
        XCTAssertTrue(practise.waitForExistence(timeout: 5), "no Practise these measures")
        XCTAssertTrue(practise.label.contains("m. 1–2"), practise.label)
        snapshot("49-report-most-mistakes")

        tap(practise)
        XCTAssertTrue(waitUntilGone(app.navigationBars["Practice report"]), "the report stayed")
        XCTAssertTrue(progress("Pass 1 · Clean 0/3").waitForExistence(timeout: 10), "no new session on the range")
        let chip = app.buttons["settingsChip"]
        XCTAssertTrue(chip.label.contains("m. 1–2"), chip.label)
        snapshot("50-practising-the-range")

        tap(app.buttons["practiceBack"])
        let summary = app.staticTexts["detailSummary"]
        app.reveal(summary)
        XCTAssertEqual(summary.label, "Right · Wait · m. 1–2")
    }

    /// History's mistake hotspots (R10.3, R10.7): a saved session's wrong note shows under Most mistakes on the
    /// piece detail, and Practise these measures starts pass 1 on that range with the piece's hands.
    func testPieceDetailShowsSavedMistakesAndPractisesThem() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        app.startFromDetail()
        XCTAssertTrue(progress("Pass 1 · Clean 0/3").waitForExistence(timeout: 10))
        // The wrong note comes before the second event, in measure 1; ending after the pass saves the session.
        playFromMenu("Play this piece (1 wrong note)")
        XCTAssertTrue(progress("Pass 2 · Clean 0/3").waitForExistence(timeout: 30))
        endPractice()
        tap(app.buttons["reportBack"])
        XCTAssertTrue(app.buttons["detailStart"].waitForExistence(timeout: 10), "Back did not return to the detail")

        let mistake = app.descendants(matching: .any).matching(
            NSPredicate(format: "identifier == 'historyMostMistakes' AND label == 'Measure 1: 1 wrong'")
        ).firstMatch
        app.reveal(mistake)
        XCTAssertTrue(mistake.waitForExistence(timeout: 10), "the detail's Most mistakes lacks m. 1")
        let practise = app.buttons["historyPractiseMeasures"]
        app.reveal(practise)
        XCTAssertTrue(practise.label.contains("m. 1–2"), practise.label)
        snapshot("51-detail-most-mistakes")

        tap(practise)
        XCTAssertTrue(progress("Pass 1 · Clean 0/3").waitForExistence(timeout: 15), "no session on the range")
        let chip = app.buttons["settingsChip"]
        XCTAssertTrue(chip.label.contains("m. 1–2"), chip.label)
    }

    /// Practice history (R4.4): a finished wait-mode session is listed with its score, mode and results,
    /// and deleting it removes it.
    func testHistoryKeepsAFinishedSessionUntilDeleted() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        // Other journeys may already have saved sessions on this simulator.
        let entries = app.descendants(matching: .any).matching(identifier: "historyEntry")
        app.openSection("history")
        XCTAssertTrue(app.navigationBars["History"].waitForExistence(timeout: 10))
        let before = entries.count

        app.openPiece("C Major Scale")
        connectOnDetail()
        tapOnDetail(app.buttons["Right"])
        setGoalToOne()
        app.startFromDetail()
        playFromMenu("Play this piece")
        XCTAssertTrue(app.navigationBars["Practice report"].waitForExistence(timeout: 30), "the goal was not reached")
        // Back on the report returns to the piece detail (docs/report-completion.md E2).
        tap(app.buttons["reportBack"])
        XCTAssertTrue(app.buttons["detailStart"].waitForExistence(timeout: 10), "Back did not return to the detail")

        app.openSection("history")
        XCTAssertTrue(waitForCount(entries, before + 1), "the finished session was not saved")
        let newest = entries.element(boundBy: 0)
        for text in [
            "C Major Scale", "Wait mode", "Right hand", "Whole piece", "Goal reached", "1 of 1 passes clean",
            "100% right first time", "0 wrong",
        ] {
            XCTAssertTrue(newest.label.contains(text), "history entry lacks \(text): \(newest.label)")
        }
        snapshot("9-history-entry")

        newest.swipeLeft()
        tap(app.buttons["Delete"])
        XCTAssertTrue(waitForCount(entries, before), "the entry was not deleted")
        snapshot("10-history-after-delete")
    }

    /// A complex library score (multiple voices, cross-voice ties, graces) moves past its first notes in wait
    /// mode with both hands: Clair de lune once stopped at the first note on Windows. Every score's full
    /// play-through is checked in the core (`PlayThroughTests`).
    func testClairDeLuneMovesOnInWaitMode() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openLibrary()
        let search = app.searchFields.firstMatch
        tap(search)
        search.typeText("Clair")
        let row = app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Clair de lune'")).firstMatch
        tap(row)
        XCTAssertTrue(app.buttons["detailStart"].waitForExistence(timeout: 30), "the detail did not open")
        connectOnDetail()
        tapOnDetail(app.buttons["Both"])
        app.startFromDetail()
        playFromMenu("Play this piece")

        let measure = app.descendants(matching: .any)["currentMeasure"].firstMatch
        func number() -> Int {
            guard measure.exists, let range = measure.label.range(of: "Measure ") else { return 0 }
            return Int(measure.label[range.upperBound...].prefix { $0.isNumber }) ?? 0
        }
        let deadline = Date().addingTimeInterval(90)
        while number() < 3, Date() < deadline {
            usleep(500_000)
        }
        snapshot("60-clair-de-lune-moves-on")
        XCTAssertGreaterThanOrEqual(number(), 3, "wait mode stuck at \(measure.exists ? measure.label : "no measure")")
    }

    /// Lowers the goal from 3 to 1 in the detail's More settings.
    private func setGoalToOne() {
        tapOnDetail(app.buttons["practiceMore"])
        let goal = app.steppers.matching(NSPredicate(format: "label BEGINSWITH 'Goal'")).firstMatch
        XCTAssertTrue(goal.waitForExistence(timeout: 10))
        goal.buttons.element(boundBy: 0).tap()
        goal.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(
            app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Goal: 1 clean'")).firstMatch
                .waitForExistence(timeout: 5))
        tap(app.buttons["practiceMoreDone"])
    }

    private func waitForCount(_ query: XCUIElementQuery, _ count: Int, timeout: TimeInterval = 10) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while query.count != count, Date() < deadline {
            usleep(200_000)
        }
        return query.count == count
    }

    private func playFromMenu(_ item: String) {
        tap(app.buttons["fakePianoMenu"])
        tap(app.buttons[item])
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        guard element.waitForExistence(timeout: 15) else {
            // The automatic failure screenshot is sometimes missing; keep what the screen showed (A17 run
            // 46270317766: Play on the fake piano never showed Pause, with no frame of why).
            snapshot("missing-element-line-\(line)")
            let labels = app.staticTexts.allElementsBoundByIndex.map(\.label).filter { !$0.isEmpty }.prefix(12)
            let buttons = app.buttons.allElementsBoundByIndex.map(\.label).filter { !$0.isEmpty }.prefix(12)
            XCTFail("missing \(element); texts \(Array(labels)); buttons \(Array(buttons))", file: file, line: line)
            return
        }
        // Tap on-screen elements at their centre without asking `isHittable`: for SwiftUI menu items that
        // query can itself fail ("Activation point invalid") while the menu animates in.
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
