import XCTest

/// The finding keys drill (docs/ux.md "Keyboard geography drill", A37) with the fake piano: the prompt is a name in
/// large type, the on-screen keyboard names no keys, a wrong key is named, five right first tries raise the level,
/// and the finished set is saved apart from note reading, on Home and in History for the profile that played it only.
@MainActor
final class KeyDrillUITests: XCTestCase {
    private var app: XCUIApplication!

    func testASetOfFindingKeysIsPlayedOnTheFakePianoAndSavedForItsProfileOnly() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = [
            "-uiTestFreshData", "YES", "-fakePiano", "YES", "-uiTestDrillSeed", "7", "-uiTestDrillSetSeconds", "40",
        ]
        app.launch()
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 30))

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

        tap(app.buttons["keysStart"])
        let prompt = app.staticTexts["keysPrompt"]
        XCTAssertTrue(prompt.waitForExistence(timeout: 30), "no prompt")
        XCTAssertEqual(app.staticTexts["drillLevel"].label, "Middle octave")
        XCTAssertTrue(prompt.label.range(of: "^[A-G]4$", options: .regularExpression) != nil, prompt.label)
        XCTAssertFalse(app.descendants(matching: .any)["drillStaff"].exists, "a finding keys prompt is engraved")

        // The on-screen keyboard (shown with no piano connected) names no keys, not even to VoiceOver.
        let keyboard = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Piano keyboard'"))
        if keyboard.count == 0 { tap(app.buttons["drillKeyboard"]) }
        let whiteKeys = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'White key'"))
        XCTAssertTrue(waitForCount(whiteKeys, atLeast: 7), "the keyboard keys are not plain white keys")
        let noteName = NSPredicate(
            format: "label MATCHES %@ AND identifier != 'keysPrompt'", "^[A-G][#b♯♭]?[0-9]$")
        XCTAssertEqual(
            app.descendants(matching: .any).matching(noteName).count, 0, "the keyboard shows a key's name")
        snapshot("55-keys-prompt")

        tap(app.buttons["drillPiano"])
        tap(app.buttons["source.Fake Piano"])
        tap(app.buttons["Done"])

        tap(app.buttons["drillPlayWrong"])
        let youPlayed = app.staticTexts["drillYouPlayed"]
        XCTAssertTrue(youPlayed.waitForExistence(timeout: 10), "a wrong key was not named")
        XCTAssertTrue(youPlayed.label.hasPrefix("You played "), youPlayed.label)

        // That one missed, then five right at the first try: the level rises to the black-key groups.
        for answered in 1...6 {
            answer(expecting: answered)
        }
        XCTAssertTrue(
            waitForLabel(app.staticTexts["drillLevel"], "Black-key groups"), "five right first tries did not level up")

        XCTAssertTrue(app.buttons["drillDone"].waitForExistence(timeout: 60), "the set did not end")
        snapshot("56-keys-summary")
        tap(app.buttons["drillDone"])

        // Saved as finding keys, apart from note reading.
        let last = app.staticTexts["keysLast"]
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        XCTAssertTrue(last.label.contains("Black-key groups") && last.label.contains("%"), last.label)
        XCTAssertFalse(app.staticTexts["drillLast"].label.contains("%"), "the set shows as note reading")
        let entries = app.descendants(matching: .any).matching(identifier: "keysEntry")
        let noteEntries = app.descendants(matching: .any).matching(identifier: "drillEntry")
        app.openSection("history")
        XCTAssertTrue(waitForCount(entries, atLeast: 1), "the set is not in Mia's history")
        XCTAssertEqual(entries.count, 1)
        XCTAssertEqual(noteEntries.count, 0, "the set is listed as note reading")

        tap(app.buttons["switchProfile"])
        tap(app.buttons["profile-Me"])
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 10))
        XCTAssertTrue(last.waitForExistence(timeout: 10))
        XCTAssertFalse(last.label.contains("%"), "Mia's set shows on Me's Home: \(last.label)")
        app.openSection("history")
        XCTAssertTrue(app.navigationBars["History"].waitForExistence(timeout: 10))
        XCTAssertEqual(entries.count, 0, "Mia's set shows in Me's history")
    }

    /// Plays the open prompt until `answered` prompts are answered; a tap between prompts plays nothing, so it is
    /// tried again.
    private func answer(expecting answered: Int, file: StaticString = #filePath, line: UInt = #line) {
        let progress = app.staticTexts["drillProgress"]
        for _ in 0..<5 {
            XCTAssertTrue(app.staticTexts["keysPrompt"].waitForExistence(timeout: 15), file: file, line: line)
            tap(app.buttons["drillPlayAnswer"])
            if waitFor({ progress.exists && progress.label.hasPrefix("\(answered) ·") }, timeout: 4) { return }
        }
        XCTFail("prompt \(answered) was not answered: \(progress.label)", file: file, line: line)
    }

    private func waitFor(_ condition: () -> Bool, timeout: TimeInterval = 10) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            usleep(200_000)
        }
        return condition()
    }

    private func waitForLabel(_ element: XCUIElement, _ label: String) -> Bool {
        waitFor { element.exists && element.label == label }
    }

    private func waitForCount(_ query: XCUIElementQuery, atLeast count: Int) -> Bool {
        waitFor { query.count >= count }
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
