import Foundation
import Practice
import ScoreCore
import Verovio

/// A built-in score laid out by Verovio, with everything Practice and Playback need.
struct LoadedScore: Sendable {
    let id: String
    let title: String
    var pages: [ScorePage]
    let timemap: [TimemapEntry]
    let mei: MEIIndex
    let pitches: [String: UInt8]
    var layoutWidth: Int
    /// R8 performance order (repeats, jumps, graces, ornaments, tempo map) read from the MusicXML.
    /// Compressed scores have none and keep R1's written order.
    var performance: PerformanceScore? = nil
    /// Finger numbers (A25): the score's notes as fingering reads them, Verovio's MEI to engrave them into,
    /// and what the pages show. `nil` for a compressed score, or when loaded without finger numbers.
    var fingering: ScoreFingering? = nil
    var baseMEI: String? = nil
    var fingerDisplay: FingerDisplay? = nil

    func events(for hands: HandSelection) -> [ExpectedEvent] {
        guard let performance else {
            return ExpectedEventBuilder.build(timemap: timemap, mei: mei, pitches: pitches, hands: hands)
        }
        return PerformanceNoteIDs.resolve(
            performance.events(hands), score: performance, timemap: timemap, mei: mei, pitches: pitches)
    }

    var measureRange: ClosedRange<Int> {
        let numbers = mei.measureNumberByID.values
        return (numbers.min() ?? 1)...(numbers.max() ?? 1)
    }

    /// The MEI ids of every measure whose written number is in `numbers`.
    func measureIDs(numbered numbers: Set<Int>) -> Set<String> {
        guard !numbers.isEmpty else { return [] }
        return Set(mei.measureNumberByID.filter { numbers.contains($0.value) }.keys)
    }
}

enum ScoreLoadError: LocalizedError {
    case resourcesMissing
    case loadFailed(String)
    case noNotes
    case unsupported(String)

    var errorDescription: String? {
        switch self {
        case .resourcesMissing: "Verovio resources are missing from the app bundle."
        case .loadFailed(let log): "Verovio could not read the score. \(log)"
        case .noNotes: "The score has no notes to play."
        case .unsupported(let message): "This score's repeats can't be followed: \(message)."
        }
    }
}

