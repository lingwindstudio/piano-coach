import PlaybackCore
import SwiftUI

/// Piano problems that outlast what is playing: notes that may still be sounding, and all notes off
/// that could not be sent. Each stays until all notes off reaches that piano (R7).
struct PianoWarnings: View {
    let health: OutputHealth
    /// Adds the identifiers UI tests look for (one copy on screen).
    var identified = true

    var body: some View {
        ForEach(health.unreleased, id: \.id) { unreleased in
            if let pedal = health.pedalFailures.first(where: { $0.piano.id == unreleased.id }) {
                warning(
                    String(
                        localized:
                            "Notes may still be sounding on \(unreleased.name): the pedal could not be lifted: \(pedal.error)"
                    ),
                    id: "releaseWarning")
            } else {
                warning(
                    String(
                        localized:
                            "Notes may still be sounding on \(unreleased.name): all notes off could not be sent."),
                    id: "releaseWarning")
            }
        }
        ForEach(cleanupOnly, id: \.piano.id) { failure in
            warning(
                String(localized: "All notes off could not be sent to \(failure.piano.name): \(failure.error)"),
                id: "cleanupWarning")
        }
    }

    /// A piano already listed as maybe sounding needs no second line.
    private var cleanupOnly: [OutputHealth.CleanupFailure] {
        health.cleanupFailures.filter { failure in !health.unreleased.contains { $0.id == failure.piano.id } }
    }

    private func warning(_ text: String, id: String) -> some View {
        Label(text, systemImage: "exclamationmark.triangle")
            .labelStyle(.titleAndIcon)
            .foregroundStyle(.orange)
            .font(.callout)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier(identified ? id : "")
    }
}
