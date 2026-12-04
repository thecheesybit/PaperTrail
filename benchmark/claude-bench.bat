@echo off
rem Claude helper: build debug + androidTest, run the diagnostic smoke test on the emulator/device, pull results.
setlocal
cd /d "%~dp0\.."
set LOG=benchmark\results\claude-bench.log
echo ==== %DATE% %TIME% ==== > %LOG%
if not defined JAVA_HOME if exist "C:\Program Files\Java\jdk-17\bin\java.exe" set "JAVA_HOME=C:\Program Files\Java\jdk-17"
echo JAVA_HOME=%JAVA_HOME% >> %LOG%
set SDK=%LOCALAPPDATA%\Android\Sdk
set ADB=%SDK%\platform-tools\adb.exe
echo --- AVDs --- >> %LOG%
"%SDK%\emulator\emulator.exe" -list-avds >> %LOG% 2>&1
echo --- devices --- >> %LOG%
"%ADB%" devices >> %LOG% 2>&1
set ONLY=real_quiz
if exist benchmark\results\only.txt set /p ONLY=<benchmark\results\only.txt
"%ADB%" get-state 1>nul 2>nul
if not errorlevel 1 goto haveDevice
for /f "usebackq delims=" %%A in (`"%SDK%\emulator\emulator.exe" -list-avds`) do if not defined AVD set "AVD=%%A"
echo starting emulator %AVD% >> %LOG%
start "" "%SDK%\emulator\emulator.exe" -avd %AVD% -no-snapshot-save
"%ADB%" wait-for-device
:bootwait
timeout /t 5 /nobreak >nul
set BOOT=
for /f %%B in ('"%ADB%" shell getprop sys.boot_completed') do set BOOT=%%B
if not "%BOOT%"=="1" goto bootwait
:haveDevice
echo --- gradle --- >> %LOG%
call gradlew.bat :app:testDebugUnitTest --console=plain -q > benchmark\results\unit-tests.log 2>&1
if errorlevel 1 (echo UNIT TESTS FAILED >> %LOG%) else (echo UNIT TESTS PASSED >> %LOG%)
call gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --console=plain -q >> %LOG% 2>&1
if errorlevel 1 (echo GRADLE FAILED >> %LOG% & echo DONE-FAIL >> %LOG% & exit /b 1)
"%ADB%" install -r -t app\build\outputs\apk\debug\app-debug.apk >> %LOG% 2>&1
"%ADB%" install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk >> %LOG% 2>&1
echo --- instrument only=%ONLY% --- >> %LOG%
"%ADB%" shell am instrument -w -e only %ONLY% -e class com.resyst.qscan.PaperTrailDiagnosticSmokeTest com.resyst.qscan.debug.test/androidx.test.runner.AndroidJUnitRunner >> %LOG% 2>&1
"%ADB%" exec-out run-as com.resyst.qscan.debug cat files/diag_out/bench_blocks.json > benchmark\results\claude.blocks.json
"%ADB%" exec-out run-as com.resyst.qscan.debug cat files/diag_out/diagnostic_report.txt > benchmark\results\claude.report.txt
"%ADB%" exec-out run-as com.resyst.qscan.debug cat files/diag_out/UserPdfs_Smoke_Diagnostic.pdf > benchmark\results\claude.pdf
for %%F in (app\src\androidTest\assets\diag\*%ONLY%*) do "%ADB%" exec-out run-as com.resyst.qscan.debug cat files/diag_out/enh_%%~nxF > benchmark\results\enh_%%~nxF
for %%F in (app\src\androidTest\assets\diag\*%ONLY%*) do "%ADB%" exec-out run-as com.resyst.qscan.debug cat files/diag_out/photo_%%~nxF > benchmark\results\photo_%%~nxF 2>nul
echo DONE-OK >> %LOG%
