# Tests and qualification

`python tools/build.py` runs JVM tests for calibration, orientation, focal selection,
pan/zoom geometry, exposure, camera metering and CPU imaging references, plus Android
lint. Only synthetic white-balance oracle rows are included; the original SDK was
used offline, not embedded as a runtime dependency.

`app/src/androidTest` covers locale selection, recipe round trips, GPU LUT generation,
viewfinder controls, capture and darkroom copy saving. Run with an authorized connected device:

```sh
sh ./gradlew :app:connectedDebugAndroidTest
```

`ImagePipelineTest` exercises native and scaled RAW output, rotation, the
film cache and both density precision policies on synthetic data. It caps the
worker's reported storage buffer range at 128 MiB and checks actual descriptor
writes, RAW submission and wait counts, and memory accounting across reuse
and release. The driver and available memory are unchanged.
For the 4080 x 3072 regression, use a device with enough GPU memory and run

```sh
adb shell am instrument -w -e fullSensor true -e class io.github.c52e.filcamera.ImagePipelineTest io.github.c52e.filcamera.debug.test/androidx.test.runner.AndroidJUnitRunner
```

Run both large-image regressions on a device with several GiB available.
The 4096 x 4112 bitmap test checks conversion against Android color management
around pixel 2^24 and verifies seed-dependent grain on both sides. The 7032 x
4688 test checks halation row consistency separately.

```sh
adb shell am instrument -w -e largePhotoRegression true -e class io.github.c52e.filcamera.LargePhotoGpuTest io.github.c52e.filcamera.debug.test/androidx.test.runner.AndroidJUnitRunner
```

The capture/edit acceptance test requires camera permission and adds one photo and
two darkroom copies. With automatic gallery saving off, batch saving still works
and repeating the batch reuses the gallery copy. The test saves a darkroom copy
with each setting and checks that only the enabled save adds a gallery copy.
The background capture test holds development while taking ten photos. It checks
that preview frames continue, the shutter locks at ten outstanding photos and
each photo uses the gallery setting from shutter time. The first result must appear
before the queue empties. Changing the recipe and returning from the library must
also restore the shutter while development continues. A separate three-shot test
simulates two gallery failures and checks that one grouped notice survives the
next successful shot. Both tests restore the gallery setting.

The lifecycle test blocks the temporary DNG and JPEG paths of two new captures
to simulate write failures. It finishes the activity and reopens it in the same
process with two jobs pending. It checks recovery, retention of the failed
render's original, capture timestamps and a sensor vs. DNG render comparison.
The tests retain the resulting files and diagnostic reports. The capture/edit test also restores language and orientation.

For batch original export, select a capture with edits and undeveloped imports.
Cancel the folder picker and verify the selection remains. Export twice to the
same folder and compare file hashes with the originals. Check that existing files
remain intact and each run adds one file per selection. With a full destination,
check that failed and unattempted items remain selected for retry.

For native changes, compare pre-JPEG encoded sRGB to a qualified reference: RMS ≤1,
p99 ≤3 and max ≤16 in 8-bit code units. Test spatial energy/radius, flat fields and
fixed-seed grain statistics as well; a color-only test does not qualify spatial
changes. A build/lint pass is not evidence of camera HAL compatibility.

For UI/localization changes, check English, Simplified Chinese (zh-CN/zh-SG),
Traditional Chinese (zh-TW/zh-HK/zh-MO), Japanese and another system locale
(English fallback). Check system-language changes and Android 13+ per-app language
settings, portrait/landscape, font scaling, permission denial, camera
restart, gallery browsing and darkroom cancel/save. Keep system orientation lock
separate from sensor-derived photo orientation.

Test each available RAW lens on a new device, including physical result pairing,
manual white-balance confirmation, capture, DNG import/export and edit. Processing
failures must retain originals and prior results. Avoid a Cartesian product of all
films/papers/effects: use representative fixed recipes and expand only on failures.

Optional device checks:

- `RawHighlightsTest` checks opposed-channel reconstruction against an independent
  double-precision CFA oracle followed by the CPU demosaic, for all four Bayer
  patterns, odd crop origins, padded 3-byte pixel strides, split green gains,
  lens shading and strict/relaxed arithmetic. Unsaturated input must match the
  off path within 1e-6, and fully clipped 2/3/17/64-pixel squares must remain finite
  with reduced false chroma. With `rawHighlightsFixture=true`, the test reads a
  user-provided `cache/highlight-input.dng`, collects five alternating on/off pairs
  at preview/full resolution after warm-up, and writes
  `cache/raw-highlights-performance.json` plus `highlight-on.jpg`/`highlight-off.jpg`.
  It never publishes these images or changes the original fixture. GPU intervals
  and end-to-end preparation are reported separately; camera capture speed is not
  inferred from RAW-only timing.

