import Observation
import Practice
import SwiftUI

/// The top-level destinations (docs/ux.md Navigation): Home, Library and History, with Settings at the bottom.
enum AppSection: String, Hashable, CaseIterable, Identifiable {
    case home, library, history, settings

    var id: Self { self }

    var title: LocalizedStringKey {
        switch self {
        case .home: "Home"
        case .library: "Library"
        case .history: "History"
        case .settings: "Settings"
        }
    }

    var systemImage: String {
        switch self {
        case .home: "house"
        case .library: "books.vertical"
        case .history: "clock.arrow.circlepath"
        case .settings: "gearshape"
        }
    }
}

/// How the practice screen opens: ready to start, starting a pass, playing the demo, or playing one of the piece's
/// takes (P17), then the demo after it when comparing.
enum PracticeLaunch: Hashable {
    case ready, start, listen
    case take(id: String, compare: Bool)
}

/// A screen opened on top of a destination: a piece's detail, or its practice screen.
enum PieceRoute: Hashable {
    case detail(ScoreFile)
    case practice(ScoreFile, PracticeLaunch)

    var file: ScoreFile {
        switch self {
        case .detail(let file), .practice(let file, _): file
        }
    }
}

/// Where the player is: the chosen destination and the pieces opened on top of it.
@MainActor
@Observable
final class AppNavigation {
    var section: AppSection? = .home
    /// The piece opened from Home or the Library (its detail, then its practice screen), on top of the
    /// destination.
    var path: [PieceRoute] = []
    /// On iPhone the split view shows one column: the destination, unless the player goes back to the list.
    var compactColumn = NavigationSplitViewColumn.detail
    /// The sidebar shows beside a destination; an open piece gets the whole width.
    var columns = NavigationSplitViewVisibility.all
    /// The piano connection sheet (`DevicesView`).
    var showDevices = false
    /// The note reading drill (A36), full screen over everything.
    var showDrill = false
    /// The finding keys drill (A37), full screen over everything.
    var showKeyDrill = false

    func show(_ section: AppSection) {
        self.section = section
        path = []
        compactColumn = .detail
    }

    /// The piece's detail, with its practice settings.
    func open(_ file: ScoreFile) {
        path = [.detail(file)]
    }

    /// Straight to the piece's practice screen (Continue), with its detail one step back.
    func practise(_ file: ScoreFile) {
        path = [.detail(file), .practice(file, .ready)]
    }
}

/// The sidebar with Home, Library and History and Settings at its bottom; on iPhone it collapses to a stack
/// that opens on Home, with the list one step back.
struct AppShell: View {
    let profile: Profile
    @State private var navigation = AppNavigation()

    var body: some View {
        @Bindable var navigation = navigation
        NavigationSplitView(
            columnVisibility: $navigation.columns, preferredCompactColumn: $navigation.compactColumn
        ) {
            List(selection: $navigation.section) {
                ForEach([AppSection.home, .library, .history]) { section in
                    NavigationLink(value: section) {
                        Label(section.title, systemImage: section.systemImage)
                    }
                    .accessibilityIdentifier("sidebar.\(section.rawValue)")
                }
            }
            .navigationTitle("Piano Coach")
            .safeAreaInset(edge: .bottom) {
                settingsRow
            }
        } detail: {
            NavigationStack(path: $navigation.path) {
                destination
                    .navigationDestination(for: PieceRoute.self) { route in
                        switch route {
                        case .detail(let file):
                            PieceDetailView(file: file)
                                .id(file.id)
                        case .practice(let file, let launch):
                            ScoreScreen(file: file, launch: launch, showDevices: $navigation.showDevices)
                                .id(file.id)
                        }
                    }
            }
        }
        // Beside the screen, also in portrait, rather than an overlay that hides it (docs/ux.md Platforms).
        .navigationSplitViewStyle(.balanced)
        .environment(navigation)
        .sheet(isPresented: $navigation.showDevices) {
            DevicesView()
        }
        .fullScreenCover(isPresented: $navigation.showDrill) {
            NoteDrillScreen(kind: .notes)
        }
        .fullScreenCover(isPresented: $navigation.showKeyDrill) {
            NoteDrillScreen(kind: .keys)
        }
        .onChange(of: navigation.section) { _, _ in
            navigation.path = []
        }
        .onChange(of: navigation.path) { _, path in
            navigation.columns = path.isEmpty ? .all : .detailOnly
        }
    }

    @ViewBuilder
    private var destination: some View {
        switch navigation.section ?? .home {
        case .home: HomeView(profile: profile)
        case .library: LibraryView()
        case .history: HistoryView()
        case .settings: SettingsView()
        }
    }

