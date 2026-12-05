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

## Current Repository State (`v2.1.0`, `versionCode = 3`)

All code, unit tests, and benchmark fixtures for `v2.1.0` are implemented, wired end-to-end, verified against **113 JVM unit tests (0 failures)** plus `:app:assembleRelease`, and benchmarked on `OPD2415` (`66/66` questions found, `93.7%` word recall, `96.2%` word precision, `306 ms/image`), plus follow-up parser/crop refinements for clipped `:59:34` timers, leading `Hide Q2.`, `O1,`/`O2 ` radio options, and `0.024`/`0.022` card padding.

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

## v2.3.0 (Dec 2026): Moodle-faithful answer-key PDF

Driven by `real_quiz_m2_1..9.jpg`: a 9-question mock retaken on 5 Dec, with WhatsApp copies of the user's photos and the user's v2.2.0 PDF. The target layout is Moodle's own "Attempt review" PDF.

- **Text-anchored crop** (`domain/classifier/MoodlePageLayout.kt`, `data/pipeline/PageLayoutProbe.kt`): OCR the whole uncropped photo once and bound the question by Moodle landmarks:
  - the left info box ("Question N / Not yet answered / Marked out of / Flag question");
  - the "Time left/Hide" box;
  - the right panel (Quiz navigation, number grid, Finish attempt, Webcam, plus scraps clipped at the edge);
  - the Previous/Next page buttons.
  It replaces the colour crop on the first pass only when the info box is found; re-runs keep the stored (possibly hand-edited) crop.
- **Moodle numbers and marks**: `QuestionPageEntity.sourceQuestionNumber` / `sourceMarks` (Room v5, `MIGRATION_4_5`). `PdfQuestionOrder` sorts and labels the PDF by them ("Question 7 [Single Choice] (Marks: 2.00)"). Dedup uses equal Moodle numbers when both pages have one, so the same bank question asked twice stays twice.
- **PDF layout**: options print as `a.`/`1.` like Moodle; True/False are unlabeled; no per-question "Direction:" lines; no yellow correction highlights.
- **OcrPostCorrector**: never touches option rows or lines of 4 words or fewer (it had turned Moodle→Model, WebCT→Web, ATutor→Tutor, Jargons→Jargon). It fixes stray mid-word capitals ("commUnication").
- **Parser**:
  - keeps Moodle's "Q10." label in the stem and normalises its OCR ("QI0" → "Q10");
  - strips debris before the label (": Q4.", "i Q6.");
  - strips timer variants (`1:5530 Hde`, `1:55.36`, `lime lett`, clipped "Tirne");
  - reads a wide "of" under the stem as the `______` blank and drops 1–2 letter scraps;
  - reads `Ol.` as option 1;
  - removes sidebar phrases glued onto lines.
- **Capture**: the 64-bit picture-hash duplicate guard no longer blocks or holds auto-captures (`MoodleFrameAnalyzer.BLOCK_REPEATS_BY_PICTURE_HASH = false`). Different questions with the same layout hash 0–4 bits apart, which silently lost Q8 in the user's run.
- Tests: `MoodlePageLayoutTest`, `PdfQuestionOrderTest`, plus additions to `AnswerKeyCaptureFixesTest` and `OcrPostCorrectorTest` (133 JVM tests).

## v2.2.0 (Dec 2026) — answer-key reliability on laptop photos of the CET mock quiz