Standard DNG import: supply any supported user-owned standard Bayer file as
`standard-input.dng` in the debug app cache, then run
`StandardDngImportTest` with instrumentation argument `standardDngImport=true`.
The optional fixture check imports the original, develops preview/final sizes,
checks repeatability after reopening, saves an edit, and verifies byte-identical
original export and output dimensions against the prepared input. It does not
require a particular image size or GainMap. Test imports, edits and outputs are
removed and user fixtures stay unchanged. Fixture files are
not distributed with the source.

The same class always runs synthetic packed 12-bit/big-endian 16-bit decoding,
truncated/required-opcode rejection, optional unsupported GainMap handling, and
mapped GainMap GPU-versus-CPU checks. App-authored DNG regression remains in `DngImportTest`.
`imaging` unit tests cover DNG as-shot white balance, analog/camera calibration,
dual-illuminant normalization, and pixel-center shading coordinates. This does
not establish universal DNG support or matching proprietary camera JPEG rendering.

- `GpuFilmCacheTest`, enabled with instrumentation argument `retainedDng` set
  to an existing DNG path relative to the debug app's `files` directory, runs
  same-binary GPU-negative-cache on/off comparisons. It checks exact pre-JPEG
  RGBA SHA-256 equality for print edits, film/seed/source/resolution invalidation,
  fixed-seed grain, dispatch failure recovery, close/reopen and cache release.
  It writes timings, transfer/dispatch counts and hashes to
  `cache/gpu-film-cache.json`, without publishing a photo or changing the DNG.
  Compare warm `preview-control-*` and `preview-hit-*` render medians; exclude
  the first control's pipeline initialization. Timing excludes RAW preparation,
  JPEG encoding and display. The test also exercises full-resolution caching,
  while the product only enables caching for editing previews.

- `DngImportTest`, enabled with instrumentation argument `dngImport=true`,
  reads `cache/import-input.dng` in the debug app. It imports and develops the
  input, verifies that the original is unchanged and removes its own output.
- `ReleaseSmokeTest`, enabled with `releaseSmoke=true`, controls the separately
  installed signed release through accessibility. Grant that app camera permission
  first. The test creates a real photo and verifies its library entry; it keeps
  the photo. These optional tests are skipped in ordinary instrumentation runs.

- `JpegImportTest` uses synthetic JPEGs to check import/library reload, default
  recipes, reproducible rendering, save/export integrity, all eight EXIF orientations,
  corrupt-file rejection, sRGB/Display P3 color conversion and cancellation. Run with
  `-Pandroid.testInstrumentationRunnerArguments.class=io.github.c52e.filcamera.JpegImportTest`.
- `JpegGpuCacheTest#cacheParityInvalidationAndCleanup` checks resident bitmap GPU
  conversion, zero image uploads during rendering, exact CPU-upload/resident transport
  parity on the same GPU route, the existing numerical gates against the old host
  spatial route, exact cached/uncached output, film/seed/source invalidation,
  cancellation after conversion, dispatch failure and resource release. Invalid
  bitmap samples are covered by `BitmapGpuConversionTest`.
  `#realJpegPreviewCachePerformance`, enabled with `jpegCachePerformance=true`, uses
  `cache/jpeg-performance-input.jpg` and writes `cache/jpeg-gpu-cache-performance.json`.
  It runs only the editing preview resolution (at most 3 MP), with three paired
  cache-off/prime/print-edit-hit runs, and never renders the full-resolution source.

- `HeicImportTest`, enabled with `heicImport=true`, reads the supplied sample from
  `cache/heic-input.heic`. It checks the complete 4096x3072 tiled image, orientation
  dimensions, P3 conversion, GPU cache parity, save/export
  integrity and release. Renders use only the <=3 MP editing preview.

- `BitmapGpuConversionTest` compares RGBA8888 and extended-sRGB RGBAF16 ramps
  (negative values, transfer-curve boundaries and values above one) to the Android
  ColorSpace CPU oracle, with maximum linear error <=5e-6, and verifies invalid
  input cleanup. CPU pixel conversion exists only in instrumentation.
- `BitmapGpuPerformanceTest`, enabled with `bitmapGpuPerformance=true`, compares
  three paired CPU-oracle/GPU preparations for `cache/jpeg-performance-input.jpg`
  and `cache/heic-input.heic`, exclusively at <=3 MP preview resolution. It writes
  `cache/bitmap-gpu-performance.json`. This does not run full-resolution renders.
