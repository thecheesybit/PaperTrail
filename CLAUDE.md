# CLAUDE.md — PaperTrail Handoff & Session Resume Guide

This file is automatically read by Claude Code at session start so any new session can immediately understand the project state and resume the pending `v2.1.0` verification and release workflow.

## Build & Test Environment

- **JDK 17 required:** Always set `JAVA_HOME="C:\Program Files\Java\jdk-17"` (Android Studio's bundled JBR 25 fails with Kotlin 2.1.0).
- **Android SDK:** `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`, configured via git-ignored `local.properties`.
- **Signing:** Release builds sign using git-ignored `keystore.properties` + `keystore/papertrail-release.jks`. Never lose this keystore or existing installs cannot upgrade in place.
- **Common commands (PowerShell):**
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
  .\gradlew :app:testDebugUnitTest              # 112 JVM unit tests
  .\gradlew :app:assembleDebug :app:assembleDebugAndroidTest
  .\gradlew :app:assembleRelease
  .\benchmark\run-device-bench.ps1 -Label after  # requires tablet over adb
  ```
- **Safe side-by-side device testing:** `debug` builds use `applicationIdSuffix = ".debug"` (`com.resyst.qscan.debug`) and `Updater.kt` skips update checks when `packageName != "com.resyst.qscan"`, so instrumented benchmarks never overwrite the user's signed release install or data.

---

## Current Repository State (Ready for On-Device Benchmark & `v2.1.0` Release)

All code, unit tests, and benchmark fixtures for the scanning/cropping/OCR/PDF-hardening pass are implemented, wired end-to-end, and passing **112 JVM unit tests (0 failures)** plus `:app:assembleDebug`, `:app:assembleDebugAndroidTest`, and `:app:assembleRelease`.

### What Is Completed & Wired

1. **Zoom-, Distance- & Glare-Adaptive Cropping (`data/imaging/`)**
   - `DocumentCropDetector.kt`: Falls back to `CropQuad.NONE` (0..1) instead of `CropQuad.FULL` (4% inset); skips cropping for screenshots/PDF renders via `ScreenshotHeuristics.kt` (`ImageOrigin` read from EXIF in `GalleryImporter.kt`); integrates `AdaptiveScreenDetector.kt` (Otsu dark/bright luminance split for dark-mode/low-contrast screens); rejoins glare- and white-option-box-split Moodle card fragments (`mergeSplitCardFragments`) and supports cards down to `MIN_MOODLE_CARD_AREA = 0.025f` so distant/un-zoomed laptop photos crop cleanly to the question card.
   - `MoodleFrameAnalyzer.kt`: Lowered `MIN_CARD_AREA` to `0.025f` and raised `MAX_CARD_AREA` to `0.92f` so live auto-capture works both from normal sitting distance and zoomed-in framing.
   - `ImageEnhancer.kt` + `EnhanceMath.kt`: Percentile contrast stretching and up to 2x upscaling (`UPSCALE_TARGET_LONG_EDGE = 1500f`) for small cropped cards.
   - `CaptureViewModel.kt`: Safe held-duplicate "capture anyway" submission and cancellation cleanup without deleting already-enqueued raw files.

2. **ML Kit Hang Guard (`data/ocr/LocalOcrEngine.kt`)**
   - Bounds each `TextRecognizer.process` call with a 20s timeout (`OCR_TIMEOUT_MS`), recreates the recognizer under `Mutex` on timeout, and retries once.
   - Populates element-level `words: List<OcrWord>` (`text`, `confidence`, `box`) for downstream OCR post-correction.

3. **Offline Post-OCR Word Correction & PDF Highlighting (`data/ocr/correction/`, `data/pdf/`)**
   - Dictionary assets in `app/src/main/assets/dict/` (`frequency_dictionary_en_82_765.txt`, `bigrams_trimmed.txt`, built via `scripts/build-dictionaries.py`).
   - `OcrPostCorrector.kt`: Uses `CorrectionDictionary`, `WeightedEditDistance`, `OcrConfusions`, `CorrectionConfig`, bigram context, kerned digit merging (`11 4` -> `114`), and per-document vocabulary (`DOC_VOCAB_MIN_CONFIDENCE`, `DOC_VOCAB_MIN_COUNT`) while protecting numbers, formulas, acronyms, URLs, and camelCase identifiers.
   - Wired lazily in `AppContainer.kt` -> `PageProcessingCoordinator.kt`, persisted in Room v4 (`QuestionPageEntity.correctionsSerialized`, `MigrationSql.MIGRATION_3_4`, `QScanDatabase.kt`), and cleared on manual edits/reprocess.
   - `AiReadablePdfGenerator.kt`: Highlights auto-corrected words in soft yellow behind the rendered text (`findHighlightWordSpans` / `drawTextWithHighlights`) without altering selectable PDF text.

4. **LMS Quiz Chrome Stripping & Parser Fixes (`domain/classifier/QuizChrome.kt`, `QuestionParser.kt`)**
   - Wired `QuizChrome` (fuzzy, position-independent detection of `Time left h:mm:ss Hide` variants like `Tirme leff ... H`, `Started on` / `State` / `Completed on` / `Time taken` review summaries, `Marked out of`, breadcrumbs, `Next page` / `Previous page` / `Finish attempt` nav chrome, `Select one:` / `Select one or more:`, `Answer:`) into `QuestionParser.kt` and `isAssessmentChromeForRedaction`.
   - Fixed radio-circle `O`/`0`/`C`/`G`/`D` + numbered options (`O 1.`, `O1.`) while protecting `Q1.`..`Q6.` question prefixes; added inline multi-option splitting (`O1. ... O 2. ...`) and trailing nav-chrome stripping (`Next pge`, `Ptext page`); allowed non-sequential radio-prefixed digit options (`O 1.` + `O 3.`); added `\u25EF` (`◯`) to `standaloneTrueFalseRegex`; fixed numbered statements (`1.`, `2.`) followed by lettered options (`A)`..`D)`) staying in the stem.

5. **Baked-In AI Agent Instructions (`data/pdf/AgentInstructions.kt`, `AiReadablePdfGenerator.kt`)**
   - Every generated PDF ends with an `"Instructions for AI agents"` page (and embeds the plain text in PDF `keywords` metadata) specifying the 3-agent Orchestrator (Opus 5.5 medium) + Worker/Reviewer (Sonnet 5.5 medium) workflow to produce a marked answer key with no explanations.

6. **Benchmark Harness (`benchmark/`)**
   - `benchmark/groundtruth.json`, `benchmark/score.py`, `benchmark/run-device-bench.ps1`.
   - Fixtures in `app/src/androidTest/assets/diag/` now include the original shots/PDFs, `pdf_cet_mock_p1..11.jpg` (from the user's CET review PDF), and `real_quiz_p1..8.jpg` (the 8 real laptop quiz-mode photos uploaded by the user).
   - `D:\pdf-ocr-baseline` exists as a detached git worktree holding the untouched `v2.0.0` baseline (+ `.debug` suffix and `PaperTrailDiagnosticSmokeTest` output harness) for fair before/after scoring.

---

## Remaining User Intent to Resume (`v2.1.0` Verification & Release)

When the user connects their Android tablet (`adb devices` non-empty):

1. **Run the on-device benchmark** (comparing baseline vs current `main`):
   ```powershell
   $env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
   # Optional baseline score from D:\pdf-ocr-baseline:
   # Push-Location D:\pdf-ocr-baseline; .\benchmark\run-device-bench.ps1 -Label baseline; Pop-Location
   .\benchmark\run-device-bench.ps1 -Label after
   ```
   Inspect `benchmark\results\after.score.json` and `benchmark\results\after.report.txt` (and pull the generated diagnostic PDFs from `run-as com.resyst.qscan.debug` if visual inspection is needed). Check that `real_quiz_p1..8.jpg` and `pdf_cet_mock_p1..11.jpg` extract stems, options, and question types cleanly without timer/sidebar leaks.
2. **Bump version & build release APK** (only after benchmark passes):
   - In `app/build.gradle.kts`: bump `versionCode = 3` and `versionName = "2.1.0"`.
   - Update `README.md` (add `2.1.0` changelog entry) and `PROGRESS_REPORT.md` if needed.
   - Build signed release APK: `.\gradlew :app:assembleRelease`.
   - Install in-place over the tablet's existing `v2.0.0` release install (`adb install -r app\build\outputs\apk\release\app-release.apk`) — verify existing projects remain intact.
3. **Publish GitHub Release `v2.1.0`** (so `v2.0.0` installs receive the in-app update notification):
   ```powershell
   Copy-Item app\build\outputs\apk\release\app-release.apk PaperTrail-2.1.0-release.apk
   .\scripts\make-version-json.ps1 -ApkPath PaperTrail-2.1.0-release.apk -VersionCode 3 -VersionName 2.1.0 -Notes "Adaptive zoom/glare cropping, QuizChrome stripping, offline OCR post-correction with PDF word highlighting, and baked-in AI agent instructions."
   git add -A && git commit -m "chore: release v2.1.0"
   git tag v2.1.0 && git push origin main --tags
   gh release create v2.1.0 PaperTrail-2.1.0-release.apk version.json --title "PaperTrail 2.1.0" --notes "..." --latest
   ```
   (Remember: upload `version.json` alongside/after the APK and verify `https://github.com/thecheesybit/PaperTrail/releases/latest/download/version.json` returns HTTP 200. Clean up `D:\pdf-ocr-baseline` worktree once benchmark comparison is complete.)
