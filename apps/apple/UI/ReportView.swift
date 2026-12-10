import Practice
import SwiftUI

/// Wrong-note report (R5): totals, passes, wrong notes and the measures with most errors.
struct ReportView: View {
    let report: PracticeReport
    /// How these stars compare with the profile's best for the piece (R9); `nil` when nothing was saved.
    var best: ReportBest?
    let completion: ReportCompletion
    @Environment(\.dismiss) private var dismiss
    /// An action was taken: the sheet is going, so a second tap does nothing.
    @State private var finished = false

    var body: some View {
        NavigationStack {
            List {
                ReportSummarySection(
                    stars: Stars.of(report), best: best, elapsedMs: report.elapsedMs, accuracy: report.accuracy)
                ReportTakeSection(actions: completion.take) { action in finish(action) }
                MostMistakesSection(focus: completion.focus) { target in finish { completion.practise(target) } }
                SwiftUI.Section("Details") {
                    LabeledContent("Events completed", value: "\(report.completedEvents)")
                    LabeledContent("Right first time", value: "\(report.firstTryEvents)")
                    LabeledContent("Wrong notes", value: "\(report.wrongNoteCount)")
                    LabeledContent("Clean passes in a row", value: "\(report.streak)")
                    if report.goalReached {
                        Label("Goal reached", systemImage: "checkmark.seal.fill").foregroundStyle(.green)
                    }
                }
                if !report.passes.isEmpty {
                    SwiftUI.Section("Passes") {
                        ForEach(Array(report.passes.enumerated()), id: \.offset) { index, pass in
                            LabeledContent("Pass \(index + 1)") {
                                if pass.clean {
                                    Label("Clean", systemImage: "checkmark").foregroundStyle(.green)
                                } else {
                                    Text("\(pass.wrongNotes) wrong")
                                }
                            }
                        }
                    }
                }
                if !report.measureErrors.isEmpty {
                    SwiftUI.Section("Errors by measure") {
                        ForEach(report.measureErrors.sorted { $0.errors > $1.errors }, id: \.measure) { item in
                            LabeledContent("Measure \(item.measure)", value: "\(item.errors)")
                        }
                    }
                }
                if !report.wrongNotes.isEmpty {
                    SwiftUI.Section("Wrong notes") {
                        ForEach(Array(report.wrongNotes.enumerated()), id: \.offset) { _, note in
                            VStack(alignment: .leading) {
                                Text(
                                    "Measure \(note.measure), beat \(note.beat.formatted(.number.precision(.fractionLength(0...2))))"
                                )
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
            .navigationTitle("Practice report")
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
}
