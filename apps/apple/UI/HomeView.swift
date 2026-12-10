import Practice
import SwiftUI

/// Home (docs/ux.md Navigation): continue the last piece in one tap, today's practice time against the daily
/// goal, and the other recent pieces.
struct HomeView: View {
    let profile: Profile
    @Environment(HistoryModel.self) private var history
    @Environment(ScoreLibrary.self) private var library
    @Environment(AppNavigation.self) private var navigation
    @Environment(DrillSetsStore.self) private var drills
    @Environment(ProfileModel.self) private var profiles

    /// The last piece plus this many more.
    private static let recentCount = 4

    var body: some View {
        let recent = recentPieces
        List {
            if let last = recent.first {
                SwiftUI.Section("Continue") {
                    ContinueRow(file: last, best: Stars.best(in: history.entries, scoreId: last.id)) {
                        navigation.practise(last)
                    }
                }
            } else if history.book.state != .loading {
                SwiftUI.Section {
                    Text("Pick a piece in the Library to start.")
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("homeEmpty")
                    Button("Open Library", systemImage: AppSection.library.systemImage) {
                        navigation.show(.library)
                    }
                }
            }
            SwiftUI.Section("Today") {
                TodayProgress(
                    practisedMs: PracticeDays.practisedMs(history.entries, on: .now, calendar: .current),
                    goalMinutes: profile.dailyGoalMinutes)
            }
            SwiftUI.Section("Note reading") {
                DrillCard(kind: .notes, last: drills.sets(profileId: profile.id).first) {
                    navigation.showDrill = true
                }
            }
            SwiftUI.Section("Finding keys") {
                DrillCard(kind: .keys, last: profiles.keyDrills.sets(profileId: profile.id).first) {
                    navigation.showKeyDrill = true
                }
            }
            if recent.count > 1 {
                SwiftUI.Section("Recent") {
                    ForEach(recent.dropFirst()) { file in
                        NavigationLink(value: PieceRoute.detail(file)) {
                            LibraryRow(file: file, best: Stars.best(in: history.entries, scoreId: file.id))
                        }
                    }
                }
            }
        }
        .navigationTitle("Home")
        .modifier(TopLevelToolbar())
    }

    /// The most recently practised pieces that are still in the library, newest first.
    private var recentPieces: [ScoreFile] {
        let files = Dictionary(
            (library.bundled + library.privatePieces + library.imported).map { ($0.id, $0) },
            uniquingKeysWith: { first, _ in first })
        return HomeSummary.recentScoreIds(history.entries, limit: Self.recentCount + 1) { files[$0] != nil }
            .compactMap { files[$0] }
    }
}

/// The last piece, opened in one tap.
private struct ContinueRow: View {
    let file: ScoreFile
    let best: Int
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                LevelBadge(level: file.piece?.level, size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text(file.title)
                        .font(.headline)
                        .foregroundStyle(.primary)
                    if let other = file.otherTitle {
                        Text(other).font(.subheadline).foregroundStyle(.secondary)
                    }
                    if best > 0 {
                        StarsView(count: best, size: 11)
                    }
                }
                Spacer(minLength: 8)
                Label("Continue", systemImage: "play.fill")
                    .labelStyle(.titleAndIcon)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 14)
                    .frame(minHeight: 36)
                    .background(Style.accent, in: Capsule())
            }
            .padding(.vertical, 6)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("Continue \(file.title)"))
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("continuePiece")
    }
}

/// "12 min of 20 min today" with a bar.
private struct TodayProgress: View {
    let practisedMs: Int64
    let goalMinutes: Int

    var body: some View {
        let minutes = HomeSummary.minutes(practisedMs)
        let progress = HomeSummary.goalProgress(practisedMs: practisedMs, goalMinutes: goalMinutes)
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("\(minutes) min")
                    .font(.title2.weight(.semibold))
                    .monospacedDigit()
                Text("of \(goalMinutes) min today")
                    .foregroundStyle(.secondary)
                Spacer(minLength: 0)
                if progress >= 1 {
                    Label("Goal reached", systemImage: "checkmark.circle.fill")
                        .labelStyle(.titleAndIcon)
                        .font(.subheadline)
                        .foregroundStyle(Style.accent)
                }
            }
            ProgressView(value: progress)
                .tint(Style.accent)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("todayProgress")
    }
}

/// The note reading (A36) or finding keys (A37) drill: the last set in one line, and a new one in one tap.
private struct DrillCard: View {
    let kind: DrillKind
    let last: DrillRecord?
    let start: () -> Void

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: kind == .notes ? "music.note" : "pianokeys")
                .font(.title2)
                .foregroundStyle(Style.accent)
                .frame(width: 40, height: 40)
                .background(Style.accent.opacity(0.15), in: RoundedRectangle(cornerRadius: 8))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(kind == .notes ? "Note reading" : "Finding keys").font(.headline)
                Text(last?.summaryLine(kind) ?? Self.blurb(kind))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier(kind == .notes ? "drillLast" : "keysLast")
            }
            Spacer(minLength: 8)
            Button("Start a set", action: start)
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier(kind == .notes ? "drillStart" : "keysStart")
        }
        .padding(.vertical, 6)
    }

    private static func blurb(_ kind: DrillKind) -> String {
        kind == .notes
            ? String(localized: "One minute of notes to read and play.")
            : String(localized: "One minute of keys to find by name.")
    }
}
