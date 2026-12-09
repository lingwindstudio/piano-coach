import Practice
import SwiftUI

/// Finished practice sessions, newest first (R4.4): delete one by swiping, or clear all.
struct HistoryView: View {
    @Environment(HistoryModel.self) private var history
    @Environment(ProfileModel.self) private var profiles
    @Environment(DrillSetsStore.self) private var drills
    @State private var confirmClear = false

    var body: some View {
        let sets = drills.sets(profileId: profiles.current?.id)
        let keySets = profiles.keyDrills.sets(profileId: profiles.current?.id)
        List {
            Section {
                ForEach(history.entries) { entry in
                    HistoryRow(entry: entry)
                }
                .onDelete { offsets in
                    for id in offsets.map({ history.entries[$0].id }) {
                        history.delete(id: id)
                    }
                }
            } header: {
                // Only the current profile's sessions are ever listed (D11).
                if let profile = profiles.current, !history.entries.isEmpty {
                    Text("\(profile.nickname)'s sessions")
                        .textCase(nil)
                        .accessibilityIdentifier("historyProfile")
                }
            } footer: {
                if !history.entries.isEmpty {
                    Text("Kept on this device only. Never uploaded, synced or backed up.")
                }
            }
            if !sets.isEmpty {
                Section("Note reading") {
                    ForEach(sets, id: \.finishedAtMs) { set in
                        DrillRow(kind: .notes, record: set)
                    }
                }
            }
            if !keySets.isEmpty {
                Section("Finding keys") {
                    ForEach(keySets, id: \.finishedAtMs) { set in
                        DrillRow(kind: .keys, record: set)
                    }
                }
            }
        }
        .overlay {
            if history.entries.isEmpty && sets.isEmpty && keySets.isEmpty {
                ContentUnavailableView(
                    "No sessions yet", systemImage: "clock",
                    description: Text("Finished practice sessions appear here. They stay on this device."))
            }
        }
        .navigationTitle("History")
        .modifier(TopLevelToolbar())
        .toolbar {
            ToolbarItem(placement: .secondaryAction) {
                Button("Clear All", role: .destructive) { confirmClear = true }
                    .disabled(history.entries.isEmpty)
            }
        }
        .confirmationDialog(
            "Delete all of \(profiles.current?.nickname ?? "")'s practice history?", isPresented: $confirmClear,
            titleVisibility: .visible
        ) {
            Button("Delete All", role: .destructive, action: history.clearAll)
        } message: {
            Text("Other profiles' history is kept.")
        }
        .alert(
            "Practice history",
            isPresented: Binding(get: { history.error != nil }, set: { if !$0 { history.error = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(history.error ?? "")
        }
    }
}

private struct HistoryRow: View {
    let entry: HistoryEntry

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline) {
                Text(entry.scoreTitle).font(.headline)
                StarsView(count: Stars.of(entry), size: 11)
                Spacer()
                Text(Date(timeIntervalSince1970: Double(entry.finishedAtMs) / 1000), format: .dateTime)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Text("\(mode) · \(hands) · \(section) · \(duration)")
                .font(.subheadline)
                .foregroundStyle(.secondary)
            Text(results).font(.subheadline)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("historyEntry")
    }

    private var mode: String {
        switch entry.mode {
        case .wait:
            if entry.chunks != nil {
                String(localized: "Wait mode in chunks")
            } else if entry.handsInTurn != nil {
                String(localized: "Wait mode, hands in turn")
            } else {
                String(localized: "Wait mode")
            }
        case .tempo:
            if let ladder = entry.ladder {
                String(localized: "Tempo ladder to \(ladder.target)%")
            } else {
                String(localized: "In tempo \(entry.tempoPercent ?? 100)%")
            }
        }
    }

    private var hands: String {
        switch entry.hands {
        case .both: String(localized: "Both hands")
        case .right: String(localized: "Right hand")
        case .left: String(localized: "Left hand")
        }
    }

    private var section: String {
        guard let section = entry.section else { return String(localized: "Whole piece") }
        return section.title
    }

    private var duration: String {
        ClockText.of(ms: entry.durationMs)
    }

    private var results: String {
        let accuracy = entry.accuracy.formatted(.percent.precision(.fractionLength(0)))
        let wrong = String(localized: "\(entry.wrongNotes) wrong")
        switch entry.mode {
        case .wait:
            let outcome =
                entry.goalReached == true
                ? String(localized: "Goal reached")
                : (entry.passes ?? 0) >= PracticeSession.passLimit
                    ? String(localized: "Pass limit reached") : String(localized: "Ended early")
            let passes = String(localized: "\(entry.cleanPasses ?? 0) of \(entry.passes ?? 0) passes clean")
            return [outcome, passes, String(localized: "\(accuracy) right first time"), wrong].joined(separator: " · ")
        case .tempo:
            let t = entry.timing
            let played = String(localized: "\(entry.completedEvents) of \(entry.totalEvents) played")
            let timing = String(
                localized:
                    "On time \(t?.onTime ?? 0) · Early \(t?.early ?? 0) · Late \(t?.late ?? 0) · Missed \(t?.missed ?? 0)"
            )
            guard let ladder = entry.ladder else { return [played, timing, wrong].joined(separator: " · ") }
            let passes = ladder.steps.reduce(0) { $0 + $1.passes }
            return [ladder.summary, String(localized: "\(passes) passes"), played, timing, wrong]
                .joined(separator: " · ")
        }
    }
}

/// A note reading (A36) or finding keys (A37) set: when, how many and how well, and the level it ended on.
private struct DrillRow: View {
    let kind: DrillKind
    let record: DrillRecord

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline) {
                Text(kind == .notes ? "Note reading" : "Finding keys").font(.headline)
                Spacer()
                Text(Date(timeIntervalSince1970: Double(record.finishedAtMs) / 1000), format: .dateTime)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Text("\(record.answered) answered · \(record.summaryLine(kind))")
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(kind == .notes ? "drillEntry" : "keysEntry")
    }
}
