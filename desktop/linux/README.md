# TinyFlow for Linux

[Download TinyFlow v0.15.0 for Linux](https://github.com/apowaf/TinyFlow/releases/download/v0.15.0/TinyFlow-x86_64.AppImage) · [Setup](#getting-started) · [Release checksums](https://github.com/apowaf/TinyFlow/releases/tag/v0.15.0)

This x86-64 AppImage runs on Niri with Wayland. It uses GTK 3, GLib/GI and PulseAudio-compatible audio, including PipeWire Pulse. It has been tested on CachyOS with Noctalia.

## 10 MiB at idle, including swap

In a live snapshot on an 8 GB Niri desktop, TinyFlow's tray and AppImage
mount together used **98% less RAM plus swap** than Hex. Most of Hex's
memory had moved to swap, so the RAM-only difference was much smaller.

| Idle process footprint | TinyFlow | Hex |
| :--- | ---: | ---: |
| Proportional RAM (PSS) | **4.36 MiB** | 7.25 MiB |
| Proportional swap (SwapPss) | **5.67 MiB** | 503.09 MiB |
| **RAM + swap** | **10.03 MiB** | **510.35 MiB** |

This is one Linux snapshot, not a controlled head-to-head benchmark or a
Windows measurement. TinyFlow had run for 48 minutes and Hex for 10 hours
49 minutes, with different workloads. Values sum `/proc/PID/smaps_rollup`
across each service's processes, not the filesystem cache.

### What changed in TinyFlow

In a separate paired test, both Linux builds dictated the same English
speech sample in nested Niri. The optimized build returned to **8.4 MiB**
after insertion instead of **128.2 MiB**. Both inserted the same text.

| Same fixture, same workflow | Original | Optimized |
| :--- | ---: | ---: |
| Idle RAM after insertion (PSS) | 128.2 MiB | **8.4 MiB** |
| Sampled peak RAM + swap | 135.6 MiB | **117.6 MiB** |
| Full 10-second audio queue, separate allocation test | 4,881 KiB | **333 KiB** |

The trade-off is a cold start: the fixture recorder started about 1.0 s
after the simulated shortcut instead of 0.4 s. Wait for the pill to appear
before speaking. These are single-run observations, not latency guarantees.

## Getting started

From the download directory, install the AppImage at the path used by the shortcut below and start it once.

```sh
mkdir -p "$HOME/.local/bin"
install -m 755 TinyFlow-x86_64.AppImage "$HOME/.local/bin/TinyFlow.AppImage"
"$HOME/.local/bin/TinyFlow.AppImage" --show
```

TinyFlow starts
in the system tray and registers an XDG login entry. Click its icon to
choose languages, change login startup, or quit. Closing the window leaves
the tray running. `--show` opens the control center directly.

Add a binding inside `binds` in your Niri config. For example, if installed
as `~/.local/bin/TinyFlow.AppImage`:

```kdl
Alt+Space repeat=false { spawn-sh "$HOME/.local/bin/TinyFlow.AppImage --toggle"; }
```

If another app already uses Alt+Space, try **Alt+Shift+Space** instead.
The `shortcut` string in `~/.config/tinyflow/settings.json` is a display
label; Niri owns the binding. To change it, quit TinyFlow, edit both the
binding and label, then relaunch. The AppImage never rewrites Niri settings.

Focus a text field, press the shortcut to start, and press it again or
click ✓ to insert. × discards. Click the two-letter button to cycle through
languages added in the control center. Earlier speech stays in the transcript.
Click a language row to make it active. The trash icon removes it from
the cycle without deleting the cached download.

### Live captions and recording limits

**Live captions** in the Control Center are off by default. Turn them on
to see a short, rolling preview above the pill while you speak. The preview
uses the same offline recognizer, can change as recognition catches up,
does not take keyboard focus, and disappears when capture stops. Only the
finalized transcript is used for insertion.

**Recording limit** defaults to **5 minutes**. Choose **15 minutes**,
**30 minutes** or **Unlimited** in the Control Center. Both settings apply
to the next dictation and persist across restarts. At the limit, TinyFlow
stops listening and finishes processing audio it already captured. It
never inserts the result automatically: click **Keep** to use it or
**Discard** to clear it. If recognition falls behind instead, the same
choice is offered for any transcript recovered from the queued audio.
The shortcut does not confirm recovery. Keep still checks the original
window before typing and offers manual copying if that check fails.

The app needs internet only to fetch checked model files. Dictation runs
locally, with no audio files or history. It uses `parec` for capture and
`wtype` to type a single line. If Niri can't confirm the original window
at delivery, the app offers manual copying. A window ID cannot identify a
field or browser tab: keep the destination focused until typing finishes.

## Memory and startup

The idle tray is a native GIO service. It starts a single worker on demand
with a private socket for commands. Closing the last window or finishing
dictation releases Python, GTK and recognition memory after 1.5 seconds
unless a recording, download or recovery dialog is still active. A quick
follow-up hotkey reuses the same worker. Wait for the recording pill before
speaking, especially on the first dictation after idle. The first launch
may also start a short worker to set up autostart.

For memory comparisons include the AppImage mount helper and any active
worker, not just the tray PID. Measure `Pss` and `SwapPss` in each process's
`/proc/PID/smaps_rollup` separately. The service's memory counter also
includes reclaimable filesystem cache.

## Build and checks

Follow the [shared source setup](../README.md), then run `./build.sh` here.
The script checks the AppImage packaging tool hashes and builds the native
library with Rust. If the upstream continuous artifacts change, verify new
hashes before updating the pins. `python3 generate_catalog.py --check` compares
the catalog with Android. After building, run `python3 -B -m unittest discover -v`
to exercise the engine, worker recovery and private D-Bus tray lifecycle
without a microphone.

The build uses a C compiler, pkg-config, GIO, Arch Linux system Python, PyGObject, Pycairo, GTK 3,
gtk-layer-shell, wtype, libpulse utilities and system license texts. The
AppImage includes the Python runtime, bindings, layer-shell bridge, capture
and typing helpers; it uses host GTK 3, GLib/GI, PulseAudio-compatible audio
(including PipeWire Pulse), Wayland and system libraries. It is not a generic
X11/GNOME/KDE build. TinyFlow is GPL-3.0-or-later. TinyASR is Apache-2.0.
