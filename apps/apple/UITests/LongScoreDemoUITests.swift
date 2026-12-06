import UIKit
import XCTest

/// The demo on the longest pieces stays responsive (the Windows app hung on Clair de lune): Demo pressed while
/// the score loads, right after it loads, and again after Stop and Play.
@MainActor
final class LongScoreDemoUITests: XCTestCase {
    private var app: XCUIApplication!

    /// Search text and the start of the Library row of each piece, the largest scores first.
    private let pieces = [
        ("Clair de lune", "Clair de lune"),
        ("Presto agitato", "Moonlight Sonata"),
        ("Fantaisie", "Fantaisie-Impromptu"),
        ("Liebestraum", "Liebestraum No. 3"),
        ("Arabesque", "Arabesque No. 1"),
    ]

    func testDemoOnLongScoresStaysResponsive() throws {
        // The iPad step runs it; the iPhone run skips it to save time.
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "runs on iPad")
        continueAfterFailure = false
        for (search, title) in pieces {
            app = XCUIApplication()
            // No piano: the demo plays on this device.
            app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES"]
            app.launch()
            open(search: search, title: title)
            demo(title)
        }
    }

    private func open(search text: String, title: String) {
        app.openLibrary()
        let search = app.searchFields.firstMatch
        search.tap()
        search.typeText(text)
        let row = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10), "no Library row \(title)")
        row.tap()
        XCTAssertTrue(app.buttons["detailStart"].waitForExistence(timeout: 30), "the detail of \(title) did not open")
    }

    private func demo(_ title: String) {
        // Into practice; the score loads behind it.
        app.buttons["detailStart"].tap()
        let toggle = app.buttons["demoToggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 10), "\(title): the practice screen did not open")

        // During the load: Demo pressed three times, each answered at once.
        let loading = !app.scrollViews["scoreScroll"].exists
        for _ in 0..<3 {
            flip(toggle, "\(title): Demo did not answer while loading")
        }
        // Play pressed while the score may still be loading is ignored or starts the demo; either way the screen
        // answers below.
        let play = app.buttons["Play"]
        if play.exists { play.tap() }
        XCTAssertTrue(
            app.scrollViews["scoreScroll"].waitForExistence(timeout: 120), "\(title): the score did not load")
        XCTAssertEqual(app.state, .runningForeground, title)

        // Right after the load: Demo off, then on (stopped), then Play.
        if toggle.value as? String == "On" {
            flip(toggle, "\(title): Demo did not turn off after loading")
        }
        flip(toggle, "\(title): Demo did not turn on after loading")
        self.play(title)

        // Stop and play again.
        respond(within: 5, "\(title): Stop did not stop the demo") {
            app.buttons["Stop"].tap()
        } until: {
            app.buttons["Play"].exists
        }
        self.play(title)
        respond(within: 5, "\(title): the second Stop did not stop the demo") {
            app.buttons["Stop"].tap()
        } until: {
            app.buttons["Play"].exists
        }
        XCTAssertEqual(app.state, .runningForeground, title)
        add(attachment("\(title) \(loading ? "Demo pressed during the load" : "loaded before Demo")"))
    }

    /// Taps the Demo toggle and waits for its value to change.
    private func flip(_ toggle: XCUIElement, _ message: String) {
        let before = toggle.value as? String
        respond(within: 5, message) {
            toggle.tap()
        } until: {
            toggle.value as? String != before
        }
    }
    /// Play starts the demo at once, and the screen keeps answering while it plays.
    private func play(_ title: String) {
        let play = app.buttons["Play"]
        XCTAssertTrue(play.waitForExistence(timeout: 10), "\(title): no Play")
        respond(within: 10, "\(title): Play did not start the demo") {
            play.tap()
        } until: {
            app.buttons["Pause"].exists
        }
        keyboardAnswers(title)
    }

    /// The keyboard toggle shows and hides the keyboard within a few seconds while the demo plays.
    private func keyboardAnswers(_ title: String) {
        let keyboard = app.buttons["keyboardToggle"]
        for _ in 0..<2 {
            let before = keyboard.label
            respond(within: 5, "\(title): the keyboard toggle did not answer during the demo") {
                keyboard.tap()
            } until: {
                keyboard.label != before
            }
        }
    }

    /// Runs `action`, then waits until `condition` holds, failing if the whole takes longer than `seconds`: a
    /// hung main thread delays the tap itself, so its time counts too.
    private func respond(
        within seconds: TimeInterval, _ message: String, file: StaticString = #filePath, line: UInt = #line,
        _ action: () -> Void, until condition: () -> Bool
    ) {
        let start = Date()
        action()
        var held = condition()
        while !held, Date().timeIntervalSince(start) < seconds {
            usleep(100_000)
            held = condition()
        }
        let elapsed = Date().timeIntervalSince(start)
        XCTAssertTrue(
            held && elapsed <= seconds, "\(message) (\(String(format: "%.1f", elapsed)) s)", file: file, line: line)
    }

    private func attachment(_ name: String) -> XCTAttachment {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        return shot
    }
}
