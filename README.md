# Rex Android

An Android client for the Rex protocol, laid out like the Rex macOS/iOS apps, for 12-inch tablets with a keyboard.

## Build
    ./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
    ./gradlew :app:testDebugUnitTest    # snapshot decoder, keymap, emulator-accuracy tests
Needs JDK 17+ and the Android SDK (compileSdk 37.2). `local.properties` points at `~/Library/Android/sdk`.

## Connecting
The app speaks `rex.control.v1` / `rex.data.terminal.v1` over WebSocket. Add a host as:
- `ssh://user@host[:port][/socket]` – works with a default server (unix socket only). Each connection is an SSH
  channel running `rex __internal dial-stdio` on the host. Log in with the app's own key (shown in the host
  dialog; add it to `~/.ssh/authorized_keys`) or a password (sealed with the Android Keystore). Host keys are
  trusted on first use. `rex` must be on the PATH, in `~/.local/bin`, or in the Mac app's usual location.
- `rex.<tailnet>.ts.net` after `rex server start --tailscale`.
- `host:7297` after `rex server start --extra-listen :7297 --allow-anonymous` (trusted networks only).

## Tests
- Unit tests cover the snapshot decoder (with Ghostty's fixture), key bindings, and typed-text mapping.
- `AccuracyTest` compares the emulator with the server's own rendering: record with
  `python3 tools/record_accuracy.py <server.sock> <dir>` against a throwaway server
  (`rex server run --listen <short path> --restore=false`), then run tests with `REX_ACC_DIR=<dir>`.
- `./gradlew connectedDebugAndroidTest` drives the input-method path (composition, commit, Enter, Delete) on a device.

## Layout
- `terminal/` – VT emulator, Ghostty `GHOSTSNP` snapshot decoder, Unicode width tables
- `protocol/` – control connection (reconnect token), data streams (HELLO/RESUME), address resolution
- `model/` – per-host state: sessions, views, block activity, ownership/resize, prompts
- `keys/` – Android key → W3C key events, Rex binding specs and key sequences
- `ui/` – Compose UI: sidebar, tab strip, split panes, command palette, settings; `ui/terminal/` renderer + input view

Notes: Android intercepts Meta (⌘) chords on recent versions, so Ctrl+Shift shortcuts are on by default.
Themes are converted from the Rex app's design tokens; fonts are JetBrains Mono (OFL) and Symbols Nerd Font (MIT).
