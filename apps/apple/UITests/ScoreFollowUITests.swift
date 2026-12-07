import XCTest

/// Measure follow on a long score (A16): the current measure is highlighted and kept in view in wait
/// mode and the demo, a section jumps to its start, and scrolling by hand stops following until Back to current.
/// Short pages split the score into several engraved pages, so the demo really turns a page.
@MainActor
final class ScoreFollowUITests: XCTestCase {
    private var app: XCUIApplication!

    private var measure: XCUIElement { app.descendants(matching: .any)["currentMeasure"].firstMatch }
    private var score: XCUIElement { app.scrollViews["scoreScroll"].firstMatch }

    func testLongScoreFollowsTheMeasureAndTurnsPages() {
        continueAfterFailure = false
        app = XCUIApplication()
        // No piano: the demo plays on this device.
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES", "-scorePageHeight", "1500"]
        app.launch()

        // A section chosen on the detail starts there, far down the score.
        openFurElise()
        chooseSectionFromMeasure18()
        startWithoutKeyboard()
        XCTAssertTrue(waitUntil { self.currentMeasure == 18 && self.measureInView }, describe())
        snapshot("20-section-start-in-view")

        // Back to the whole piece: wait mode starts at measure 1, highlighted and in view.
        app.goBack()
        let section = app.buttons["detailSection"]
        app.reveal(section)
        XCTAssertTrue(section.label.contains("18–31"), section.label)
        tap(section)
        tap(app.buttons["sectionWholePiece"])
        closeSectionEditor()
        startWithoutKeyboard()
        XCTAssertTrue(waitUntil { self.currentMeasure == 1 && self.measureInView }, describe())
        XCTAssertEqual(currentPage, 1, describe())
        XCTAssertEqual(measure.value as? String, "Following")
        snapshot("21-wait-mode-measure")

        // The demo turns the page: it moves onto the next engraved page while following, and the
        // current measure there is in view.
        // Listen plays at once: stop it, to start again at half speed.
        tap(app.buttons["demoToggle"])
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 10), "Listen did not play")
        tap(app.buttons["Stop"])
        // At half speed, so the demo still has measures left after the page turn when the manual scroll
        // below gets there: a tall iPad page turns late, and at full speed run 46319066189 finished first.
        // The speed is in the transport's ⋯, set before Play.
        openMore()
        let speed = app.sliders["Speed"]
        XCTAssertTrue(speed.waitForExistence(timeout: 10))
        // adjust(toNormalizedSliderPosition:) cannot synthesize this SwiftUI slider: drag the thumb (1x of
        // 0.5...1.25) past the left end instead.
        speed.coordinate(withNormalizedOffset: CGVector(dx: 2.0 / 3, dy: 0.5))
            .press(forDuration: 0.3, thenDragTo: speed.coordinate(withNormalizedOffset: CGVector(dx: -0.2, dy: 0.5)))
        closeMore()
        tap(app.buttons["Play"])
        XCTAssertTrue(waitUntil(timeout: 180) { (self.currentPage ?? 0) >= 2 }, describe())
        XCTAssertEqual(measure.value as? String, "Following")
        XCTAssertTrue(waitUntil { self.measureInView }, describe())
        XCTAssertTrue(waitUntil(timeout: 120) { (self.currentMeasure ?? 0) >= 14 && self.measureInView }, describe())
        snapshot("22-demo-page-turned")

        // Scrolling by hand stops following: the demo moves on out of view and Back to current appears.
        score.swipeDown(velocity: .fast)
        score.swipeDown(velocity: .fast)
        let follow = app.buttons["followButton"]
        XCTAssertTrue(follow.waitForExistence(timeout: 5), "manual scrolling did not stop following")
        XCTAssertEqual(measure.value as? String, "Not following")
        sleep(3)
        XCTAssertTrue(waitUntil { self.measure.exists && !self.measureInView }, describe())
        snapshot("23-follow-paused")

        // Back to current brings the current measure back.
        tap(follow)
        XCTAssertTrue(waitUntil { self.measureInView }, describe())
        XCTAssertFalse(follow.exists)
        XCTAssertEqual(measure.value as? String, "Following")
        snapshot("24-follow-resumed")
        tap(app.buttons["Stop"])
    }

    /// Zoom (A19, R8.11): at 50%, 100% and 200% the score is drawn again and the whole current system
    /// (everything above and below its staves) stays inside the visible score, during the pass Start began.
    func testZoomKeepsTheWholeCurrentSystemInView() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES"]
        app.launch()

        openFurElise()
        chooseSectionFromMeasure18()
        startWithoutKeyboard()
        // Start began a wait pass at the section's start; nothing is played, so it stays there while zooming.
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 10), "Start did not begin a pass")
        XCTAssertTrue(waitUntil { self.currentMeasure == 18 && self.systemInView }, describe())
        openMore()
        XCTAssertEqual(zoomLabel, "100%")
        closeMore()
        snapshot("25-zoom-100")

        openMore()
        for _ in 0..<4 { tap(app.buttons["zoomOut"]) }
        XCTAssertEqual(zoomLabel, "50%")
        XCTAssertFalse(app.buttons["zoomOut"].isEnabled)
        closeMore()
        XCTAssertTrue(waitUntil { self.currentMeasure == 18 && self.systemInView }, describe())
        snapshot("26-zoom-50")

        openMore()
        tap(app.buttons["zoomReset"])
        for _ in 0..<6 { tap(app.buttons["zoomIn"]) }
        XCTAssertEqual(zoomLabel, "200%")
        XCTAssertFalse(app.buttons["zoomIn"].isEnabled)
        closeMore()
        XCTAssertTrue(waitUntil { self.currentMeasure == 18 && self.systemInView }, describe())
        XCTAssertTrue(app.buttons["Pause"].exists, "zooming ended the pass")
        snapshot("27-zoom-200")
    }

    /// The focused practice screen on an iPad in landscape (docs/ux.md "Practice screen"): the score covers at
    /// least 75 % of the window and at most eight controls stay on screen.
    func testPracticeScreenLayoutOnIPadLandscape() throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else {
            throw XCTSkip("The layout budget is checked on iPad")
        }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES"]
        app.launch()
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }

        app.openPiece("Twinkle")
        startWithoutKeyboard()
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 10), "Start did not begin a pass")
        let window = app.windows.firstMatch.frame
        XCTAssertTrue(waitUntil { self.score.frame.width > window.width / 2 }, "the score did not lay out")

        // The score covers at least 75 % of the window.
        let share = Double(score.frame.width * score.frame.height) / Double(window.width * window.height)
        let measured = "score area \(Int((share * 100).rounded())) % of the window \(window), score \(score.frame)"
        let note = XCTAttachment(string: measured)
        note.name = "48-score-area"
        note.lifetime = .keepAlways
        add(note)
        XCTAssertGreaterThanOrEqual(share, 0.75, measured)

        // At most eight persistent controls (the keyboard hidden): every control on screen is one of them.
        var controls: [String] = []
        for type in [XCUIElement.ElementType.button, .switch, .slider, .segmentedControl, .stepper, .textField] {
            for element in app.descendants(matching: type).allElementsBoundByIndex
            where element.exists && element.isHittable && window.intersects(element.frame) {
                controls.append(element.identifier.isEmpty ? element.label : element.identifier)
            }
        }
        let counted = "\(controls.count) controls: \(controls.joined(separator: ", "))"
        let list = XCTAttachment(string: counted)
        list.name = "48-controls"
        list.lifetime = .keepAlways
        add(list)
        XCTAssertLessThanOrEqual(controls.count, 8, counted)
        snapshot("48-practice-ipad-landscape")
    }

    private var system: XCUIElement { app.descendants(matching: .any)["currentSystem"].firstMatch }

    /// "100%" from the reset button's label "Zoom 100 percent, reset", while ⋯ is open.
    private var zoomLabel: String {
        let reset = app.buttons["zoomReset"]
        guard reset.exists else { return "-" }
        let label = reset.label
        return label.split(separator: " ").dropFirst().first.map { "\($0)%" } ?? label
    }

    /// The whole current system (not just the measure's centre) is inside the visible score.
    private var systemInView: Bool {
        guard system.exists, score.exists else { return false }
        let box = system.frame
        return !box.isEmpty && box.minY >= score.frame.minY - 1 && box.maxY <= score.frame.maxY + 1
    }

    /// From the label "Measure 14, page 2".
    private var currentMeasure: Int? { labelNumber(after: "Measure ") }
    private var currentPage: Int? { labelNumber(after: "page ") }

    private func labelNumber(after prefix: String) -> Int? {
        guard measure.exists, let range = measure.label.range(of: prefix) else { return nil }
        return Int(measure.label[range.upperBound...].prefix { $0.isNumber })
    }

    /// The current measure's centre is inside the visible score.
    private var measureInView: Bool {
        guard measure.exists else { return false }
        let box = measure.frame
        return score.frame.contains(CGPoint(x: box.midX, y: box.midY))
    }

    private func describe() -> String {
        // Each read checks `exists` first: reading a missing element's value fails the test (run 46413924626).
        "measure \(measure.exists ? measure.label : "none") (\(measure.exists ? measure.value as? String ?? "-" : "-")) at "
            + "\(measure.exists ? measure.frame : .zero), zoom \(zoomLabel), "
            + "system \(system.exists ? system.frame : .zero), score \(score.frame)"
    }

    /// Polls until `condition` holds once. It is not evaluated again afterwards: the current measure is redrawn
    /// on a page turn and can be missing for a moment.
    private func waitUntil(timeout: TimeInterval = 10, _ condition: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            if condition() {
                return true
            }
            usleep(250_000)
        } while Date() < deadline
        return false
    }

    /// On the piece detail, sets the section to start at measure 18.
    private func chooseSectionFromMeasure18() {
        let section = app.buttons["detailSection"]
        app.reveal(section)
        // The section's measures come from the preview, so the row is enabled once the score is read.
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: section)
        XCTAssertEqual(XCTWaiter.wait(for: [enabled], timeout: 60), .completed, "the score did not load")
        tap(section)
        let from = app.steppers.matching(NSPredicate(format: "label BEGINSWITH 'From measure'")).firstMatch
        XCTAssertTrue(from.waitForExistence(timeout: 10))
        for _ in 1..<18 {
            from.buttons.element(boundBy: 1).tap()
        }
        XCTAssertTrue(from.label.contains("18"), from.label)
        closeSectionEditor()
    }

    /// Start on the detail, then hide the keyboard so the score has the room.
    private func startWithoutKeyboard() {
        app.startFromDetail()
        tap(app.buttons["Hide keyboard"])
        XCTAssertTrue(score.waitForExistence(timeout: 30))
    }

    /// Opens the transport's ⋯ (zoom, the demo speed, End).
    private func openMore() {
        tap(app.buttons["transportMore"])
        XCTAssertTrue(app.buttons["zoomReset"].waitForExistence(timeout: 10), "⋯ did not open")
    }

    /// Closes ⋯ by tapping outside it, so it no longer covers the score.
    private func closeMore() {
        let dismiss = app.otherElements["PopoverDismissRegion"].firstMatch
        if dismiss.exists {
            dismiss.tap()
        } else {
            app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap()
        }
        XCTAssertTrue(
            waitUntil { !self.app.buttons["zoomReset"].exists }, "⋯ stayed open")
    }

    /// Done in the section editor.
    private func closeSectionEditor() {
        tap(app.buttons["sectionDone"])
        XCTAssertTrue(
            waitUntil {
                !self.app.steppers.matching(NSPredicate(format: "label BEGINSWITH 'From measure'")).firstMatch.exists
            },
            "the section popover stayed open")
    }

    /// The library is long: search for the simplified piece (level 2) rather than scroll to it.
    private func openFurElise() {
        app.openLibrary()
        let search = app.searchFields.firstMatch
        search.tap()
        search.typeText("Elise")
        let row = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Für Elise (easy)'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        XCTAssertTrue(app.buttons["detailStart"].waitForExistence(timeout: 30), "the detail did not open")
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
