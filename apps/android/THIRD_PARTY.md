# Third-party components in the Android app

| Component | Version | License | How it ships |
| --- | --- | --- | --- |
| [Verovio](https://github.com/rism-digital/verovio) | 6.4.1 (tag `version-6.4.1`) | LGPL-3.0-or-later | Separate shared library `lib/<abi>/libverovio.so`, built from the unmodified source release, plus part of its `data/` folder as `assets/verovio-data.zip` (unpacked on first launch) |
| Code bundled inside Verovio: pugixml, jsonxx, midifile, miniz-cpp/miniz, crc, tuning-library | as in Verovio 6.4.1 `include/` | MIT, MIT, BSD-2-Clause, MIT (+ public domain), public domain, MIT | compiled into `libverovio.so` |
| Music fonts Bravura and Leipzig, text font Liberation (glyph and CSS data in `verovio-data.zip`) | as in Verovio 6.4.1 `data/` | SIL OFL 1.1 | asset |
| [Oboe](https://github.com/google/oboe) | 1.9.3 | Apache-2.0 | Prefab AAR, `liboboe.so` |
| [AndroidSVG](https://github.com/BigBadaboom/androidsvg) | 1.4 | Apache-2.0 | AAR |
| AndroidX, Jetpack Compose, Kotlin, kotlinx | see `gradle/libs.versions.toml` | Apache-2.0 | Maven dependencies |
| libc++ (`libc++_shared.so`, Android NDK) | NDK 27.2.12479018 | Apache-2.0 with LLVM exception | shared library |
| [Salamander Grand Piano V3](https://github.com/sfzinstruments/SalamanderGrandPiano) by Alexander Holm (piano sound) | commit `3382bf9` | CC BY 3.0 | 120 trimmed Ogg Vorbis samples in `assets/piano/`; attribution and the list of changes in [`licenses/SalamanderGrandPiano-NOTICE.txt`](licenses/SalamanderGrandPiano-NOTICE.txt) |
| [stb_vorbis](https://github.com/nothings/stb) | v1.25, commit `6b5799b` | MIT or public domain (Unlicense) | compiled into `libpianocoach_audio.so` to decode the piano samples |
| Bundled long scores `prelude-in-c`, `pachelbel-canon` (original arrangements of public-domain works) | — | CC0 1.0; see [`scores/SOURCES.md`](scores/SOURCES.md) | asset |

## Bundled music from PDMX

Three built-in songs are unedited MusicXML files from PDMX (public-domain MusicXML from MuseScore.com,
<https://zenodo.org/records/15571083>); sources in the repository's `fixtures/complex/SOURCES.md`. The app
shows each one's line under the score:

- Beethoven, Bagatelle in A minor WoO 59 "Für Elise" · from PDMX / MuseScore.com · CC0 1.0 (<https://creativecommons.org/publicdomain/zero/1.0/>)
- Chopin, Nocturne in E-flat major Op. 9 No. 2 · from PDMX / MuseScore.com · Public Domain Mark 1.0 (<https://creativecommons.org/publicdomain/mark/1.0/>)
- Satie, Gymnopédie No. 1 (1888) · from PDMX / MuseScore.com · CC0 1.0 (<https://creativecommons.org/publicdomain/zero/1.0/>)

## Verovio: LGPL-3.0 obligations and how we meet them

1. **Separate, replaceable library.** Verovio is compiled by its own CMake project
   (`cmake/CMakeLists.txt`, `BUILD_AS_ANDROID_LIBRARY=ON`) into `libverovio.so`. It is not
   linked statically. Our code lives in `libpianocoach_score.so`, which reaches Verovio only through
   its public C API (`tools/c_wrapper.h`) and the dynamic linker. Kotlin loads `verovio` first, then
   `pianocoach_score` (`score/VerovioToolkit.kt`).
2. **Unmodified source and how to get it.** The build downloads
   `https://github.com/rism-digital/verovio/archive/refs/tags/version-6.4.1.tar.gz` (Gradle task
   `fetchVerovio`, into `apps/android/.verovio/`). We apply no patches. Build switches:
   `NO_HUMDRUM_SUPPORT`, `NO_PAE_SUPPORT`, `NO_ABC_SUPPORT`, `NO_GABC_SUPPORT`,
   `NO_DARMS_SUPPORT`, built in Release (`-O2`) for `arm64-v8a` and `x86_64` with
   `ANDROID_STL=c++_shared` and 16 KB page alignment (see `app/src/main/cpp/CMakeLists.txt`).
3. **Relinking / replacing.** A user can build a modified Verovio with the same NDK, ABI and STL
   and swap it in:
   - Build: point `-DVEROVIO_SRC` at your modified tree (edit `VEROVIO_SRC` in
     `app/build.gradle.kts`) and run `./gradlew :app:assembleDebug`, **or**
   - Replace in an existing APK: unzip, overwrite `lib/<abi>/libverovio.so`, then re-sign with
     `zipalign` + `apksigner` (any key; the debug APK is not tied to a store key). The C API in
     `c_wrapper.h` is the only interface our code uses, so any compatible build works.
4. **License texts and notices travel with the app.** The full texts live in
   [`licenses/`](licenses/): Verovio's own `COPYING` (GPL-3.0) and `COPYING.LESSER` (LGPL-3.0),
   Apache-2.0 (Oboe, AndroidSVG, AndroidX, Compose, Kotlin), libc++ (Apache-2.0 with LLVM
   exception), the licenses of the code bundled inside Verovio and the OFL-1.1 font licenses.
   - **In the APK:** the Gradle task `licenseAssets` copies `licenses/` and this file into
     `assets/licenses/` of every build (look inside the APK with any zip tool).
   - **In the CI artifact:** the `piano-coach-debug-apk` artifact holds `app-debug.apk` plus the
     same `licenses/` folder and this file.
   - **In the app:** the **Licenses** button (below the input panel) lists this summary and every
     text in `assets/licenses/` and shows each in full.
5. **No restrictions.** We do not forbid reverse engineering for debugging such modifications, and
   the APK is distributed unsigned-for-store (debug key) for sideloading.
