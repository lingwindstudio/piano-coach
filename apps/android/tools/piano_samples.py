"""Builds the app's piano samples (AN37) from Salamander Grand Piano V3 (CC BY 3.0, Alexander Holm).

Changes made to the original recordings, as listed in NOTICE and the About screen:
4 of the 16 velocity layers (v4, v8, v12, v16), the 30 sampled notes (minor thirds from A0; the
notes between are pitch-shifted by the app), both microphones mixed to mono, resampled to 32 kHz,
the leading silence cut, shortened to 2.5-9 s with a fade-out, one gain for all, Ogg Vorbis.

Usage: python piano_samples.py <download cache dir>   (needs ffmpeg with libvorbis on PATH)
Writes apps/android/app/src/main/assets/piano/<midi>_<layer>.ogg; the output is committed.
"""

import os
import subprocess
import sys
import urllib.request
from collections.abc import Iterator

import numpy as np
from numpy.typing import NDArray

COMMIT = "3382bf9496bba2486f5ab0de55a264d1dfc38404"
BASE = f"https://raw.githubusercontent.com/sfzinstruments/SalamanderGrandPiano/{COMMIT}/Samples/"
LAYERS = ["v4", "v8", "v12", "v16"]
NAMES = ["A", "C", "D#", "F#"]
RATE = 32000
FADE = 0.4
Pcm = NDArray[np.float32]
"""Mono float32 samples at RATE."""

OUT = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "..",
    "app",
    "src",
    "main",
    "assets",
    "piano",
)


def roots() -> Iterator[tuple[int, str]]:
    """(midi, Salamander name) for A0, C1, D#1 ... C8."""
    for i in range(30):
        midi = 21 + 3 * i
        octave = (midi - 12) // 12
        yield midi, f"{NAMES[i % 4]}{octave}"


def seconds(midi: int) -> float:
    """How long the sample of [midi] is kept: 9 s at A0 down to 2.5 s in the treble."""
    return min(9.0, max(2.5, 9.0 - (midi - 21) * 0.08))


def decode(path: str) -> Pcm:
    """[path] decoded by ffmpeg to mono float32 at RATE."""
    raw = subprocess.run(
        [
            "ffmpeg",
            "-v",
            "error",
            "-i",
            path,
            "-ac",
            "1",
            "-ar",
            str(RATE),
            "-f",
            "f32le",
            "-",
        ],
        check=True,
        capture_output=True,
    ).stdout
    return np.frombuffer(raw, dtype="<f4").copy()


def main() -> None:
    cache = sys.argv[1]
    os.makedirs(cache, exist_ok=True)
    os.makedirs(OUT, exist_ok=True)
    clips: dict[tuple[int, int], Pcm] = {}  # (midi, layer index) -> trimmed clip
    for midi, name in roots():
        for layer, v in enumerate(LAYERS):
            src = os.path.join(cache, f"{name}{v}.flac")
            if not os.path.exists(src):
                urllib.request.urlretrieve(
                    BASE + urllib.request.quote(f"{name}{v}.flac"), src
                )
            x = decode(src)
            # Cut the silence before the hammer: start 2 ms before the first sample above -50 dBFS of its peak.
            start = max(
                0, int(np.argmax(np.abs(x) > np.abs(x).max() * 0.00316)) - RATE // 500
            )
            x = x[start : start + int(seconds(midi) * RATE)]
            n = int(FADE * RATE)
            x[-n:] *= np.linspace(1.0, 0.0, n) ** 2
            clips[(midi, layer)] = x
    gain = 0.9 / max(np.abs(x).max() for x in clips.values())
    for (midi, layer), x in clips.items():
        dst = os.path.join(OUT, f"{midi:03d}_{layer}.ogg")
        subprocess.run(
            [
                "ffmpeg",
                "-v",
                "error",
                "-y",
                "-f",
                "f32le",
                "-ar",
                str(RATE),
                "-ac",
                "1",
                "-i",
                "-",
                "-c:a",
                "libvorbis",
                "-q:a",
                "4",
                "-map_metadata",
                "-1",
                "-fflags",
                "+bitexact",
                dst,
            ],
            input=(x * gain).astype("<f4").tobytes(),
            check=True,
        )
    print(
        f"{len(clips)} samples, gain {gain:.3f}, {sum(os.path.getsize(os.path.join(OUT, f)) for f in os.listdir(OUT)) / 1e6:.1f} MB"
    )


if __name__ == "__main__":
    main()
