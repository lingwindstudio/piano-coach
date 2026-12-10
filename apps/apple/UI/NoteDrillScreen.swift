import InputCore
import Practice
import ScoreCore
import SwiftUI

/// A one-minute note reading set (docs/ux.md "Note reading drill", A36): one prompt at a time, engraved by Verovio,
/// answered on the piano or the on-screen keyboard, then a summary saved for the profile the set started with.
/// With `kind` `.keys` it is the finding keys drill ("Keyboard geography drill", A37): the prompt is a name in large
/// type, not engraved, and the on-screen keyboard shows no names.
struct NoteDrillScreen: View {
    let kind: DrillKind

    @Environment(MIDIManager.self) private var midi
    @Environment(AppSettings.self) private var settings
    @Environment(FakePiano.self) private var fakePiano
    @Environment(ProfileModel.self) private var profiles
    @Environment(\.dismiss) private var dismiss
    @Environment(\.horizontalSizeClass) private var sizeClass

    /// The set under way; nil until the profile's sets are read.
    @State private var drill: NoteDrill?
    /// The profile the set is saved for, fixed when it starts.
    @State private var profileId: String?
    /// The open prompt's engraving; nil while it is engraved.
    @State private var page: ScorePage?
    /// The finding keys prompt on screen; kept while its right answer is tinted.
    @State private var keysPrompt: DrillPrompt?
    /// Why the prompt could not be engraved; the prompt is not on screen meanwhile, so it can't be answered.
    @State private var renderError: String?
    @State private var tint: Color?
    @State private var youPlayed: String?
    @State private var summary: DrillRecord?
    /// The profile's past sets could not be read: no set starts (its level is unknown) until a read succeeds.
    @State private var historyUnread = false
    @State private var nowMs: Int64 = 0
    /// Bumped by every prompt, so a late tint reset or engraving of an earlier one changes nothing.
    @State private var promptToken = 0
    @State private var showKeyboard = false
    @State private var showDevices = false
    @State private var sampler = SamplerOutput()

    private static let wrongTint = Duration.milliseconds(600)
    private static let rightTint = Duration.milliseconds(250)

    private var drills: DrillSetsStore { kind == .notes ? profiles.drills : profiles.keyDrills }

    var body: some View {
        VStack(spacing: 0) {
            topBar
            Divider()
            if settings.fakePianoEnabled, summary == nil {
                fakePianoBar
            }
            if let summary {
                summaryView(summary)
            } else {
                drillArea
                if showKeyboard {
                    Divider()
                    KeyboardView(
                        showsNames: kind == .notes,
                        onPress: { pitch in
                            sampler.noteOn(pitch: pitch, velocity: 90)
                            pressed(Int(pitch))
                        },
                        onRelease: { pitch in
                            sampler.noteOff(pitch: pitch)
                            drill?.released(Int(pitch))
                        }
                    )
                    .frame(height: 150)
                    .background(.bar)
                }
            }
        }
        .sheet(isPresented: $showDevices) {
            DevicesView()
        }
        .task { await start() }
        .task(id: drill?.hasStarted == true && summary == nil) {
            // Ends the set when its minute is up, and moves the time bar.
            while !Task.isCancelled, let drill, drill.hasStarted, summary == nil {
                nowMs = Self.clockMs()
                if drill.isOver(at: nowMs) {
                    finish()
                    return
                }
                try? await Task.sleep(for: .milliseconds(100))
            }
        }
        .onAppear {
            midi.onNotes = { messages, _ in
                for message in messages {
                    switch message {
                    case .on(let pitch, _): pressed(Int(pitch))
                    case .off(let pitch): drill?.released(Int(pitch))
                    }
                }
            }
            if case .connected = midi.connection {} else { showKeyboard = true }
        }
        .onChange(of: midi.connection) { _, connection in
            if case .connected = connection { showKeyboard = false }
        }
        .onDisappear {
            midi.onNotes = nil
            fakePiano.stop()
            sampler.allNotesOff()
        }
    }

