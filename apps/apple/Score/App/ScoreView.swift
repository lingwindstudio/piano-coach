import ScoreCore
import SwiftUI

/// Draws Verovio pages with SwiftUI Canvas, highlights the current notes and measure, and keeps the
/// whole current system at the top of the view, with the following systems under it, until the
/// player scrolls away (R8.11). Pinching zooms.
struct ScoreView: View {
    let score: LoadedScore
    /// Notes under the cursor (practice) or sounding (demo).
    var highlighted: Set<String> = []
    /// Notes already played correctly in the current event.
    var matched: Set<String> = []
    /// The measure being played (MEI id), from the demo position; it wins over `highlighted`, so a
    /// silent measure or an opening rest is still followed.
    var currentMeasureID: String?
    /// Measure number to show while no note is highlighted (the start of the chosen section).
    var restingMeasure: Int?
    var highlightColor: Color = .accentColor
    /// Measures (MEI ids) lightly tinted as mistake hotspots (R10.6), distinct from the current-measure highlight.
    var tintedMeasures: Set<String> = []
    /// Follow the music; manual scrolling turns it off until the player taps Back to current.
    @Binding var following: Bool
    /// Called when a pinch ends, with its magnification.
    var onPinch: (Double) -> Void = { _ in }
    /// Bumped by the screen to bring the current measure back into view, e.g. after a popover that
    /// covered the score closes (a scroll requested while it was up may not have happened).
    var followRequest = 0
    /// Called with the note a tap on the score means (A25: set its finger); `nil` leaves taps alone.
    var onNoteTap: ((String) -> Void)? = nil
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var interacting = false
    @State private var pinch = 1.0
    @State private var offsetRequest: OffsetRequest?

    private var target: ScoreFollowTarget? {
        let resting = restingMeasure.map { number in
            Set(score.mei.measureNumberByID.filter { $0.value == number }.keys)
        }
        return ScoreFollowTarget.find(
            in: score.pages, measure: currentMeasureID, notes: highlighted, resting: resting ?? [])
    }

    var body: some View {
        let target = target
        GeometryReader { geometry in
            let width = geometry.size.width
            let height = geometry.size.height
            ScrollViewReader { proxy in
                ScrollView(.vertical) {
                    VStack(spacing: Self.pageSpacing) {
                        ForEach(Array(score.pages.enumerated()), id: \.offset) { index, page in
                            let follow = target?.page == index ? target?.follow : nil
                            ZStack(alignment: .topLeading) {
                                // Each page gets only its own marks, so a new highlight redraws the pages it
                                // is on, not every page of a long score (the demo of a dense piece updates it
                                // many times a second).
                                PageCanvas(
                                    page: page,
                                    width: width,
                                    highlighted: highlighted.filter { page.noteBounds[$0] != nil },
                                    matched: matched.filter { page.noteBounds[$0] != nil },
                                    follow: follow,
                                    measureNumber: follow?.measureIDs.first.flatMap {
                                        score.mei.measureNumberByID[$0]
                                    },
                                    pageNumber: index + 1,
                                    following: following,
                                    highlightColor: highlightColor,
                                    tintedMeasures: tintedMeasures.filter { page.measureBounds[$0] != nil },
                                    onNoteTap: onNoteTap.map { tap in
                                        (accepts: { score.fingering?.note(id: $0) != nil }, tap: tap)
                                    },
                                    takesTaps: onNoteTap != nil
                                )
                                .equatable()
                                if let follow {
                                    FollowRegion(page: page, follow: follow, width: width, visibleHeight: height)
                                }
                            }
                            .id("page-\(index)")
                        }
                    }
                }
                .modifier(OffsetScroller(request: offsetRequest))
                .scaleEffect(pinch, anchor: .top)
                .accessibilityIdentifier("scoreScroll")
                .onManualScroll { isInteracting in
                    interacting = isInteracting
                    if isInteracting { following = false }
                }
                .simultaneousGesture(
                    MagnifyGesture()
                        .onChanged { pinch = min(2, max(0.5, $0.magnification)) }
                        .onEnded { value in
                            pinch = 1
                            onPinch(value.magnification)
                        }
                )
                .onAppear { if following, target != nil { scrollToFollow(proxy, width: width, height: height) } }
                // The page, the view size and the layout are part of the key: the same rectangle on
                // another page, or after a rotation, resize or zoom, is somewhere else.
                .onChange(of: FollowKey(target: target, width: width, height: height)) { _, key in
                    guard following, key.target != nil else { return }
                    scrollToFollow(proxy, width: width, height: height)
                }
                // A new layout (zoom, rotation) keeps the current measure in view even while not
                // following, unless the player is scrolling right now.
                .onChange(of: score.layoutWidth) { _, _ in
                    guard target != nil, !interacting else { return }
                    scrollToFollow(proxy, width: width, height: height, always: true)
                }
                .onChange(of: followRequest) { _, _ in
                    guard target != nil else { return }
                    following = true
                    scrollToFollow(proxy, width: width, height: height)
                }
                .onChange(of: following) { _, isFollowing in
                    guard isFollowing, target != nil else { return }
                    scrollToFollow(proxy, width: width, height: height)
                }
                .overlay(alignment: .bottomTrailing) {
                    if !following, target != nil {
                        Button {
                            following = true
                        } label: {
                            Label("Back to current", systemImage: "arrow.down.to.line")
                        }
                        .buttonStyle(.borderedProminent)
                        .padding(12)
                        .accessibilityIdentifier("followButton")
                    }
                }
            }
        }
    }

