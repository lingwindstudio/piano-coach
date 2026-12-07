import AVFoundation
import XCTest

@testable import PianoCoach

/// Renders the bundled piano sound offline through AVAudioUnitSampler, as the speaker output plays it (A35).
@MainActor
final class PianoSoundRenderTests: XCTestCase {
    private static let rate = 44_100.0

    /// An offline AVAudioEngine around a sampler with the first loadable of `candidates`.
    @MainActor
    private final class Rig {
        let engine = AVAudioEngine()
        let sampler = AVAudioUnitSampler()
        let loaded: (sound: PianoSound, warning: String?)
        private let buffer: AVAudioPCMBuffer

        init(candidates: [(PianoSound, URL?)] = PianoSound.bundled()) throws {
            engine.attach(sampler)
            engine.connect(sampler, to: engine.mainMixerNode, format: nil)
            let format = try XCTUnwrap(
                AVAudioFormat(standardFormatWithSampleRate: PianoSoundRenderTests.rate, channels: 2))
            try engine.enableManualRenderingMode(.offline, format: format, maximumFrameCount: 4096)
            loaded = PianoSound.load(into: sampler, candidates: candidates)
            try engine.start()
            buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: engine.manualRenderingFormat, frameCapacity: 4096))
        }

        /// The next `seconds` of the left channel.
        func render(_ seconds: Double) throws -> [Float] {
            var out: [Float] = []
            var left = Int(seconds * PianoSoundRenderTests.rate)
            while left > 0 {
                let status = try engine.renderOffline(AVAudioFrameCount(min(left, 4096)), to: buffer)
                XCTAssertEqual(status, .success)
                let channel = try XCTUnwrap(buffer.floatChannelData)[0]
                out.append(contentsOf: UnsafeBufferPointer(start: channel, count: Int(buffer.frameLength)))
                left -= Int(buffer.frameLength)
            }
            return out
        }

        /// Silence: all notes and the pedal released, then enough time for any release to end.
        func reset() throws {
            sampler.sendController(64, withValue: 0, onChannel: 0)
            for pitch in UInt8(0)...127 {
                sampler.stopNote(pitch, onChannel: 0)
            }
            _ = try render(1.5)
        }
    }

    private static func slice(_ x: [Float], _ from: Double, _ to: Double) -> [Float] {
        Array(x[Int(from * rate)..<min(x.count, Int(to * rate))])
    }

    private static func rms(_ x: [Float], _ from: Double, _ to: Double) -> Float {
        let s = slice(x, from, to)
        return (s.reduce(0) { $0 + $1 * $1 } / Float(max(s.count, 1))).squareRoot()
    }

    /// Power of `x` (already windowed) at the first six harmonics of `f0`.
    private static func harmonicPower(_ x: [Double], _ f0: Double) -> Double {
        var total = 0.0
        for harmonic in 1...6 {
            let w = 2 * Double.pi * f0 * Double(harmonic) / rate
            var re = 0.0
            var im = 0.0
            for (i, v) in x.enumerated() {
                re += v * cos(w * Double(i))
                im -= v * sin(w * Double(i))
            }
            total += re * re + im * im
        }
        return total
    }

    private static func hann(_ x: [Float]) -> [Double] {
        let n = Double(x.count - 1)
        return x.enumerated().map { i, v in Double(v) * (0.5 - 0.5 * cos(2 * Double.pi * Double(i) / n)) }
    }

    func testTheGrandPianoLoads() throws {
        let rig = try Rig()
        XCTAssertEqual(rig.loaded.sound, .grand)
        XCTAssertNil(rig.loaded.warning)
    }

    /// Sampled roots and the semitones pitch-shifted from them, in the 22.05 kHz bass and 32 kHz treble.
    func testEveryNoteSoundsAtItsPitch() throws {
        let rig = try Rig()
        for pitch: UInt8 in [45, 52, 59, 60, 61, 69, 88] {
            rig.sampler.startNote(pitch, withVelocity: 90, onChannel: 0)
            let x = try rig.render(1.2)
            try rig.reset()
            let f0 = 440 * pow(2, (Double(pitch) - 69) / 12)
            let window = Self.hann(Self.slice(x, 0.15, 1.15))
            let atPitch = Self.harmonicPower(window, f0)
            let semitoneOff = max(
                Self.harmonicPower(window, f0 * pow(2, 1.0 / 12)),
                Self.harmonicPower(window, f0 / pow(2, 1.0 / 12)))
            XCTAssertGreaterThan(atPitch, 4 * semitoneOff, "MIDI \(pitch)")
        }
    }

    /// A struck note decays while held and dies away within the release once the key is up.
    func testTheEnvelopeDecaysWhileHeldAndEndsAfterRelease() throws {
        let rig = try Rig()
        rig.sampler.startNote(60, withVelocity: 100, onChannel: 0)
        let held = try rig.render(0.6)
        rig.sampler.stopNote(60, onChannel: 0)
        let released = try rig.render(0.8)
        let attack = Self.rms(held, 0, 0.1)
        let ringing = Self.rms(held, 0.4, 0.6)
        XCTAssertGreaterThan(attack, 0.01)
        XCTAssertLessThan(ringing, attack)
        XCTAssertGreaterThan(ringing, attack * 0.05)
        XCTAssertLessThan(Self.rms(released, 0.5, 0.8), ringing * 0.02)
    }

    /// With the sustain pedal down the note keeps sounding after the key is up, and stops when it lifts.
    func testTheSustainPedalHoldsReleasedNotes() throws {
        let rig = try Rig()
        rig.sampler.sendController(64, withValue: 127, onChannel: 0)
        rig.sampler.startNote(60, withVelocity: 100, onChannel: 0)
        let held = try rig.render(0.5)
        rig.sampler.stopNote(60, onChannel: 0)
        let pedalled = try rig.render(0.8)
        rig.sampler.sendController(64, withValue: 0, onChannel: 0)
        let lifted = try rig.render(0.8)
        let ringing = Self.rms(held, 0.3, 0.5)
        XCTAssertGreaterThan(ringing, 0.005)
        // The recording itself decays to about half by then; without the pedal the release is ~50 dB down.
        XCTAssertGreaterThan(Self.rms(pedalled, 0.1, 0.3), ringing * 0.2)
        XCTAssertLessThan(Self.rms(lifted, 0.5, 0.8), ringing * 0.02)
    }

    func testHarderNotesAreLouder() throws {
        let rig = try Rig()
        var levels: [Float] = []
        for velocity: UInt8 in [30, 60, 90, 120] {
            rig.sampler.startNote(60, withVelocity: velocity, onChannel: 0)
            levels.append(Self.rms(try rig.render(0.3), 0, 0.3))
            try rig.reset()
        }
        XCTAssertEqual(levels, levels.sorted(), "\(levels)")
        XCTAssertGreaterThan(levels[3], levels[0] * 2, "\(levels)")
    }

    /// A grand that can't be loaded falls back to the upright, which still plays; with nothing loadable the
    /// sampler's default tone is used.
    func testAnUnloadableGrandFallsBackToTheUpright() throws {
        let broken = FileManager.default.temporaryDirectory.appending(path: "broken-\(UUID()).sf2")
        try Data("not a SoundFont".utf8).write(to: broken)
        defer { try? FileManager.default.removeItem(at: broken) }
        let upright = PianoSound.bundled().first { $0.0 == .upright }?.1
        XCTAssertNotNil(upright)

        let rig = try Rig(candidates: [(.grand, broken), (.upright, upright)])
        XCTAssertEqual(rig.loaded.sound, .upright)
        XCTAssertNotNil(rig.loaded.warning)
        rig.sampler.startNote(60, withVelocity: 100, onChannel: 0)
        XCTAssertGreaterThan(Self.rms(try rig.render(0.3), 0, 0.3), 0.005)

        let none = try Rig(candidates: [(.grand, nil), (.upright, nil)])
        XCTAssertEqual(none.loaded.sound, .defaultTone)
        XCTAssertNotNil(none.loaded.warning)
    }
}
