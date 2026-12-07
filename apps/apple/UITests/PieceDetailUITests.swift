import XCTest

/// Piece detail and the practice settings card (docs/ux.md Navigation, "Practice settings"): a Library row opens
/// the detail; the hands, mode and tempo chosen there are what Start practises, and History records them.
@MainActor
final class PieceDetailUITests: XCTestCase {
    private var app: XCUIApplication!

    func testDetailSettingsCarryIntoPractice() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "YES", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("C Major Scale")
        let header = app.descendants(matching: .any)["detailHeader"].firstMatch
        XCTAssertTrue(header.waitForExistence(timeout: 10), "the detail has no header")
        XCTAssertTrue(header.label.contains("C Major Scale"), header.label)
        XCTAssertTrue(
            app.descendants(matching: .any)["scorePreview"].firstMatch.waitForExistence(timeout: 30),
            "the score preview did not load")
        snapshot("43-detail")
        let summary = app.staticTexts["detailSummary"]
        app.reveal(summary)
        XCTAssertEqual(summary.label, "Both · Wait")

        // Connect the fake piano, then choose the right hand, tempo mode and 75 %.
        tapOnDetail(app.buttons["Connect piano"])
        tap(app.buttons["source.Fake Piano"])
        tap(app.buttons["Done"])
        tapOnDetail(app.buttons["Right"])
        tapOnDetail(app.buttons["Tempo"])
        tapOnDetail(app.buttons["75 %"])
        app.reveal(summary)
        XCTAssertEqual(summary.label, "Right · 75 %")
        snapshot("44-detail-settings")

        // Start practises those settings: the right hand at 75 % of the marked 80 beats per minute.
        app.startFromDetail()
        let status = app.staticTexts["tempoStatus"]
        XCTAssertTrue(status.waitForExistence(timeout: 10), "Start did not begin tempo practice")
        XCTAssertTrue(status.label.contains("♩=60"), status.label)
        // The top bar's settings chip says what the next pass practises.
        let practising = app.buttons["settingsChip"]
        XCTAssertTrue(practising.waitForExistence(timeout: 10))
        XCTAssertTrue(practising.label.contains("Right · 75 %"), practising.label)
        snapshot("45-practice-from-detail")

        // Play it through: the report and History show the same hands and tempo. Pause first: the count-in
        // redraws close the fake piano menu; the script's start begins the pass again.
        tap(app.buttons["Pause"])
        playFromMenu("Play this piece in time (1 wrong note)")
        XCTAssertTrue(app.navigationBars["Tempo report"].waitForExistence(timeout: 60), "tempo practice did not finish")
        // Back on the report leaves practice for the detail (docs/report-completion.md AC3).
        tap(app.buttons["reportBack"])

        // Back on the detail the settings are unchanged for the next pass.
        app.reveal(summary)
        XCTAssertEqual(summary.label, "Right · 75 %")

        app.openSection("history")
        let newest = app.descendants(matching: .any).matching(identifier: "historyEntry").element(boundBy: 0)
        XCTAssertTrue(newest.waitForExistence(timeout: 10), "the session was not saved")
        for text in ["C Major Scale", "In tempo 75%", "Right hand"] {
            XCTAssertTrue(newest.label.contains(text), "history entry lacks \(text): \(newest.label)")
        }
    }

    /// Listen opens the practice screen in Demo mode and plays the demo.
    func testListenPlaysTheDemo() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES"]
        app.launch()

        app.openPiece("Twinkle")
        app.listenFromDetail()
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 30), "Listen did not play the demo")
        tap(app.buttons["Stop"])
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 10), "the demo did not stop")
    }

    private func tapOnDetail(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        app.reveal(element)
        tap(element, file: file, line: line)
    }

    private func playFromMenu(_ item: String) {
        tap(app.buttons["fakePianoMenu"])
        tap(app.buttons[item])
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 15), "missing \(element)", file: file, line: line)
        // Tap on-screen elements at their centre: SwiftUI menu items can fail `isHittable` while animating in.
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