    // MARK: - Top bar

    private var topBar: some View {
        HStack(spacing: 12) {
            Button {
                // Leaving early keeps nothing.
                dismiss()
            } label: {
                Label("Back", systemImage: "chevron.backward")
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityIdentifier("drillBack")
            Text(kind == .notes ? "Note reading" : "Finding keys")
                .font(.headline)
            Spacer(minLength: 8)
            Text(kind.name(drill?.level ?? 1))
                .font(.subheadline.weight(.medium))
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("drillLevel")
            if summary == nil {
                Button {
                    showKeyboard.toggle()
                } label: {
                    Label("Keyboard", systemImage: "pianokeys")
                        .labelStyle(.iconOnly)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("drillKeyboard")
            }
            pianoDot
        }
        .padding(.horizontal, 12)
        .background(.bar)
    }

    private var pianoDot: some View {
        let status = PianoStatus(midi.connection)
        return Button {
            showDevices = true
        } label: {
            HStack(spacing: 6) {
                Circle()
                    .fill(status.colour)
                    .frame(width: 10, height: 10)
                if sizeClass != .compact {
                    Text(status.title)
                        .font(.subheadline)
                        .lineLimit(1)
                        .frame(maxWidth: 140)
                }
            }
            .padding(.horizontal, 8)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("Piano: \(status.title)"))
        .accessibilityIdentifier("drillPiano")
    }

    // MARK: - The prompt

    private var drillArea: some View {
        VStack(spacing: 16) {
            Spacer(minLength: 8)
            Group {
                if historyUnread {
                    ContentUnavailableView {
                        Label("Could not read your past sets", systemImage: "clock.arrow.circlepath")
                    } description: {
                        Text("They are kept as they are. Try again to start where you left off.")
                            .accessibilityIdentifier("drillHistoryUnread")
                    } actions: {
                        Button("Try again") { Task { await start() } }
                            .buttonStyle(.borderedProminent)
                            .accessibilityIdentifier("drillHistoryRetry")
                        Button("Back") { dismiss() }
                            .accessibilityIdentifier("drillHistoryBack")
                    }
                } else if let renderError {
                    // Never the note's name: the drill is reading it.
                    ContentUnavailableView {
                        Label("Could not show the note", systemImage: "exclamationmark.triangle")
                    } description: {
                        Text(renderError)
                            .accessibilityIdentifier("drillRenderError")
                    } actions: {
                        Button("Try again") { Task { await engrave() } }
                            .buttonStyle(.borderedProminent)
                            .accessibilityIdentifier("drillRetry")
                        Button("Back") { dismiss() }
                    }
                } else if kind == .keys, let keysPrompt {
                    keysPromptView(keysPrompt)
                } else if let page, drill?.isShown == true || tint != nil {
                    DrillStaffView(page: page, tint: tint)
                        .accessibilityElement()
                        .accessibilityLabel(Text("Note to play"))
                        .accessibilityIdentifier("drillStaff")
                } else {
                    ProgressView()
                }
            }
            .frame(maxWidth: 520, maxHeight: 360)
            .padding(.horizontal, 24)
            Text(youPlayed ?? " ")
                .font(.headline)
                .foregroundStyle(Style.tryAgain)
                .accessibilityIdentifier(youPlayed == nil ? "drillNoMiss" : "drillYouPlayed")
            Spacer(minLength: 8)
            if let drill {
                VStack(spacing: 6) {
                    Text("\(drill.answered) · \(Self.percent(drill)) %")
                        .font(.subheadline)
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("drillProgress")
                    ProgressView(value: Double(drill.remainingMs(at: nowMs)), total: Double(drill.setMs))
                        .tint(Style.accent)
                        .frame(maxWidth: 520)
                        .accessibilityLabel(Text("Time left"))
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 16)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private static func percent(_ drill: NoteDrill) -> Int {
        drill.answered == 0 ? 0 : Int((100 * Double(drill.rightFirstTry) / Double(drill.answered)).rounded())
    }

    /// "F♯3", "Every E♭" in large type, with "2 of 4" while an "Every" prompt is being found.
    private func keysPromptView(_ prompt: DrillPrompt) -> some View {
        let token = promptToken
        return VStack(spacing: 12) {
            Text(prompt.display)
                .font(.system(size: 56, weight: .semibold, design: .rounded))
                .minimumScaleFactor(0.4)
                .lineLimit(2)
                .multilineTextAlignment(.center)
                .foregroundStyle(tint ?? .primary)
                .accessibilityIdentifier("keysPrompt")
            Text(prompt.together ? " " : "\(drill?.found.count ?? 0) of \(prompt.notes.count)")
                .font(.headline)
                .monospacedDigit()
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("keysFound")
        }
        // Runs once on screen and again for each new prompt; onAppear alone can miss a prompt replaced in place.
        .task(id: token) { drawn(prompt, token: token) }
    }

    // MARK: - Summary

    private func summaryView(_ record: DrillRecord) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Set finished")
                    .font(.title2.weight(.semibold))
                Grid(alignment: .leading, horizontalSpacing: 24, verticalSpacing: 8) {
                    GridRow {
                        Text("Answered").foregroundStyle(.secondary)
                        Text("\(record.answered)").monospacedDigit()
                    }
                    GridRow {
                        Text("Accuracy").foregroundStyle(.secondary)
                        Text("\(record.accuracyPercent) %").monospacedDigit()
                    }
                    GridRow {
                        Text("Median time").foregroundStyle(.secondary)
                        Text(record.medianText).monospacedDigit()
                    }
                    GridRow {
                        Text("Level reached").foregroundStyle(.secondary)
                        Text(kind.name(record.endLevel))
                    }
                }
                let missed = record.mostMissed(3)
                if !missed.isEmpty {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Missed most").foregroundStyle(.secondary)
                        Text(missed.map { "\($0.label) · \($0.count)" }.joined(separator: "   "))
                            .monospacedDigit()
                    }
                }
                HStack(spacing: 12) {
                    Button("Again") { Task { await start() } }
                        .buttonStyle(.borderedProminent)
                        .accessibilityIdentifier("drillAgain")
                    Button("Back") { dismiss() }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("drillDone")
                }
                .padding(.top, 8)
            }
            .padding(24)
            .frame(maxWidth: 520, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .accessibilityIdentifier("drillSummary")
    }

    // MARK: - Fake piano (testing)

    private var fakePianoBar: some View {
        HStack(spacing: 12) {
            Label("Fake piano", systemImage: "testtube.2")
                .font(.subheadline)
                .foregroundStyle(.secondary)
            Button("Play answer") {
                guard let drill, let prompt = drill.prompt else { return }
                let keys = prompt.notes.map(\.midi).filter { !drill.found.contains($0) }.map { UInt8($0) }
                // An "Every" prompt's keys one by one, as they are found; any other prompt's together.
                let chords = prompt.together ? [keys] : keys.map { [$0] }
                fakePiano.play(.playAlong(name: "drill answer", chords: chords, gapMs: 200, rollMs: 0))
            }
            .accessibilityIdentifier("drillPlayAnswer")
            Button("Play wrong") {
                guard let prompt = drill?.prompt else { return }
                let wrong = (prompt.notes.last?.midi ?? 60) + 1
                fakePiano.play(.playAlong(name: "drill wrong", chords: [[UInt8(wrong)]], gapMs: 200))
            }
            .accessibilityIdentifier("drillPlayWrong")
            Spacer()
        }
        .buttonStyle(.bordered)
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .background(.yellow.opacity(0.12))
    }

    // MARK: - The set

    private static func clockMs() -> Int64 { Int64((ProcessInfo.processInfo.systemUptime * 1000).rounded()) }

    /// Reads the profile's sets first, so the set starts at its last level and brings back its weak notes.
    private func start() async {
        guard let id = profiles.current?.id else { return }
        profileId = id
        summary = nil
        drill = nil
        page = nil
        keysPrompt = nil
        renderError = nil
        youPlayed = nil
        tint = nil
        historyUnread = false
        await drills.load(id)
        guard profiles.current?.id == id else { return }
        guard let startLevel = drills.startLevel(id) else {
            // Not read is not empty: never start at level 1 as if there were no sets, and say so here, calmly.
            drills.error = nil
            historyUnread = true
            return
        }
        let sets = drills.sets(profileId: id)
        let defaults = UserDefaults.standard
        let seed =
            defaults.object(forKey: "uiTestDrillSeed") != nil
            ? UInt64(max(0, defaults.integer(forKey: "uiTestDrillSeed")))
            : UInt64.random(in: 0...UInt64.max)
        let seconds = defaults.integer(forKey: "uiTestDrillSetSeconds")
        drill = NoteDrill(
            startLevel: startLevel, seed: seed,
            weakNotes: DrillRecord.weakNotes(sets), setMs: seconds > 0 ? Int64(seconds) * 1000 : NoteDrill.setMs,
            kind: kind)
        await advance()
    }

    /// The next prompt, engraved before it is shown; the set ends when there is none.
    private func advance() async {
        guard var next = drill else { return }
        promptToken += 1
        page = nil
        keysPrompt = nil
        tint = nil
        youPlayed = nil
        guard let prompt = next.next(at: Self.clockMs()) else {
            drill = next
            finish()
            return
        }
        drill = next
        if kind == .keys {
            // Shown as text: on screen once the view appears (drawn), never engraved.
            keysPrompt = prompt
        } else {
            await engrave()
        }
    }

    /// Engraves the open prompt and only then shows it: the first one starts the minute, so engraving takes no
    /// time from the set. A failure shows an error and keeps the prompt hidden.
    private func engrave() async {
        guard let prompt = drill?.prompt else { return }
        let token = promptToken
        renderError = nil
        do {
            let engraved = try await ScoreEngine.shared.renderDrill(DrillNotation.mei(prompt))
            guard token == promptToken, drill?.prompt == prompt else { return }
            page = engraved
            nowMs = Self.clockMs()
            drill?.shown(at: nowMs)
        } catch {
            guard token == promptToken else { return }
            renderError = error.localizedDescription
        }
    }

    /// The finding keys prompt is on screen: its keys and time count from now; the first starts the minute.
    private func drawn(_ prompt: DrillPrompt, token: Int) {
        guard token == promptToken, drill?.prompt == prompt, drill?.isShown == false else { return }
        nowMs = Self.clockMs()
        drill?.shown(at: nowMs)
    }

    private func pressed(_ pitch: Int) {
        guard var current = drill, summary == nil else { return }
        let answer = current.played(pitch, at: Self.clockMs())
        drill = current
        let token = promptToken
        switch answer {
        case .ignored, .partial:
            break
        case .wrong(let played):
            youPlayed = String(localized: "You played \(DrillNote.name(ofKey: played))")
            tint = Style.tryAgain
            Task {
                try? await Task.sleep(for: Self.wrongTint)
                if token == promptToken { tint = nil }
            }
        case .right:
            youPlayed = nil
            tint = Style.accent
            Task {
                try? await Task.sleep(for: Self.rightTint)
                guard token == promptToken, summary == nil else { return }
                await advance()
            }
        }
    }

    /// Saves the finished set for the profile it started with and shows its summary.
    private func finish() {
        guard summary == nil, let drill, drill.hasStarted, let profileId else { return }
        promptToken += 1
        let record = drill.record(finishedAtMs: Int64((Date().timeIntervalSince1970 * 1000).rounded()))
        drills.add(record, profileId: profileId)
        summary = record
        tint = nil
        youPlayed = nil
        fakePiano.stop()
        sampler.allNotesOff()
    }
}
