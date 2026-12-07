import SwiftUI

/// About the app and third-party notices (Backlog A10). Verovio is LGPL-3.0 and ships as a separate,
/// replaceable dynamic framework; the full notices for everything bundled are in ThirdPartyNotices.txt.
struct AboutView: View {
    @State private var verovioRuntimeVersion = ""
    /// Pieces from the private lingshf/scores checkout, credited with the built-in ones.
    private let privatePieces: [ScoreFile]

    init(privatePieces: [ScoreFile] = []) {
        self.privatePieces = privatePieces
    }

    private static let repository = URL(string: "https://github.com/lingwindstudio/piano-coach")!
    private static let buildInstructions = repository.appending(path: "tree/main/apps/apple")

    var body: some View {
        List {
            SwiftUI.Section {
                LabeledContent("Version", value: Self.appVersion)
                Text(Self.copyright)
                    .accessibilityIdentifier("aboutCopyright")
                Text("Practise piano from a score with your digital piano over MIDI.")
                Link("Source code", destination: Self.repository)
            } header: {
                Text("Piano Coach")
            }

            SwiftUI.Section {
                Text(
                    """
                    Music notation is engraved by Verovio (https://www.verovio.org), © RISM Digital Center and \
                    contributors, licensed under the GNU Lesser General Public License v3.0.
                    The app links an unmodified Verovio dynamically as Verovio.framework. You may replace it with \
                    your own build: get the source, rebuild it with the app's build script, replace \
                    Frameworks/Verovio.framework inside the app and re-sign it.
                    """)
                if !verovioRuntimeVersion.isEmpty {
                    LabeledContent("Running version", value: verovioRuntimeVersion)
                }
                Link("Verovio \(Self.verovioVersion) source", destination: Self.verovioSource)
                Link("Build script and relinking instructions", destination: Self.buildInstructions)
                resourceText("GNU LGPL v3.0", name: "COPYING.LESSER", subdirectory: "VerovioData")
                resourceText("GNU GPL v3.0", name: "COPYING", subdirectory: "VerovioData")
            } header: {
                Text("Verovio \(Self.verovioVersion)")
            }

            SwiftUI.Section {
                Text(
                    """
                    Piano sound: "Salamander Grand Piano V3" by Alexander Holm \
                    (https://github.com/sfzinstruments/SalamanderGrandPiano), licensed under Creative Commons \
                    Attribution 3.0 (CC BY 3.0, https://creativecommons.org/licenses/by/3.0/). Trimmed for this \
                    app: 4 velocity layers, 30 notes, mono, resampled, shortened. Neither the author nor the \
                    licensor endorses Piano Coach.
                    """)
                resourceText("Salamander Grand Piano changes", name: "NOTICE.txt", subdirectory: "GrandPiano")
                resourceText("CC BY 3.0", name: "LICENSE-CC-BY-3.0.txt", subdirectory: "GrandPiano")
                Text(
                    """
                    Fallback sound: "Upright Piano KW" (small, 2019-07-03) from the FreePats project \
                    (https://freepats.zenvoid.org), recorded by Gonzalo and Roberto from a Kawai upright piano. \
                    Dedicated to the public domain under Creative Commons CC0 1.0.
                    """)
                resourceText("CC0 1.0 Universal", name: "LICENSE-CC0.txt", subdirectory: "PianoSound")
            } header: {
                Text("Piano sound")
            }

            SwiftUI.Section {
                Text(
                    """
                    Verovio's bundled music and text fonts (Bravura, Petaluma, Leipzig, Leland, Gootville, \
                    Liberation) are licensed under the SIL Open Font License 1.1. Verovio also includes humlib \
                    and midifile (BSD 2-Clause), pugixml, jsonxx, miniz-cpp and tuning-library (MIT), and \
                    public-domain miniz and CRC code.
                    """)
                NavigationLink("All third-party notices") {
                    NoticeText(title: "Third-party notices", text: Self.text(named: "ThirdPartyNotices.txt"))
                }
            } header: {
                Text("Fonts and libraries")
            }

            SwiftUI.Section {
                Text(
                    """
                    The built-in pieces are public-domain works: most are arranged for this app, and some \
                    come unchanged from PDMX / MuseScore.com, each under the licence in its line below. Scores \
                    you import stay on this device, and pieces from your private scores folder are read from it; neither is \
                    ever part of the app download.
                    """)
                ForEach((ScoreFile.bundled() + privatePieces).filter { $0.attribution != nil }) { file in
                    Text(file.attribution ?? "")
                        .font(.footnote)
                }
            } header: {
                Text("Scores")
            }
        }
        .navigationTitle("About")
        .task {
            verovioRuntimeVersion = (try? await ScoreEngine.shared.version()) ?? ""
        }
    }

    @ViewBuilder
    private func resourceText(_ title: LocalizedStringKey, name: String, subdirectory: String) -> some View {
        if let text = Self.text(named: name, subdirectory: subdirectory) {
            NavigationLink(title) {
                NoticeText(title: title, text: text)
            }
        }
    }

    /// The publisher line from Info.plist (NSHumanReadableCopyright). The app is proprietary.
    private static var copyright: String {
        Bundle.main.infoDictionary?["NSHumanReadableCopyright"] as? String ?? "© 2026 lingshf. All rights reserved."
    }

    private static var appVersion: String {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        return "\(version) (\(build))"
    }

    /// The version Verovio.framework was built from (its Info.plist), which names the upstream source tag.
    private static var verovioVersion: String {
        Bundle(identifier: "org.rism-digital.verovio")?.infoDictionary?["CFBundleShortVersionString"] as? String
            ?? "6.4.1"
    }

    private static var verovioSource: URL {
        URL(string: "https://github.com/rism-digital/verovio/releases/tag/version-\(verovioVersion)")!
    }

    private static func text(named name: String, subdirectory: String? = nil) -> String? {
        Bundle.main.url(forResource: name, withExtension: nil, subdirectory: subdirectory)
            .flatMap { try? String(contentsOf: $0, encoding: .utf8) }
    }
}

/// A long licence or notice text, selectable so it can be copied.
private struct NoticeText: View {
    let title: LocalizedStringKey
    let text: String?

    var body: some View {
        ScrollView {
            Text(text ?? String(localized: "This text is missing from this build."))
                .font(.caption.monospaced())
                .textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding()
        }
        .navigationTitle(title)
    }
}
