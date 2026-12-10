import XCTest

/// The note reading drill (docs/ux.md "Note reading drill", A36) with the fake piano: a wrong answer names what was
/// played, five right first tries raise the level, the finished set shows a summary and is saved on Home and in
/// History for the profile that played it only.
@MainActor
final class NoteDrillUITests: XCTestCase {
    private var app: XCUIApplication!

    func testASetPlayedOnTheFakePianoRisesALevelAndIsSavedForItsProfileOnly() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = [
            "-uiTestFreshData", "YES", "-fakePiano", "YES", "-uiTestDrillSeed", "7", "-uiTestDrillSetSeconds", "40",
        ]
        app.launch()
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 30))

        // A second profile, so the set can be checked to be hers only.
        app.openSettings()
        tap(app.buttons["addProfile"])
        let nickname = app.textFields["profileNickname"]
        tap(nickname)
        nickname.typeText("Mia")
        tap(app.buttons["saveProfile"])
        XCTAssertTrue(app.buttons["editProfile-Mia"].waitForExistence(timeout: 10), "Mia was not added")
        tap(app.buttons["switchProfile"])
        tap(app.buttons["profile-Mia"])
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 10))

        tap(app.buttons["drillStart"])
        XCTAssertTrue(app.descendants(matching: .any)["drillStaff"].waitForExistence(timeout: 30), "no prompt")
        XCTAssertEqual(app.staticTexts["drillLevel"].label, "Treble")
        tap(app.buttons["drillPiano"])
        tap(app.buttons["source.Fake Piano"])
        tap(app.buttons["Done"])
        snapshot("50-drill-prompt")

        // A wrong key names what was played; the prompt stays until it is played right.
        tap(app.buttons["drillPlayWrong"])
        let youPlayed = app.staticTexts["drillYouPlayed"]
        XCTAssertTrue(youPlayed.waitForExistence(timeout: 10), "a wrong key was not named")
        XCTAssertTrue(youPlayed.label.hasPrefix("You played "), youPlayed.label)
        snapshot("51-drill-wrong")

        // That one missed, then five right at the first try: the level rises to Bass.
        for answered in 1...6 {
            answer(expecting: answered)
        }
        XCTAssertTrue(waitForLabel(app.staticTexts["drillLevel"], "Bass"), "five right first tries did not level up")
        XCTAssertTrue(
            app.staticTexts["drillProgress"].label.hasPrefix("6 · 83"), app.staticTexts["drillProgress"].label)

        // The set ends by itself and is summarised.
        XCTAssertTrue(app.buttons["drillDone"].waitForExistence(timeout: 60), "the set did not end")
        snapshot("52-drill-summary")
        tap(app.buttons["drillDone"])

        let last = app.staticTexts["drillLast"]
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        XCTAssertTrue(last.label.contains("Bass") && last.label.contains("%"), last.label)
        let entries = app.descendants(matching: .any).matching(identifier: "drillEntry")
        app.openSection("history")
        XCTAssertTrue(waitForCount(entries, 1), "the set is not in Mia's history")

        // Another profile has none of Mia's sets.
        tap(app.buttons["switchProfile"])
        tap(app.buttons["profile-Me"])
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 10))
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        XCTAssertFalse(last.label.contains("%"), "Mia's set shows on Me's Home: \(last.label)")
        app.openSection("history")
        XCTAssertTrue(app.navigationBars["History"].waitForExistence(timeout: 10))
        XCTAssertEqual(entries.count, 0, "Mia's set shows in Me's history")
    }

    /// When the prompt can't be engraved the drill says so and offers to try again; it never asks for a note by name.
    func testARenderFailureShowsAnErrorNotAQuestion() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-uiTestFreshData", "YES", "-uiTestDrillRenderFails", "YES", "-uiTestDrillSeed", "7"]
        app.launch()
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 30))
        tap(app.buttons["drillStart"])
        XCTAssertTrue(app.buttons["drillRetry"].waitForExistence(timeout: 30), "no error for a failed engraving")
        XCTAssertFalse(app.descendants(matching: .any)["drillStaff"].exists, "a prompt shows without its engraving")
        // The on-screen keyboard names its keys; hide it, so only the drill's own text is checked.
        let keyboard = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Piano keyboard'"))
        if keyboard.count > 0 { tap(app.buttons["drillKeyboard"]) }
        XCTAssertTrue(waitForCount(keyboard, 0), "the keyboard did not hide")
        let noteName = NSPredicate(format: "label MATCHES %@", "^[A-G][#b]?[0-9]( [A-G][#b]?[0-9])*$")
        XCTAssertEqual(app.staticTexts.matching(noteName).count, 0, "a note's name is shown as the question")
        XCTAssertTrue(app.staticTexts["drillProgress"].label.hasPrefix("0 ·"))
        snapshot("53-drill-render-error")
        tap(app.buttons["drillBack"])
        XCTAssertTrue(app.buttons["drillStart"].waitForExistence(timeout: 10))
    }

    /// Past sets that can't be read are not taken for none: no set starts (not even at level 1) until Try again
    /// reads them, and Back leaves.
    func testUnreadPastSetsStartNoSetUntilTheyAreRead() {
        continueAfterFailure = false
        app = XCUIApplication()
        // The profile's own read at launch and the drill's first read fail (one of them may be shared); only the
        // note reading bank fails, so its alert is the only one.
        app.launchArguments = ["-uiTestFreshData", "YES", "-uiTestNoteDrillReadFails", "2", "-uiTestDrillSeed", "7"]
        app.launch()
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 30))
        dismissAlert()
        XCTAssertEqual(app.alerts.count, 0, "another alert is still up: \(app.alerts.firstMatch.label)")
        tap(app.buttons["drillStart"])
        XCTAssertTrue(app.buttons["drillHistoryRetry"].waitForExistence(timeout: 30), "no notice for unread sets")
        XCTAssertTrue(app.buttons["drillHistoryBack"].exists, "the drill screen did not open")
        XCTAssertFalse(app.descendants(matching: .any)["drillStaff"].exists, "a set started without its history")
        XCTAssertFalse(app.staticTexts["drillProgress"].exists, "a set started without its history")
        snapshot("54-drill-history-unread")
        tap(app.buttons["drillHistoryBack"])
        XCTAssertTrue(app.buttons["drillStart"].waitForExistence(timeout: 10))

        tap(app.buttons["drillStart"])
        let staff = app.descendants(matching: .any)["drillStaff"]
        for _ in 0..<3 where !staff.waitForExistence(timeout: 10) {
            tap(app.buttons["drillHistoryRetry"])
        }
        XCTAssertTrue(staff.exists, "Try again did not start the set once the sets were read")
        XCTAssertEqual(app.staticTexts["drillLevel"].label, "Treble")
        XCTAssertFalse(app.buttons["drillHistoryRetry"].exists)
    }

    private func dismissAlert() {
        let ok = app.alerts.buttons["OK"]
        if ok.waitForExistence(timeout: 3) { ok.tap() }
    }

    /// Plays the open prompt until `answered` prompts are answered; a tap while the next prompt is engraved
    /// plays nothing, so it is tried again.
    private func answer(expecting answered: Int, file: StaticString = #filePath, line: UInt = #line) {
        let progress = app.staticTexts["drillProgress"]
        for _ in 0..<5 {
            XCTAssertTrue(
                app.descendants(matching: .any)["drillStaff"].waitForExistence(timeout: 15), file: file, line: line)
            tap(app.buttons["drillPlayAnswer"])
            if waitForPrefix(progress, "\(answered) ·", timeout: 4) { return }
        }
        XCTFail("prompt \(answered) was not answered: \(progress.label)", file: file, line: line)
    }

    private func waitForPrefix(_ element: XCUIElement, _ prefix: String, timeout: TimeInterval) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if element.exists, element.label.hasPrefix(prefix) { return true }
            usleep(200_000)
        }
        return false
    }

    private func waitForLabel(_ element: XCUIElement, _ label: String, timeout: TimeInterval = 10) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if element.exists, element.label == label { return true }
            usleep(200_000)
        }
        return false
    }

    private func waitForCount(_ query: XCUIElementQuery, _ count: Int, timeout: TimeInterval = 10) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if query.count == count { return true }
            usleep(200_000)
        }
        return query.count == count
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        guard element.waitForExistence(timeout: 15) else {
            snapshot("missing-element-line-\(line)")
            let labels = app.staticTexts.allElementsBoundByIndex.map(\.label).filter { !$0.isEmpty }.prefix(12)
            let buttons = app.buttons.allElementsBoundByIndex.map(\.label).filter { !$0.isEmpty }.prefix(12)
            XCTFail("missing \(element); texts \(Array(labels)); buttons \(Array(buttons))", file: file, line: line)
            return
        }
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
