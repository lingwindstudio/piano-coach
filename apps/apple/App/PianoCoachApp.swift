import CoreMIDI
import Observation
import Practice
import ScoreCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

@main
struct PianoCoachApp: App {
    @State private var midi = MIDIManager()
    @State private var settings = AppSettings()
    @State private var fakePiano = FakePiano()
    @State private var profiles = ProfileModel()
    /// Shared by every profile: Home, Library and Settings read the same pieces.
    @State private var library = ScoreLibrary()
    /// Finger numbers on the score and the player's marks on each piece (A25).
    @State private var fingering = FingeringModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(midi)
                .environment(settings)
                .environment(fakePiano)
                .environment(profiles)
                .environment(library)
                .environment(profiles.practiceSettings)
                .environment(profiles.drills)
                .environment(fingering)
                .task(id: settings.fakePianoEnabled) {
                    fakePiano.onTopologyChange = midi.refresh
                    midi.outputRefusal = { [fakePiano] id in fakePiano.refusal(for: id) }
                    if settings.fakePianoEnabled { fakePiano.plugIn() } else { fakePiano.unplug() }
                }
                // All notes off to the connected piano when the app leaves, demo or not (R7).
                .onChange(of: scenePhase) { _, phase in
                    if phase == .background { midi.cleanUpConnectedPiano() }
                }
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.willTerminateNotification)) { _ in
                    midi.cleanUpConnectedPiano()
                }
        }
    }
}

/// Small user preferences.
@MainActor
@Observable
final class AppSettings {

    /// Shows the simulated test piano (`FakePiano`); also set by the launch argument `-fakePiano YES`.
    var fakePianoEnabled: Bool {
        didSet { UserDefaults.standard.set(fakePianoEnabled, forKey: FakePiano.enabledKey) }
    }

    init() {
        fakePianoEnabled = UserDefaults.standard.bool(forKey: FakePiano.enabledKey)
        // The demo output is no longer chosen by hand; it follows the connected piano.
        UserDefaults.standard.removeObject(forKey: "demo.destination")
    }
}

/// Opens the profile picker or the app's navigation shell, with the current profile's history.
struct RootView: View {
    @Environment(ProfileModel.self) private var profiles
    @AppStorage(Appearance.key) private var appearance = Appearance.system

    var body: some View {
        @Bindable var profiles = profiles
        Group {
            if let current = profiles.current, let history = profiles.history, !profiles.choosing {
                AppShell(profile: current)
                    .environment(history)
                    .id(current.id)
            } else if profiles.loaded {
                ProfilePickerView()
            } else {
                ProgressView()
            }
        }
        .alert(
            "Practice settings",
            isPresented: Binding(
                get: { profiles.practiceSettings.error != nil },
                set: { if !$0 { profiles.practiceSettings.error = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(profiles.practiceSettings.error ?? "")
        }
        .alert(
            "Note reading",
            isPresented: Binding(
                get: { profiles.drills.error != nil }, set: { if !$0 { profiles.drills.error = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(profiles.drills.error ?? "")
        }
        .alert(
            "Finding keys",
            isPresented: Binding(
                get: { profiles.keyDrills.error != nil }, set: { if !$0 { profiles.keyDrills.error = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(profiles.keyDrills.error ?? "")
        }
        .alert(
            "Takes",
            isPresented: Binding(
                get: { profiles.takes.error != nil }, set: { if !$0 { profiles.takes.error = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(profiles.takes.error ?? "")
        }
        .tint(Style.accent)
        .preferredColorScheme(appearance.colorScheme)
        .sheet(isPresented: $profiles.showProfiles) {
            ProfilesView()
        }
        .sheet(item: $profiles.editing) { target in
            ProfileEditor(target: target)
        }
        .alert(
            "Profiles",
            isPresented: Binding(get: { profiles.error != nil }, set: { if !$0 { profiles.error = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(profiles.error ?? "")
        }
    }
}