    /// Scrolls after the update that moved the anchor has been laid out, unless the player has
    /// scrolled away (or, for `always`, is scrolling) in the meantime.
    /// Scrolls again once the animation has ended, in case the first scroll ran before the moved
    /// anchor was laid out.
    /// Where possible (iOS 18, macOS 15) this scrolls to the computed content offset rather than to
    /// the anchor, which did not move a tall single page reliably.
    private func scrollToFollow(_ proxy: ScrollViewProxy, width: Double, height: Double, always: Bool = false) {
        Task { @MainActor in
            guard always ? !interacting : following else { return }
            scroll(proxy, width: width, height: height, animated: true)
            try? await Task.sleep(for: .milliseconds(400))
            guard always ? !interacting : following else { return }
            scroll(proxy, width: width, height: height, animated: false)
        }
    }

    /// With Reduce Motion the score jumps rather than glides.
    private func scroll(_ proxy: ScrollViewProxy, width: Double, height: Double, animated requested: Bool) {
        let animated = requested && !reduceMotion
        if #available(iOS 18.0, macOS 15.0, *), let y = followOffset(width: width, height: height) {
            offsetRequest = OffsetRequest(sequence: (offsetRequest?.sequence ?? 0) + 1, y: y, animated: animated)
        } else if animated {
            withAnimation(.easeInOut(duration: 0.3)) { proxy.scrollTo(FollowAnchor.id, anchor: .top) }
        } else {
            proxy.scrollTo(FollowAnchor.id, anchor: .top)
        }
    }

    /// The content offset that puts the current system at the top of the view: the pages above it
    /// (with the stack spacing) plus its place on its page.
    private func followOffset(width: Double, height: Double) -> Double? {
        guard let target, score.pages.indices.contains(target.page) else { return nil }
        var y = 0.0
        for page in score.pages[..<target.page] {
            y += pageHeight(page, width: width) + Self.pageSpacing
        }
        let page = score.pages[target.page]
        let scale = page.viewBox.width > 0 ? width / page.viewBox.width : 1
        let top = FollowViewport.top(
            for: target.follow, scale: scale, pageHeight: pageHeight(page, width: width), visibleHeight: height)
        let offset = y + top
        return offset.isFinite ? offset : nil
    }

    private func pageHeight(_ page: ScorePage, width: Double) -> Double {
        page.viewBox.width > 0 ? page.viewBox.height * width / page.viewBox.width : page.viewBox.height
    }

    static let pageSpacing = 12.0
}

/// A still picture of a score's first systems (the piece detail), scaled to the width it is given: no
/// cursor, scrolling or gestures.
struct ScorePreview: View {
    let score: LoadedScore
    /// How many systems to show from the top of the first page.
    var systems = 2
    /// Measures (MEI ids) lightly tinted as mistake hotspots (R10.6).
    var tintedMeasures: Set<String> = []

    var body: some View {
        if let page = score.pages.first, page.viewBox.width > 0 {
            // A little below the last shown system, so its lowest notes are not cut.
            let bottom = page.systems.prefix(systems).map(\.maxY).max().map { $0 + 20 } ?? page.viewBox.height
            let height = max(1, min(page.viewBox.height, bottom))
            GeometryReader { geometry in
                let width = geometry.size.width
                PageCanvas(
                    page: page, width: width, highlighted: [], matched: [], follow: nil, measureNumber: nil,
                    pageNumber: 1, following: false, highlightColor: .accentColor, tintedMeasures: tintedMeasures
                )
                .frame(width: width, height: geometry.size.height, alignment: .top)
                .clipped()
            }
            .aspectRatio(page.viewBox.width / height, contentMode: .fit)
            .accessibilityElement()
            .accessibilityLabel(Text("Score preview"))
            .accessibilityIdentifier("scorePreview")
        }
    }
}

