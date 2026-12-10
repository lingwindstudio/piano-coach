import Practice
import SwiftUI

/// Tempo-mode report (R6): totals, timing stats, each event's grade and the wrong notes. A tempo-ladder session
/// (R11) covers its finished passes together and says how far up the ladder it got.
struct TempoReportView: View {
    let report: TempoReport
    /// "Reached 68 % of 75 %" for a tempo-ladder session (R11.7), else `nil`.
    var ladderSummary: String?
    /// How these stars compare with the profile's best for the piece (R9); `nil` when nothing was saved.
    var best: ReportBest?
    let completion: ReportCompletion
    @Environment(\.dismiss) private var dismiss
    /// An action was taken: the sheet is going, so a second tap does nothing.
    @State private var finished = false

    var body: some View {
        NavigationStack {
            List {
                if let ladderSummary {
                    SwiftUI.Section {
                        Text(ladderSummary)
                            .font(.headline)
                            .accessibilityIdentifier("ladderSummary")
                    }
                }
                ReportSummarySection(
                    stars: Stars.of(report), best: best, elapsedMs: Int64(report.elapsedMs),
                    accuracy: report.accuracy)
                ReportTakeSection(actions: completion.take) { action in finish(action) }
                MostMistakesSection(focus: completion.focus) { target in finish { completion.practise(target) } }
                SwiftUI.Section("Details") {
                    LabeledContent("Events played", value: "\(report.completedEvents) of \(report.totalEvents)")
                    LabeledContent("Right first time", value: "\(report.firstTryEvents)")
                    LabeledContent("Wrong notes", value: "\(report.wrongNoteCount)")
                }
                SwiftUI.Section("Timing") {
                    LabeledContent("On time", value: "\(report.timing.onTime)")
                    LabeledContent("Early", value: "\(report.timing.early)")
                    LabeledContent("Late", value: "\(report.timing.late)")
                    LabeledContent("Missed", value: "\(report.timing.missed)")
                    LabeledContent("Average offset", value: Self.ms(report.timing.meanOffsetMs, signed: true))
                    LabeledContent("Average distance from the beat", value: Self.ms(report.timing.meanAbsOffsetMs))
                }
                .accessibilityIdentifier("tempoTiming")
                if !report.measureErrors.isEmpty {
                    SwiftUI.Section("Errors by measure") {
                        ForEach(report.measureErrors.sorted { $0.errors > $1.errors }, id: \.measure) { item in
                            LabeledContent("Measure \(item.measure)", value: "\(item.errors)")
                        }
                    }
                }
                let notOnTime = report.grades.filter { $0.grade != .onTime }
                if !notOnTime.isEmpty {
                    SwiftUI.Section("Not on time") {
                        // A ladder's passes each grade the same events, so the position identifies a row.
                        ForEach(Array(notOnTime.enumerated()), id: \.offset) { _, grade in
                            LabeledContent("Measure \(grade.measure), beat \(Self.beat(grade.beat))") {
                                Text(TempoGradeLabel.text(grade.grade, offsetMs: grade.offsetMs))
                            }
                        }
                    }
                }
                if !report.wrongNotes.isEmpty {
                    SwiftUI.Section("Wrong notes") {
                        ForEach(Array(report.wrongNotes.enumerated()), id: \.offset) { _, note in
                            VStack(alignment: .leading) {
                                Text("Measure \(note.measure), beat \(Self.beat(note.beat))")
                                Text(
                                    "Played \(KeyboardView.name(of: note.played)), expected \(note.expected.map(KeyboardView.name(of:)).joined(separator: " "))"
                                )
                                .font(.callout)
                                .foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Tempo report")
            .toolbar {
                ReportToolbar(back: { finish(completion.back) }, again: { finish(completion.again) })
            }
        }
        .interactiveDismissDisabled()
    }

    private func finish(_ action: () -> Void) {
        guard !finished else { return }
        finished = true
        dismiss()
        action()
    }

    private static func beat(_ beat: Double) -> String {
        beat.formatted(.number.precision(.fractionLength(0...2)))
    }

    nonisolated static func ms(_ value: Double, signed: Bool = false) -> String {
        let number = Int(value.rounded())
        return signed && number > 0 ? "+\(number) ms" : "\(number) ms"
    }
}

enum TempoGradeLabel {
    static func text(_ grade: TempoSession.Grade, offsetMs: Double?) -> String {
        let offset = offsetMs.map { " (\(TempoReportView.ms($0, signed: true)))" } ?? ""
        switch grade {
        case .onTime: return String(localized: "On time\(offset)")
        case .early: return String(localized: "Early\(offset)")
        case .late: return String(localized: "Late\(offset)")
        case .missed: return String(localized: "Missed")
        }
    }
}
