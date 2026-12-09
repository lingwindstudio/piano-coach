import SwiftUI

/// On-screen piano, the fallback input when no MIDI device is connected (rule R2: same path as
/// MIDI). Expected keys are marked as a hint.
struct KeyboardView: View {
    var lowest: UInt8 = 36
    var highest: UInt8 = 96
    var height: CGFloat = 150
    var expected: Set<UInt8> = []
    /// Off in the finding keys drill: no "C4" under the C keys, and VoiceOver says only white or black key.
    var showsNames = true
    var onPress: (UInt8) -> Void
    var onRelease: (UInt8) -> Void

    @State private var pressed: Set<UInt8> = []

    private var whiteKeyWidth: CGFloat { 40 }
    private var blackKeyWidth: CGFloat { 24 }

    private var whiteKeys: [UInt8] { (lowest...highest).filter { !Self.isBlack($0) } }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                ZStack(alignment: .topLeading) {
                    HStack(spacing: 1) {
                        ForEach(whiteKeys, id: \.self) { pitch in
                            key(pitch, black: false)
                                .frame(width: whiteKeyWidth - 1, height: height)
                                .id(pitch)
                        }
                    }
                    ForEach((lowest...highest).filter(Self.isBlack), id: \.self) { pitch in
                        key(pitch, black: true)
                            .frame(width: blackKeyWidth, height: height * 0.6)
                            .offset(x: offset(ofBlack: pitch))
                    }
                }
            }
            .onAppear { proxy.scrollTo(UInt8(60), anchor: .center) }
            .onChange(of: expected) { _, pitches in
                if let target = pitches.min().map({ Self.isBlack($0) ? $0 - 1 : $0 }) {
                    withAnimation { proxy.scrollTo(target, anchor: .center) }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(Text("Piano keyboard"))
    }

    private func key(_ pitch: UInt8, black: Bool) -> some View {
        let isPressed = pressed.contains(pitch)
        return RoundedRectangle(cornerRadius: 4)
            .fill(isPressed ? Color.accentColor : (black ? Color.black : Color.white))
            .overlay(RoundedRectangle(cornerRadius: 4).stroke(Color.gray.opacity(0.6)))
            .overlay(alignment: .bottom) {
                VStack(spacing: 2) {
                    if expected.contains(pitch) {
                        Circle().fill(Color.orange).frame(width: 10, height: 10)
                    }
                    if showsNames, pitch % 12 == 0 {
                        Text("C\(Int(pitch) / 12 - 1)").font(.caption2).foregroundStyle(.secondary)
                    }
                }
                .padding(.bottom, 6)
            }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        if pressed.insert(pitch).inserted { onPress(pitch) }
                    }
                    .onEnded { _ in
                        if pressed.remove(pitch) != nil { onRelease(pitch) }
                    }
            )
            .accessibilityElement()
            .accessibilityLabel(showsNames ? Text(Self.name(of: pitch)) : black ? Text("Black key") : Text("White key"))
            .accessibilityAddTraits(.isButton)
            .accessibilityAction {
                onPress(pitch)
                onRelease(pitch)
            }
    }

    private func offset(ofBlack pitch: UInt8) -> CGFloat {
        let whitesBefore = whiteKeys.filter { $0 < pitch }.count
        return CGFloat(whitesBefore) * whiteKeyWidth - blackKeyWidth / 2
    }

    static func isBlack(_ pitch: UInt8) -> Bool {
        [1, 3, 6, 8, 10].contains(pitch % 12)
    }

    static func name(of pitch: UInt8) -> String {
        let names = ["C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B"]
        return "\(names[Int(pitch % 12)])\(Int(pitch) / 12 - 1)"
    }
}