Driven by `real_quiz_hd_q1..q4.jpg` (the user's 1600px photos) and `real_quiz_p1..p8.jpg`.

- `QuizChrome.isTimerToggleButton`: a standalone `Hide`/`Hde`/`Show` OCR line is dropped (it used to lead stems: "Hide Q1. ...").
- `QuestionParser`: tiny debris (<=3 chars, no label) between `Select one:` and the first option is dropped; fill-in-the-blank stems ending in "is/of/the/called/..." get ` ______` back (`withBlankMarker`); dotless radio-letter options (`Oa The ...`, `Ob A ...`) parse when they continue the a,b,c sequence.
- `OcrPostCorrector`: a correction that would make a line identical to another line is reverted (was turning the distractor "Communicare" into a second "Communicate").
- `ConfidenceClassifier`:
  - `sourceImageReason`: unreadable symbols (`(Cos ?)`, `()`, `Sin )`) or two identical options -> HYBRID_DIAGRAM with the card photo attached (`attachFullImage`).
  - `cropLooksCutOff`: <2 options, options starting at B/2, or an empty stem -> `attachFullPhoto`, a widened crop (`CropExpansion.expanded`, +max(12%, 45% card height) vertically, +8% horizontally). This catches faint cards the colour detector only half finds.
  - Several fallback fragments with <=1 option each collapse into ONE page, so answer-key numbering stays right.
- `PageProcessingCoordinator.saveFullPhoto` / `blockPaths` wire those images; `AgentInstructions` tell the AI the photo wins over typed text.
- Unit tests: `AnswerKeyCaptureFixesTest`, `OcrCorrectorOptionGuardTest`.
- No release keystore on the user's PC (Krishnansh); test builds ship as the `.debug` APK.
- `benchmark/claude-bench.bat`: double-click runnable on Windows. It runs the unit tests, builds, runs the smoke test on the running emulator (fixtures filtered by `benchmark/results/only.txt`, default `real_quiz`) and pulls the report, JSON, PDF and enhanced crops into `benchmark/results/`. It uses the system `JAVA_HOME` (Temurin 17), not Android Studio's JBR 25.

## Next Steps (Future Sessions)

- If you add new real-world quiz captures to `app/src/androidTest/assets/diag/` and `benchmark/groundtruth.json`, connect the tablet and run `.\benchmark\run-device-bench.ps1` (resolves wireless ADB mDNS endpoint).
- Clean up `D:\pdf-ocr-baseline` worktree once no longer needed for before/after comparisons.
- For future releases beyond `v2.1.0`, increment `versionCode` and `versionName` in `app/build.gradle.kts`, sign with `keystore/papertrail-release.jks`, generate `version.json` via `scripts/make-version-json.ps1`, and publish a GitHub Release so existing installs auto-update in place.

## v2.3.1 — capture without focus hunting (5 Dec 2026)

- Problem: on the user's phone continuous autofocus kept hunting on the lit screen. Every hunt made the live sharpness check fail, which reset the 3-2-1 countdown, so auto-capture looped for seconds.
- `CameraFocusController` (ui/screens/capture): one-shot `FocusMeteringAction` (AF+AE, `disableAutoCancel`) at the preview centre 500 ms after binding; this switches CameraX from continuous AF to a locked lens. Tap on the preview focuses there. `onSweepStarted/Finished` set `MoodleFrameAnalyzer.focusBusyUntilMs` so capture waits for the lock.
- `MoodleFrameAnalyzer`: countdown removed. Fires when framed and steady for `FIRE_STEADY_MS` (280 ms) if sharp, or `FORCE_FIRE_STEADY_MS` (1.4 s) if the live check calls it soft. Asks for one refocus (`FrameGuidance.refocusAt`) after `REFOCUS_AFTER_BLUR_MS` (650 ms) of blur, at most every `REFOCUS_MIN_INTERVAL_MS` (2.5 s).
- Auto route takes `BurstPicker.BURST_SHOTS` (3) photos back to back (`captureBurstToFiles`); `CaptureViewModel.onAutoBurstCaptured` scores Laplacian variance over the live card quad on a 1000 px decode, keeps the best (`BurstPicker.sharpestIndex`), deletes the others and calls `onAutoPhotoCaptured`. Manual shutter stays single-shot.
- `ImageCapture` now uses `CAPTURE_MODE_MINIMIZE_LATENCY` (JPEG quality 95) so takePicture does not run its own AF/AE pre-capture.
- Tests: `BurstPickerTest`.
