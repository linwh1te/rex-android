# rex-android

[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)
![Kotlin · Jetpack Compose](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)

An independent Android client for the [Rex](#not-affiliated) terminal multiplexer protocol. It is built for
12-inch tablets with a hardware keyboard and laid out like Rex's desktop apps: a session sidebar, tabs, split
panes, a command palette, and a fast native terminal.

> **Not affiliated** with the makers of Rex. This is a third-party client that speaks Rex's public protocol
> (`rex.control.v1`, `rex.data.terminal.v1`).

## Features
- **Sessions, tabs and splits** mirrored live from the Rex server, with block activity, ownership and resize.
  It works with several hosts at once.
- **Native terminal**: its own VT emulator, a decoder for Ghostty's binary snapshot format to resume and attach
  instantly, a Unicode width table, mouse reporting, selection and copy/paste, scrollback, pinch to zoom, and
  OSC 133 prompt jumps.
- **Keyboard first**: Android keys are mapped to Rex key events and bindings. Ctrl+Shift shortcuts stand in for ⌘,
  which recent Android versions intercept. An on-screen key bar appears while the soft keyboard is open.
- **Input methods**: inline preedit for Chinese/Japanese/Korean IMEs. The view reports the terminal cursor to the
  IME (`CursorAnchorInfo`), so floating candidate windows (e.g. [typ-s8](https://github.com/linwh1te/typ-s8))
  sit right under the text being composed.
- **Connections**: SSH (the app's own key or a password sealed with the Android Keystore; host keys trusted on first
  use), Tailscale names, or plain `host:port` on trusted networks. Reconnects resume where they left off.
- **Themes**: built-in Plain Dark / Plain Light, plus any themes you add locally (see [Themes](#themes)).
  Fonts: JetBrains Mono and Symbols Nerd Font.

## Connecting
Add a host in the app as one of:

| Address | Server side |
|---|---|
| `ssh://user@host[:port][/socket]` | A default `rex` server on a Unix socket. Each connection is an SSH channel running `rex __internal dial-stdio`. `rex` must be on the PATH, in `~/.local/bin`, or in the Mac app's usual location. Add the app's public key (shown in the host dialog) to `~/.ssh/authorized_keys`, or use a password. |
| `rex.<tailnet>.ts.net` | `rex server start --tailscale` |
| `host:7297` | `rex server start --extra-listen :7297 --allow-anonymous` (trusted networks only) |

## Build
Requirements: JDK 17+, Android SDK with compileSdk 37.2 (set `sdk.dir` in `local.properties`).

```sh
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease      # minified; signed with the debug key so it installs without setup
./gradlew :app:testDebugUnitTest
adb install -r app/build/outputs/apk/release/app-release.apk
```

Replace the release signing config before distributing builds.

## Themes
`app/src/main/assets/themes-builtin.json` holds the two built-in themes. A local build also loads
`app/src/main/assets/themes.json` when it exists. That file holds a list in the same format and is ignored by
git, so you can keep themes there that you may not redistribute. The default themes in the settings are
`merino-dark` / `merino-light`; when they are missing, the app falls back to the first built-in theme of the
matching appearance.

## Tests
- Unit tests: the snapshot decoder (against Ghostty's fixture), key bindings, typed-text mapping, session model,
  and theme parsing.
- `AccuracyTest` compares the emulator with the server's own rendering. Record cases against a throwaway server
  (`rex server run --listen <short path> --restore=false`) with
  `python3 tools/record_accuracy.py <server.sock> <dir>`, then run the tests with `REX_ACC_DIR=<dir>`.
- `./gradlew connectedDebugAndroidTest` drives the input-method path (composition, commit, Enter, Delete) on a device.

## Project layout
| Path | Contents |
|---|---|
| `terminal/` | VT parser and emulator, Ghostty `GHOSTSNP` snapshot decoder, Unicode width tables |
| `protocol/` | Control connection (reconnect token), data streams (HELLO/RESUME), SSH transport, address resolution |
| `model/` | Per-host state: sessions, views, block activity, ownership/resize, prompts, settings |
| `keys/` | Android keys → W3C key events, Rex binding specs and key sequences |
| `ui/` | Compose UI: sidebar, tab strip, split panes, command palette, settings |
| `ui/terminal/` | Terminal renderer and the input view (IME connection, cursor reporting) |

## Not affiliated
Rex and its macOS/iOS apps belong to their respective owners. rex-android is an unofficial project with no
connection to them. It talks to a Rex server you run yourself.

## License
[MIT](LICENSE). Third-party components:
- [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono): SIL Open Font License 1.1 (`app/src/main/assets/fonts/JetBrainsMono-OFL.txt`)
- [Symbols Nerd Font](https://github.com/ryanoasis/nerd-fonts): MIT (`app/src/main/assets/fonts/SymbolsNerdFont-LICENSE.txt`)
- [Ghostty](https://github.com/ghostty-org/ghostty) snapshot format and test fixtures: MIT
- [OkHttp](https://github.com/square/okhttp) (Apache-2.0), [JSch](https://github.com/mwiede/jsch) (BSD-3-Clause),
  [Bouncy Castle](https://www.bouncycastle.org/) (MIT), AndroidX and Kotlin libraries (Apache-2.0)
