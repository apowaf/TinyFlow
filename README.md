<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/hero-dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/images/hero-light.png">
  <img alt="TinyFlow — Free, open-source, 100% offline voice dictation for Android" src="docs/images/hero-dark.png" width="100%">
</picture>

<br>

**Free, open-source, 100% offline voice dictation for Android** — right alongside your existing keyboard.

<br>

[![Beta Release](https://img.shields.io/badge/beta-v0.14.0%20%C2%B7%20build%2014-dafa87?style=for-the-badge&labelColor=1a1b19)](https://github.com/apowaf/TinyFlow/releases)
[![Android 13+ ARM64](https://img.shields.io/badge/Android%2013%2B-arm64--v8a-23664d?style=for-the-badge&labelColor=1a1b19)](#download)
[![94 Languages](https://img.shields.io/badge/Languages-94%20Offline-2353ac?style=for-the-badge&labelColor=1a1b19)](#open-source-models--provenance)
[![License: GPL-3.0-or-later](https://img.shields.io/badge/License-GPL--3.0--or--later-4a4c45?style=for-the-badge&labelColor=1a1b19)](LICENSE)
[![ASR: TinyASR Apache-2.0](https://img.shields.io/badge/ASR-TinyASR%20Apache--2.0-7349ba?style=for-the-badge&labelColor=1a1b19)](https://github.com/dkaraush/tinyasr)

<p>
  <a href="#download">Download APK</a> •
  <a href="#demo">Demo</a> •
  <a href="#screenshots">Screenshots</a> •
  <a href="#why-tinyflow">Why TinyFlow</a> •
  <a href="#gestures--controls">Gestures</a> •
  <a href="#privacy--safety">Privacy</a> •
  <a href="#build-from-source">Build</a>
</p>

</div>

> [!NOTE]
> TinyFlow is currently available for **Android (64-bit ARM, Android 13+)**. **PC support (Windows, macOS, Linux) is coming very soon.**

---

## Demo

https://github.com/user-attachments/assets/3bf062fe-7236-42db-8ebb-fc59befc4739

<p align="center">
  <sub>
    <strong>30-second overview</strong> — live Airplane Mode dictation floating above your keyboard (<code>Silero VAD → TinyASR INT4 → TinyPar</code>), one-handed gestures (hands-free lock, drag to cancel, snooze &amp; shake), 94 offline languages, and live appearance customization.
  </sub>
</p>

---

## Screenshots

<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/images/screen-bubble.png" alt="TinyFlow floating dictation overlay above your existing Android keyboard" width="100%" />
      <br />
      <strong>Dictate Anywhere</strong>
      <br />
      <sub>Floating controls right above your own keyboard</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/screen-main.png" alt="TinyFlow Main screen with floating bubble toggle and offline language status" width="100%" />
      <br />
      <strong>Clean Control Center</strong>
      <br />
      <sub>One-tap toggle, offline badge &amp; live test pad</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/screen-appearance.png" alt="TinyFlow Appearance customization with live preview, custom hex colors, opacity and size sliders" width="100%" />
      <br />
      <strong>Make It Yours</strong>
      <br />
      <sub>Custom hex colors, opacity, size &amp; side gap</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/screen-languages.png" alt="TinyFlow 94 offline languages picker with compact model packs" width="100%" />
      <br />
      <strong>94 Languages</strong>
      <br />
      <sub>Compact ~30–39 MiB packs downloaded once</sub>
    </td>
  </tr>
</table>

---

## Why TinyFlow?

Tools like **Wispr Flow** proved how effortless voice-first typing can feel — but they lock dictation behind paid subscriptions, accounts, and cloud servers. **TinyFlow** brings that same fast, anywhere dictation completely **free, open source, and offline on your own device**.

| | **TinyFlow** | **Cloud Dictation Apps** |
| :--- | :--- | :--- |
| **Price & Account** | Free forever, no account required | Paid monthly subscription + sign-in |
| **Processing** | 100% on-device (TinyASR + Silero VAD + TinyPar) | Audio streamed to remote cloud servers |
| **Works Offline** | Yes — airplane mode & zero-signal friendly | No — requires active internet |
| **Your Keyboard** | Keep Gboard, HeliBoard, SwiftKey, or anything else | Often forces a separate keyboard |
| **Languages** | 94 languages, dialects & scripts (37 compact packs) | Varies by plan / cloud availability |
| **Source & License** | Open source (`GPL-3.0-or-later`) | Closed-source proprietary |

### Highlights

- **Keep your keyboard** — Use the keyboard mic or Quick Settings to bring up floating controls when you need them.
- **Automatic punctuation & formatting** — TinyASR supplies punctuation and capitalization. Silero detects speech and TinyPar formats longer transcripts into paragraphs.
- **Persistent bubble (TinyFlow only)** — Hold to talk, tap or slide inward for hands-free mode, drag down to cancel, or snooze for 10 minutes with shake-to-wake.
- **Deeply customizable** — Tune idle & recording colors independently (presets or any hex code), background opacity, bubble size, side gap, edge snapping, haptics, and sound cues.
- **HeliBoard mic button** — Enable *TinyFlow Voice Input* in Android's keyboard settings and keep HeliBoard as your default. Its microphone opens TinyFlow's floating bubble. Confirm to finalize the text and return to HeliBoard.
- **Quick Settings** — Add the TinyFlow tile and tap it to dictate with the same floating bubble. Confirm to copy the transcript, or cancel to leave the clipboard unchanged.

---

## Download

Grab the latest **Beta APK** from [**GitHub Releases**](https://github.com/apowaf/TinyFlow/releases).

### Which build should I use?

Both **TinyFlow** (`org.tinyflow`) and **TinyFlow Lite** (`org.tinyflow.lite`) are available for download. **TinyFlow** is intended for users who want the optional persistent bubble. **TinyFlow Lite** is intended for users who prefer on-demand dictation without accessibility access or persistent bubble services.

Because the two builds use different Android package IDs, they can technically be installed side by side without conflicts. However, installing **only one build at a time** is recommended—having both installed is unnecessary and can create duplicate keyboard microphone and Quick Settings tile entries.

If you previously installed the **Smaller** build (`org.tinyflow`), you will need to install **TinyFlow Lite** (`org.tinyflow.lite`) as a separate app. Settings and downloaded language models will not automatically transfer from `org.tinyflow`.

| Feature | TinyFlow (`TinyFlow.apk`) | TinyFlow Lite (`TinyFlow-Lite.apk`) |
| :--- | :---: | :---: |
| Android package ID | `org.tinyflow` | `org.tinyflow.lite` |
| Offline speech recognition | Yes | Yes |
| HeliBoard microphone | Yes | Yes |
| Quick Settings tile | Yes | Yes |
| On-demand floating controls | Yes | Yes |
| Mid-recording language switching | Yes | Yes |
| Configurable recording duration | Yes | Yes |
| Unlimited recording option | Yes | Yes |
| Try dictation without accessibility | Yes | Yes |
| Transcript recovery | Yes | Yes |
| Personal dictionary and optional dictation history | Yes | Yes |
| Persistent floating bubble | Optional | No |
| Hold-to-record | Yes | No |
| Snooze and shake-to-wake | Yes | No |
| Accessibility service | Yes | No |
| Microphone foreground service | Yes | No |
| Notification permission | Optional | No |
| External speech recognition requests | No | No |

### Quick Start

1. **Install the APK** on an `arm64-v8a` device running **Android 13 or newer**.
2. **Choose a language** — Open the app, tap **Change**, search from 94 options, and download your pack once for offline use (~30–39 MiB).
3. **Allow microphone access.** Use the keyboard shortcut or Quick Settings tile without enabling accessibility.
4. **Optional persistent bubble (TinyFlow only)** — Enable the TinyFlow accessibility service and turn on the bubble to show it automatically over eligible text fields.

Select each language you want to use with **Change**. The two-letter switch becomes available when at least two selected languages are installed. Downloading a shared model does not automatically add its other languages.

Turn on **Appearance → Live captions** in either build to preview speech above the recording controls. Dimmed words are guesses and can change. Captions are off by default and disappear when you stop or cancel.

**Recording limit:** Keyboard mic and Quick Settings recordings default to **5 minutes** and can be set to **5 minutes**, **15 minutes**, **30 minutes**, or **Unlimited** under **Recording limit** on Main. Switching languages does not reset the timer. When a limit is reached, microphone capture stops and TinyFlow finishes processing the audio already captured, then displays **Recording limit reached** so you can confirm or discard the transcript. TinyFlow clears the active keyboard draft before asking for confirmation.

If the phone cannot keep up, recording stops and **Keep partial text?** lets you accept or discard the portion it decoded. If the keyboard reports that insertion failed, **Copy instead?** offers to copy that text. Nothing is copied by that prompt until you confirm.

---

## Personal dictionary and dictation history

Open **Main → Personal dictionary → Add** to turn a phrase like `tiny flow` into `TinyFlow`. Choose all languages or a single language, and turn on **Match case** for exact capitalization. Tap an entry to edit or delete it. You can also start from **Last dictation → Add to dictionary** and trim the transcript to the phrase you want.

Live drafts and captions follow the recognizer while you speak. After speech cleanup, the dictionary applies replacements once per finalized language segment. Longer whole phrases win, followed by language-specific and case-sensitive entries. Use **Import** and **Export** to transfer up to 500 entries between builds. Exported JSON files contain your phrases and replacements in plain text. Import keeps existing entries.

**Main → Dictation history** is off by default. Enable it to save the last 10 confirmed dictations in app-private storage on your device. Tap a card to copy, swipe to delete, or open **More** for the full text and dictionary shortcut. Entries expire after 24 hours by default. You can select one hour or seven days instead. Expired entries are removed while the app is running or next time it opens. Turning off history clears all entries. History is excluded from dictionary exports.

## Gestures & Controls

### Live dictation

Under **Appearance**, both builds offer three speech settings.

- **Live typing** is on by default. The voice keyboard uses Android composition. The persistent bubble in the full build waits for selection acknowledgements before revising the draft. Keep the cursor in place. Switching fields, locking the screen or an editor rejecting a change can leave draft text behind. Disable live typing for confirmation-only insertion. Editors that start with a selection or an unknown cursor position use confirmation-only insertion.
- **Clean up speech** is on by default. It filters common fillers in English, Arabic, Azerbaijani, Czech, French, German, Italian, Polish, Portuguese, Russian, Slovak, Spanish, Turkish and Ukrainian. It also removes selected repeated function words except in Azerbaijani and Turkish. Turn it off for verbatim speech. The personal dictionary runs after cleanup.
- **Detect language** is opt-in. It downloads a checksum-verified 3.7 MiB TinyLID model from the same pinned Telegram release. Choose two or more languages first. Detection uses short audio windows in memory and can delay previews by up to two seconds. It can miss short switches or confuse similar languages. Switching manually overrides detection for that recording. All 94 choices remain available manually.

Tap **✓** to finish keyboard dictation or copy from Quick Settings. Tap **×** to clear an active draft or cancel copying. The gestures below apply to **TinyFlow**'s optional persistent bubble.

| Goal | Gesture |
| :--- | :--- |
| **Hold to talk** | Press and hold (~170 ms), speak, and release to finalize the text |
| **Hands-free mode** | Tap the bubble once — or slide inward toward the double arrow during a hold until you feel a tick — then tap **✓** to finish or **×** to clear the draft |
| **Cancel while holding** | Drag down to the red **×** target and release when it snaps in |
| **Reposition bubble** | Drag right away to move anywhere on screen (auto-lifts above the keyboard on reopen and remembers its spot) |
| **10-minute snooze** | Drop the idle bubble onto the bottom-center sleep icon — **shake your phone** or tap **Resume now** in the app to wake it early |

---

## Privacy & Safety

Both builds need microphone access for dictation and internet access for model downloads. **TinyFlow Lite** does not monitor which text fields are focused through Android accessibility. Neither build accepts speech recognition requests from other apps.

Keyboard dictation applies any enabled dictionary replacements without reading text around the cursor. Quick Settings copies confirmed text to the system clipboard. Marking it sensitive hides previews on supported systems, but the clipboard is shared storage.

- **Zero audio retention** — Audio is captured as 16 kHz mono PCM16 in memory only, streamed through a bounded queue to TinyASR, and discarded when no longer needed for recognition or retries. Touching the bubble pre-primes audio so early syllables aren't clipped; dragging immediately discards that buffer before decoding.
- **Minimal accessibility scope** — The accessibility service checks window bounds, focused editor metadata, and the active input connection strictly to position the bubble and insert text. It never requests view node trees or reads surrounding text, skips password and non-text fields, and cancels immediately if focus changes or the screen locks.
- **Last dictation** — Even with history off, Main offers a two-minute in-memory shortcut for copying the latest transcript or adding a dictionary entry. A new dictation, dismissal or screen lock clears the shortcut. Dismissing the shortcut keeps any separately saved history. Editors requesting no personalized learning are excluded from both features.

---

## Open-Source Models & Provenance

TinyFlow is built on top of open-source speech recognition software and publicly available model weights:

| Component | Source | Purpose | License |
| :--- | :--- | :--- | :--- |
| **TinyASR** | [dkaraush/tinyasr](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84) | Lightweight Rust INT4 Zipformer ASR engine with C API | [Apache-2.0](app/src/main/assets/TinyASR-LICENSE.txt) |
| **Language Packs (`.tzf`)** | [TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR/tree/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models) | 37 quantized multilingual acoustic/ASR model packs covering 94 options | [Apache-2.0](app/src/main/assets/TinyASR-LICENSE.txt) |
| **Silero VAD (`silero_vad.onnx`)** | Bundled in [TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR/tree/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models) | On-device voice activity detection | [Apache-2.0](app/src/main/assets/TinyASR-LICENSE.txt) |
| **TinyPar (`tinypar.tpar`)** | Bundled in [TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR/tree/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models) | Paragraph reflow for longer dictations | [Apache-2.0](app/src/main/assets/TinyASR-LICENSE.txt) |
| **TinyLID (`tinylid.bin`)** | [TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR/tree/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models) | Optional on-device language identification | [Apache-2.0](app/src/main/assets/TinyASR-LICENSE.txt) |

Live editing, transcript cleanup and missed-speech recovery draw on [BloodASR](https://github.com/SaddexRnx/BloodASR). See the [attribution notice](app/src/main/assets/BloodASR-NOTICE.txt).

- **Verified downloads:** Packs download on demand over HTTPS from the pinned Hugging Face revision. TinyFlow checks the archive size and SHA-256 before decompression, then stores a checksum of the installed file to detect later damage. If an older pack has no installed checksum, **Repair older language files** downloads verified replacements without deleting the current files first.
- **No cloud inference:** Once a language pack is downloaded, dictation works completely offline with zero network calls.

---

## Build from Source

See [docs/BUILDING.md](docs/BUILDING.md) for full prerequisites (JDK 17+, Rust, `cargo-ndk 4.1.2`, Android SDK 36 / NDK `28.2.13676358`), architecture overview, and JVM + on-device instrumentation tests.

```powershell
rustup target add aarch64-linux-android
cargo install cargo-ndk --version 4.1.2 --locked
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

### Contributing

Pull requests and bug reports are welcome — please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a PR.

<details>
<summary><strong>Updating README screenshots from a real device</strong></summary>

Use [`tools/frame_screenshots.py`](tools/frame_screenshots.py) (requires `pillow`) to wrap raw Android captures into matching device frames:

```powershell
# Frame a folder of raw phone screenshots into docs/images/
python tools/frame_screenshots.py path/to/raw_screenshots/ --out docs/images

# Or capture directly from a connected Android phone via ADB
python tools/frame_screenshots.py --adb docs/images/screen-main.png
```

</details>

---

## License

- **TinyFlow** is free software licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** — see [LICENSE](LICENSE).
- **TinyASR** and the **TelegramMessenger/TinyASR** models are licensed under the **Apache License 2.0** — see [app/src/main/assets/TinyASR-LICENSE.txt](app/src/main/assets/TinyASR-LICENSE.txt) (also included inside the APK).
- The **Gradle Wrapper** retains its upstream Apache-2.0 license.
