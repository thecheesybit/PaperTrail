# In-app self-update

PaperTrail checks GitHub for a newer release, asks the user, downloads the signed APK, verifies it and installs it over
the running app with `PackageInstaller`. No Firebase, no server.

## How it works

1. **Check.** On launch and return to the app (at most every 6 h) and once a day in the background (WorkManager,
   network required), the app reads
   `https://github.com/thecheesybit/PaperTrail/releases/latest/download/version.json`.
   The Settings button "Check for updates" forces a check. The "Automatically check for updates" switch (default on)
   turns launch and background checks off.
2. **Announce.** If `versionCode` is higher than the installed build: a notification "PaperTrail X.Y.Z is available"
   (background checks only, once per release) and an in-app dialog "Update available" with notes, **Update** / **Later**.
   Later hides it until the next launch. Nothing is blocking.
3. **Update.** If "Install unknown apps" is off for PaperTrail, the dialog sends the user to that switch and resumes
   when they come back. Then a foreground service downloads the APK (resumable, progress in dialog and notification) into
   `cache/updates/`, checks SHA-256, package name, versionCode and that the signing certificate matches the installed
   app, and commits a `PackageInstaller` session. Android 12+ may install without a prompt; otherwise a confirm screen
   (or notification) appears.
4. **After.** `PackageReplacedReceiver` runs in the new version, deletes the download and posts "Updated to X".

Code: `app/src/main/java/com/resyst/qscan/update/`. Repo and URLs live in `UpdateConfig.kt`.

## version.json

```json
{"versionCode": 2, "versionName": "2.0.0",
 "apkUrl": "https://github.com/thecheesybit/PaperTrail/releases/download/v2.0.0/PaperTrail-2.0.0-release.apk",
 "sha256": "<64 hex chars>", "sizeBytes": 123, "notes": "What changed"}
```

`apkUrl` must be https on `github.com` (path under this repo's `releases/download/`) or `objects.githubusercontent.com`.
Invalid manifests are ignored.

## Releasing

1. Bump `versionCode` (must increase) and `versionName` in `app/build.gradle.kts`.
2. `./gradlew :app:assembleRelease` (signed through `keystore.properties`, same key as every earlier release).
3. Generate the manifest:
   ```powershell
   Copy-Item app\build\outputs\apk\release\app-release.apk PaperTrail-2.0.0-release.apk
   .\scripts\make-version-json.ps1 -ApkPath PaperTrail-2.0.0-release.apk -VersionCode 2 -VersionName 2.0.0 -Notes "..."
   ```
4. Create release `v2.0.0` marked **latest** with both assets (`gh release create v2.0.0 PaperTrail-2.0.0-release.apk version.json --latest`).
5. Confirm `.../releases/latest/download/version.json` downloads without signing in.

Never publish a pre-release as latest, and upload `version.json` last so users never see a manifest without its APK.

## Why data is kept

The update installs over the same package (`com.resyst.qscan`) with the same signing key and a higher `versionCode`.
Android then replaces the code and keeps the Room database, files and DataStore. The app never uninstalls itself. A
mismatched key or package is rejected before install (and by Android again).

**Back up the release keystore** (`keystore.properties` and the `.jks` it points to) somewhere safe. If it is lost, no
future build can update installed copies; users would have to uninstall (erasing data) and reinstall.

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| "Up to date" but a release exists | Release not marked latest, `version.json` missing from it, or its `versionCode` is not higher. `adb logcat -s PaperTrailUpdate` shows the check result. |
| Dialog never appears after launch | Throttled (6 h) or auto-check off; use Settings > Check for updates. "Later" hides it until the next launch. |
| No notification | Notification permission denied, or the app is open (the dialog shows instead). Only the daily background check notifies. |
| Dialog shows "Open settings" | Allow "Install unknown apps" for PaperTrail, then return; the update resumes. |
| "does not match the installed app" | Different signing key or package. Do not uninstall to work around it (erases data); rebuild with the right key. |
| "failed verification" | The release asset changed while downloading, or `sha256` in `version.json` is wrong. Regenerate it with the script and retry. |
| Android asks to confirm | Normal on Android 11 and below; the system decides on 12+. |
| Play Protect scan window | Normal for sideloaded updates; the install continues. |
| Bad release published | Publish a fixed one with a higher `versionCode`; Android cannot downgrade without erasing data. |
