"""Builds the app's grand piano sound (A35) from Salamander Grand Piano V3 (CC BY 3.0, Alexander Holm).

The recipe follows Android's apps/android/tools/piano_samples.py (AN37), but writes one SoundFont 2 for
AVAudioUnitSampler. Changes made to the original recordings, as listed in NOTICE and the About screen:
4 of the 16 velocity layers (v4, v8, v12, v16), the 30 sampled notes (minor thirds from A0; each one
also plays the semitone above and below), both microphones mixed to mono, resampled to 22.05 kHz below
middle C and 32 kHz from it, the leading silence cut, shortened to 2.5-9 s with a fade-out, one gain for
all, 16-bit PCM.

Usage: python salamander_sf2.py <download cache dir> <output dir>   (pip: numpy scipy soundfile)
Writes <output dir>/GrandPiano/{GrandPiano.sf2,NOTICE.txt,LICENSE-CC-BY-3.0.txt}; CI caches it, it is
not committed.
"""

import os
import shutil
import struct
import sys
import urllib.parse
import urllib.request
from collections.abc import Iterator
from math import gcd, log2

import numpy as np
import soundfile
from numpy.typing import NDArray
from scipy.signal import resample_poly

COMMIT = "3382bf9496bba2486f5ab0de55a264d1dfc38404"
BASE = f"https://raw.githubusercontent.com/sfzinstruments/SalamanderGrandPiano/{COMMIT}/Samples/"
LAYERS = ["v4", "v8", "v12", "v16"]
# Highest velocity of each layer, as Android's synth (kLayerTop).
LAYER_TOP = [48, 72, 100, 127]
NAMES = ["A", "C", "D#", "F#"]
FADE = 0.4
# Seconds the sound takes to die away after the key (or the pedal) is released.
RELEASE = 0.35
# How much velocity lowers the volume inside a layer (centibels at velocity 0); the layers already
# differ in loudness, so this is milder than the SoundFont default of 960.
VELOCITY_CB = 300
HERE = os.path.dirname(os.path.abspath(__file__))
Pcm = NDArray[np.float32]


def roots() -> Iterator[tuple[int, str]]:
    """(midi, Salamander name) for A0, C1, D#1 ... C8."""
    for i in range(30):
        midi = 21 + 3 * i
        yield midi, f"{NAMES[i % 4]}{(midi - 12) // 12}"


def seconds(midi: int) -> float:
    """How long the sample of [midi] is kept: 9 s at A0 down to 2.5 s in the treble."""
    return min(9.0, max(2.5, 9.0 - (midi - 21) * 0.08))


def rate(midi: int) -> int:
    """Sample rate of [midi]: below middle C the partials above 11 kHz are inaudible, so 22.05 kHz."""
    return 22050 if midi < 60 else 32000


