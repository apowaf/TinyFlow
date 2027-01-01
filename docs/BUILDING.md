# Building & Verifying TinyFlow

## Prerequisites

- **JDK** 17+ (tested with JDK 22)
- **Git**
- **Rust** stable toolchain (`rustup`) with the `aarch64-linux-android` target
- **cargo-ndk** `4.1.2`
- **Android SDK** Platform `36`, Build Tools `36.0.0`
- **Android NDK** `28.2.13676358`

Set `ANDROID_HOME` (or `sdk.dir` in untracked `local.properties`). Set `ANDROID_NDK_HOME` if your NDK is installed outside `$ANDROID_HOME/ndk/28.2.13676358`.

## Build

### Release options

**TinyFlow** (`org.tinyflow`) includes the optional persistent bubble. **TinyFlow Lite** (`org.tinyflow.lite`) excludes accessibility and persistent bubble services for on-demand dictation. Neither accepts external speech recognition requests. Because the package IDs differ, existing Smaller (`org.tinyflow`) users must install TinyFlow Lite separately; settings and downloaded models will not automatically transfer. Installing only one build at a time is recommended to avoid duplicate dictation options. See the [feature comparison](../README.md#which-build-should-i-use).

| Build | Gradle tasks | Unsigned output under `app/build/outputs/apk/` | Signed filename |
| --- | --- | --- | --- |
| TinyFlow | `:app:assembleRelease :app:lintRelease` | `release/app-release-unsigned.apk` | `TinyFlow.apk` |
| TinyFlow Lite | `:app:assembleLite :app:lintLite` | `lite/app-lite-unsigned.apk` | `TinyFlow-Lite.apk` |

Run the tasks with `sh gradlew` on Linux/macOS or `.\gradlew.bat` on Windows. Sign the APK before installing or distributing it. Updates require the same signing key as the installed app. The debug build uses the TinyFlow feature set.

### Development build

```powershell
rustup target add aarch64-linux-android
cargo install cargo-ndk --version 4.1.2 --locked
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

- On **Windows**, you can use an official [cargo-ndk 4.1.2 release binary](https://github.com/bbqsrc/cargo-ndk/releases/tag/v4.1.2) instead of compiling it. Place it on `PATH` or set `cargo.ndk.dir` in `local.properties`.
- On **Linux / macOS**, run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`.

### How `compileTinyAsr` Works

The Gradle task `compileTinyAsr` (automatically invoked before `preBuild`) sparse-checks out the pinned [TinyASR source](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84) into the git-ignored `build/tinyasr/` directory, copies sources into `build/tinyasr-live/`, applies `app/src/main/rust/session.patch` and adds `recovery.rs`. It builds `libtinyasr.a` with `--features c-api`, and links it with `app/src/main/cpp/tinyflow.c` into `libtinyflow.so` using NDK Clang (with 16 KB page alignment).

- After the first Android build, run `cargo test --manifest-path build/tinyasr-live/Cargo.toml --lib` with a host Rust toolchain to test the patched recognizer, including gaps, greedy fallback and overlapping segments.
- The first build requires internet access to fetch the pinned TinyASR revision and Gradle/Cargo dependencies.
- The debug APK is output to `app/build/outputs/apk/debug/app-debug.apk`.

## Verification & Tests

### JVM Unit Tests

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
```

Covers editor eligibility, single-use sessions, gesture state machine, edge snapping & free placement, Unicode & paragraph replacement, shake detection, language catalog integrity, and model checksum verification.

### On-Device Instrumentation Tests (ARM64 Android 13+)

These tests run on a connected `arm64-v8a` device and verify real offline decoding and overlay touch gestures:

```powershell
.\tools\New-TestSpeech.ps1
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class 'org.tinyflow.OfflineTest#installEnglish' org.tinyflow.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class 'org.tinyflow.OfflineTest#decodeOffline' org.tinyflow.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class 'org.tinyflow.GestureWindowTest' org.tinyflow.test/androidx.test.runner.AndroidJUnitRunner
adb uninstall org.tinyflow.test
```

- `tools/New-TestSpeech.ps1` generates a 16 kHz mono signed little-endian PCM16 fixture at `app/build/test-audio/speech.pcm` using Windows SAPI (`"The quick brown fox jumps over the lazy dog. Today is a beautiful day."`). On Linux/macOS, supply an equivalent PCM16 clip at that path before building the test APK.
- `GestureWindowTest` sends touch events to an isolated `FloatingBubble` backed by a simulated `WindowManager` without touching the microphone or other apps.
- `BubbleTest` is an optional end-to-end test that requires an unlocked device, visible software keyboard, and an active TinyFlow accessibility service binding.

### Long-session checks

On a phone, test the keyboard mic and tile separately. Speak for more than five minutes, pause, change languages, then confirm. Check that the first and last sentences survive and that cancelling leaves the field or clipboard unchanged. Repeat with a second shortcut while recording; it must not take over. Locking the device or moving to a different editor must invalidate the result.

For 15-, 30- and 60-minute runs, record `adb shell dumpsys meminfo org.tinyflow` before recording and at each interval. Time the delay from confirming to seeing the text. Include natural pauses and a stretch of continuous speech. The JVM tests simulate audio frames, not device memory, microphone timing or native recognition speed.

## Architecture Overview

| Area | Files |
| :--- | :--- |
| Native JNI & ASR wrapper | `app/src/main/cpp/tinyflow.c`, `TinyAsr.kt` |
| Model catalog & verified downloads | `Language.kt`, `Models.kt` |
| Audio capture & inference | `DictationEngine.kt`, `SpeechRouting.kt`, `SpeechText.kt`, `MicService.kt` |
| Keyboard, tile and result delivery | `VoiceInputMethodService.kt`, `DictationTileService.kt`, `DictateActivity.kt`, `ShortcutBubble.kt`, `RecordingLimit.kt`, `TranscriptDelivery.kt` |
| Accessibility overlay & session guard | `BubbleService.kt`, `BubbleDraft.kt`, `Session.kt`, `ShakeDetector.kt` |
| Floating bubble view & gestures | `FloatingBubble.kt`, `BubbleGesture.kt`, `BubbleStyle.kt`, `InteractionSounds.kt` |
| App UI (Jetpack Compose) | `MainActivity.kt`, `Appearance.kt`, `Guide.kt`, `LanguagePicker.kt` |
