# PaperTrail

PaperTrail is an Android app (package `com.resyst.qscan`, version 2.3.1) that turns photos of exam and quiz screens, especially Moodle quizzes, into clean, AI-readable PDFs. You capture each question with the camera or import it from the gallery. The app crops, enhances and reads it on the device with ML Kit, parses the stem and options, and exports a flow-packed A4 PDF with real, selectable text. Questions whose text cannot be read reliably fall back to the cropped image.

Repository: https://github.com/thecheesybit/PaperTrail

## Features

| Area | What it does |
|---|---|
| Camera capture | Manual shutter and hands-free auto-capture (Settings: "Hands-Free Auto-Capture"). Blur rejection guard and duplicate question guard, both switchable in Settings. Manual crop and relight (Original, Document Crisp, High-Contrast B/W) in the crop review sheet. |
| Import from gallery (new in 2.0) | Pick one or many photos. Pages are added in the order you selected them, up to 50 per batch (extra selections are ignored). Works when starting a new project (import button on the capture screen) and inside an existing project ("Add from gallery" on the project review screen). |
| Automatic compression (new in 2.0) | Every page image, from gallery or camera, is re-encoded before it is stored (details below). |
| On-device OCR | Google ML Kit text recognition, bundled with the app. No images or text leave the phone. |
| Question parsing and classification | Detects stem and options, strips quiz chrome (timers, "Quiz navigation", "Marked out of" and similar), assigns a question type (single choice, multi-select, true/false, short answer, matching dropdown, essay or cloze, unknown) and a confidence verdict. Low-confidence or diagram questions use image fallback or hybrid output. |
| Moodle dropdown capture | Open a Moodle dropdown, capture it, and attach the choices to the question; they are printed in the PDF. |
| AI-readable PDF export | A4, selectable text with bundled Noto Sans, wrapped and flow-packed. Saved to `Downloads/re-syst`. |
| Library | Past projects and generated PDFs, with automatic pruning of old projects beyond a limit. |
| Settings | Theme (dark by default), auto-capture, blur guard, duplicate guard, update check controls. |
| In-app updates (new in 2.0) | Checks GitHub Releases, asks you, downloads, verifies and installs over the running app. See [In-app updates](#in-app-updates). |

### Automatic compression

Implemented in `data/imaging/ImageCompressor.kt` and used by both the gallery importer and camera capture.

- EXIF orientation is applied to the pixels, so the stored JPEG carries no rotation tag.
- Long edge is limited to 2400 px. Smaller images are never upscaled.
- JPEG quality steps down 85, 78, 70, 62, 60 until the file is at most about 600 KB (the last step, 60, is kept even if it is still larger).
- If decoding runs out of memory, it retries with a 2000 px and then a 1600 px long edge.
- The result is written atomically (temp file, then move), so a failure never leaves a half-written page.
- Example: a 4.5 MB phone photo typically becomes a few hundred KB. Actual size depends on the content.

Why 2400 px: the OCR pipeline in `ImageEnhancer.kt` decodes the raw capture at up to 4096 px, works to an output long edge of 2800 px, and falls back to 2400 to 2000 and then 1600 to 1400 when memory is short. Stored enhanced crops are capped at 2000 px. A 2400 px raw page keeps enough detail for small text in the crop while being far smaller than a full-resolution photo.

Gallery import behaviour (`data/imaging/GalleryImporter.kt`):

- Items are processed strictly one after another, so page order equals selection order.
- Each item is compressed, then the document quad and a perceptual hash are computed, then the page is enqueued for OCR.
- Duplicates are skipped only when the "Duplicate Question Guard" setting is on. With it off, nothing is skipped as a duplicate.
- Blurry imports are kept. The blur guard applies to live camera captures, not to gallery imports.
- A failure on one photo is logged and counted; the rest of the batch continues. Cancelling stops the batch. The temporary file of a failed or skipped item is deleted.
- The result summary reports imported, skipped duplicates, failed, and total original versus compressed bytes.

## How it works

```mermaid
flowchart TD
    A[Camera capture<br/>manual or auto] --> C
    B[Gallery import<br/>1 to 50 photos, in selection order] --> C
    C[Compress<br/>EXIF baked in, long edge <= 2400 px,<br/>JPEG 85 to 60 until about 600 KB] --> D
    D[Crop detection<br/>document quad + perceptual hash] --> E
    E{Guards}
    E -->|blurry camera shot or duplicate<br/>when guard is on| X[Rejected / skipped]
    E -->|accepted| F[Enqueue page in Room DB<br/>status PENDING]
    F --> G[PageProcessingCoordinator]
    G --> H[Enhance: perspective warp, relight,<br/>chrome redaction, resolution ladder]
    H --> I[ML Kit OCR on device]
    I --> J[QuestionParser + ConfidenceClassifier]
    J -->|good text| K[TEXT_EXTRACTED]
    J -->|diagram found| L[HYBRID_DIAGRAM]
    J -->|low confidence| M[IMAGE_FALLBACK]
    K --> N[Project review screen<br/>edit, re-crop, reprocess, attach dropdown choices]
    L --> N
    M --> N
    N --> O[AiReadablePdfGenerator<br/>PdfBox-Android, A4]
    O --> P[Downloads/re-syst]
```

1. Capture or import. The camera screen (CameraX) captures manually or automatically when the Moodle card is stable. The gallery importer feeds the same pipeline.
2. Compress. See above.
3. Crop detection. `DocumentCropDetector` finds the question card quad; `ImageQualityAnalyzer` computes blur metrics and a perceptual hash used by the blur and duplicate guards.
4. Enqueue. The page is stored in Room with a raw image path, crop quad and filter, then handed to `PageProcessingCoordinator`. Pages still `PENDING` or `PROCESSING` are re-enqueued when the app launches.
5. Enhance. `ImageEnhancer` applies the perspective crop and relight filter, redacts assessment chrome, and picks the highest resolution that fits in memory.
6. OCR. `LocalOcrEngine` runs ML Kit and sorts lines into reading order.
7. Parse and classify. `QuestionParser` splits stem and options and detects the question type. `ConfidenceClassifier` decides whether the text is trustworthy, based on mean and low-percentile OCR confidence, alphanumeric ratio and minimum stem length. `DiagramDetector` flags figures.
8. Review. The project review screen shows each page with its status and lets you edit text, re-crop, reprocess, replace a page, or attach Moodle dropdown choices. Numbering is kept consistent across the project.
9. Export. `AiReadablePdfGenerator` lays out text questions, dropdown choices and fallback images, then `DownloadsPdfExporter` copies the file to `Downloads/re-syst` through MediaStore.

Processing modes are `PENDING`, `PROCESSING`, `TEXT_EXTRACTED`, `HYBRID_DIAGRAM`, `IMAGE_FALLBACK` and `FAILED`.

## In-app updates

New in 2.0. Full details are in [docs/SELF-UPDATE.md](docs/SELF-UPDATE.md). There is no Firebase and no server of your own; GitHub Releases is the distribution channel.

1. Check. On launch and when returning to the app (at most every 6 hours), and once a day in the background (WorkManager, network required), the app reads `https://github.com/thecheesybit/PaperTrail/releases/latest/download/version.json`. "Check for updates" in Settings forces a check. The "Automatically check for updates" switch (default on) disables launch and background checks.
2. Announce. If `versionCode` in the manifest is higher than the installed build, an in-app dialog shows the release notes with Update and Later. Background checks also post a notification, once per release. Nothing is blocking.
3. Update. You tap Update. If "Install unknown apps" is not allowed for PaperTrail, the dialog sends you to that setting once and resumes when you return. A foreground service downloads the APK (resumable, with progress), then verifies SHA-256, package name, versionCode and that the signing certificate matches the installed app. Only then is it committed to `PackageInstaller`. Android 12 and later may install without a confirm screen; older versions show one.
4. After. `PackageReplacedReceiver` deletes the download and posts "Updated to X".

Your projects, pages and settings are kept because the update installs over the same package (`com.resyst.qscan`), signed with the same key, with a higher `versionCode`. Android replaces the code and keeps app data. The app never uninstalls itself.

Upgrading from 1.0.0: version 1.0.0 has no updater. Install the 2.0.0 APK manually once, over the old app. Never uninstall 1.0.0 first, because that erases your data. After that, updates arrive in the app.

## Install

1. Open the [Releases](https://github.com/thecheesybit/PaperTrail/releases) page and download the latest `PaperTrail-<version>-release.apk`.
2. When Android asks, allow your browser or file manager to "Install unknown apps".
3. Open the APK and install. If PaperTrail is already installed, install over it. Do not uninstall to update, because that deletes all data.
4. Grant the camera permission on first use. Notifications are optional and only used for update messages.

Requirements: Android 8.0 (API 26) or newer. A camera is optional (declared `required="false"`), so gallery import works without one.

## Build from source

Prerequisites:

- JDK 17. Set `JAVA_HOME` to a JDK 17. Android Studio's bundled JBR 25 fails with Kotlin 2.1, so do not rely on it.
- Android SDK with platform 35 (`compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`). Put its path in `local.properties` (`sdk.dir=...`), which is git-ignored.

Toolchain versions (from `gradle/libs.versions.toml`): AGP 8.7.3, Kotlin 2.1.0, KSP 2.1.0-1.0.29, Compose BOM 2025.02.00, CameraX 1.4.2, ML Kit text recognition 16.0.1, Room 2.6.1, DataStore 1.1.2, WorkManager 2.10.0, PdfBox-Android 2.0.27.0, Coil 2.7.0.

```bash
./gradlew :app:testDebugUnitTest     # JVM unit tests
./gradlew :app:assembleDebug         # debug APK: app/build/outputs/apk/debug/
./gradlew :app:assembleRelease       # signed, minified release APK (needs keystore.properties)
```

### Release signing

Create `keystore.properties` in the repo root (it is git-ignored, as is the `keystore/` folder):

```properties
storeFile=keystore/papertrail-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

`storeFile` is resolved relative to the project's `app` module by Gradle's `file()`, so check the path resolves to your `.jks`. If `storeFile` is missing, the release build has no signing configuration and will not produce an installable signed APK.

Back up the keystore and `keystore.properties` somewhere safe. If you lose the key, no future build can be installed over existing installs, and users would have to uninstall (erasing their data) and reinstall.

## Releasing a new version

1. In `app/build.gradle.kts`, increase `versionCode` (must be higher than the previous release) and set `versionName`.
2. Build: `./gradlew :app:assembleRelease`. Use the same signing key as every earlier release.
3. Copy the APK to the asset name the updater expects and generate the manifest (PowerShell):

   ```powershell
   Copy-Item app\build\outputs\apk\release\app-release.apk PaperTrail-2.0.0-release.apk
   .\scripts\make-version-json.ps1 -ApkPath PaperTrail-2.0.0-release.apk `
       -VersionCode 2 -VersionName 2.0.0 -Notes "What changed"
   ```

   Parameters of `make-version-json.ps1`:

   | Parameter | Required | Meaning |
   |---|---|---|
   | `-ApkPath` | yes | Path to the signed release APK (used for SHA-256 and size). |
   | `-VersionCode` | yes | Integer, must match `versionCode` in Gradle. |
   | `-VersionName` | yes | Must match `versionName`. Also decides the asset name and tag. |
   | `-Notes` | no | Text shown in the update dialog (truncated to 4000 characters by the app). |
   | `-Repo` | no | Defaults to `thecheesybit/PaperTrail`. |
   | `-OutDir` | no | Where `version.json` is written; defaults to the current directory. |

4. Publish, with the manifest uploaded alongside the APK and the release marked latest:

   ```bash
   gh release create v2.0.0 PaperTrail-2.0.0-release.apk version.json \
     --title "PaperTrail 2.0.0" --notes "What changed" --latest
   ```

5. Confirm `https://github.com/thecheesybit/PaperTrail/releases/latest/download/version.json` downloads without signing in.

Asset and URL rules the app enforces (`update/UpdateManifest.kt`, `update/UpdateConfig.kt`):

- The script writes `apkUrl` as `https://github.com/<repo>/releases/download/v<versionName>/PaperTrail-<versionName>-release.apk`. Keep the tag `v<versionName>` and that asset name.
- `apkUrl` must be HTTPS, with no credentials or custom port, no `..` in the path, and host `github.com` (path must start with `/thecheesybit/PaperTrail/releases/download/`) or `objects.githubusercontent.com`.
- `sha256` must be 64 lowercase hex characters. `versionCode` must be positive. `versionName` must be 1 to 64 characters. `sizeBytes` must be 0 to 500 MB. Invalid manifests are ignored.
- Downloads may only be redirected to GitHub hosts.
- Never mark a pre-release as latest, and upload `version.json` last so users never see a manifest without its APK.

## Project structure

```
app/src/main/java/com/resyst/qscan/
  QScanApp.kt                  Application class; builds the container, re-enqueues unfinished pages
  di/                          AppContainer: manual dependency wiring
  domain/
    model/                     Models (QuestionPage, Project, ProcessingMode, QuestionType, ...)
    classifier/                QuestionParser, ConfidenceClassifier
    repository/                QScanRepository contract
  data/
    imaging/                   Crop detection, enhancement, quality/blur analysis, diagram and Moodle
                               frame detection, ImageCompressor, GalleryImporter
    ocr/                       LocalOcrEngine (ML Kit with timeout/retry) and correction/
                               (SymSpell-style dictionary, weighted OCR confusions, OcrPostCorrector)
    pipeline/                  PageProcessingCoordinator, question numbering, block extents
    pdf/                       AiReadablePdfGenerator (PdfBox-Android, word highlights) and AgentInstructions
    local/db/                  Room database, entities, DAOs, migrations
    local/prefs/               Theme preferences (DataStore)
    local/storage/             Project files, retention pruning, Downloads PDF exporter
    repository/                QScanRepositoryImpl
  ui/
    MainActivity.kt, navigation/, theme/, components/
    screens/                   capture, home, library, project (review), settings
  update/                      Self-updater: checker, manifest, downloader, verifier, installer,
                               service, receivers, scheduler, notifications, dialog host
app/src/test/                  JVM unit tests
app/src/androidTest/           Instrumented diagnostic smoke test
docs/SELF-UPDATE.md            Updater design and release notes
scripts/make-version-json.ps1  Generates version.json for a release
PROGRESS_REPORT.md             Detailed architecture notes
```

## Permissions

| Permission | Why |
|---|---|
| `CAMERA` | Capture question screens. The camera feature is optional. |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Update check and APK download from GitHub only. |
| `REQUEST_INSTALL_PACKAGES` | Lets the app hand the verified update APK to the system installer. |
| `UPDATE_PACKAGES_WITHOUT_USER_ACTION` | Allows silent updates where Android 12+ permits them; otherwise a confirm screen is shown. |
| `POST_NOTIFICATIONS` | "Update available", download progress and "Updated" notifications (Android 13+). |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | Keep the APK download alive while the app is in the background. |
| `WAKE_LOCK` | Keep the CPU awake during the download (and used by WorkManager). |
| `WRITE_EXTERNAL_STORAGE` (API 28 and lower) | Legacy PDF export to Downloads. |
| `READ_EXTERNAL_STORAGE` (API 32 and lower) | Legacy access to exported files. |

Gallery import uses the system photo picker or document picker, so it does not need a storage permission on current Android versions.

## Privacy

- All OCR, parsing, cropping and PDF generation run on the device. ML Kit text recognition is the bundled (non-cloud) model.
- The only network use in the code is the updater in `update/`: one small `version.json` request to GitHub, and the APK download from GitHub when you tap Update. No analytics, no crash reporting, no accounts. A search of the source finds one other URL, the "Icon by Flaticon" attribution link in Settings, which opens in your browser only if you tap it.
- Your photos, text and PDFs stay in app storage and `Downloads/re-syst`.
- `allowBackup` is enabled in the manifest, so Android device backups may include app data.

## Testing

Unit tests (`./gradlew :app:testDebugUnitTest`, 113 test cases) cover:

| Test file | Covers |
|---|---|
| `data/imaging/ImageCompressorMathTest` | Target dimensions, sample size, EXIF axis swap, quality ladder. |
| `data/imaging/ImagingHeuristicsTest` | Glare-split card merging, dark-mode Otsu detection, screenshot heuristics, upscale math. |
| `data/ocr/correction/OcrPostCorrectorTest` | Confusion-weighted edit distance, bigram disambiguation, kerned digit merge, formula/vocab protection. |
| `data/pdf/AgentInstructionsTest`, `PdfHighlightMathTest` | Baked-in AI agent instructions, PDF corrected-word highlight spans, DB migration 3->4. |
| `data/pipeline/PipelineMathTest` | Pipeline sizing and geometry helpers. |
| `domain/classifier/ClassifierAndParserTest`, `ParserRegressionTest`, `QuizChromeAndParserFixesTest` | Question parsing, type detection, confidence classification, QuizChrome stripping, regressions on real Moodle layouts. |
| `data/local/storage/ProjectRetentionAndFileTest` | Project pruning and file handling. |
| `update/UpdateManifestTest` | Manifest parsing and `apkUrl` and host validation. |
| `update/UpdatePolicyTest` | When to check and when to offer an update. |

Instrumented: `app/src/androidTest/.../PaperTrailDiagnosticSmokeTest.kt` runs the imaging and OCR pipeline on provided PDFs and screenshots on a device. It is a diagnostic run, not a pass/fail UI test, and needs input files on the device. Run it with `./gradlew :app:connectedDebugAndroidTest` on a connected device or emulator.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Gradle fails with a Kotlin or JDK error | Use JDK 17 (`JAVA_HOME`), not Android Studio's bundled JBR 25. |
| Release build is unsigned or fails to sign | Create `keystore.properties` and check `storeFile` points at your `.jks`. |
| "App not installed" when installing a new APK | Package or signing key differs from the installed app, or the `versionCode` is lower. Do not uninstall (it erases data); build with the original key and a higher `versionCode`. |
| "Up to date" although a release exists | The release is not marked latest, it has no `version.json`, or its `versionCode` is not higher. `adb logcat -s PaperTrailUpdate` shows the check result. |
| Update dialog does not show | The 6-hour throttle, auto-check is off, or you chose Later (hidden until next launch). Use Settings, Check for updates. |
| Dialog says to open settings | Allow "Install unknown apps" for PaperTrail, then return; the update resumes. |
| "failed verification" | The asset changed during download or `sha256` in `version.json` is wrong. Regenerate with the script. |
| Photo rejected as blurry or duplicate (camera) | Retake, or turn off the Blur Rejection Guard or Duplicate Question Guard in Settings. |
| Page shows image fallback instead of text | OCR confidence was low or the page has a diagram. Re-crop and reprocess, or retake in better light. |
| Some gallery photos were not added | Only the first 50 of a selection are used. Failed or duplicate items are counted in the import summary. |

More updater cases are in [docs/SELF-UPDATE.md](docs/SELF-UPDATE.md).

## Changelog

### 2.3.1 (versionCode 6)

- Fixed: the camera no longer hunts for focus. Focus is set once when the camera opens and then locked. It is only re-run when the question card stays blurry, at most once every 2.5 seconds. You can also tap the preview to focus at that spot.
- Changed: auto-capture fires as soon as the question is framed and steady (about a quarter of a second). The 3-2-1 countdown is gone, so focus changes can no longer restart it.
- Added: each auto-capture takes a burst of 3 full-resolution photos and keeps the sharpest one. The blur guard still rejects a shot that is blurred in all three.
- Changed: the shutter uses the fast capture mode, so it no longer runs its own focus step before each photo. Manual shots are still a single photo.

### 2.3.0 (versionCode 5)

- Added: crop from the page text. The whole photo is read once and the question is located from Moodle's own landmarks: the "Question N / Marked out of" info box, the timer, the quiz-navigation panel and the Previous/Next buttons. The colour crop is the fallback.
- Added: Moodle question number and marks are read from each photo (database v5). The PDF is ordered and numbered like Moodle's "Attempt review" page, e.g. "Question 2 [Single Choice] (Marks: 2.00)". Two photos of the same Moodle number count as one question.
- Changed: options print with Moodle's labels (a., b. / 1., 2.). Moodle's "Q10." label stays in the question text. No per-question "Direction:" lines and no yellow highlights.
- Fixed: the spelling fixer no longer changes options or short lines. It had turned Moodle into Model, WebCT into Web, ATutor into Tutor and Jargons into Jargon.
- Fixed: the picture-fingerprint duplicate guard no longer blocks auto-capture. Different questions with the same layout looked identical to it, so a question could be silently skipped.
- Fixed: the parser now handles the following.
  - Timer variants (`1:5530 Hde`, `1:55.36`).
  - Sidebar text glued onto lines.
  - Junk before `Q4.`.
  - `QI0` read for `Q10`.
  - `Ol.` read for option 1.
  - The fill-in blank misread as "of".

### 2.2.0 (versionCode 4)

- Fixed: a correction can no longer make two options identical ("Communicare" stayed distinct from "Communicate").
- Fixed: a standalone `Hide` button, debris after `Select one:`, and dotless `Oa`/`Ob` radio options are now handled, and fill-in-the-blank stems keep their blank.
- Added: questions with unreadable symbols, or with a crop that looks cut off, carry their photo in the PDF. Broken fragments of one question merge into a single page.

### 2.1.0 (versionCode 3)

- Improved: zoom-, distance-, and glare-adaptive Moodle card cropping (`mergeSplitCardFragments`, `MIN_MOODLE_CARD_AREA = 0.025f`, `AdaptiveScreenDetector` dark-mode Otsu detection, and zero-crop `CropQuad.NONE` for screenshots/PDF renders).
- Improved: fuzzy `QuizChrome` stripping (inline timers like `Time left 1:59:26 Hide` / `Tirme leff`, review summary tables, trailing nav chrome, radio-circle `O 1.` / `O1,` / `O2 ` options, inline multi-option splitting, and numbered statements before lettered options).
- Added: offline post-OCR word correction (`OcrPostCorrector` using unigram/bigram frequency dictionaries, confusion-weighted edit distance, kerned digit merging, and formula/acronym/doc-vocab protection) with soft yellow word highlighting in exported PDFs.
- Added: 20s ML Kit timeout + recognizer recreation retry to prevent scan queue hangs.
- Added: baked-in `"Instructions for AI agents"` final page and PDF metadata in every exported PDF.
- Added: on-device benchmark suite in `benchmark/` (66/66 questions found, 93.7% word recall, 96.2% word precision on `OPD2415`).

### 2.0.0 (versionCode 2)

- Added: import from gallery, single or multi-select, up to 50 per batch, in selection order, for new and existing projects.
- Added: automatic compression of every page image (EXIF baked in, 2400 px long edge, JPEG 85 down to 60 until about 600 KB).
- Added: in-app updates from GitHub Releases with SHA-256, package and signing-certificate verification, notification, dialog and `PackageInstaller` install.
- Added: Settings controls "Check for updates" and "Automatically check for updates".
- Added: new permissions for updating (internet, install packages, notifications, foreground service) and an update notification icon.
- Added: unit tests for compression math and the updater.

### 1.0.0

- Initial public release: camera capture with auto-capture, blur and duplicate guards, crop and relight, on-device OCR, question parsing and classification, Moodle dropdown capture, AI-readable PDF export, library and settings.

## License

No license file yet. All rights reserved by the author.

Icon by Flaticon (attribution shown in Settings).