private struct OffsetRequest: Equatable {
    /// A new request scrolls even to the same offset.
    let sequence: Int
    let y: Double
    let animated: Bool
}

/// Scrolls to `request` (a content offset), keeping the scroll position for the player otherwise.
private struct OffsetScroller: ViewModifier {
    let request: OffsetRequest?

    func body(content: Content) -> some View {
        if #available(iOS 18.0, macOS 15.0, *) {
            content.modifier(PositionScroller(request: request))
        } else {
            content
        }
    }
}

@available(iOS 18.0, macOS 15.0, *)
private struct PositionScroller: ViewModifier {
    let request: OffsetRequest?
    @State private var position = ScrollPosition(edge: .top)

    func body(content: Content) -> some View {
        content
            .scrollPosition($position)
            .onChange(of: request) { _, request in
                guard let request else { return }
                if request.animated {
                    withAnimation(.easeInOut(duration: 0.3)) { position.scrollTo(y: request.y) }
                } else {
                    position.scrollTo(y: request.y)
                }
            }
    }
}

private struct FollowKey: Equatable {
    let target: ScoreFollowTarget?
    let width: Double
    let height: Double
}

private enum FollowAnchor {
    static let id = "follow"
}

/// Where following scrolls to (the top of the current system, less a margin; see `FollowViewport`),
/// laid out as a real child of the page so scrollTo finds its position.
private struct FollowRegion: View {
    let page: ScorePage
    let follow: ScoreFollow
    let width: Double
    let visibleHeight: Double

    var body: some View {
        let scale = page.viewBox.width > 0 ? width / page.viewBox.width : 1
        let top = FollowViewport.top(
            for: follow, scale: scale, pageHeight: page.viewBox.height * scale, visibleHeight: visibleHeight)
        // Padding, not offset: scrollTo uses the laid-out frame.
        Color.clear.frame(width: width, height: 1).id(FollowAnchor.id)
            .padding(.top, top.isFinite ? top : 0)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

extension View {
    /// Calls `action(true)` when the player starts dragging the scroll view (not when it scrolls
    /// programmatically) and `action(false)` when they let go.
    fileprivate func onManualScroll(_ action: @escaping (Bool) -> Void) -> some View {
        modifier(ManualScroll(action: action))
    }
}

private struct ManualScroll: ViewModifier {
    let action: (Bool) -> Void

    func body(content: Content) -> some View {
        if #available(iOS 18.0, macOS 15.0, *) {
            content.onScrollPhaseChange { old, phase in
                if phase == .interacting {
                    action(true)
                } else if old == .interacting {
                    action(false)
                }
            }
        } else {
            content.simultaneousGesture(
                DragGesture(minimumDistance: 12).onChanged { _ in action(true) }.onEnded { _ in action(false) })
        }
    }
}

private struct PageCanvas: View, Equatable {
    /// Equal when everything drawn is: the tap action reads the current score when it runs, so only whether
    /// notes take a tap counts.
    nonisolated static func == (a: PageCanvas, b: PageCanvas) -> Bool {
        a.page.id == b.page.id && a.width == b.width && a.highlighted == b.highlighted && a.matched == b.matched
            && a.follow == b.follow && a.measureNumber == b.measureNumber && a.pageNumber == b.pageNumber
            && a.following == b.following && a.highlightColor == b.highlightColor
            && a.tintedMeasures == b.tintedMeasures && a.takesTaps == b.takesTaps
    }

    let page: ScorePage
    let width: Double
    let highlighted: Set<String>
    let matched: Set<String>
    /// The current measure when it is on this page.
    let follow: ScoreFollow?
    let measureNumber: Int?
    let pageNumber: Int
    let following: Bool
    let highlightColor: Color
    /// Hotspot measures (MEI ids) to tint where they are on this page.
    var tintedMeasures: Set<String> = []
    /// Notes that take a tap, and what a tap on one does.
    var onNoteTap: (accepts: (String) -> Bool, tap: (String) -> Void)? = nil
    /// Whether `onNoteTap` is set, for `==`.
    var takesTaps = false

    /// The hotspot tint (R10.6): light, and another colour than the current-measure highlight.
    static let hotspotColor = Color.orange

    private var scale: Double { page.viewBox.width > 0 ? width / page.viewBox.width : 1 }

