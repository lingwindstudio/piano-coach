import Foundation

#if canImport(FoundationXML)
    import FoundationXML
#endif

/// One drawable shape or text run, in document coordinates (the root `viewBox`).
public struct DisplayItem: Sendable, Equatable {
    public enum Content: Sendable, Equatable {
        /// Filled with the non-zero rule unless `fill` is false; stroked when `strokeWidth > 0`.
        case shape(path: [PathElement], fill: Bool, strokeWidth: Double)
        case text(String, position: Point, fontSize: Double, anchor: TextAnchor, italic: Bool, bold: Bool)
    }

    public enum TextAnchor: String, Sendable {
        case start, middle, end
    }

    public var content: Content
    /// Nearest enclosing engraved note (`g.note`), used for highlighting.
    public var noteID: String?
    public var bounds: Rect?
    /// The finger number (`g.fing` id) this is part of, if any.
    public var fingeringID: String? = nil
}

/// A finger number engraved on a page (`g.fing`), with the box of its text estimated from the font size.
public struct FingerSpot: Sendable, Equatable {
    public var id: String
    public var text: String
    public var box: Rect
}

/// A Verovio SVG page reduced to a flat display list.
public struct ScorePage: Sendable {
    /// Identifies this engraving: every page read from Verovio gets a new one, so a view can skip redrawing a
    /// page whose id and marks have not changed.
    public private(set) var id = UUID()
    public var viewBox: Rect
    public var items: [DisplayItem]
    /// Bounding box of every engraved note, for scrolling to the cursor.
    public var noteBounds: [String: Rect]
    /// Bounding box of every engraved measure (`g.measure`), by its id.
    public var measureBounds: [String: Rect] = [:]
    /// The measure (`g.measure` id) each note is engraved in.
    public var measureOfNote: [String: String] = [:]
    /// Everything drawn for each system (`g.system`), top to bottom: staves, notes, slurs, ornaments,
    /// dynamics, text and ledger lines, but never into a neighbouring system's staff lines (a slur's
    /// control points can overshoot what is drawn).
    public var systems: [Rect] = []
    /// The staff lines of each system, top to bottom.
    public var staves: [Rect] = []
    /// Index into `systems` of each measure.
    public var systemOfMeasure: [String: Int] = [:]
    /// The finger numbers on this page, in document order.
    public var fingerings: [FingerSpot] = []

    public init(svg: Data) throws {
        let parser = SVGParser()
        self = try parser.parse(svg)
    }

    init(viewBox: Rect, items: [DisplayItem], noteBounds: [String: Rect]) {
        self.viewBox = viewBox
        self.items = items
        self.noteBounds = noteBounds
    }

    /// Where the score follows `notes`: the measures they are in (highlighted), their whole system and
    /// the region to keep on screen, that system and the next one. `nil` when none of the notes is here.
    public func follow(_ notes: Set<String>) -> ScoreFollow? {
        follow(measures: Set(notes.compactMap { measureOfNote[$0] }))
    }

    /// Like `follow(_:)` for measures given by id; ids not on this page are ignored.
    public func follow(measures: Set<String>) -> ScoreFollow? {
        let measures = measures.filter { measureBounds[$0] != nil }
        guard !measures.isEmpty else { return nil }
        let ordered = measures.sorted {
            (measureBounds[$0]?.minY ?? 0, measureBounds[$0]?.minX ?? 0)
                < (measureBounds[$1]?.minY ?? 0, measureBounds[$1]?.minX ?? 0)
        }
        let highlight = ordered.compactMap { measureBounds[$0] }.reduce(nil) { (union: Rect?, box: Rect) in
            union.map { $0.union(box) } ?? box
        }
        guard let highlight else { return nil }
        var current = highlight
        var view = highlight
        if let system = ordered.compactMap({ systemOfMeasure[$0] }).first {
            current = current.union(systems[system])
            view = current
            if system + 1 < systems.count {
                view = view.union(systems[system + 1])
            }
        }
        return ScoreFollow(measureIDs: ordered, highlight: highlight, system: current, view: view)
    }
}

/// The current measure on a page and the part of the page that must stay visible.
public struct ScoreFollow: Sendable, Equatable {
    /// Ids of the current measures, in reading order.
    public var measureIDs: [String]
    /// Union of the current measures' boxes.
    public var highlight: Rect
    /// Everything drawn for the current measures' system; it must be wholly visible.
    public var system: Rect
    /// The current measures' system and the next system on the page.
    public var view: Rect
}