    private var settingsRow: some View {
        let selected = navigation.section == .settings
        return VStack(spacing: 0) {
            Divider()
            Button {
                navigation.show(.settings)
            } label: {
                Label(AppSection.settings.title, systemImage: AppSection.settings.systemImage)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .padding(.horizontal, 20)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .foregroundStyle(selected ? Style.accent : Color.primary)
            .accessibilityAddTraits(selected ? .isSelected : [])
            .accessibilityIdentifier("sidebar.settings")
            .padding(.vertical, 4)
        }
        .background(.bar)
    }
}

/// Top right on every top-level screen (docs/ux.md Navigation): the piano status, the profile and Settings.
struct TopLevelToolbar: ViewModifier {
    @Environment(AppNavigation.self) private var navigation

    func body(content: Content) -> some View {
        content.toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                PianoStatusPill()
                ProfileAvatarButton()
                Button {
                    navigation.show(.settings)
                } label: {
                    Label("Settings", systemImage: "gearshape")
                }
                .accessibilityIdentifier("openSettings")
            }
        }
    }
}

/// The piano connection in a few words, with its colour.
struct PianoStatus {
    let title: String
    let detail: String
    let action: String
    let colour: Color

    init(_ connection: MIDIManager.ConnectionState) {
        switch connection {
        case .connected(let device):
            title = device.name
            detail = String(localized: "Connected and ready to practise.")
            action = String(localized: "Choose piano…")
            colour = Style.good
        case .lost(let device):
            title = String(localized: "Disconnected")
            detail = String(localized: "\(device.name) disconnected. Reconnect it to practise.")
            action = String(localized: "Reconnect")
            colour = Style.tryAgain
        case .none:
            title = String(localized: "No piano")
            detail = String(localized: "Connect your digital piano by USB or Bluetooth to practise.")
            action = String(localized: "Connect piano")
            colour = Color.secondary
        }
    }
}

/// A small pill with the piano's state; tapping it shows the state and a way to (re)connect.
struct PianoStatusPill: View {
    @Environment(MIDIManager.self) private var midi
    @Environment(AppNavigation.self) private var navigation
    @Environment(\.horizontalSizeClass) private var sizeClass
    @State private var showPopover = false

    var body: some View {
        let status = PianoStatus(midi.connection)
        Button {
            showPopover = true
        } label: {
            HStack(spacing: 6) {
                Circle()
                    .fill(status.colour)
                    .frame(width: 8, height: 8)
                if sizeClass == .compact {
                    Image(systemName: "pianokeys")
                } else {
                    Text(status.title)
                        .lineLimit(1)
                        .frame(maxWidth: 160)
                }
            }
            .font(.subheadline.weight(.medium))
            .foregroundStyle(.primary)
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .background(.quaternary, in: Capsule())
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("Piano: \(status.title)"))
        .accessibilityIdentifier("pianoStatus")
        .popover(isPresented: $showPopover) {
            VStack(alignment: .leading, spacing: 12) {
                Label {
                    Text(status.title)
                } icon: {
                    Circle().fill(status.colour).frame(width: 10, height: 10)
                }
                .font(.headline)
                Text(status.detail)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Button(status.action) {
                    showPopover = false
                    // The connection sheet opens once the popover has gone.
                    Task {
                        try? await Task.sleep(for: .milliseconds(400))
                        navigation.showDevices = true
                    }
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("pianoStatusAction")
            }
            .padding()
            .frame(width: 300, alignment: .leading)
            .presentationCompactAdaptation(.popover)
        }
    }
}

/// The current profile's initials; tapping switches profile.
struct ProfileAvatarButton: View {
    @Environment(ProfileModel.self) private var profiles

    var body: some View {
        if let profile = profiles.current {
            Button {
                profiles.choosing = true
            } label: {
                InitialsAvatar(nickname: profile.nickname, size: 30)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("Switch profile"))
            .accessibilityValue(Text(profile.nickname))
            .accessibilityIdentifier("switchProfile")
        }
    }
}

/// A plain avatar: the nickname's first letter in the accent colour (docs/ux.md Profiles).
struct InitialsAvatar: View {
    let nickname: String
    var size: CGFloat = 30

    var body: some View {
        Text(nickname.first.map { String($0).uppercased() } ?? "?")
            .font(.system(size: size * 0.45, weight: .semibold))
            .foregroundStyle(Style.accent)
            .frame(width: size, height: size)
            .background(Style.accent.opacity(0.15), in: Circle())
            .accessibilityHidden(true)
    }
}
