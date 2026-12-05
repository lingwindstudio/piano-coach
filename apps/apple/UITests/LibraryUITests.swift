import XCTest

/// The song library (docs/ux.md "Library"): level sections, both titles, and one search box for Chinese,
/// English and pinyin initials.
@MainActor
final class LibraryUITests: XCTestCase {
    func testSearchFindsAPieceByItsPinyinInitials() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES"]
        app.launch()

        app.openLibrary()
        XCTAssertTrue(app.staticTexts["C Major Scale"].waitForExistence(timeout: 30))
        XCTAssertTrue(app.staticTexts["C大调音阶"].exists, "the other-language title is missing")
        snapshot(app, "30-library")

        let search = app.searchFields.firstMatch
        search.tap()
        search.typeText("mlh")
        XCTAssertTrue(app.staticTexts["Jasmine Flower"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["茉莉花"].exists)
        XCTAssertFalse(app.staticTexts["C Major Scale"].exists, "search did not filter")
        snapshot(app, "31-library-search")
    }

    /// About names the app, its version and the publisher, before the third-party notices.
    func testAboutShowsTheVersionAndThePublisher() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES"]
        app.launch()

        // About is in Settings, which every top-level screen opens from its toolbar.
        app.openSettings()
        app.settingsRow("settingsAbout").tap()
        let copyright = app.staticTexts["aboutCopyright"]
        XCTAssertTrue(copyright.waitForExistence(timeout: 10), "About has no publisher line")
        XCTAssertEqual(copyright.label, "© 2026 lingshf. All rights reserved.")
        XCTAssertTrue(app.staticTexts["Version"].exists)
        snapshot(app, "34-about")
    }

    /// Importing (docs/ux.md "Library"): "Add score" is prefilled from the file, with its key, metre and length;
    /// the imported score goes on the "未分级 Unrated" shelf with them and is found by its composer.
    func testImportPrefillsAddScoreAndTheComposerIsSearchable() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = [
            "-fakePiano", "NO", "-uiTestFreshData", "YES", "-uiTestImport", "petzold-minuet-in-g",
        ]
        app.launch()

        // The Library offers the test file once it shows.
        app.openLibrary()
        let facts = app.staticTexts["importFacts"]
        XCTAssertTrue(facts.waitForExistence(timeout: 60), "Add score did not open")
        XCTAssertTrue(facts.label.contains("G major") && facts.label.contains("3/4"), facts.label)
        XCTAssertTrue(facts.label.contains("64 measures"), facts.label)
        XCTAssertEqual(app.textFields["importComposerEn"].value as? String, "Christian Petzold")
        let title = app.textFields["importTitleEn"]
        XCTAssertEqual(title.value as? String, "Minuet in G Major")
        snapshot(app, "32-add-score")

        title.tap()
        title.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 40) + "My Minuet")
        app.buttons["importAdd"].tap()
        let closed = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: facts)
        wait(for: [closed], timeout: 30)
        // The new score opens; on iPhone the library is behind it.
        if !app.searchFields.firstMatch.waitForExistence(timeout: 5) {
            app.navigationBars.buttons.element(boundBy: 0).tap()
        }

        // The list is long and the Unrated shelf comes last: search by the composer to bring it up.
        let search = app.searchFields.firstMatch
        search.tap()
        search.typeText("petzold")
        XCTAssertTrue(app.staticTexts["My Minuet"].waitForExistence(timeout: 30), "not found by its composer")
        XCTAssertTrue(app.staticTexts[LibraryText.unrated].exists, "not on the Unrated shelf")
        XCTAssertFalse(app.staticTexts["C Major Scale"].exists, "search did not filter")
        let details = app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'G major · 3/4 · '"))
        // Two built-in Petzold minuets (easy and original) plus the import.
        XCTAssertEqual(details.count, 3, "the import has no key, metre or length")
        snapshot(app, "33-imported-found-by-composer")
    }

    /// Private scores (docs/ux.md "Library"): a lingshf/scores checkout's pieces join the library, marked private,
    /// found by pinyin initials and read in place. The app makes a stand-in checkout (`-uiTestPrivateScores`).
    func testPiecesFromThePrivateScoresCheckoutJoinTheLibrary() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-fakePiano", "NO", "-uiTestFreshData", "YES", "-uiTestPrivateScores", "YES"]
        app.launch()

        app.openLibrary()
        let search = app.searchFields.firstMatch
        search.tap()
        search.typeText("tkzc")
        let row = app.staticTexts["Castle in the Sky"]
        XCTAssertTrue(row.waitForExistence(timeout: 30), "the private piece is not in the library")
        XCTAssertTrue(app.staticTexts["天空之城"].exists)
        XCTAssertTrue(
            app.descendants(matching: .any)["privatePiece"].firstMatch.exists, "the row is not marked private")
        XCTAssertFalse(app.staticTexts["C Major Scale"].exists, "search did not filter")
        snapshot(app, "34-private-score")

        row.tap()
        app.startFromDetail()
    }

    private enum LibraryText {
        static let unrated = "未分级 Unrated"
    }

    private func snapshot(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