/// Where a vertical score view scrolls to follow (R8.11): the current system's whole extent, with a
/// margin, at the top of the visible area, so the following systems fill the rest of a tall view.
public enum FollowViewport {
    /// Points kept clear above and below the current system.
    public static let margin = 12.0

    /// The content offset (points from the top of the page) to show at the top of the visible area.
    /// - Parameters:
    ///   - scale: points per page unit.
    ///   - pageHeight: the page's height in points.
    ///   - visibleHeight: the score area left between the toolbars, the safe area and overlays.
    public static func top(for follow: ScoreFollow, scale: Double, pageHeight: Double, visibleHeight: Double)
        -> Double
    {
        let top = max(0, follow.system.minY * scale - margin)
        // At the end of the page the view cannot scroll past it; the current system is still whole.
        return max(0, min(top, pageHeight - visibleHeight))
    }

    /// The systems of `page` wholly inside the visible area starting at `top` (points).
    public static func visibleSystems(on page: ScorePage, top: Double, scale: Double, visibleHeight: Double)
        -> [Int]
    {
        page.systems.indices.filter { index in
            let box = page.systems[index]
            return box.minY * scale >= top - 0.5 && box.maxY * scale <= top + visibleHeight + 0.5
        }
    }
}

/// What the score view follows: the page and the region on it. Two targets on different pages
/// differ even when their regions have the same coordinates, so a page change is always noticed.
public struct ScoreFollowTarget: Sendable, Equatable {
    /// Index into the score's pages.
    public var page: Int
    public var follow: ScoreFollow

    /// The explicit current `measure` (the demo position) wins; otherwise the measures of `notes`;
    /// otherwise the `resting` measures (a section start, or the current event's measure). Notes none of the
    /// pages draws fall back to `resting`, so the current measure stays followed if a new layout (zoom,
    /// rotation) does not draw a note the running session still names. `nil` when none of them is engraved.
    public static func find(
        in pages: [ScorePage], measure: String? = nil, notes: Set<String> = [], resting: Set<String> = []
    ) -> ScoreFollowTarget? {
        if let measure {
            return first(in: pages) { $0.follow(measures: [measure]) }
        }
        if !notes.isEmpty, let target = first(in: pages, { $0.follow(notes) }) {
            return target
        }
        return first(in: pages) { $0.follow(measures: resting) }
    }

    private static func first(
        in pages: [ScorePage], _ follow: (ScorePage) -> ScoreFollow?
    ) -> ScoreFollowTarget? {
        for (index, page) in pages.enumerated() {
            if let found = follow(page) {
                return ScoreFollowTarget(page: index, follow: found)
            }
        }
        return nil
    }
}

public enum SVGError: Error {
    case invalidDocument(String)
}

/// Parses the SVG subset Verovio emits: nested `svg` with `viewBox`, `g`, `defs`, `use`, `path`,
/// `rect`, `polygon`, `polyline`, `line`, `circle`, `ellipse` and `text`/`tspan`.
final class SVGParser {
    private final class Node {
        let name: String
        let attributes: [String: String]
        var children: [Node] = []
        var text = ""

        init(name: String, attributes: [String: String]) {
            self.name = name
            self.attributes = attributes
        }
    }

    private final class TreeBuilder: NSObject, XMLParserDelegate {
        var root: Node?
        private var stack: [Node] = []

        func parser(
            _ parser: XMLParser,
            didStartElement name: String,
            namespaceURI: String?,
            qualifiedName: String?,
            attributes: [String: String]
        ) {
            let node = Node(name: name, attributes: attributes)
            stack.last?.children.append(node)
            if root == nil { root = node }
            stack.append(node)
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            stack.last?.text += string
        }