/// Owns the Verovio toolkit. Verovio is not thread-safe, so all calls go through this actor.
actor ScoreEngine {
    static let shared = ScoreEngine()

    private var toolkit: UnsafeMutableRawPointer?
    /// The last score loaded with finger numbers, without its pages: a new layout of it (zoom, rotation) only
    /// loads `source` and renders, instead of reading the MusicXML and Verovio's MEI again.
    private var prepared: (data: Data, fingers: FingerDisplay, score: LoadedScore, source: String)?

    /// Page height in layout units. One tall page fits the built-in scores; UI tests pass
    /// `-scorePageHeight` to split a score into several pages, as a very long score would be.
    nonisolated static var pageHeight: Int {
        let height = UserDefaults.standard.integer(forKey: "scorePageHeight")
        return height > 0 ? height : 60000
    }

    /// Same options as fixtures/tools/export_verovio.py, so note ids match the shared fixtures.
    private static func layoutOptions(width: Int) -> String {
        """
        {"xmlIdSeed": 1, "pageWidth": \(width), "pageHeight": \(pageHeight), "adjustPageHeight": true,
         "header": "none", "footer": "none", "svgViewBox": true, "breaks": "auto"}
        """
    }

    private func handle() throws -> UnsafeMutableRawPointer {
        if let toolkit { return toolkit }
        guard let data = Bundle.main.url(forResource: "VerovioData", withExtension: nil) else {
            throw ScoreLoadError.resourcesMissing
        }
        enableLog(false)
        guard let created = vrvToolkit_constructorResourcePath(data.path) else {
            throw ScoreLoadError.resourcesMissing
        }
        toolkit = created
        return created
    }

    func version() throws -> String {
        String(cString: vrvToolkit_getVersion(try handle()))
    }

    /// - Parameter width: Verovio page width in layout units. Callers derive it from the view width
    ///   (see `ScoreZoom.layoutWidth`) so systems break to fit the screen.
    /// - Parameter fingers: finger numbers to engrave (A25); `nil` leaves them out, as Verovio reads the file.
    func load(_ file: ScoreFile, width: Int, fingers: FingerDisplay? = nil) throws -> LoadedScore {
        let data = try Data(contentsOf: file.url)
        let tk = try handle()
        vrvToolkit_resetOptions(tk)
        _ = vrvToolkit_setOptions(tk, Self.layoutOptions(width: width))
        if let fingers, let cached = prepared, cached.data == data, cached.score.id == file.id,
            cached.fingers == fingers
        {
            if vrvToolkit_loadData(tk, cached.source) {
                var score = cached.score
                score.layoutWidth = width
                score.pages = try renderPages(tk)
                return score
            }
            prepared = nil
        }
        let loaded: Bool
        var title = file.title
        var performance: PerformanceScore?
        var fingering: ScoreFingering?
        var input = ""
        switch file.format {
        case .musicXML:
            let text = try ScoreImport.decodeMusicXML(data)
            performance = try Self.performance(of: text)
            // Verovio keeps a part's first <staves>; R8 reads every part with its largest count.
            input = PerformanceScore.staffCountsUpFront(text)
            // Each note gets an id, so a finger number (and a tap on the note) maps to its note index.
            if fingers != nil, let read = ScoreFingering(musicXML: text), let withIDs = read.addingNoteIDs(to: input) {
                input = withIDs
                fingering = read
            }
            loaded = vrvToolkit_loadData(tk, input)
            title = ScoreImport.title(ofMusicXML: text) ?? title
        case .compressed:
            loaded = data.withUnsafeBytes { buffer in
                vrvToolkit_loadZipDataBuffer(
                    tk, buffer.bindMemory(to: UInt8.self).baseAddress, Int32(buffer.count))
            }
        }
        guard loaded else {
            throw ScoreLoadError.loadFailed(String(cString: vrvToolkit_getLog(tk)))
        }
        let timemapJSON = String(
            cString: vrvToolkit_renderToTimemap(tk, #"{"includeMeasures": true, "includeRests": false}"#))
        let timemap = try TimemapEntry.decode(Data(timemapJSON.utf8))
        guard timemap.contains(where: { !($0.on ?? []).isEmpty }) else {
            throw ScoreLoadError.noNotes
        }
        let meiText = String(cString: vrvToolkit_getMEI(tk, "{}"))
        let mei = try MEIIndex(mei: Data(meiText.utf8))

        var pitches: [String: UInt8] = [:]
        for id in Set(timemap.flatMap { $0.on ?? [] }) {
            let json = String(cString: vrvToolkit_getMIDIValuesForElement(tk, id))
            if let object = try? JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any],
                let pitch = (object["pitch"] as? NSNumber)?.intValue, (0...127).contains(pitch)
            {
                pitches[id] = UInt8(pitch)
            }
        }

        var score = LoadedScore(
            id: file.id,
            title: title,
            pages: [],
            timemap: timemap,
            mei: mei,
            pitches: pitches,
            layoutWidth: width,
            performance: performance
        )
        if let fingering, let fingers {
            score.fingering = fingering
            score.baseMEI = meiText
            if fingers.show || meiText.contains("<fing") {
                if let engraved = try engrave(score, fingers: fingers, toolkit: tk) {
                    score.fingerDisplay = fingers
                    prepared = (data, fingers, score, engraved.mei)
                    score.pages = engraved.pages
                    return score
                }
                // Verovio could not read its own MEI back: show the score as it was read (same note ids).
                guard vrvToolkit_loadData(tk, input) else {
                    throw ScoreLoadError.loadFailed(String(cString: vrvToolkit_getLog(tk)))
                }
                score.fingering = nil
                score.baseMEI = nil
            } else {
                score.fingerDisplay = fingers
                prepared = (data, fingers, score, input)
            }
        }
        score.pages = try renderPages(tk)
        return score
    }

    /// The pages of `score` with `fingers` engraved; `nil` if it has no finger numbers or Verovio fails, so
    /// the pages on screen stay as they are.
    func redraw(_ score: LoadedScore, fingers: FingerDisplay) -> [ScorePage]? {
        guard score.fingering != nil, score.baseMEI != nil, let tk = try? handle() else { return nil }
        vrvToolkit_resetOptions(tk)
        _ = vrvToolkit_setOptions(tk, Self.layoutOptions(width: score.layoutWidth))
        guard let engraved = try? engrave(score, fingers: fingers, toolkit: tk) else {
            prepared = nil
            return nil
        }
        if var cached = prepared, cached.score.id == score.id {
            cached.fingers = fingers
            cached.score.fingerDisplay = fingers
            cached.source = engraved.mei
            prepared = cached
        }
        return engraved.pages
    }

    /// Loads Verovio's MEI of `score` with `fingers` written in as `<fing>` and renders it; `nil` if Verovio
    /// cannot read it or draws no pages.
    private func engrave(_ score: LoadedScore, fingers: FingerDisplay, toolkit tk: UnsafeMutableRawPointer) throws
        -> (pages: [ScorePage], mei: String)?
    {
        guard let fingering = score.fingering, let base = score.baseMEI else { return nil }
        let mei = FingeringMEI.decorated(base, fingers: fingering.shown(fingers), index: score.mei)
        guard vrvToolkit_loadData(tk, mei) else { return nil }
        let pages = try renderPages(tk)
        return pages.isEmpty ? nil : (pages, mei)
    }

    /// One note reading prompt (A36), engraved as one page fitted tightly around its clef and notes. Throws if
    /// Verovio can't read it or draws nothing, so the drill shows an error instead of a question it can't show.
    func renderDrill(_ mei: String) throws -> ScorePage {
        if UserDefaults.standard.bool(forKey: "uiTestDrillRenderFails") {
            throw ScoreLoadError.loadFailed("The test asked the drill's engraving to fail.")
        }
        let tk = try handle()
        vrvToolkit_resetOptions(tk)
        _ = vrvToolkit_setOptions(
            tk,
            """
            {"pageWidth": 2000, "pageHeight": 2000, "adjustPageWidth": true, "adjustPageHeight": true,
             "header": "none", "footer": "none", "svgViewBox": true, "breaks": "none",
             "pageMarginLeft": 20, "pageMarginRight": 20, "pageMarginTop": 20, "pageMarginBottom": 20}
            """)
        // A later full score load reads its own source again, so the cached layout stays valid.
        guard vrvToolkit_loadData(tk, mei) else {
            throw ScoreLoadError.loadFailed(String(cString: vrvToolkit_getLog(tk)))
        }
        guard let page = try renderPages(tk).first, !page.items.isEmpty, !page.noteBounds.isEmpty else {
            throw ScoreLoadError.loadFailed(String(cString: vrvToolkit_getLog(tk)))
        }
        return page
    }

    private func renderPages(_ tk: UnsafeMutableRawPointer) throws -> [ScorePage] {
        var pages: [ScorePage] = []
        let count = vrvToolkit_getPageCount(tk)
        if count > 0 {
            for page in 1...count {
                pages.append(
                    try ScorePage(svg: Data(String(cString: vrvToolkit_renderToSVG(tk, Int32(page), false)).utf8)))
            }
        }
        return pages
    }

    /// R8 reading of a MusicXML score; an ambiguous repeat structure is rejected (R8.8).
    nonisolated static func performance(of musicXML: String) throws -> PerformanceScore? {
        do {
            return try PerformanceScore.parse(musicXML)
        } catch {
            throw ScoreLoadError.unsupported(error.message)
        }
    }
}

/// A score in the list: bundled with the app (the D12 catalog, fixtures/library/catalog.json, plus the C major
/// scale), from the private lingshf/scores checkout, or imported by the user into the app sandbox. Imported files never go into the repo, CI or the
/// IPA; their record comes from the details given on import (the `.meta.json` sidecar) and the file itself.
struct ScoreFile: Identifiable, Hashable, Sendable {
    let id: String
    let url: URL
    /// In the app's language (the catalog title), or the file's own title for an imported score.
    let title: String
    let format: ScoreFormat
    let isImported: Bool
    /// The credit line shown under the score and on the About screen (the catalog's attribution).
    var attribution: String? = nil
    /// The catalog record (or an import's): level, tags, both titles, key, metre and length.
    var piece: LibraryPiece? = nil

    /// The title in the other language, shown smaller (nil if it is the same).
    var otherTitle: String? { piece?.title.other(chinese: Self.chinese).nilIfEqual(to: title) }

    /// "C major · 4/4 · 0:32".
    var details: String {
        [piece?.key, piece?.metre, piece?.lengthText].compactMap { $0 }.joined(separator: " · ")
    }

    static var chinese: Bool { Locale.preferredLanguages.first?.hasPrefix("zh") == true }

    /// The catalog bundled from fixtures/library (nil only if the bundle is broken).
    static let catalog: LibraryCatalog? = Bundle.main.url(
        forResource: "catalog", withExtension: "json", subdirectory: "library"
    )
    .flatMap { try? Data(contentsOf: $0) }
    .flatMap { try? LibraryCatalog.parse($0) }

    /// The C major scale is a warm-up with no catalog entry; it opens level 1.
    static let scale = LibraryPiece(
        id: "c-major-scale", title: Bilingual(zh: "C大调音阶", en: "C Major Scale", pinyin: "C da diao yin jie"),
        composer: Bilingual(zh: "练习", en: "Exercise", pinyin: "lian xi"), level: 1, tags: ["five-finger", "scales"],
        key: "C major", metre: "4/4", file: "scores/c-major-scale.musicxml")

    var isPrivate: Bool { id.hasPrefix(PrivateLibrary.idPrefix) }

    static func bundled() -> [ScoreFile] {
        ([scale] + (catalog?.pieces ?? [])).compactMap(file)
    }

    /// Where a catalog piece is in the bundle. The ids of the earlier built-in scores stay as they were, so
    /// their history and stars carry over: `scores/x` is `x`, and the PDMX scores (copied to the bundle root,
    /// as `scores/` has a simplified `fur-elise`) are `pdmx/x`.
    private static func file(_ piece: LibraryPiece) -> ScoreFile? {
        guard piece.source == "bundled", let path = piece.file else {
            return nil
        }
        let name = (path as NSString).lastPathComponent
        let stem = (name as NSString).deletingPathExtension
        let ext = (name as NSString).pathExtension
        let (id, directory): (String, String?) =
            switch (path as NSString).deletingLastPathComponent {
            case "scores": (stem, "scores")
            case "complex/scores": ("pdmx/\(stem)", nil)
            default: (piece.id, "library/scores")
            }
        guard let url = Bundle.main.url(forResource: stem, withExtension: ext, subdirectory: directory),
            let format = ScoreFormat(rawValue: ext.lowercased())
        else {
            return nil
        }
        return ScoreFile(
            id: id, url: url, title: piece.title.inLanguage(chinese: chinese), format: format, isImported: false,
            attribution: piece.attribution, piece: piece)
    }
}

extension String {
    fileprivate func nilIfEqual(to other: String) -> String? { isEmpty || self == other ? nil : self }
}

extension ScoreFile {
    // In an extension so the memberwise initializer stays available.
    /// A piece from the private lingshf/scores checkout, read in place (`PrivateLibrary`).
    init?(private source: PrivatePiece) {
        guard let format = ScoreFormat(rawValue: source.url.pathExtension.lowercased()) else {
            return nil
        }
        self.init(
            id: source.id, url: source.url, title: source.piece.title.inLanguage(chinese: Self.chinese),
            format: format, isImported: false, attribution: source.piece.attribution, piece: source.piece)
    }
}