    /// The boxes of this page's tinted measures, every occurrence on the page.
    private var tintedBoxes: [Rect] {
        tintedMeasures.isEmpty ? [] : tintedMeasures.compactMap { page.measureBounds[$0] }
    }

    var body: some View {
        let height = page.viewBox.height * scale
        // The page is drawn once; only the coloured notes are drawn again over it when the highlight moves, so
        // a fast demo does not redraw thousands of shapes for every note.
        PageInk(page: page, scale: scale)
            .equatable()
            .overlay {
                if !highlighted.isEmpty || !matched.isEmpty {
                    Canvas { context, _ in
                        context.scaleBy(x: scale, y: scale)
                        for item in page.items {
                            guard let id = item.noteID else { continue }
                            if matched.contains(id) {
                                PageInk.draw(item, in: &context, color: .green)
                            } else if highlighted.contains(id) {
                                PageInk.draw(item, in: &context, color: highlightColor)
                            }
                        }
                    }
                    .allowsHitTesting(false)
                }
            }
            .frame(width: width, height: height)
            .accessibilityHidden(true)
            .modifier(NoteTaps(page: page, scale: scale, system: follow?.system, onNoteTap: onNoteTap))
            .background(alignment: .topLeading) {
                // The current system's whole extent (everything above and below its staves), for UI tests.
                if let follow {
                    Rectangle()
                        .fill(highlightColor.opacity(0.001))
                        .frame(width: follow.system.width * scale, height: follow.system.height * scale)
                        .offset(x: follow.system.minX * scale, y: follow.system.minY * scale)
                        .accessibilityElement()
                        .accessibilityLabel("Current system")
                        .accessibilityIdentifier("currentSystem")
                }
            }
            .background(alignment: .topLeading) {
                if let follow {
                    RoundedRectangle(cornerRadius: 6)
                        .fill(highlightColor.opacity(0.07))
                        .stroke(highlightColor.opacity(0.35), lineWidth: 1)
                        .frame(width: follow.highlight.width * scale + 8, height: follow.highlight.height * scale + 8)
                        .offset(x: follow.highlight.minX * scale - 4, y: follow.highlight.minY * scale - 4)
                        .accessibilityElement()
                        .accessibilityIdentifier("currentMeasure")
                        .accessibilityLabel("\(measureNumber.map { "Measure \($0)" } ?? "Measure"), page \(pageNumber)")
                        .accessibilityValue(following ? "Following" : "Not following")
                }
            }
            .background(alignment: .topLeading) {
                ForEach(Array(tintedBoxes.enumerated()), id: \.offset) { _, box in
                    RoundedRectangle(cornerRadius: 6)
                        .fill(Self.hotspotColor.opacity(0.14))
                        .frame(width: box.width * scale + 8, height: box.height * scale + 8)
                        .offset(x: box.minX * scale - 4, y: box.minY * scale - 4)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
            .overlay(alignment: .topLeading) {
                if let cursor = cursorRect {
                    RoundedRectangle(cornerRadius: 4)
                        .fill(highlightColor.opacity(0.15))
                        .frame(width: cursor.width * scale + 12, height: cursor.height * scale + 12)
                        .offset(x: cursor.minX * scale - 6, y: cursor.minY * scale - 6)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
    }

    private var cursorRect: Rect? {
        var result: Rect?
        for id in highlighted {
            guard let bounds = page.noteBounds[id] else { continue }
            result = result.map { $0.union(bounds) } ?? bounds
        }
        return result
    }
}

/// One note reading prompt (A36), fitted into the space it is given, with its notes in `tint` when set.
struct DrillStaffView: View {
    let page: ScorePage
    var tint: Color?

    var body: some View {
        GeometryReader { geometry in
            let box = page.viewBox
            let width = CGFloat(box.width)
            let height = CGFloat(box.height)
            let scale: CGFloat =
                width > 0 && height > 0 ? min(geometry.size.width / width, geometry.size.height / height) : 1
            Canvas { context, size in
                context.translateBy(
                    x: (size.width - width * scale) / 2 - CGFloat(box.minX) * scale,
                    y: (size.height - height * scale) / 2 - CGFloat(box.minY) * scale)
                context.scaleBy(x: scale, y: scale)
                for item in page.items {
                    let color = item.noteID != nil ? (tint ?? Color.primary) : Color.primary
                    PageInk.draw(item, in: &context, color: color)
                }
            }
        }
    }
}

/// A page's notation in its plain colours. Equal for the same page and size, so it is drawn once.
private struct PageInk: View, Equatable {
    let page: ScorePage
    let scale: Double

    nonisolated static func == (a: PageInk, b: PageInk) -> Bool {
        a.page.id == b.page.id && a.scale == b.scale
    }

    var body: some View {
        Canvas { context, _ in
            context.scaleBy(x: scale, y: scale)
            for item in page.items {
                // A suggested finger is drawn lighter than the score's own or the player's.
                let suggestion = item.fingeringID.map(FingeringMEI.isSuggestion) ?? false
                Self.draw(item, in: &context, color: suggestion ? .secondary : .primary)
            }
        }
    }

    static func draw(_ item: DisplayItem, in context: inout GraphicsContext, color: Color) {
        switch item.content {
        case .shape(let elements, let fill, let strokeWidth):
            let path = Path(elements)
            if fill {
                context.fill(path, with: .color(color))
            }
            if strokeWidth > 0 {
                context.stroke(path, with: .color(color), lineWidth: strokeWidth)
            }
        case .text(let string, let position, let fontSize, let anchor, let italic, let bold):
            var font = Font.system(size: fontSize, design: .serif)
            if italic { font = font.italic() }
            if bold { font = font.bold() }
            let unit: UnitPoint =
                switch anchor {
                case .start: .bottomLeading
                case .middle: .bottom
                case .end: .bottomTrailing
                }
            context.draw(
                Text(string).font(font).foregroundStyle(color), at: CGPoint(x: position.x, y: position.y), anchor: unit)
        }
    }
}

/// Taps on a page's notes and finger numbers (A25), and an accessibility element on each finger number of the
/// current system: the fingers for what is played now, without thousands of elements on a long score.
private struct NoteTaps: ViewModifier {
    let page: ScorePage
    let scale: Double
    /// The current system's extent when it is on this page.
    let system: Rect?
    let onNoteTap: (accepts: (String) -> Bool, tap: (String) -> Void)?

    func body(content: Content) -> some View {
        if let onNoteTap {
            content
                .contentShape(Rectangle())
                .onTapGesture(coordinateSpace: .local) { location in
                    let point = Point(location.x / scale, location.y / scale)
                    if let id = page.fingerTarget(at: point, slop: 12 / scale, accepts: onNoteTap.accepts) {
                        onNoteTap.tap(id)
                    }
                }
                .overlay(alignment: .topLeading) {
                    FingerElements(spots: system.map { page.fingerings(in: $0) } ?? [], scale: scale)
                        .equatable()
                }
        } else {
            content
        }
    }
}

/// An invisible accessibility element over each finger number ("Finger 3"). It is score text, not one of the
/// screen's controls; taps go through to the page, which opens the note's fingers.
private struct FingerElements: View, Equatable {
    let spots: [FingerSpot]
    let scale: Double

    nonisolated static func == (a: FingerElements, b: FingerElements) -> Bool {
        a.spots == b.spots && a.scale == b.scale
    }

    var body: some View {
        ZStack(alignment: .topLeading) {
            ForEach(Array(spots.enumerated()), id: \.offset) { _, spot in
                if FingeringMEI.noteID(ofFingering: spot.id) != nil {
                    // Nearly clear rather than clear, so the element is kept.
                    Rectangle()
                        .fill(Color.primary.opacity(0.001))
                        .frame(width: max(spot.box.width * scale, 1), height: max(spot.box.height * scale, 1))
                        .offset(x: spot.box.minX * scale, y: spot.box.minY * scale)
                        .accessibilityElement()
                        .accessibilityLabel("Finger \(spot.text)")
                        .accessibilityValue(FingeringMEI.isSuggestion(spot.id) ? "Suggested" : "")
                        .accessibilityIdentifier("finger")
                        .accessibilityAddTraits(.isStaticText)
                }
            }
        }
        .allowsHitTesting(false)
    }
}

extension Path {
    init(_ elements: [PathElement]) {
        self.init()
        for element in elements {
            switch element {
            case .move(let p): move(to: CGPoint(x: p.x, y: p.y))
            case .line(let p): addLine(to: CGPoint(x: p.x, y: p.y))
            case .quad(let p, let c): addQuadCurve(to: CGPoint(x: p.x, y: p.y), control: CGPoint(x: c.x, y: c.y))
            case .cubic(let p, let c1, let c2):
                addCurve(
                    to: CGPoint(x: p.x, y: p.y), control1: CGPoint(x: c1.x, y: c1.y),
                    control2: CGPoint(x: c2.x, y: c2.y))
            case .close: closeSubpath()
            }
        }
    }
}
