"""Export Verovio's view of each built-in score so platform tests can run without Verovio.

Usage: pip install verovio==6.4.1 && python fixtures/tools/export_verovio.py
Writes fixtures/verovio/<name>.timemap.json, <name>.mei and <name>.pitches.json (note id -> MIDI pitch),
plus <name>.page1.svg for the scores in SVG_SCORES, rendered with the apps' layout options.
The ids are deterministic because the toolkit uses xmlIdSeed=1, the same option the apps pass.
"""

import json
from pathlib import Path

import verovio

OPTIONS = {"xmlIdSeed": 1}
TIMEMAP_OPTIONS = {"includeMeasures": True, "includeRests": False}
RENDER_OPTIONS = {
    "xmlIdSeed": 1,
    "pageWidth": 1600,
    "pageHeight": 60000,
    "adjustPageHeight": True,
    "header": "none",
    "footer": "none",
    "svgViewBox": True,
    "breaks": "auto",
}
SVG_SCORES = {"twinkle", "fur-elise"}
# Library scores whose Verovio view a platform test needs: Clair de lune has two ties ending on one note.
LIBRARY_SCORES = ["debussy-clair-de-lune"]


def main() -> None:
    root = Path(__file__).resolve().parent.parent
    out_dir = root / "verovio"
    out_dir.mkdir(exist_ok=True)
    library = [
        root / "library" / "scores" / f"{name}.musicxml" for name in LIBRARY_SCORES
    ]
    for score in sorted((root / "scores").glob("*.musicxml")) + library:
        name = score.name.removesuffix(".musicxml")
        toolkit = verovio.toolkit()
        toolkit.setOptions(OPTIONS)
        if not toolkit.loadData(score.read_text(encoding="utf-8")):
            raise RuntimeError(f"Verovio could not load {score}")
        timemap = toolkit.renderToTimemap(TIMEMAP_OPTIONS)
        note_ids = sorted({note for entry in timemap for note in entry.get("on", [])})
        pitches = {
            note: toolkit.getMIDIValuesForElement(note)["pitch"] for note in note_ids
        }
        write(out_dir / f"{name}.timemap.json", json.dumps(timemap, indent=1))
        write(
            out_dir / f"{name}.pitches.json",
            json.dumps(pitches, indent=1, sort_keys=True),
        )
        write(out_dir / f"{name}.mei", toolkit.getMEI({}))
        if name in SVG_SCORES:
            toolkit.setOptions(RENDER_OPTIONS)
            toolkit.redoLayout()
            write(out_dir / f"{name}.page1.svg", toolkit.renderToSVG(1))
        print("exported", name, toolkit.getVersion())


def write(path: Path, text: str) -> None:
    path.write_text(text.rstrip("\n") + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
