import CoreMIDI
import InputCore
import PlaybackCore
import Practice
import ScoreCore
import SwiftUI

/// One piece, focused on the score (docs/ux.md "Practice screen"): a slim top bar (back, title, the settings
/// chip, the piano dot), the score with transient banners above it, the optional on-screen keyboard and a slim
/// transport (play/pause, restart, progress, demo, keyboard, ⋯). Eight persistent controls; the rest sits in
/// ⋯, the chip or hardware keyboard shortcuts.
struct ScoreScreen: View {
    enum Mode: String, CaseIterable, Identifiable {
        case practice, demo
        var id: Self { self }
    }

    /// What the transport's first button does now.
    private enum PrimaryAction {
        case start, pause, resume, play

        var title: LocalizedStringKey {
            switch self {
            case .start: "Start"
            case .pause: "Pause"
            case .resume: "Resume"
            case .play: "Play"
            }
        }

        var systemImage: String {
            self == .pause ? "pause.fill" : "play.fill"
        }
    }

    let file: ScoreFile
    /// Opened ready, starting a pass or playing the demo (the piece detail's Start and Listen).
    let launch: PracticeLaunch
    @Binding var showDevices: Bool

    @Environment(MIDIManager.self) private var midi
    @Environment(AppSettings.self) private var settings
    @Environment(FakePiano.self) private var fakePiano
    @Environment(HistoryModel.self) private var history
    @Environment(ProfileModel.self) private var profiles
    @Environment(PracticeSettingsStore.self) private var practiceSettings
    @Environment(FingeringModel.self) private var fingering
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dismiss) private var dismiss
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var score: LoadedScore?
    @State private var loadError: String?
    @State private var mode: Mode = .practice
    @State private var practice = PracticeController()
    @State private var tempo = TempoController()
    @State private var showTempoReport = false
    @State private var demo = DemoPlayer()
    @State private var sampler = SamplerOutput()
    /// Hidden by default when a piano is connected (set once the screen appears).
    @State private var showKeyboard = true
    @State private var showReport = false
    /// The settings chip's popover (a sheet on iPhone).
    @State private var showSettings = false
    /// The transport's ⋯ popover: zoom, the demo speed, End and the attribution.
    @State private var showMore = false
    /// The note whose finger is being chosen (A25).
    @State private var fingerNote: FingeredNote?
    @State private var layoutWidth = 0
    /// Score zoom in percent, remembered per profile (`ScoreZoomPreference`).
    @State private var zoom = ScoreZoom.standard
    /// The last layout (zoom, rotation) could not be drawn; the previous one stays on screen.
    @State private var renderError: String?
    /// The score follows the music until the player scrolls it by hand.
    @State private var following = true
    @State private var followRequest = 0
    @State private var demoError: String?
    /// The demo notice the player dismissed, or that hid itself after a while.
    @State private var dismissedNotice: String?
    /// The piano output of the current demo run, whose send failures pause the demo.
    @State private var pianoOutput: MIDIDeviceOutput?
    /// The piano stopped taking the demo (e.g. unplugged) and it paused before the connection changed.
    @State private var demoPausedByPiano = false
    @State private var fakeScripts: [FakePianoScript] = []
    /// What the running session practises, for its history entry.
    @State private var started: (context: PracticeHistory.Context, goal: Int, tempoPercent: Int)?
    /// The settings the running session started with: changed ones apply from the next pass.
    @State private var startedSettings: PracticeSettings?
    /// Back was tapped on the report: the practice screen closes once the report has gone.
    @State private var leavingAfterReport = false
    /// The saved session beat this profile's best stars for the piece (R9), for its report.
    @State private var reportBest: ReportBest?
    /// The practice settings were read from the piece detail's card.
    @State private var settingsApplied = false
    /// The launch (start a pass, play the demo) has run once the score was first laid out.
    @State private var launched = false
    /// Listen was asked for (here or on the piece detail) before the score was laid out: it plays once it is,
    /// unless a second tap or leaving the app cancels it (P2).
    @State private var listenQueued = false
    /// The hands and span the demo has loaded, so an unchanged choice does not stop it.
    @State private var demoLoaded: DemoChoice?
    /// Shown when Listen is tapped for a section that is never played in that order.
    @State private var unplayableNotice: String?
    /// The reported session's hotspot measures (MEI ids), tinted beside its report until practice starts (R10.6).
    @State private var hotspotTint: Set<String> = []
    /// Records each pass as a take (P17).
    @State private var capture = TakeCapture()
    /// The take the demo transport plays instead of the demo, and where its demo starts when comparing.
    @State private var takeRun: TakeRun?

    private struct TakeRun: Equatable {
        var take: Take
        var demoFromMs: Double?
    }

    /// How long a demo notice stays before it hides itself.
    private static let noticeDuration = Duration.seconds(12)

    var body: some View {
        // In two parts: one chain of every modifier is too much for the type checker.
        observedScreen
            .onChange(of: tempo.session?.isFinished) { _, finished in
                guard finished == true else { return }
                capture.endPass(monotonicMilliseconds(), accuracy: tempo.liveReport?.accuracy)
                if tempo.ladder != nil {
                    // The next pass starts at once (R11.2); the session is saved when the ladder finishes.
                    guard !tempo.finishLadderPass() else { return }
                    saveLadderHistory()
                } else {
                    saveTempoHistory()
                }
                showTempoReport = true
            }
            .onChange(of: tempo.runStartedAtMs) { _, startedAt in
                // A tempo run (each ladder pass too) is a pass from its first event's due time.
                guard let startedAt, let session = tempo.session, let first = session.due.first,
                    let pass = takePass(
                        hands: started?.context.hands ?? practice.hands, section: session.section,
                        tempoPercent: session.tempoPercent)
                else { return }
                capture.startPass(startedAt + Int64(first.rounded()), pass, event: tempo.currentEvent)
            }
            .onChange(of: tempo.session?.nextEventIndex) { _, _ in
                capture.cursor(monotonicMilliseconds(), event: tempo.currentEvent)
            }
            .onChange(of: midi.connection) { _, connection in
                // A script belongs to the input it was started on.
                fakePiano.stop()
                // A piano plays the notes: the on-screen keyboard makes way for the score.
                if case .connected = connection { showKeyboard = false }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .background { enterBackground() }
            }
            .onAppear {
                applySettings()
                attachMIDI()
                capture.save = { [takes = profiles.takes] take, profileId in takes.add(take, profileId: profileId) }
            }
            .onChange(of: currentSettings) { _, settings in
                guard settingsApplied else { return }
                practiceSettings.set(settings, profileId: profiles.current?.id, scoreId: file.id)
            }
            .onChange(of: profiles.current?.id, initial: true) { _, id in
                zoom = ScoreZoomPreference.zoom(for: id)
            }
            .onDisappear {
                fakePiano.stop()
                demo.stop()
                saveRunningLadder()
                tempo.stop()
                capture.close()
                midi.onNotes = nil
                midi.onPedal = nil
                midi.onDelivered = nil
                midi.onConnectionLost = nil
                fakePiano.onControl = nil
            }
            .sheet(
                isPresented: $showReport,
                onDismiss: {
                    practice.clearEndedReport()
                    leaveAfterReport()
                },
                content: {
                    if let report = practice.endedReport ?? practice.report {
                        ReportView(
                            report: report, best: reportBest,
                            completion: reportCompletion { ReportFocus(report: report, hands: $0, events: $1) })
                    }
                }
            )
            .sheet(
                isPresented: $showTempoReport,
                onDismiss: {
                    tempo.clearEndedReport()
                    leaveAfterReport()
                },
                content: {
                    if let report = tempo.shownReport {
                        TempoReportView(
                            report: report, ladderSummary: tempo.ladder?.record?.summary, best: reportBest,
                            completion: reportCompletion { ReportFocus(report: report, hands: $0, events: $1) })
                    }
                })
    }

    private var observedScreen: some View {
        VStack(spacing: 0) {
            topBar
            Divider()
            if settings.fakePianoEnabled {
                fakePianoBar
            }
            scoreArea
            if showKeyboard {
                Divider()
                KeyboardView(
                    expected: mode == .practice
                        ? (tempo.isActive ? tempo.expectedPitches : practice.expectedPitches) : [],
                    onPress: keyboardPressed,
                    onRelease: { pitch in
                        sampler.noteOff(pitch: pitch)
                        capture.noteOff(monotonicMilliseconds(), pitch: pitch)
                    }
                )
                .frame(height: 150)
                .background(.bar)
            }
            Divider()
            transport
        }
        .background(alignment: .topLeading) { shortcuts }
        .navigationTitle(score?.title ?? file.title)
        .toolbar(.hidden, for: .navigationBar)
        .onChange(of: mode) { _, newMode in
            if newMode == .practice {
                demo.stop()
                endTakePlayback()
            } else {
                practice.pause()
                tempo.pause()
            }
        }
        .onChange(of: practice.hands) { _, _ in
            loadDemo()
        }
        .onChange(of: practice.section) { _, _ in
            // A new section jumps to its start, and the demo plays only it.
            following = true
            loadDemo()
        }
        .onChange(of: showSettings) { _, showing in
            // The settings covered the score while the section may have moved: jump there now.
            if !showing { followRequest += 1 }
        }
        .onChange(of: practice.lastResult) { _, result in
            if result == .goalReached || result == .passLimitReached {
                saveWaitHistory()
                showReport = true
            } else if result == .passCompleted, settingsChanged {
                // Settings changed during the pass apply from the next one: a new session with them, without a
                // count-in, which only comes before the first pass and after a restart (R14.5).
                saveWaitHistory()
                startPractice(countsIn: false)
            }
        }
        .onChange(of: showReport || showTempoReport) { _, showing in
            // Every way out of a report starts practice or leaves the screen: the tint goes with the report.
            if showing { tintHotspots() } else { hotspotTint = [] }
        }
        .onChange(of: pianoOutput?.failure) { _, error in
            // The piano's output failed mid-demo (not because it went away, handled below): that demo
            // stops, releasing its notes best effort, and the next one plays on this device (R7.1).
            guard let error, demo.state == .playing, let run = pianoOutput,
                midi.demoDestination?.id == run.destination.id
            else { return }
            demo.stop()
            showDemoNotice(
                String(
                    localized:
                        "\(run.destination.name) stopped responding (\(error)). Demo stopped; the next demo plays on this device."
                ))
        }
        .onChange(of: sampler.lastError) { _, error in
            if error != nil, midi.demoDestination == nil {
                demo.pause()
            }
        }
        .onChange(of: midi.demoDestination) { _, piano in
            // The demo plays where the piano is: a change mid-demo pauses it (releasing its notes,
            // CC123 on a piano) rather than moving the sound somewhere the player didn't expect.
            guard demo.state == .playing || demoPausedByPiano else { return }
            demoPausedByPiano = false
            demo.pause()
            showDemoNotice(
                piano.map { String(localized: "Demo paused. Play continues on \($0.name).") }
                    ?? String(localized: "The piano disconnected. Demo paused; Play continues on this device."))
        }
    }

    // MARK: - Top bar

    /// Back, the title, the settings chip and the piano dot, in at most 48 points.
    private var topBar: some View {
        HStack(spacing: 4) {
            Button {
                dismiss()
            } label: {
                Label("Back", systemImage: "chevron.backward")
                    .labelStyle(.iconOnly)
                    .font(.title3.weight(.medium))
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .keyboardShortcut(.escape, modifiers: [])
            .accessibilityIdentifier("practiceBack")
            Text(score?.title ?? file.title)
                .font(.headline)
                .lineLimit(1)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 8)
            settingsChip
                .layoutPriority(1)
            pianoDot
        }
        .padding(.horizontal, 8)
        .frame(height: 44)
    }

    /// What the next pass practises, e.g. "Right · 75 % · m. 5–12"; it pauses and opens the settings.
    private var settingsChip: some View {
        let summary = currentSettings.summary
        return Button(action: openSettings) {
            HStack(spacing: 6) {
                Image(systemName: "slider.horizontal.3")
                    .foregroundStyle(.secondary)
                Text(summary)
                    .lineLimit(1)
            }
            .font(.subheadline.weight(.medium))
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(.quaternary, in: Capsule())
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(summary))
        .accessibilityHint(Text("Pauses and opens the practice settings"))
        .accessibilityIdentifier("settingsChip")
        .popover(isPresented: $showSettings) {
            settingsPanel
        }
    }

    /// The detail's settings card; a running pass keeps its settings, the next pass uses the new ones.
    private var settingsPanel: some View {
        NavigationStack {
            Form {
                PracticeSettingsCard(settings: settingsBinding, score: score)
                SwiftUI.Section {
                } footer: {
                    Text("Changes apply to the next pass.")
                }
            }
            .navigationTitle("Practice settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { showSettings = false }
                        .accessibilityIdentifier("practiceSettingsDone")
                }
            }
        }
        .frame(minWidth: 360, idealWidth: 420, minHeight: 420, idealHeight: 540)
        .presentationDetents([.medium, .large])
    }

    /// The piano connection as a coloured dot (with its name where there is room); it opens the connection.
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
        .accessibilityIdentifier("practicePiano")
    }

    // MARK: - Score

    private var scoreArea: some View {
        // The banners sit above the score, never over it, so no note is hidden while they show.
        VStack(spacing: 0) {
            banners
            GeometryReader { geometry in
                Group {
                    if let score {
                        ScoreView(
                            score: score,
                            highlighted: mode == .practice ? practiceHighlight : demo.highlighted,
                            matched: mode == .practice && !tempo.isActive ? practice.matchedNoteIDs : [],
                            currentMeasureID: mode == .practice ? nil : demo.currentMeasureID,
                            restingMeasure: sessionMeasure ?? practice.section?.from,
                            tintedMeasures: hotspotTint,
                            following: $following,
                            onPinch: { setZoom(ScoreZoom.clamp(Double(zoom) * $0)) },
                            followRequest: followRequest,
                            onNoteTap: noteTap
                        )
                        .padding(.horizontal, 8)
                    } else if let loadError {
                        ContentUnavailableView(
                            "Can't show this score", systemImage: "exclamationmark.triangle",
                            description: Text(loadError))
                    } else {
                        ProgressView()
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                }
                .task(id: ScoreZoom.layoutWidth(forViewWidth: geometry.size.width, percent: zoom)) {
                    await load(viewWidth: geometry.size.width)
                }
                .task(id: FingerKey(display: fingering.display(for: file.id), layoutWidth: layoutWidth)) {
                    await redrawFingers()
                }
            }
        }
        .confirmationDialog(
            fingerNote.map { String(localized: "Finger for \($0.pitch)") } ?? "",
            isPresented: Binding(get: { fingerNote != nil }, set: { if !$0 { fingerNote = nil } }),
            titleVisibility: .visible,
            presenting: fingerNote
        ) { note in
            ForEach(1...5, id: \.self) { finger in
                Button("Finger \(finger)") { fingering.set(finger, piece: file.id, note: note) }
            }
            Button("No finger") { fingering.set(0, piece: file.id, note: note) }
            if fingering.marks.marks(for: file.id)[note.index] != nil {
                Button("Reset to default") { fingering.set(nil, piece: file.id, note: note) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("Finger numbers are a guide; they are never graded.")
        }
    }

    // MARK: - Finger numbers (A25)

    /// Taps on notes choose fingers while the finger numbers are shown.
    private var noteTap: ((String) -> Void)? {
        guard fingering.show, score?.fingering != nil else { return nil }
        return { noteID in chooseFinger(noteID: noteID) }
    }

    /// A tap on a note (or its finger number) opens its fingers.
    private func chooseFinger(noteID: String) {
        fingerNote = score?.fingering?.note(id: noteID)
    }

    /// Engraves the finger numbers again after they are switched or a mark changes, keeping the layout.
    private func redrawFingers() async {
        let display = fingering.display(for: file.id)
        guard let current = score, current.fingering != nil, current.fingerDisplay != display else { return }
        guard let pages = await ScoreEngine.shared.redraw(current, fingers: display), !Task.isCancelled,
            score?.layoutWidth == current.layoutWidth
        else { return }
        score?.pages = pages
        score?.fingerDisplay = display
    }

    private var practiceHighlight: Set<String> {
        tempo.isActive ? tempo.currentNoteIDs : practice.currentNoteIDs
    }

    /// The written measure of the running session's current event. The score follows it when a new layout
    /// (zoom, rotation) no longer draws the highlighted notes.
    private var sessionMeasure: Int? {
        tempo.isActive ? tempo.currentEvent?.measure : practice.session?.currentEvent?.measure
    }

    // MARK: - Banners

    /// Errors and notices above the score: they come and go with what they are about, never a
    /// permanent panel.
    private var banners: some View {
        VStack(spacing: 8) {
            if let takeLabel {
                PracticeBanner(
                    text: takeLabel, systemImage: "waveform", tint: .accentColor, identifier: "takePlaybackLabel"
                ) {
                    Button("Done") { mode = .practice }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("takePlaybackDone")
                }
                .transition(bannerTransition)
            }
            if let disconnect = disconnectNotice {
                PracticeBanner(text: disconnect, systemImage: "cable.connector.slash", tint: Style.tryAgain) {
                    Button("Reconnect") { showDevices = true }
                        .buttonStyle(.borderedProminent)
                        .accessibilityIdentifier("reconnectButton")
                }
                .transition(bannerTransition)
            }
            if mode == .practice, let error = tempo.enabled ? tempo.setupError : practice.setupError {
                PracticeBanner(text: error, systemImage: "exclamationmark.triangle", tint: .red) {}
                    .transition(bannerTransition)
            }
            if mode == .practice, let error = clickAudioError {
                PracticeBanner(
                    text: error, systemImage: "speaker.slash", tint: .red, identifier: "clickAudioError"
                ) {}
                .transition(bannerTransition)
            }
            if let warning = fingering.warning {
                PracticeBanner(text: warning, systemImage: "hand.raised", tint: Style.tryAgain) {
                    Button {
                        fingering.warning = nil
                    } label: {
                        Label("Dismiss", systemImage: "xmark")
                            .labelStyle(.iconOnly)
                            .frame(minWidth: 32, minHeight: 32)
                    }
                    .buttonStyle(.borderless)
                }
                .transition(bannerTransition)
            }
            if let renderError {
                PracticeBanner(
                    text: renderError, systemImage: "exclamationmark.triangle", tint: Style.tryAgain,
                    identifier: "renderError"
                ) {}
                .transition(bannerTransition)
            }
            if mode == .demo, let notice = demoNotice, notice.text != dismissedNotice {
                PracticeBanner(text: notice.text, systemImage: notice.systemImage, tint: notice.tint) {
                    Button {
                        dismissedNotice = notice.text
                    } label: {
                        Label("Dismiss", systemImage: "xmark")
                            .labelStyle(.iconOnly)
                            .frame(minWidth: 32, minHeight: 32)
                    }
                    .buttonStyle(.borderless)
                }
                .transition(bannerTransition)
                .task(id: notice.text) {
                    try? await Task.sleep(for: Self.noticeDuration)
                    if !Task.isCancelled { dismissedNotice = notice.text }
                }
            }
            // Piano warnings are about the connection, not the mode, so they show in both (R7). They stay
            // until all notes off reaches that piano.
            if !midi.health.unreleased.isEmpty || !midi.health.cleanupFailures.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    PianoWarnings(health: midi.health)
                }
                .modifier(BannerBackground(tint: Style.tryAgain))
                .transition(bannerTransition)
            }
        }
        .frame(maxWidth: 600)
        .padding(.horizontal, 12)
        .padding(.vertical, hasBanners ? 8 : 0)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.25), value: bannerSignature)
    }

    /// Whether any banner shows; with none the strip above the score takes no room.
    private var hasBanners: Bool {
        takeLabel != nil || disconnectNotice != nil
            || (mode == .practice && (tempo.enabled ? tempo.setupError : practice.setupError) != nil)
            || (mode == .practice && clickAudioError != nil) || fingering.warning != nil || renderError != nil
            || (mode == .demo && demoNotice.map { $0.text != dismissedNotice } == true)
            || !midi.health.unreleased.isEmpty || !midi.health.cleanupFailures.isEmpty
    }

    private var bannerTransition: AnyTransition {
        reduceMotion ? .opacity : .move(edge: .top).combined(with: .opacity)
    }

    /// What the banners say, so their changes animate.
    private var bannerSignature: [String] {
        [
            takeLabel ?? "", disconnectNotice ?? "", renderError ?? "", demoNotice?.text ?? "", dismissedNotice ?? "",
            "\(midi.health.unreleased.count) \(midi.health.cleanupFailures.count)",
            practice.setupError ?? "", tempo.setupError ?? "", clickAudioError ?? "", fingering.warning ?? "",
        ]
    }

    /// The piano went away: practice paused, or in practice mode, the piano that is gone.
    private var disconnectNotice: String? {
        if case .connected = midi.connection { return nil }
        if practice.pausedForDeviceLoss || tempo.pausedForDeviceLoss {
            return String(localized: "Piano disconnected – practice paused")
        }
        if mode == .practice, case .lost(let device) = midi.connection {
            return String(localized: "\(device.name) disconnected")
        }
        return nil
    }

    /// Why the metronome's clicks can't sound (R14.6). They always use this device's audio, whatever the demo
    /// plays on, so the sampler's reason is shown here and not left to `demoNotice`, which shows a piano's.
    private var clickAudioError: String? {
        guard tempo.enabled ? tempo.clickAudioFailed : practice.clickAudioFailed else { return nil }
        let failed = tempo.enabled ? tempo.clickFailureReason : practice.clickFailureReason
        let reason = failed ?? sampler.lastError ?? String(localized: "Sound is unavailable.")
        return String(localized: "Count-in and metronome clicks can't sound on this device: \(reason)")
    }

    /// Where the count-in and metronome clicks sound: this device's sampler, or for UI tests an output that
    /// always fails (`-uiTestFailClickAudio YES`).
    private var clickOutput: any ClickOutput {
        UserDefaults.standard.bool(forKey: FailingClickOutput.enabledKey) ? FailingClickOutput.shared : sampler
    }

    /// The demo's current problem or warning (R7.1, A20), if any.
    private var demoNotice: (text: String, systemImage: String, tint: Color)? {
        let piano = midi.demoPiano
        if let error = demoError ?? (piano == nil ? sampler.lastError : pianoOutput?.failure) {
            return (error, "speaker.slash", .red)
        }
        if piano == nil, let warning = sampler.soundWarning {
            return (warning, "exclamationmark.triangle", Style.tryAgain)
        }
        return nil
    }

    private func showDemoNotice(_ text: String?) {
        demoError = text
        dismissedNotice = nil
    }

    // MARK: - Transport

    /// Play/pause, restart, the progress, demo, the keyboard and ⋯, in at most 56 points.
    private var transport: some View {
        HStack(spacing: 4) {
            primaryButton
            secondaryButton
            progress
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 8)
            demoToggle
            keyboardToggle
            moreButton
        }
        .padding(.horizontal, 8)
        .frame(height: 52)
        .background(.bar)
    }

    private var primaryButton: some View {
        let action = primaryAction
        return Button(action: performPrimary) {
            Label(action.title, systemImage: action.systemImage)
                .labelStyle(.iconOnly)
                .font(.title3.weight(.semibold))
                .foregroundStyle(.white)
                .frame(width: 44, height: 44)
                .background(Circle().fill(Color.accentColor))
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .keyboardShortcut(.space, modifiers: [])
        .disabled(score == nil)
        .opacity(score == nil ? 0.4 : 1)
    }

    /// Restart in practice; Stop in the demo.
    @ViewBuilder private var secondaryButton: some View {
        if mode == .demo {
            Button(action: demo.stop) {
                Label("Stop", systemImage: "stop.fill").labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
            }
            .keyboardShortcut("r", modifiers: [])
            .disabled(demo.state == .stopped)
        } else {
            Button(action: restartPractice) {
                Label("Restart", systemImage: "arrow.counterclockwise").labelStyle(.iconOnly)
                    .frame(minWidth: 44, minHeight: 44)
            }
            .keyboardShortcut("r", modifiers: [])
            .disabled(!tempo.isActive && practice.session == nil)
        }
    }

    private var primaryAction: PrimaryAction {
        if mode == .demo {
            return demo.state == .playing ? .pause : .play
        }
        let state: (paused: Bool, finished: Bool)? =
            tempo.session.map { (paused: $0.isPaused, finished: $0.isFinished) }
            ?? practice.session.map { (paused: $0.isPaused, finished: $0.isFinished) }
        guard let state, !state.finished else { return .start }
        return state.paused ? .resume : .pause
    }

    private func performPrimary() {
        switch primaryAction {
        case .start: startPractice()
        case .play: playDemo()
        case .resume:
            if tempo.isActive { tempo.resume() } else { practice.resume() }
        case .pause:
            if mode == .demo {
                demo.pause()
            } else if tempo.isActive {
                tempo.pause()
            } else {
                practice.pause()
            }
        }
    }

    /// The progress line ("Pass 2 · Clean 1/3 · m. 8") over the latest feedback.
    private var progress: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(progressText)
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.75)
                .accessibilityIdentifier(mode == .practice && tempo.isActive ? "tempoStatus" : "practiceProgress")
            feedback
                .font(.caption)
                .lineLimit(1)
        }
    }

    private var progressText: String {
        if mode == .demo {
            return PracticeProgress.demo(measure: demo.currentMeasureID.flatMap { score?.mei.measureNumberByID[$0] })
        }
        if let session = tempo.session {
            if let ladder = tempo.ladder {
                return PracticeProgress.ladder(ladder)
            }
            return PracticeProgress.tempo(bpm: session.bpm, measure: tempo.currentEvent?.measure)
        }
        if let chunks = practice.chunks {
            return PracticeProgress.chunks(chunks)
        }
        if let handsInTurn = practice.handsInTurn {
            return PracticeProgress.handsInTurn(handsInTurn)
        }
        if let session = practice.session {
            return PracticeProgress.wait(
                pass: session.passNumber, streak: session.streak, goal: session.goal,
                measure: session.currentEvent?.measure)
        }
        return String(localized: "Ready")
    }

    @ViewBuilder private var feedback: some View {
        if mode == .demo {
            // Where the demo plays follows the piano connection (the piano dot changes it).
            let piano = midi.demoPiano
            Text(piano.map { String(localized: "Plays on \($0.name)") } ?? String(localized: "Plays on this device"))
                .foregroundStyle(.secondary)
        } else if tempo.isActive {
            tempoResultText
        } else if practice.session != nil {
            resultText
        }
    }

    @ViewBuilder
    private var resultText: some View {
        if practice.session?.isPaused == true {
            Text("Paused").foregroundStyle(.secondary)
        } else if let beat = practice.countInBeat {
            Text("Count-in \(beat)…").foregroundStyle(.blue)
                .accessibilityIdentifier("waitCountIn")
        } else {
            switch practice.lastResult {
            case .wrong: Label("Wrong note", systemImage: "xmark.circle.fill").foregroundStyle(.red)
            case .match: Label("Good – keep going", systemImage: "checkmark.circle").foregroundStyle(.green)
            case .eventCompleted: Label("Right", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
            case .passCompleted:
                Label("Pass complete – again from the start", systemImage: "repeat").foregroundStyle(.blue)
            case .goalReached: Label("Goal reached", systemImage: "star.fill").foregroundStyle(Style.star)
            case .passLimitReached: Label("Pass limit reached", systemImage: "flag.checkered")
            case .ignored, .none: Text("Play the highlighted notes").foregroundStyle(.secondary)
            }
        }
    }

    @ViewBuilder
    private var tempoResultText: some View {
        if tempo.session?.isPaused == true {
            Text("Paused").foregroundStyle(.secondary)
        } else if let beat = tempo.countInBeat {
            Text("Count-in \(beat)…").foregroundStyle(.blue)
                .accessibilityIdentifier("tempoCountIn")
        } else if tempo.session?.isFinished == true {
            Label("Finished", systemImage: "flag.checkered")
        } else {
            switch tempo.lastResult {
            case .wrong: Label("Wrong note", systemImage: "xmark.circle.fill").foregroundStyle(.red)
            case .match: Label("Good – keep going", systemImage: "checkmark.circle").foregroundStyle(.green)
            case .onTime: Label("On time", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
            case .early: Label("Early", systemImage: "arrow.left.circle.fill").foregroundStyle(.orange)
            case .late: Label("Late", systemImage: "arrow.right.circle.fill").foregroundStyle(.orange)
            case .ignored, .none: Text("Play the highlighted notes in time").foregroundStyle(.secondary)
            }
        }
    }

    /// Listen: one tap plays the demo of the chosen hands and section (queued while the score loads); tapped
    /// again it goes back to practice, cancelling a queued Listen.
    private var demoToggle: some View {
        Button(action: toggleListen) {
            Label("Listen", systemImage: mode == .demo ? "headphones.circle.fill" : "headphones")
                .labelStyle(.iconOnly)
                .font(.title3)
                .frame(minWidth: 44, minHeight: 44)
        }
        .keyboardShortcut("d", modifiers: [])
        .accessibilityValue(mode == .demo ? Text("On") : Text("Off"))
        .accessibilityAddTraits(mode == .demo ? .isSelected : [])
        .accessibilityIdentifier("demoToggle")
    }

    private var keyboardToggle: some View {
        Button {
            showKeyboard.toggle()
        } label: {
            Label(showKeyboard ? "Hide keyboard" : "Show keyboard", systemImage: "pianokeys")
                .labelStyle(.iconOnly)
                .font(.title3)
                .symbolVariant(showKeyboard ? .fill : .none)
                .frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityIdentifier("keyboardToggle")
    }

    /// ⋯: zoom, the demo speed, ending the session and the score's attribution.
    private var moreButton: some View {
        Button {
            showMore = true
        } label: {
            Label("More", systemImage: "ellipsis.circle")
                .labelStyle(.iconOnly)
                .font(.title3)
                .frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityIdentifier("transportMore")
        .popover(isPresented: $showMore) {
            morePanel
                .environment(fingering)
        }
    }

    private var morePanel: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text("Zoom")
                Spacer(minLength: 16)
                zoomControls
            }
            VStack(alignment: .leading, spacing: 8) {
                Text("Finger numbers")
                FingerNumbersToggle(identifier: "fingeringToggle", segmented: true)
            }
            if mode == .demo {
                demoSpeed
            }
            if mode == .practice, sessionRunning {
                Button(role: .destructive) {
                    closeMore(then: endPractice)
                } label: {
                    Label("End practice", systemImage: "xmark.circle")
                }
                .accessibilityIdentifier("practiceEnd")
            }
            if let attribution = file.attribution {
                Text(attribution)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("attribution")
            }
        }
        .padding()
        .frame(minWidth: 300, idealWidth: 340, alignment: .leading)
        .presentationCompactAdaptation(.popover)
    }

    /// A session that has not finished yet.
    private var sessionRunning: Bool {
        if let session = tempo.session { return !session.isFinished }
        return practice.session.map { !$0.isFinished } ?? false
    }

    /// Closes ⋯, then runs `action` once the popover has gone (a sheet can't open while it is up).
    private func closeMore(then action: @escaping () -> Void) {
        showMore = false
        Task {
            try? await Task.sleep(for: .milliseconds(400))
            action()
        }
    }

    private var demoSpeed: some View {
        HStack {
            Image(systemName: "tortoise")
            Slider(value: $demo.speed, in: 0.5...1.25, step: 0.05)
                .frame(minWidth: 140)
            Image(systemName: "hare")
            Text(demo.speed.formatted(.percent.precision(.fractionLength(0))))
                .monospacedDigit()
                .frame(width: 48, alignment: .trailing)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(Text("Speed"))
    }

    // MARK: - Zoom

    private var zoomControls: some View {
        let size: CGFloat = 32
        return HStack(spacing: 4) {
            Button {
                setZoom(ScoreZoom.zoomOut(zoom))
            } label: {
                Image(systemName: "minus.magnifyingglass").frame(minWidth: size, minHeight: size)
            }
            .disabled(zoom <= ScoreZoom.min)
            .accessibilityLabel("Zoom out")
            .accessibilityIdentifier("zoomOut")
            Button {
                setZoom(ScoreZoom.standard)
            } label: {
                Text("\(zoom)%").monospacedDigit().frame(minWidth: size * 1.5, minHeight: size)
            }
            .accessibilityLabel("Zoom \(zoom) percent, reset")
            .accessibilityIdentifier("zoomReset")
            Button {
                setZoom(ScoreZoom.zoomIn(zoom))
            } label: {
                Image(systemName: "plus.magnifyingglass").frame(minWidth: size, minHeight: size)
            }
            .disabled(zoom >= ScoreZoom.max)
            .accessibilityLabel("Zoom in")
            .accessibilityIdentifier("zoomIn")
        }
        .buttonStyle(.bordered)
        .labelStyle(.automatic)
        .font(.body)
    }

    private func setZoom(_ percent: Int) {
        zoom = ScoreZoom.clamp(Double(percent))
        if let id = profiles.current?.id {
            ScoreZoomPreference.remember(zoom, for: id)
        }
    }

    // MARK: - Keyboard shortcuts

    /// Hardware keyboard shortcuts without a button of their own (H, [ and ], and zoom): invisible buttons, so
    /// they work wherever the screen is and add no control. Space, R, D and Esc sit on their buttons.
    private var shortcuts: some View {
        ZStack {
            Button("Hands") { perform(.hands) }
                .keyboardShortcut(KeyEquivalent(PracticeShortcut.hands.key), modifiers: [])
            Button("Previous section") { perform(.previousSection) }
                .keyboardShortcut(KeyEquivalent(PracticeShortcut.previousSection.key), modifiers: [])
            Button("Next section") { perform(.nextSection) }
                .keyboardShortcut(KeyEquivalent(PracticeShortcut.nextSection.key), modifiers: [])
            Button("Zoom out") { setZoom(ScoreZoom.zoomOut(zoom)) }
                .keyboardShortcut("-", modifiers: .command)
                .disabled(zoom <= ScoreZoom.min)
            Button("Actual size") { setZoom(ScoreZoom.standard) }
                .keyboardShortcut("0", modifiers: .command)
            Button("Zoom in") { setZoom(ScoreZoom.zoomIn(zoom)) }
                .keyboardShortcut("+", modifiers: .command)
                .disabled(zoom >= ScoreZoom.max)
        }
        .frame(width: 0, height: 0)
        .opacity(0)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    /// The shortcuts that change the settings: like the chip, they apply from the next pass.
    private func perform(_ shortcut: PracticeShortcut) {
        switch shortcut {
        case .hands:
            settingsBinding.wrappedValue = currentSettings.cyclingHands()
        case .previousSection, .nextSection:
            guard let score else { return }
            let direction = shortcut == .nextSection ? 1 : -1
            settingsBinding.wrappedValue = currentSettings.shiftingSection(by: direction, within: score.measureRange)
        case .playPause, .restart, .demo, .back:
            break
        }
    }

    // MARK: - Fake piano (testing)

    private var fakePianoBar: some View {
        HStack(spacing: 12) {
            Menu {
                Button("Play this piece (1 wrong note)") { playFakePiece(wrongNote: true) }
                Button("Play this piece") { playFakePiece(wrongNote: false) }
                if tempo.enabled {
                    Button("Play this piece in time (1 wrong note)") { playFakePieceInTime(wrongNote: true) }
                    Button("Play this piece in time") { playFakePieceInTime(wrongNote: false) }
                }
                // Repeated, so it is still playing however long the next steps take (A14b).
                Button("Play this piece slowly") { playFakePiece(wrongNote: false, gapMs: 1500, repeats: 8) }
                Menu("Practice fixture MIDI (raw, into this score)") {
                    ForEach(fakeScripts, id: \.name) { script in
                        Button(script.name) { fakePiano.play(script) }
                    }
                }
                Button("Clear demo-out log", action: fakePiano.clearReceived)
                Divider()
                if fakePiano.playing != nil {
                    Button("Stop script", systemImage: "stop", action: fakePiano.stop)
                }
            } label: {
                Label("Fake piano", systemImage: "testtube.2")
            }
            .accessibilityIdentifier("fakePianoMenu")
            // A plain button, not a menu item: opening the menu while a demo plays can hold the UI test
            // for 60 s waiting for idle, long enough for the demo to end (A17 run 46276597260).
            Group {
                if fakePiano.isPlugged {
                    Button("Unplug", systemImage: "powerplug", action: fakePiano.unplug)
                        .accessibilityIdentifier("fakePianoUnplug")
                } else {
                    Button("Plug in", systemImage: "powerplug.fill", action: fakePiano.plugIn)
                        .accessibilityIdentifier("fakePianoPlugIn")
                }
            }
            .labelStyle(.iconOnly)
            Button {
                fakePiano.failsOutput.toggle()
            } label: {
                Label(
                    fakePiano.failsOutput ? "Output fails" : "Output works",
                    systemImage: fakePiano.failsOutput ? "speaker.slash" : "speaker.wave.1")
            }
            .labelStyle(.iconOnly)
            .accessibilityIdentifier("fakePianoFailOutput")
            Text(fakePianoStatus)
                .font(.caption)
                .monospacedDigit()
                .foregroundStyle(fakePiano.error == nil ? Color.secondary : Color.red)
                .accessibilityIdentifier("fakePianoStatus")
            Text("log")
                .font(.caption2)
                .foregroundStyle(.tertiary)
                .accessibilityLabel(Text(verbatim: fakePiano.receivedLog))
                .accessibilityIdentifier("fakePianoLog")
            Spacer(minLength: 0)
        }
        .padding(.horizontal)
        .padding(.vertical, 4)
        .background(.yellow.opacity(0.15))
        .task {
            if fakeScripts.isEmpty { fakeScripts = FakePiano.fixtureScripts(folder: "practice") }
        }
    }

    private var fakePianoStatus: String {
        if let error = fakePiano.error { return error }
        let state = fakePiano.isPlugged ? "plugged in" : "unplugged"
        let playing = fakePiano.playing.map { " · playing \($0)" } ?? ""
        return "\(state) · sent \(fakePiano.sentNotes) · received \(fakePiano.receivedNoteOns)\(playing)"
    }

    /// Plays the rest of the current pass (or the whole piece for the chosen hands) on the fake piano,
    /// then `repeats - 1` more whole passes.
    private func playFakePiece(wrongNote: Bool, gapMs: Int64 = 350, repeats: Int = 1) {
        let events: [ExpectedEvent]
        let pass: [ExpectedEvent]
        if let session = practice.session {
            pass = session.events
            events = Array(session.events[min(session.currentIndex, session.events.count)...])
        } else if let score {
            pass = score.events(for: practice.hands)
            events = pass
        } else {
            return
        }
        let chords = (events + Array(repeating: pass, count: max(0, repeats - 1)).joined()).map(\.pitches)
        fakePiano.play(
            .playAlong(
                name: "this piece", chords: chords, gapMs: gapMs,
                wrongBefore: wrongNote ? min(1, chords.count - 1) : nil))
    }

    /// Starts tempo practice from the script's `start` step and plays every event at its due time. In a running
    /// ladder session the `start` restarts the current pass, so the script plays it at the step's tempo.
    private func playFakePieceInTime(wrongNote: Bool) {
        let ladderStep = tempo.ladderRunning || tempo.ladderEnabled
        let percent =
            tempo.ladderRunning
            ? tempo.runPercent
            : tempo.ladderEnabled
                ? LadderSession(target: tempo.tempoPercent, startStep: ladderStartStep).percent : tempo.tempoPercent
        guard let score,
            let plan = try? TempoController.plan(
                score: score, hands: practice.hands, section: practice.section, tempoPercent: percent,
                ladderStep: ladderStep)
        else { return }
        let chords = plan.events.map(\.pitches)
        fakePiano.play(
            .inTime(
                name: "this piece in time", chords: chords, dueMs: plan.due,
                wrongBefore: wrongNote ? min(1, chords.count - 1) : nil))
    }

    private func handleFakeControl(_ action: FakePianoScript.Action) {
        switch action {
        case .start:
            if tempo.ladderRunning {
                tempo.restart()
            } else if tempo.enabled || practice.session == nil {
                startPractice()
            }
        case .pause:
            tempo.pause()
            practice.pause()
        case .resume:
            if tempo.isActive { tempo.resume() } else { practice.resume() }
        case .noteOn, .noteOff: break
        }
    }

    // MARK: - Actions

    /// The settings chosen on the piece detail's card; changes here go back to it (`currentSettings`).
    private func applySettings() {
        guard !settingsApplied else { return }
        settingsApplied = true
        apply(practiceSettings.settings(profileId: profiles.current?.id, scoreId: file.id))
        // A piano plays the notes, so the on-screen keyboard starts hidden.
        if case .connected = midi.connection {
            showKeyboard = false
        }
        if launch == .listen {
            mode = .demo
            listenQueued = true
        }
    }

    private func apply(_ settings: PracticeSettings) {
        practice.hands = settings.hands
        practice.section = settings.section
        practice.goal = settings.goal
        practice.chunksEnabled = settings.chunks
        practice.handsInTurnEnabled = settings.handsInTurn
        tempo.enabled = settings.mode == .tempo
        tempo.tempoPercent = settings.tempoPercent
        tempo.ladderEnabled = settings.tempoLadder
        tempo.metronome = settings.metronome
    }

    /// The settings the next pass uses.
    private var currentSettings: PracticeSettings {
        PracticeSettings(
            hands: practice.hands, section: practice.section, mode: tempo.enabled ? .tempo : .wait,
            tempoPercent: tempo.tempoPercent, metronome: tempo.metronome, goal: practice.goal,
            tempoLadder: tempo.ladderEnabled, chunks: practice.chunksEnabled,
            handsInTurn: practice.handsInTurnEnabled)
    }

    /// The chip's card edits the settings of the next pass.
    private var settingsBinding: Binding<PracticeSettings> {
        Binding(get: { currentSettings }, set: { apply($0) })
    }

    /// The settings differ from those the running session started with.
    private var settingsChanged: Bool {
        startedSettings.map { $0 != currentSettings } ?? false
    }

    /// The chip pauses whatever plays first, so nothing runs on under the settings.
    private func openSettings() {
        practice.pause()
        tempo.pause()
        if demo.state == .playing {
            demo.pause()
        }
        showSettings = true
    }

    /// Restart begins the pass again; with changed settings, or after a finished tempo ladder, it starts a new
    /// session.
    private func restartPractice() {
        capture.newRun()
        if settingsChanged || tempo.ladder?.finished == true {
            startPractice()
        } else if tempo.isActive {
            tempo.restart()
        } else {
            practice.restart(countIn: waitCountIn())
        }
    }

    /// Starts a pass or the demo once, when the score is first laid out.
    private func runLaunch() {
        guard !launched else { return }
        launched = true
        switch launch {
        case .ready, .listen: break
        case .start: startPractice()
        case .take(let id, let compare):
            if let take = profiles.takes.takes(profileId: profiles.current?.id, scoreId: file.id)?.first(where: {
                $0.id == id
            }) {
                playTake(take, compare: compare)
            }
        }
        if listenQueued, mode == .demo {
            listenQueued = false
            playDemo()
        }
    }

    private func toggleListen() {
        if mode == .demo {
            listenQueued = false
            mode = .practice
        } else {
            mode = .demo
            if score == nil { listenQueued = true } else { playDemo() }
        }
    }

    /// The demo of the chosen hands, only the section's measures when one is set.
    private func loadDemo() {
        guard let score, takeRun == nil else { return }
        let schedule = PlaybackSchedule(
            timemap: score.timemap, mei: score.mei, pitches: score.pitches, hands: practice.hands)
        let range = schedule.listenRange(of: practice.section, measureNumbers: score.mei.measureNumberByID)
        let choice = DemoChoice(hands: practice.hands, range: range)
        guard choice != demoLoaded else { return }
        demoLoaded = choice
        demo.load(schedule, span: range.span)
        if range != .unplayable, demoError != nil, demoError == unplayableNotice {
            showDemoNotice(nil)
        }
    }

    private struct DemoChoice: Equatable {
        var hands: HandSelection
        var range: ListenRange
    }

    /// Nothing plays or counts in the background: the audio background mode is only there so CoreMIDI
    /// virtual endpoints (the fake piano) can be created.
    private func enterBackground() {
        listenQueued = false
        fakePiano.stop()
        demo.pause()
        practice.pause()
        tempo.pause()
        sampler.suspend()
    }

    /// A connected piano plays the demo itself (no sound here); with no piano it plays on this device.
    private func playDemo() {
        // A chosen section that is never played in that order plays nothing, rather than the whole piece.
        if demoLoaded?.range == .unplayable, let section = practice.section {
            demo.stop()
            unplayableNotice = String(
                localized:
                    "Measures \(section.from)–\(section.to) are never played in that order. Choose another section to listen to."
            )
            showDemoNotice(unplayableNotice)
            return
        }
        following = true
        demoPausedByPiano = false
        // The piano's output is checked first; if it can't be used the demo plays here, saying why (R7.1).
        var notice: String?
        var pianoRun: MIDIDeviceOutput?
        switch midi.demoOutput() {
        case .piano(let endpoint):
            if let piano = midi.destinations.first(where: { $0.id == endpoint.id }) {
                let run = MIDIDeviceOutput(midi: midi, destination: piano)
                if run.prepare() {
                    pianoRun = run
                } else {
                    notice = Self.describe(
                        .notUsable(piano: piano.name, cause: String(localized: "its MIDI output is unavailable")))
                }
            }
        case .device(let reason):
            notice = reason.map(Self.describe)
        }
        let output: NoteOutput = pianoRun ?? sampler
        guard output.prepare() else {
            demo.pause()
            showDemoNotice(sampler.lastError ?? String(localized: "Sound is unavailable."))
            return
        }
        showDemoNotice(notice)
        // The previous run's failure was shown when it paused; its unreleased notes stay in `midi.health`.
        pianoOutput = pianoRun
        demo.play(through: output)
    }

    /// Plays a take through the demo's output with the cursor following its recorded moves; comparing, the demo of
    /// the same section and hands follows at the take's tempo after a short pause (P17). Keys played meanwhile are not
    /// graded: the screen is in demo mode.
    private func playTake(_ take: Take, compare: Bool) {
        guard let score else { return }
        let events = score.events(for: take.hands)
        var compareDemo: TakePlayback.Demo?
        if compare {
            let schedule = PlaybackSchedule(
                timemap: score.timemap, mei: score.mei, pitches: score.pitches, hands: take.hands)
            let range = schedule.listenRange(of: take.section, measureNumbers: score.mei.measureNumberByID)
            compareDemo = TakePlayback.Demo(
                schedule: schedule, span: range.span, speed: Double(take.tempoPercent ?? 100) / 100)
        }
        let plan = TakePlayback.plan(
            take,
            cursor: { index in
                guard events.indices.contains(index) else { return nil }
                let event = events[index]
                return (event.noteIDs, score.measureIDs(numbered: [event.measure]).sorted().first)
            }, demo: compareDemo)
        listenQueued = false
        takeRun = TakeRun(take: take, demoFromMs: plan.demoFromMs)
        demoLoaded = nil
        demo.fixedRate = 1
        demo.load(plan.schedule)
        mode = .demo
        playDemo()
    }

    /// Back to the piece's demo after a take played.
    private func endTakePlayback() {
        guard takeRun != nil else { return }
        demo.stop()
        takeRun = nil
        demo.fixedRate = nil
        loadDemo()
    }

    /// "Your take" or "Demo" while a take plays, by where the playback is.
    private var takeLabel: String? {
        guard mode == .demo, let takeRun else { return nil }
        if let from = takeRun.demoFromMs, demo.positionMs >= from {
            return String(localized: "Demo")
        }
        return String(localized: "Your take")
    }

    static func describe(_ notice: DemoNotice) -> String {
        switch notice {
        case .notUsable(let piano, let cause):
            String(localized: "\(piano)'s output can't be used (\(cause)). The demo plays on this device.")
        case .faulted(let piano, let cause):
            String(
                localized:
                    "\(piano) stopped responding (\(cause)). Demos play on this device until you reconnect it.")
        }
    }

    /// Starts a session with the current settings; wait mode counts in first with the metronome on unless
    /// `countsIn` is false (a later pass, R14.5).
    private func startPractice(countsIn: Bool = true) {
        guard let score else { return }
        // A ladder session being replaced keeps its finished passes (R11.4).
        saveRunningLadder()
        capture.newRun()
        following = true
        hotspotTint = []
        started = (
            PracticeHistory.Context(
                scoreId: file.id, scoreTitle: score.title,
                hands: tempo.enabled ? practice.hands : practice.sessionHands,
                section: practice.section),
            practice.goal, tempo.tempoPercent
        )
        startedSettings = currentSettings
        // The run's settings are recorded as the piece's, so a restore finishing late keeps and saves them.
        practiceSettings.set(currentSettings, profileId: profiles.current?.id, scoreId: file.id)
        if tempo.enabled {
            practice.stop()
            tempo.clickOutput = clickOutput
            tempo.start(
                score: score, hands: practice.hands, section: practice.section, ladderStartStep: ladderStartStep)
        } else {
            tempo.stop()
            tempo.clearEndedReport()
            practice.clickOutput = clickOutput
            practice.start(score: score, countIn: countsIn ? waitCountIn() : nil)
        }
    }

    /// Wait mode's count-in (R14.5): one bar at the tempo setting with the metronome on, else none. With the hands
    /// in turn it counts in the both-hands section (R13.1), once before the first stage; moving to the next stage
    /// is a pass like any other and does not count in.
    private func waitCountIn() -> MetronomePlan? {
        guard tempo.metronome, let score else { return nil }
        return TempoController.metronomePlan(
            score: score, hands: practice.sessionHands, section: practice.section, tempoPercent: tempo.tempoPercent)
    }

    private func practiseAgain() {
        if tempo.isActive || practice.session != nil {
            restartPractice()
        } else {
            startPractice()
        }
    }

    /// The report's actions; R10 runs on the whole score's events for the hands the reported session played.
    private func reportCompletion(
        _ focus: (_ hands: HandSelection, _ events: (HandSelection) -> [ExpectedEvent]) -> ReportFocus
    ) -> ReportCompletion {
        let context = started?.context
        let hands = context?.hands ?? practice.hands
        return ReportCompletion(
            focus: focus(hands) { score?.events(for: $0) ?? [] },
            again: practiseAgain,
            back: { leavingAfterReport = true },
            practise: { target in practise(target.section, hands: target.hands) },
            take: reportTake)
    }

    /// The report's take row: the last pass's take once sealed, or "Saving your take…" until it is.
    private var reportTake: ReportTakeActions {
        let takes = profiles.takes
        let profileId = profiles.current?.id
        let scoreId = file.id
        return ReportTakeActions(
            capture: capture,
            isKept: { take in
                takes.takes(profileId: profileId, scoreId: scoreId)?.first { $0.id == take.id }?.kept ?? false
            },
            play: { playTake($0, compare: false) },
            compare: { playTake($0, compare: true) },
            keep: { take, keep in
                guard let profileId = profiles.current?.id else { return }
                profiles.takes.setKept(keep, take: take, profileId: profileId)
            })
    }

    /// "Practise these measures": a new session on `section` for the reported hands; the rest of the current
    /// settings stay (docs/report-completion.md 4).
    private func practise(_ section: Practice.Section, hands: HandSelection) {
        apply(currentSettings.practising(section, hands: hands))
        startPractice()
        followRequest += 1
    }

    /// R10.6: the report's hotspots are tinted on the score beside it; starting practice clears them.
    private func tintHotspots() {
        guard let score else { return }
        let counts =
            showTempoReport
            ? (tempo.endedReport ?? tempo.liveReport)?.measureErrors
            : (practice.endedReport ?? practice.report)?.measureErrors
        let piece = Set(score.events(for: .both).map(\.measure))
        let hotspots = Hotspots.ranked([counts ?? []], pieceMeasures: piece)
        hotspotTint = score.measureIDs(numbered: Set(hotspots.map(\.measure)))
    }

    /// Back on the report closes the practice screen once the report has gone.
    private func leaveAfterReport() {
        guard leavingAfterReport else { return }
        leavingAfterReport = false
        dismiss()
    }

    /// Ends a running session; one ended after at least one pass is saved (R9.1) and shows its report. A tempo
    /// ladder discards the pass in progress and keeps the finished ones (R11.4).
    private func endPractice() {
        // The pass in progress is a take too: the report offers it.
        capture.endPass(monotonicMilliseconds(), accuracy: tempo.isActive ? tempo.liveReport?.accuracy : nil)
        if tempo.isActive {
            let laddering = tempo.ladder != nil
            showTempoReport = tempo.end()
            if laddering, showTempoReport {
                saveLadderHistory()
            }
            return
        }
        let running = practice.session.map { !$0.isFinished } ?? false
        showReport = practice.end()
        if running, showReport {
            saveWaitHistory()
        }
    }

    private func saveWaitHistory() {
        reportBest = nil
        guard let started, let report = practice.endedReport ?? practice.report,
            let entry = PracticeHistory.entry(
                id: UUID().uuidString, context: started.context, goal: started.goal, report: report,
                chunks: practice.reportChunks, handsInTurn: practice.reportHandsInTurn, finishedAtMs: Self.nowMs())
        else { return }
        save(entry)
    }

    private func saveTempoHistory() {
        reportBest = nil
        guard let started, let report = tempo.liveReport,
            let entry = PracticeHistory.entry(
                id: UUID().uuidString, context: started.context, tempoPercent: started.tempoPercent, report: report,
                finishedAtMs: Self.nowMs())
        else { return }
        save(entry)
    }

    private func save(_ entry: HistoryEntry) {
        reportBest = ReportBest(stars: Stars.of(entry), earlier: history.entries, scoreId: entry.scoreId)
        history.add(entry)
    }

    /// A tempo-ladder session with at least one finished pass, summed over its passes with its `ladder` (R11.7).
    private func saveLadderHistory() {
        reportBest = nil
        guard let started, let ladder = tempo.ladder, let report = ladder.report,
            let entry = PracticeHistory.entry(
                id: UUID().uuidString, context: started.context, tempoPercent: started.tempoPercent, report: report,
                ladder: ladder.record, finishedAtMs: Self.nowMs())
        else { return }
        save(entry)
    }

    /// Saves a ladder session left while running (a new start, leaving the screen): its finished passes are kept.
    private func saveRunningLadder() {
        guard tempo.ladderRunning else { return }
        saveLadderHistory()
    }

    /// The step a new ladder session of this piece starts on: the latest saved ladder's end step (R11.5).
    private var ladderStartStep: Int {
        PracticeHistory.ladderStartStep(in: history.entries, scoreId: file.id)
    }

    private static func nowMs() -> Int64 { Int64((Date().timeIntervalSince1970 * 1000).rounded()) }

    private func keyboardPressed(_ pitch: UInt8) {
        sampler.noteOn(pitch: pitch, velocity: 90)
        if mode == .practice {
            routeNote(.on(pitch: pitch, velocity: 90), arrival: inputTimeline.arrive())
        }
    }

    private func routeNote(_ message: NoteMessage, arrival: InputTimeline.Receipt) {
        if tempo.isActive {
            record(message, atMs: arrival.atMs)
            tempo.handle(message, arrival: arrival)
        } else {
            playWait(message, atMs: arrival.atMs)
        }
    }

    /// Wait mode: a key opens a take at the current event when no pass is being recorded, is graded, then ends the
    /// pass or moves the take's cursor (P17).
    private func playWait(_ message: NoteMessage, atMs t: Int64) {
        guard case .on = message, let session = practice.session, !session.isPaused, !session.isFinished else {
            record(message, atMs: t)
            practice.handle(message)
            return
        }
        if !capture.isRecording, let pass = waitPass(session) {
            capture.startPass(t, pass, event: session.currentEvent)
        }
        record(message, atMs: t)
        practice.handle(message)
        capture.graded(practice.lastResult)
        switch practice.lastResult {
        case .passCompleted, .goalReached, .passLimitReached: capture.endPass(t)
        default: capture.cursor(t, event: practice.session?.currentEvent)
        }
    }

    private func record(_ message: NoteMessage, atMs t: Int64) {
        switch message {
        case .on(let pitch, let velocity): capture.noteOn(t, pitch: pitch, velocity: velocity)
        case .off(let pitch): capture.noteOff(t, pitch: pitch)
        }
    }

    /// The running wait session's pass: its stage's hands with the hands in turn, a chunk step's measures.
    private func waitPass(_ session: PracticeSession) -> TakeCapture.Pass? {
        let section =
            session.section
            ?? (practice.chunks != nil
                ? session.events.first.flatMap { first in
                    session.events.last.map { Practice.Section(from: first.measure, to: $0.measure) }
                } : nil)
        return takePass(
            hands: practice.handsInTurn?.hands ?? started?.context.hands ?? practice.hands, section: section,
            tempoPercent: nil)
    }

    private func takePass(hands: HandSelection, section: Practice.Section?, tempoPercent: Int?) -> TakeCapture.Pass? {
        guard let score, let profileId = profiles.current?.id else { return nil }
        return TakeCapture.Pass(
            scoreId: file.id, profileId: profileId, hands: hands, section: section, tempoPercent: tempoPercent,
            events: score.events(for: hands))
    }

    private func attachMIDI() {
        midi.onNotes = { messages, arrival in
            guard mode == .practice else {
                for case .off(let pitch) in messages { capture.noteOff(arrival.atMs, pitch: pitch) }
                return
            }
            for message in messages {
                if tempo.isActive {
                    record(message, atMs: arrival.atMs)
                    tempo.enqueue(message, arrival: arrival)
                } else {
                    playWait(message, atMs: arrival.atMs)
                }
            }
        }
        midi.onPedal = { value in capture.pedal(monotonicMilliseconds(), value: value) }
        midi.onDelivered = { tempo.inputDelivered() }
        midi.onConnectionLost = {
            practice.deviceLost()
            tempo.deviceLost()
        }
        fakePiano.onControl = handleFakeControl
    }

    private func load(viewWidth: Double) async {
        let width = ScoreZoom.layoutWidth(forViewWidth: viewWidth, percent: zoom)
        guard viewWidth > 0, width != layoutWidth else { return }
        do {
            // UI tests pass `-uiTestScoreLoadDelay` (seconds) to hold the first layout, so taps really land
            // while the score loads.
            let delay = UserDefaults.standard.double(forKey: "uiTestScoreLoadDelay")
            if score == nil, delay > 0 {
                try? await Task.sleep(for: .seconds(delay))
                guard !Task.isCancelled else { return }
            }
            let loaded = try await ScoreEngine.shared.load(
                file, width: width, fingers: fingering.display(for: file.id))
            // A newer layout (zoom, rotation) replaced this one while it was drawn.
            guard !Task.isCancelled else { return }
            // A relayout keeps every note id (same seed, same file), so a running demo or session
            // keeps going on the new layout.
            let firstLayout = score == nil
            let sessionRunning = practice.session != nil
            score = loaded
            layoutWidth = width
            loadError = nil
            renderError = nil
            practice.noteIDPitch = loaded.pitches
            if firstLayout, !sessionRunning {
                // The section was chosen on the detail screen; keep it inside this score.
                practice.section = practice.section?.clamped(to: loaded.measureRange)
                loadDemo()
                runLaunch()
            }
        } catch  where score != nil {
            // A new layout failed: keep the one on screen and say why.
            renderError = String(localized: "The score could not be drawn at \(zoom)%: \(error.localizedDescription)")
        } catch {
            loadError = error.localizedDescription
        }
    }
}

/// Each profile's score zoom, under its own key: saving one profile's zoom never reads or rewrites
/// another's, so nothing read badly can overwrite them.
enum ScoreZoomPreference {
    static func key(for profileId: String) -> String { "scoreZoom.\(profileId)" }

    static func zoom(for profileId: String?) -> Int {
        guard let profileId, let saved = UserDefaults.standard.object(forKey: key(for: profileId)) as? Int else {
            return ScoreZoom.standard
        }
        return ScoreZoom.clamp(Double(saved))
    }

    static func remember(_ percent: Int, for profileId: String) {
        UserDefaults.standard.set(ScoreZoom.clamp(Double(percent)), forKey: key(for: profileId))
    }
}

extension Practice.Section {
    /// "Measures 1–4", or "Measures 1 (2nd time)–4" when the section starts at a repeated pass (R8.10).
    var title: String {
        guard fromOccurrence > 1 else { return String(localized: "Measures \(from)–\(to)") }
        let formatter = NumberFormatter()
        formatter.numberStyle = .ordinal
        let ordinal = formatter.string(from: NSNumber(value: fromOccurrence)) ?? "\(fromOccurrence)"
        return String(localized: "Measures \(from) (\(ordinal) time)–\(to)")
    }
}

/// A transient notice above the score: an icon, the text and its actions, e.g. Reconnect.
private struct PracticeBanner<Actions: View>: View {
    let text: String
    let systemImage: String
    let tint: Color
    /// For UI tests, on the text.
    var identifier: String?
    @ViewBuilder var actions: Actions

    var body: some View {
        HStack(spacing: 12) {
            Label {
                Text(text)
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier(identifier ?? "")
            } icon: {
                Image(systemName: systemImage)
                    .foregroundStyle(tint)
                    .accessibilityHidden(true)
            }
            .font(.callout)
            .frame(maxWidth: .infinity, alignment: .leading)
            actions
        }
        .modifier(BannerBackground(tint: tint))
    }
}

/// The banners' card: material above the score, edged in the banner's colour.
private struct BannerBackground: ViewModifier {
    let tint: Color

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(tint.opacity(0.45), lineWidth: 1))
            .shadow(color: .black.opacity(0.08), radius: 6, y: 2)
    }
}

/// What the finger numbers on screen depend on: what to show and the layout they are engraved into.
private struct FingerKey: Equatable {
    let display: FingerDisplay
    let layoutWidth: Int
}