def decode(path: str, to: int) -> Pcm:
    """[path] decoded to mono float32 at [to] Hz."""
    x, sr = soundfile.read(path, dtype="float32", always_2d=True)
    x = x.mean(axis=1)
    g = gcd(sr, to)
    return resample_poly(x, to // g, sr // g).astype(np.float32)


def chunk(tag: bytes, data: bytes) -> bytes:
    pad = b"\0" if len(data) % 2 else b""
    return tag + struct.pack("<I", len(data)) + data + pad


def listchunk(kind: bytes, *chunks: bytes) -> bytes:
    return chunk(b"LIST", kind + b"".join(chunks))


def name20(s: str) -> bytes:
    return s.encode("ascii")[:19].ljust(20, b"\0")


def zstr(s: str) -> bytes:
    b = s.encode("ascii") + b"\0"
    return b + (b"\0" if len(b) % 2 else b"")


def gen(op: int, amount: int) -> bytes:
    return struct.pack("<Hh", op, amount)


def gen_range(op: int, lo: int, hi: int) -> bytes:
    return struct.pack("<HBB", op, lo, hi)


def build_sf2(clips: dict[tuple[int, int], Pcm]) -> bytes:
    """One preset (bank 0, program 0) with one instrument of 30 x 4 zones, one sample each."""
    pcm = bytearray()
    shdr = bytearray()
    igen = bytearray()
    ibag = bytearray()
    imod = bytearray()
    midis = sorted({m for m, _ in clips})

    # Global zone: release time and a milder velocity-to-volume curve (it replaces the default
    # modulator with the same source, destination and transform).
    ibag += struct.pack("<HH", 0, 0)
    imod += struct.pack("<HHhHH", 0x0502, 48, VELOCITY_CB, 0, 0)
    igen += gen(38, round(1200 * log2(RELEASE)))
    sample_id = 0
    for r, midi in enumerate(midis):
        lo_key = 0 if r == 0 else midi - 1
        hi_key = 127 if r == len(midis) - 1 else midi + 1
        for layer in range(len(LAYERS)):
            x = clips[(midi, layer)]
            start = len(pcm) // 2
            pcm += np.clip(np.round(x * 32767), -32768, 32767).astype("<i2").tobytes()
            end = len(pcm) // 2
            pcm += b"\0" * (
                46 * 2
            )  # the 46 zero samples the format requires after each sample
            shdr += struct.pack(
                "<20sIIIIIBbHH",
                name20(f"{midi:03d}_{LAYERS[layer]}"),
                start,
                end,
                start
                + 8,  # unused (no looping), but kept inside the sample as the format asks
                end - 8,
                rate(midi),
                midi,
                0,
                0,
                1,  # mono
            )
            vel_lo = 0 if layer == 0 else LAYER_TOP[layer - 1] + 1
            ibag += struct.pack("<HH", len(igen) // 4, len(imod) // 10)
            igen += gen_range(43, lo_key, hi_key)
            igen += gen_range(44, vel_lo, LAYER_TOP[layer])
            igen += gen(58, midi)
            igen += gen(53, sample_id)
            sample_id += 1
    shdr += struct.pack("<20sIIIIIBbHH", name20("EOS"), 0, 0, 0, 0, 0, 0, 0, 0, 0)
    ibag += struct.pack("<HH", len(igen) // 4, len(imod) // 10)
    igen += gen(0, 0)
    imod += b"\0" * 10
    inst = struct.pack("<20sH", name20("Salamander Grand"), 0) + struct.pack(
        "<20sH", name20("EOI"), len(ibag) // 4 - 1
    )
    phdr = struct.pack("<20sHHHIII", name20("Salamander Grand"), 0, 0, 0, 0, 0, 0)
    phdr += struct.pack("<20sHHHIII", name20("EOP"), 0, 0, 1, 0, 0, 0)
    pbag = struct.pack("<HH", 0, 0) + struct.pack("<HH", 1, 0)
    pmod = b"\0" * 10
    pgen = gen(41, 0) + gen(0, 0)

    info = listchunk(
        b"INFO",
        chunk(b"ifil", struct.pack("<HH", 2, 1)),
        chunk(b"isng", zstr("EMU8000")),
        chunk(b"INAM", zstr("Salamander Grand Piano V3 (trimmed)")),
        chunk(b"IENG", zstr("Alexander Holm")),
        chunk(b"ICOP", zstr("CC BY 3.0 Alexander Holm")),
        chunk(
            b"ICMT",
            zstr("Trimmed for Piano Coach by apps/apple/SoundFont/salamander_sf2.py"),
        ),
    )
    sdta = listchunk(b"sdta", chunk(b"smpl", bytes(pcm)))
    pdta = listchunk(
        b"pdta",
        chunk(b"phdr", phdr),
        chunk(b"pbag", pbag),
        chunk(b"pmod", pmod),
        chunk(b"pgen", pgen),
        chunk(b"inst", inst),
        chunk(b"ibag", bytes(ibag)),
        chunk(b"imod", bytes(imod)),
        chunk(b"igen", bytes(igen)),
        chunk(b"shdr", bytes(shdr)),
    )
    return chunk(b"RIFF", b"sfbk" + info + sdta + pdta)


def main() -> None:
    cache, out = sys.argv[1], os.path.join(sys.argv[2], "GrandPiano")
    os.makedirs(cache, exist_ok=True)
    os.makedirs(out, exist_ok=True)
    clips: dict[tuple[int, int], Pcm] = {}  # (midi, layer index) -> trimmed clip
    for midi, name in roots():
        sr = rate(midi)
        for layer, v in enumerate(LAYERS):
            src = os.path.join(cache, f"{name}{v}.flac")
            if not os.path.exists(src):
                urllib.request.urlretrieve(
                    BASE + urllib.parse.quote(f"{name}{v}.flac"), src + ".part"
                )
                os.replace(src + ".part", src)
            x = decode(src, sr)
            # Cut the silence before the hammer: start 2 ms before the first sample above -50 dBFS of its peak.
            start = max(
                0, int(np.argmax(np.abs(x) > np.abs(x).max() * 0.00316)) - sr // 500
            )
            x = x[start : start + int(seconds(midi) * sr)].copy()
            n = int(FADE * sr)
            x[-n:] *= np.linspace(1.0, 0.0, n, dtype=np.float32) ** 2
            clips[(midi, layer)] = x
    gain = 0.9 / max(np.abs(x).max() for x in clips.values())
    clips = {key: x * gain for key, x in clips.items()}
    with open(os.path.join(out, "GrandPiano.sf2"), "wb") as f:
        f.write(build_sf2(clips))
    shutil.copy(
        os.path.join(HERE, "SalamanderGrandPiano-NOTICE.txt"),
        os.path.join(out, "NOTICE.txt"),
    )
    shutil.copy(
        os.path.join(HERE, "SalamanderGrandPiano-CC-BY-3.0.txt"),
        os.path.join(out, "LICENSE-CC-BY-3.0.txt"),
    )
    size = os.path.getsize(os.path.join(out, "GrandPiano.sf2"))
    print(f"{len(clips)} samples, gain {gain:.3f}, {size / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
