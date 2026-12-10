import CoreTransferable
import Practice
import SwiftUI
import UniformTypeIdentifiers

/// The piece detail's Takes list (P17, docs/ux.md "Record and compare"): newest first, kept takes marked ★, each with
/// Play, Compare, Keep, Export and Delete. Takes that can't be read show why, never an empty list.
struct TakesSection: View {
    let file: ScoreFile

    @Environment(ProfileModel.self) private var profiles
    @Environment(AppNavigation.self) private var navigation
    @State private var pendingDelete: Take?
    /// UI tests (`-uiTestExportTakes YES`) export to a temporary file and show its name instead of the share sheet.
    @State private var exportedName: String?

    var body: some View {
        let store = profiles.takes
        let profileId = profiles.current?.id
        SwiftUI.Section {
            if store.isUnreadable(profileId: profileId, scoreId: file.id) {
                Label("Your takes of this piece can't be read right now.", systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("takesUnreadable")
                Button("Try again") { Task { await load() } }
            } else if let takes = store.takes(profileId: profileId, scoreId: file.id) {
                if takes.isEmpty {
                    Text("Your passes will appear here.")
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("takesEmpty")
                }
                ForEach(takes) { take in
                    row(take)
                }
            } else if profileId != nil {
                ProgressView()
            }
            if let exportedName {
                Text(exportedName)
                    .font(.caption)
                    .accessibilityIdentifier("takeExported")
            }
        } header: {
            Text("Takes")
        }
        .task(id: profileId) { await load() }
        .confirmationDialog(
            "Delete this take?",
            isPresented: Binding(get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } }),
            titleVisibility: .visible,
            presenting: pendingDelete
        ) { take in
            Button("Delete", role: .destructive) {
                guard let profileId = profiles.current?.id else { return }
                profiles.takes.delete(take, profileId: profileId)
            }
            .accessibilityIdentifier("takeDeleteConfirm")
            Button("Cancel", role: .cancel) {}
        }
    }

    private func load() async {
        guard let profileId = profiles.current?.id else { return }
        await profiles.takes.load(profileId: profileId, scoreId: file.id)
    }

    private func row(_ take: Take) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                if take.kept {
                    Image(systemName: "star.fill")
                        .foregroundStyle(.yellow)
                        .accessibilityLabel("Kept")
                }
                Text(
                    Date(timeIntervalSince1970: Double(take.recordedAtMs) / 1000).formatted(
                        date: .abbreviated, time: .shortened)
                )
                .font(.headline)
            }
            Text(TakeText.details(take))
                .font(.subheadline)
                .foregroundStyle(.secondary)
            HStack(spacing: 4) {
                iconButton("Play", "play.fill", "takePlay") { open(take, compare: false) }
                iconButton("Compare", "rectangle.split.2x1", "takeCompare") { open(take, compare: true) }
                iconButton(take.kept ? "Kept" : "Keep", take.kept ? "star.fill" : "star", "takeKeep") {
                    guard let profileId = profiles.current?.id else { return }
                    profiles.takes.setKept(!take.kept, take: take, profileId: profileId)
                }
                exportButton(take)
                Spacer(minLength: 0)
                iconButton("Delete", "trash", "takeDelete") { pendingDelete = take }
                    .foregroundStyle(.red)
            }
            .buttonStyle(.borderless)
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(take.kept ? "takeRowKept" : "takeRow")
    }

    private func iconButton(
        _ title: LocalizedStringKey, _ systemImage: String, _ identifier: String, action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .labelStyle(.iconOnly)
                .frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityIdentifier(identifier)
    }

    @ViewBuilder
    private func exportButton(_ take: Take) -> some View {
        let name = TakeMidiFile.fileName(pieceTitle: file.title, recordedAtMs: take.recordedAtMs)
        if UserDefaults.standard.bool(forKey: "uiTestExportTakes") {
            iconButton("Export", "square.and.arrow.up", "takeExport") {
                let url = FileManager.default.temporaryDirectory.appending(path: name)
                exportedName = (try? TakeMidiFile.write(take).write(to: url)) != nil ? name : nil
            }
        } else {
            ShareLink(item: TakeExport(take: take, name: name), preview: SharePreview(name)) {
                Label("Export", systemImage: "square.and.arrow.up")
                    .labelStyle(.iconOnly)
                    .frame(minWidth: 44, minHeight: 44)
            }
            .accessibilityIdentifier("takeExport")
        }
    }

    private func open(_ take: Take, compare: Bool) {
        navigation.path.append(.practice(file, .take(id: take.id, compare: compare)))
    }
}

/// A take as a Standard MIDI File, written when it is shared.
struct TakeExport: Transferable {
    let take: Take
    let name: String

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(exportedContentType: .midi) { export in
            let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let url = folder.appending(path: export.name)
            try TakeMidiFile.write(export.take).write(to: url)
            return SentTransferredFile(url)
        }
    }
}

/// What a take was: section, hands, mode and tempo, accuracy and length.
enum TakeText {
    static func details(_ take: Take) -> String {
        let section = take.section?.title ?? String(localized: "Whole piece")
        let hands =
            switch take.hands {
            case .both: String(localized: "Both hands")
            case .right: String(localized: "Right hand")
            case .left: String(localized: "Left hand")
            }
        let mode =
            take.tempoPercent.map { String(localized: "In tempo \($0)%") } ?? String(localized: "Wait mode")
        let accuracy = take.accuracy.formatted(.percent.precision(.fractionLength(0)))
        return [section, hands, mode, accuracy, ClockText.of(ms: take.lengthMs)].joined(separator: " · ")
    }
}