        func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
            stack.removeLast()
        }
    }

    private var definitions: [String: Node] = [:]
    private var items: [DisplayItem] = []
    private var noteBounds: [String: Rect] = [:]
    private var measureBounds: [String: Rect] = [:]
    private var measureOfNote: [String: String] = [:]
    private var systems: [Rect?] = []
    private var staves: [Rect?] = []
    /// The shape being visited is a direct child of a `g.staff`: one of its staff lines.
    private var staffLine = false
    private var systemOfMeasure: [String: Int] = [:]
    private var measure: String?
    private var system: Int?
    /// The `g.fing` being visited.
    private var fingering: String?
    private var fingerings: [FingerSpot] = []

    func parse(_ data: Data) throws -> ScorePage {
        let builder = TreeBuilder()
        let xml = XMLParser(data: data)
        xml.delegate = builder
        guard xml.parse(), let root = builder.root, root.name == "svg" else {
            throw SVGError.invalidDocument(xml.parserError?.localizedDescription ?? "not an SVG document")
        }
        collectDefinitions(root)
        let viewBox = Self.viewBox(root) ?? Rect(x: 0, y: 0, width: 0, height: 0)
        let base = Transform.translate(-viewBox.minX, -viewBox.minY)
        for child in root.children {
            visit(child, transform: base, viewport: viewBox, noteID: nil, style: TextStyle())
        }
        var page = ScorePage(
            viewBox: Rect(x: 0, y: 0, width: viewBox.width, height: viewBox.height), items: items,
            noteBounds: noteBounds)
        // Drop empty systems and renumber the measures' system indexes to match.
        var index: [Int: Int] = [:]
        var kept: [(box: Rect, staff: Rect)] = []
        for (old, box) in systems.enumerated() {
            guard let box else { continue }
            index[old] = kept.count
            kept.append((box, staves[old] ?? box))
        }
        // A system reaches up to the staff lines above it and down to those below it, not into them.
        for (k, system) in kept.enumerated() {
            let floor = k > 0 ? kept[k - 1].staff.maxY : 0
            let ceiling = k + 1 < kept.count ? kept[k + 1].staff.minY : page.viewBox.height
            let top = min(system.staff.minY, max(system.box.minY, floor))
            let bottom = max(system.staff.maxY, min(system.box.maxY, ceiling))
            page.systems.append(Rect(x: system.box.minX, y: top, width: system.box.width, height: bottom - top))
            page.staves.append(system.staff)
        }
        page.systemOfMeasure = systemOfMeasure.compactMapValues { index[$0] }
        page.measureBounds = measureBounds
        page.measureOfNote = measureOfNote
        page.fingerings = fingerings
        return page
    }

    private struct TextStyle {
        var italic = false
        var bold = false
    }

    private func collectDefinitions(_ node: Node) {
        if let id = node.attributes["id"] {
            definitions[id] = node
        }
        node.children.forEach(collectDefinitions)
    }

    private func visit(_ node: Node, transform parent: Transform, viewport: Rect, noteID: String?, style: TextStyle) {
        let classes = Set((node.attributes["class"] ?? "").split(separator: " ").map(String.init))
        if classes.contains("placeholder") || node.attributes["visibility"] == "hidden"
            || node.attributes["display"] == "none"
        {
            return
        }
        var transform = parent.concatenating(Self.parseTransform(node.attributes["transform"] ?? ""))
        var noteID = noteID
        if classes.contains("note"), let id = node.attributes["id"] {
            noteID = id
            if let measure { measureOfNote[id] = measure }
        }
        let outer = (measure, system, fingering)
        defer { (measure, system, fingering) = outer }
        if classes.contains("fing"), let id = node.attributes["id"] {
            fingering = id
        }
        if classes.contains("system") {
            system = systems.count
            systems.append(nil)
            staves.append(nil)
        }
        if classes.contains("measure"), let id = node.attributes["id"] {
            measure = id
            if let system { systemOfMeasure[id] = system }
        }
        var style = style
        if classes.contains("tempo") || classes.contains("reh") || classes.contains("fing") { style.bold = true }
        if classes.contains("dynam") || classes.contains("dir") || classes.contains("mNum") { style.italic = true }

        switch node.name {
        case "defs", "style", "desc", "title", "symbol", "clipPath", "mask":
            return
        case "svg":
            var viewport = viewport
            if let box = Self.viewBox(node) {
                let width = Self.length(node.attributes["width"], relativeTo: viewport.width)
                let height = Self.length(node.attributes["height"], relativeTo: viewport.height)
                let x = Self.number(node.attributes["x"])
                let y = Self.number(node.attributes["y"])
                transform =
                    transform
                    .concatenating(.translate(x, y))
                    .concatenating(.scale(width / box.width, height / box.height))
                    .concatenating(.translate(-box.minX, -box.minY))
                viewport = box
            }
            for child in node.children {
                staffLine = false
                visit(child, transform: transform, viewport: viewport, noteID: noteID, style: style)
            }
        case "g":
            let isStaff = classes.contains("staff")
            for child in node.children {
                staffLine = isStaff
                visit(child, transform: transform, viewport: viewport, noteID: noteID, style: style)
            }
        case "use":
            let href = node.attributes["xlink:href"] ?? node.attributes["href"] ?? ""
            guard href.hasPrefix("#"), let target = definitions[String(href.dropFirst())] else { return }
            let offset = Transform.translate(Self.number(node.attributes["x"]), Self.number(node.attributes["y"]))
            let useTransform = transform.concatenating(offset)
            staffLine = false
            if target.name == "g" || target.name == "symbol" {
                for child in target.children {
                    visit(child, transform: useTransform, viewport: viewport, noteID: noteID, style: style)
                }
            } else {
                visit(target, transform: useTransform, viewport: viewport, noteID: noteID, style: style)
            }
        case "text":
            addText(node, transform: transform, noteID: noteID, style: style)
        default:
            guard let path = Self.shapePath(node) else { return }
            let fill = node.attributes["fill"] != "none" && node.name != "line" && node.name != "polyline"
            let stroke = node.attributes["stroke"] == "none" ? 0 : Self.number(node.attributes["stroke-width"])
            let isStaffLine = staffLine
            staffLine = false
            add(path: path, fill: fill, strokeWidth: stroke, transform: transform, noteID: noteID)
            if isStaffLine, let system, let bounds = items.last?.bounds {
                staves[system] = staves[system].map { $0.union(bounds) } ?? bounds
            }
        }
    }

    private func add(path: [PathElement], fill: Bool, strokeWidth: Double, transform: Transform, noteID: String?) {
        let absolute = path.map { $0.transformed(by: transform) }
        let width = strokeWidth * transform.scaleFactor
        var bounds = Rect.bounding(absolute.flatMap(\.points))
        if let box = bounds, width > 0 {
            bounds = Rect(
                x: box.minX - width / 2, y: box.minY - width / 2, width: box.width + width, height: box.height + width)
        }
        items.append(
            DisplayItem(content: .shape(path: absolute, fill: fill, strokeWidth: width), noteID: noteID, bounds: bounds)
        )
        record(bounds, for: noteID)
    }

    private func addText(_ node: Node, transform: Transform, noteID: String?, style: TextStyle) {
        var fontSize = Self.number(node.attributes["font-size"])
        var content = ""
        func collect(_ n: Node) {
            if let size = n.attributes["font-size"], Self.number(size) > 0 {
                fontSize = Self.number(size)
            }
            content += n.text.trimmingCharacters(in: .whitespacesAndNewlines)
            n.children.forEach(collect)
        }
        node.children.forEach(collect)
        content = (node.text.trimmingCharacters(in: .whitespacesAndNewlines)) + content
        guard !content.isEmpty, fontSize > 0 else { return }
        let anchor = DisplayItem.TextAnchor(rawValue: node.attributes["text-anchor"] ?? "start") ?? .start
        let position = transform.apply(Point(Self.number(node.attributes["x"]), Self.number(node.attributes["y"])))
        let size = fontSize * transform.scaleFactor
        let italic = style.italic || node.attributes["font-style"] == "italic"
        let bold = style.bold || node.attributes["font-weight"] == "bold"
        items.append(
            DisplayItem(
                content: .text(content, position: position, fontSize: size, anchor: anchor, italic: italic, bold: bold),
                noteID: noteID,
                bounds: nil,
                fingeringID: fingering
            )
        )
        // Text (dynamics, tempo, fingering, lyrics) belongs to its system's extent; its box is estimated
        // from the font size, since glyph metrics are not known here.
        let width = Double(content.count) * size * 0.6
        let left =
            switch anchor {
            case .start: position.x
            case .middle: position.x - width / 2
            case .end: position.x - width
            }
        let box = Rect(x: left, y: position.y - size * 0.8, width: width, height: size)
        if let fingering {
            fingerings.append(FingerSpot(id: fingering, text: content, box: box))
        }
        if let system {
            systems[system] = systems[system].map { $0.union(box) } ?? box
        }
    }

    private func record(_ bounds: Rect?, for noteID: String?) {
        guard let bounds else { return }
        if let measure {
            measureBounds[measure] = measureBounds[measure].map { $0.union(bounds) } ?? bounds
        }
        if let system {
            systems[system] = systems[system].map { $0.union(bounds) } ?? bounds
        }
        guard let noteID else { return }
        noteBounds[noteID] = noteBounds[noteID].map { $0.union(bounds) } ?? bounds
    }

    // MARK: - Attribute helpers

    static func number(_ value: String?) -> Double {
        guard let value else { return 0 }
        var scanner = NumberScanner(value)
        return scanner.number() ?? 0
    }

    static func length(_ value: String?, relativeTo base: Double) -> Double {
        guard let value, !value.isEmpty else { return base }
        if value.hasSuffix("%") {
            return base * number(String(value.dropLast())) / 100
        }
        return number(value)
    }

    private static func viewBox(_ node: Node) -> Rect? {
        guard let text = node.attributes["viewBox"] else { return nil }
        var scanner = NumberScanner(text)
        let values = scanner.numbers()
        guard values.count == 4, values[2] > 0, values[3] > 0 else { return nil }
        return Rect(x: values[0], y: values[1], width: values[2], height: values[3])
    }

    static func parseTransform(_ text: String) -> Transform {
        var result = Transform.identity
        var rest = Substring(text)
        while let open = rest.firstIndex(of: "("), let close = rest[open...].firstIndex(of: ")") {
            let name = rest[..<open].trimmingCharacters(
                in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: ",")))
            var scanner = NumberScanner(String(rest[rest.index(after: open)..<close]))
            let v = scanner.numbers()
            let t: Transform
            switch name {
            case "translate" where !v.isEmpty:
                t = .translate(v[0], v.count > 1 ? v[1] : 0)
            case "scale" where !v.isEmpty:
                t = .scale(v[0], v.count > 1 ? v[1] : v[0])
            case "matrix" where v.count == 6:
                t = Transform(a: v[0], b: v[1], c: v[2], d: v[3], e: v[4], f: v[5])
            case "rotate" where !v.isEmpty:
                let angle = v[0] * .pi / 180
                let rotation = Transform(a: cos(angle), b: sin(angle), c: -sin(angle), d: cos(angle))
                if v.count == 3 {
                    t = Transform.translate(v[1], v[2]).concatenating(rotation).concatenating(.translate(-v[1], -v[2]))
                } else {
                    t = rotation
                }
            case "skewX" where !v.isEmpty:
                t = Transform(c: tan(v[0] * .pi / 180))
            case "skewY" where !v.isEmpty:
                t = Transform(b: tan(v[0] * .pi / 180))
            default:
                t = .identity
            }
            result = result.concatenating(t)
            rest = rest[rest.index(after: close)...]
        }
        return result
    }

    private static func shapePath(_ node: Node) -> [PathElement]? {
        let a = node.attributes
        switch node.name {
        case "path":
            return PathDataParser.parse(a["d"] ?? "")
        case "rect":
            let x = number(a["x"])
            let y = number(a["y"])
            let w = number(a["width"])
            let h = number(a["height"])
            guard w > 0, h > 0 else { return nil }
            return [
                .move(Point(x, y)), .line(Point(x + w, y)), .line(Point(x + w, y + h)), .line(Point(x, y + h)), .close,
            ]
        case "line":
            return [.move(Point(number(a["x1"]), number(a["y1"]))), .line(Point(number(a["x2"]), number(a["y2"])))]
        case "polygon", "polyline":
            var scanner = NumberScanner(a["points"] ?? "")
            let v = scanner.numbers()
            guard v.count >= 4 else { return nil }
            var path: [PathElement] = [.move(Point(v[0], v[1]))]
            for i in stride(from: 2, to: v.count - 1, by: 2) {
                path.append(.line(Point(v[i], v[i + 1])))
            }
            if node.name == "polygon" { path.append(.close) }
            return path
        case "circle":
            let r = number(a["r"])
            return ellipse(cx: number(a["cx"]), cy: number(a["cy"]), rx: r, ry: r)
        case "ellipse":
            return ellipse(cx: number(a["cx"]), cy: number(a["cy"]), rx: number(a["rx"]), ry: number(a["ry"]))
        default:
            return nil
        }
    }

    private static func ellipse(cx: Double, cy: Double, rx: Double, ry: Double) -> [PathElement]? {
        guard rx > 0, ry > 0 else { return nil }
        let k = 0.5522847498
        let ox = rx * k
        let oy = ry * k
        return [
            .move(Point(cx + rx, cy)),
            .cubic(Point(cx, cy + ry), control1: Point(cx + rx, cy + oy), control2: Point(cx + ox, cy + ry)),
            .cubic(Point(cx - rx, cy), control1: Point(cx - ox, cy + ry), control2: Point(cx - rx, cy + oy)),
            .cubic(Point(cx, cy - ry), control1: Point(cx - rx, cy - oy), control2: Point(cx - ox, cy - ry)),
            .cubic(Point(cx + rx, cy), control1: Point(cx + ox, cy - ry), control2: Point(cx + rx, cy - oy)),
            .close,
        ]
    }
}
