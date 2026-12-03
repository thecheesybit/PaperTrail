# PaperTrail — Comprehensive Architecture & Progress Report

**App Name:** PaperTrail  
**Package / Application ID:** `com.resyst.qscan`  
**Developer Attribution:** `re/syst` (`ak.aimldev@gmail.com`)  
**Stack:** Kotlin, Jetpack Compose Material 3 (Adaptive Phone + Tablet), CameraX `1.4.2`, Google ML Kit Text Recognition `16.0.1` (100% offline/on-device), Room `2.6.1`, DataStore `1.1.2`, PdfBox-Android `2.0.27.0` + bundled `NotoSans-Regular.ttf` / `NotoSans-Bold.ttf`, Coil `2.7.0`.  
**SDK Targets:** `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, Java `17`.

---

## 1. Product Purpose & Core Behavior

PaperTrail captures live exam/assignment screens (especially Moodle `moodle.in` quizzes) hands-free or manually across portrait and landscape orientations on phones and tablets, crops cleanly around the target question card, extracts stem/options/diagrams 100% locally via ML Kit, sanitizes assessment chrome (`Time left`, `Quiz navigation`, `Marked out of`, `Tries remaining`, timers, `<input>` fields), and exports AI-readable, flow-packed A4 PDFs to `Downloads/re-syst`.

---

## 2. Repository Map & File Responsibilities

### Entry & Dependency Injection
- [QScanApp.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/QScanApp.kt): Application class initializing the singleton `AppContainer` and re-enqueuing any unfinished `PENDING`/`PROCESSING` pages on launch (`reprocessPendingOnLaunch()`).
- [AppContainer.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/di/AppContainer.kt): Manual DI container wiring Room DAOs, `ThemePreferences`, `ProjectFileManager`, `DownloadsPdfExporter`, `DocumentCropDetector`, `ImageEnhancer`, `ImageQualityAnalyzer`, `DiagramDetector`, `LocalOcrEngine`, `AiReadablePdfGenerator`, `PageProcessingCoordinator`, and `QScanRepositoryImpl`.
- [AndroidManifest.xml](file:///d:/pdf-ocr/app/src/main/AndroidManifest.xml): Declares `CAMERA` permission, legacy storage permissions (`maxSdkVersion` 28/32), `FileProvider`, and `resizeableActivity="true"` for tablet multitasking.

### Domain Layer (`domain/`)
- [Models.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/domain/model/Models.kt):
  - `ProcessingMode`: `PENDING`, `PROCESSING`, `TEXT_EXTRACTED`, `HYBRID_DIAGRAM`, `IMAGE_FALLBACK`, `FAILED`.
  - `RelightFilter`: `ORIGINAL`, `DOCUMENT_CRISP`, `HIGH_CONTRAST_BW`.
  - `QuestionType`: `SINGLE_CHOICE`, `MULTI_SELECT`, `TRUE_FALSE`, `SHORT_ANSWER`, `MATCHING_DROPDOWN`, `ESSAY_OR_CLOZE`, `UNKNOWN`.
  - `CropQuad`, `PointF2`, `RectBox`, `OcrLineResult`, `OcrResult`, `QuestionPage`, `Project`, `GeneratedPdf`.
- [QScanRepository.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/domain/repository/QScanRepository.kt): Repository contract for project lifecycle, page capture/update/reprocess/dropdown attachment, PDF compilation/export, and theme/scanner preference persistence.
- [QuestionParser.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/domain/classifier/QuestionParser.kt):
  - `parseSpatialBlocks(ocrLines, imageWidth)` / `extractSpatialBlocks(...)`: 2D spatial row clustering (`buildVisualRows`), left-gutter metadata/sidebar isolation (stripping full and partially sliced left fragments such as `Tries remaining`, `Marked out of`, `maining: 3`, `arked out of`, `ies`, `g: 2` while protecting formula tokens), and multi-question block splitting (`splitIntoQuestionBlocks` using headers, `"Check"` row markers, and vertical gaps).
  - `parseBlockWithOptionRecovery` (`recoverSequentialOptions` + `parseBlockWithOptionARescue`):
    - **2D Sequential Option-Probability Analyzer (`scoreNewOptionProbability`)**: Evaluates post-option lines using 5 signals (`>= 0.65f` threshold): expected-letter OCR confusion tokens (e.g. `◯ c.` fused to `G.`/`G`, `◯ a.` clipped to `Da.`, `◯ f.` read as `Of.`/`Of.There`), option-column `box.left` alignment, vertical gap rhythm, syntactic completeness vs. dangling connectors or trailing/leading math operators (`=`, `+`, `-`, `*`, `/`, `∑`), and compact 1-line option shape consistency.
    - **Pre-`B)` Option-A Rescue**: Rescues an unlabeled Option A right above `B)` while explicitly guarding against hijacking mid-sentence stem continuations (`prevText` lowercased without punctuation above, or large gap to `B)`).
  - `shortAnswerHints` + `choiceOverridesShortAnswerHints`: Distinguishes `"calculated multi-choice"` / `"select one"` MCQs cleanly from `SHORT_ANSWER`, and classifies numerical/ML/NLP/Cloud computation prompts (`"compute the"`, `"calculate the"`, `"what is the mse"`, `"perplexity"`, `"throughput"`, `"availability"`, etc.) as `SHORT_ANSWER` when no options exist.
- [ConfidenceClassifier.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/domain/classifier/ConfidenceClassifier.kt):
  - `classifyBlocks`: Classifies each spatial block into `TEXT_EXTRACTED`, `HYBRID_DIAGRAM`, or `IMAGE_FALLBACK`; drops cut-off edge fragments when at least one structured block exists on the same frame.
  - Protects option rows and prose (`> 18` chars or `?`) from diagram suppression and rejects giant diagram boxes covering `> 55%` of OCR lines.
  - `computeReadableSymbolRatio`: Uses `MIN_FORMULA_READABLE_RATIO = 0.50f` (counting Unicode math operators `Σ`, `∑`, `θ`, `λ`, `α`, `√`, `≤`, `≥`, `∇`, `∂`, `ŷ`, `=`, etc.) when equations are detected, preventing heavy ML/regression formulas from falling back to images; keeps `MIN_ALNUM_RATIO = 0.60f` for standard prose.
  - `areDuplicateQuestions`: Deduplicates overlapping scrolled captures using stop-word-filtered stem tokens and exact numeric-token matching (preserving calculated-question numeric variants like `17 x 7` vs `12 x 5` and short distinct True/False pairs like `"Norming..."` vs `"Forming..."`).

### Imaging, OCR, Storage, Update & PDF Engine (`data/`, `update/`)
- [DocumentCropDetector.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/DocumentCropDetector.kt), [AdaptiveScreenDetector.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/AdaptiveScreenDetector.kt), & [ScreenshotHeuristics.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/ScreenshotHeuristics.kt):
  - `findMoodleCardOnPixels`: Detects cool-blue Moodle question cards (`b - r >= 6`, `g - r >= 2`, `lum in 85..246`) cleanly separated from the grey left sidebar, rejoins glare- and white-option-box-split card fragments (`mergeSplitCardFragments`), and supports cards down to `MIN_MOODLE_CARD_AREA = 0.025f` for distant/un-zoomed screen shots.
  - Skips cropping (`CropQuad.NONE`) on synthetic screenshots/PDF renders using `ImageOrigin` + flat/ring-std statistics, and uses Otsu-based `AdaptiveScreenDetector` for dark-mode/low-contrast UIs.
- [MoodleFrameAnalyzer.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/MoodleFrameAnalyzer.kt): Live CameraX `ImageAnalysis.Analyzer` emitting `FrameGuidance` (`NO_CARD`, `TOO_FAR`, `OFF_CENTER`, `BLURRY`, `DUPLICATE`, `ALIGNING`, `LOCKED`) with `MIN_CARD_AREA = 0.025f`, `MAX_CARD_AREA = 0.92f`, `3 -> 2 -> 1` auto-capture countdown, and `dHash` duplicate guard.
- [ImageCompressor.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/ImageCompressor.kt) & [GalleryImporter.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/GalleryImporter.kt): Sequential gallery batch import (up to 50 photos) and EXIF-baked 2400 px / ~600 KB JPEG compression for both camera and gallery captures.
- [ImageQualityAnalyzer.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/ImageQualityAnalyzer.kt): Computes Laplacian variance blur score and 64-bit `dHash`.
- [DiagramDetector.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/DiagramDetector.kt): Sobel non-text interior detector rejecting hollow UI rectangles and blank LCD moiré / monitor glare.
- [ImageEnhancer.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/ImageEnhancer.kt) & [EnhanceMath.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/imaging/EnhanceMath.kt): EXIF orientation normalization, perspective warp (`setPolyToPoly`), up to 2x upscaling for small crops (`UPSCALE_TARGET_LONG_EDGE = 1500f`), percentile contrast stretch, `redactChromeRegions`, and JPEG compression.
- [LocalOcrEngine.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/ocr/LocalOcrEngine.kt) & [OcrPostCorrector.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/ocr/correction/OcrPostCorrector.kt): On-device Google ML Kit Latin text recognizer (`16.0.1`) with 20s timeout/recreate retry, element-level `OcrWord` output, and offline SymSpell-style frequency + bigram + confusion-weighted word correction (`CorrectionDictionary`, `WeightedEditDistance`, `OcrConfusions`) that protects formulas, acronyms, numbers, and per-document vocabulary while merging kerned digit pairs.
- [QuizChrome.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/domain/classifier/QuizChrome.kt): Fuzzy, position-independent LMS chrome detector integrated into `QuestionParser` (inline timers like `Time left 1:59:26 Hide` / `Tirme leff`, review summary rows, nav buttons like `Next page` / `Next pge` / `Ptext page`, radio `O 1.` options, inline multi-option splitting).
- [PageProcessingCoordinator.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/pipeline/PageProcessingCoordinator.kt): Serialized background queue running `ImageEnhancer` -> `ImageQualityAnalyzer` -> `LocalOcrEngine` -> `OcrPostCorrector` -> `redactChromeRegions` -> `DiagramDetector` -> `ConfidenceClassifier.classifyBlocks`, plus cross-photo duplicate suppression, `IMAGE_FALLBACK` upgrading, and multi-block splitting.
- [AiReadablePdfGenerator.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/pdf/AiReadablePdfGenerator.kt) & [AgentInstructions.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/pdf/AgentInstructions.kt): Compiles flow-packed A4 PDFs with PdfBox-Android + `NotoSans`, soft yellow highlights behind auto-corrected words, type tags, `Direction:` lines, `MATH_GLYPH_FALLBACKS`, and a final `"Instructions for AI agents"` page + metadata.
- [Updater.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/update/Updater.kt): GitHub Releases `version.json` checker, SHA-256 + signing-certificate verifier, foreground download service, and `PackageInstaller` updater (skipped on `.debug` builds).
- Storage / DB (`data/local/` & `data/repository/`): [Entities.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/local/db/Entities.kt), [Daos.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/local/db/Daos.kt), [QScanDatabase.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/local/db/QScanDatabase.kt) (Room v4 with `MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`), [ThemePreferences.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/local/prefs/ThemePreferences.kt), [ProjectFileManager.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/local/storage/ProjectFileManager.kt), [DownloadsPdfExporter.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/local/storage/DownloadsPdfExporter.kt), and [QScanRepositoryImpl.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/data/repository/QScanRepositoryImpl.kt).

### UI Layer (`ui/`)
- [MainActivity.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/MainActivity.kt) & [QScanNavHost.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/navigation/QScanNavHost.kt): Single-activity Material 3 shell with 3 top-level destinations (`Scan`, `Library`, `Settings`), switching between `NavigationBar` (phones) and `NavigationRail` (tablets).
- [HomeScreen.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/home/HomeScreen.kt) & [HomeViewModel.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/home/HomeViewModel.kt): Adobe Scan-inspired workspace with `New Scan` card and up to 4 `Recent Sessions`.
- [CaptureScreen.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/capture/CaptureScreen.kt), [CaptureViewModel.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/capture/CaptureViewModel.kt), [CropReviewSheet.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/capture/CropReviewSheet.kt), & [CropOverlayCanvas.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/components/CropOverlayCanvas.kt):
  - Full-screen CameraX viewfinder with `OrientationEventListener` updating `ImageCapture.targetRotation` and `ImageAnalysis.targetRotation` dynamically across portrait and landscape.
  - Adobe Scan-style 3-slot bottom bar (stacked thumbnail preview, `68dp` shutter ring with stability lock arc, `Done (N)`/`Review` pill).
  - **10-Second Paced Break Between Captures**: Every auto-capture enters `CaptureBreakPhase.EDIT_WINDOW` (`5s` tappable captured-preview card opening `CropReviewSheet` for corner/filter edits or retake/undo) followed by `CaptureBreakPhase.NEXT_COUNTDOWN` (`5s` break countdown with `MoodleFrameAnalyzer` paused and optional `Scan Now` override).
  - In-camera `MATCHING_DROPDOWN` prompt card (delayed cleanly until after `EDIT_WINDOW` ends) and blur/duplicate warnings.
- [LibraryScreen.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/library/LibraryScreen.kt) & [LibraryViewModel.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/library/LibraryViewModel.kt): Single PDF-first stream (`Downloads/re-syst`) with Share / Open / Delete actions and in-progress Drafts below.
- [ProjectReviewScreen.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/project/ProjectReviewScreen.kt) & [ProjectReviewViewModel.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/project/ProjectReviewViewModel.kt): Adaptive question card grid, live OCR status, inline text/option/dropdown editor, `Pdf` export CTA.
- [SettingsScreen.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/settings/SettingsScreen.kt) & [SettingsViewModel.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/screens/settings/SettingsViewModel.kt): Dark/light theme toggle, auto-capture / blur-guard / duplicate-guard toggles, `PaperTrail` / `re/syst` attribution, and Flaticon credit (`OCR icon by Magnific · Flaticon`).
- [QScanComponents.kt](file:///d:/pdf-ocr/app/src/main/java/com/resyst/qscan/ui/components/QScanComponents.kt) & `ui/theme/`: Shared logo mark (`R.drawable.ic_qscan_brand`), session dialogs, and dark/light Material 3 palette.

---

## 3. End-to-End Capture & Processing Flow

1. **Viewfinder Framing**: CameraX `ImageAnalysis` streams frames to `MoodleFrameAnalyzer` -> detects primary cool-blue card -> validates size, framing, sharpness, and `dHash` -> runs `3 · 2 · 1` countdown -> fires `ImageCapture`.
2. **Post-Shutter Crop & Quality Guard**: `CaptureViewModel.onAutoPhotoCaptured` EXIF-orients preview pixels, re-aligns against `DocumentCropDetector.detectQuad` (with `1.8%` X / `1.4%` Y outward safety padding), rejects blurry or near-duplicate shots, enqueues to Room + `PageProcessingCoordinator`, and starts the 10-second `EDIT_WINDOW` (5s) -> `NEXT_COUNTDOWN` (5s) break.
3. **Background Extraction**: `PageProcessingCoordinator` warps/enhances (`<= 180 KB`), runs offline ML Kit OCR, visually redacts LMS/assessment chrome, filters out false diagrams/glare via `DiagramDetector`, splits/classifies blocks cleanly via `QuestionParser` + `ConfidenceClassifier`, deduplicates across scrolled captures, and updates Room.
4. **PDF Compilation**: `AiReadablePdfGenerator` renders sorted questions (with `[Multi-Select]`, `[Short Answer]`, `[Matching]`, `[True/False]`, `Direction:` footers, diagram crops, and sanitized fallback images) and exports via `DownloadsPdfExporter`.

---

## 4. Current Verification State & Resume Notes

- **Firebase Authentication**: Explicitly skipped per user instruction (`firebase.json` / rules removed; zero Firebase SDK dependencies in `app/build.gradle.kts`).
- **Release Packaging**: Signed R8-minified + resource-shrunk release build (`isMinifyEnabled = true`, `isShrinkResources = true`) configured in [app/build.gradle.kts](file:///d:/pdf-ocr/app/build.gradle.kts) + [proguard-rules.pro](file:///d:/pdf-ocr/app/proguard-rules.pro), producing shareable APK [PaperTrail-1.0.0-release.apk](file:///d:/pdf-ocr/PaperTrail-1.0.0-release.apk).
- **Diagnostic Assets**: Real device captures (`az_shot_*`, `h_q5_*`, `v_q3_*`), user PDFs (`moodle_example`, `ehs`, `cet_anand`), and the ML/Regression/AI/NLP/Cloud Sigma smoke image (`ml_nlp_cloud_formulas_smoke.jpg`) reside in `app/src/androidTest/assets/diag/` (excluded from `app-release.apk`).
- **Automated Checks**: Verified with zero failures across **112 JVM unit tests** (`ClassifierAndParserTest`, `ParserRegressionTest`, `QuizChromeAndParserFixesTest`, `OcrPostCorrectorTest`, `ImagingHeuristicsTest`, `ImageCompressorMathTest`, `AgentInstructionsTest`, `PdfHighlightMathTest`, `PipelineMathTest`, `ProjectRetentionAndFileTest`, `UpdateManifestTest`, `UpdatePolicyTest`), plus `:app:assembleDebug`, `:app:assembleDebugAndroidTest`, and `:app:assembleRelease`.
- **Diagnostic & Benchmark Suite**: [benchmark/](file:///d:/pdf-ocr/benchmark/score.py) scores [PaperTrailDiagnosticSmokeTest.kt](file:///d:/pdf-ocr/app/src/androidTest/java/com/resyst/qscan/PaperTrailDiagnosticSmokeTest.kt) across real captures (`az_shot_*`, `h_q5_*`, `v_q3_*`), user PDFs (`pdf_moodle_example_*`, `pdf_ehs_*`, `pdf_cet_anand_*`, `pdf_cet_mock_p1..11`), and the 8 live quiz-mode laptop photos (`real_quiz_p1..8`).
- **Pending On-Device Step (`v2.1.0`)**: See [CLAUDE.md](file:///d:/pdf-ocr/CLAUDE.md) for running `.\benchmark\run-device-bench.ps1` once the tablet is reconnected, bumping `versionCode = 3` / `versionName = "2.1.0"`, and publishing the GitHub Release.
