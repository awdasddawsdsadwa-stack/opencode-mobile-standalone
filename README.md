# OpenCode Mobile Standalone (Android ARM64)

A standalone, on-device Android fork of [dzianisv/opencode-mobile](https://github.com/dzianisv/opencode-mobile) that runs the **OpenCode** AI coding agent directly on your phone—no PC, external Termux app, or separate Shizuku app required.

## The app

* **Chat first.** The app opens on a new chat. The sidebar holds your chats by date, Files and Terminal.
* **A workspace on the phone.** Projects are folders on this device, either private to the app or in `OpenCode/` in shared storage, where other apps can open them. Pick one from the chip above the message box.
* **AI providers.** Paste an API key in Settings > AI providers. No terminal needed.
* **Remote servers** still work: Settings > Servers.

## How it works

### Engine
The native ARM64 `opencode` binary from [bd-loser/opencode-bionic](https://github.com/bd-loser/opencode-bionic) ships as `libopencode.so` and runs in a foreground service (`OpenCodeServerService`) on `127.0.0.1:4096`, protected by a per-install password. It restarts itself after a crash and keeps the CPU awake only while the agent is working. Both opencode 1.x and 2.x are supported.

### Claude Code and Codex (optional)
The switch at the top of the sidebar opens two other coding assistants, each in a terminal of its own (`HostedProgram.kt`). They aren't part of this app: a button downloads the program, unmodified, from its maker's npm package, and the user signs in inside it. The app never sees that sign-in and doesn't use it for anything else. They get the same folders, MCP servers and phone tools as opencode.
- **Claude Code** (Anthropic, under Anthropic's terms) needs a program loader that Android lacks, so the app ships musl's.
- **Codex** (OpenAI, Apache-2.0) is a static program in the app's data folder, which Android won't run directly. `staticld.c` maps it into memory and starts it, and answers for the few files it expects on desktop Linux. Its own sandbox can't work on Android and is off; Android's keeps it inside this app. Pictures it makes are listed under Pictures.

`scripts/native-tools/build.sh` builds these helpers.

### Phone access (optional)
Pairing Wireless debugging in Settings > Phone access gives the agent Android's `shell` user (uid 2000), using [flyfishxu/Kadb](https://github.com/flyfishxu/Kadb). It reconnects by itself after a restart as long as Wireless debugging is on.

`AdbShellBridgeServer` exposes it to the engine on `127.0.0.1:4097`. Every request needs a per-install token, because any app on the phone can reach a loopback port:

* `/mcp` is an MCP server with `device_status`, `device_shell`, `device_list_dir`, `device_read_file`, `device_write_file`, `device_edit_file`, `device_search`, `device_logcat` and `device_screenshot`.
* `adbsh '<command>'` does the same from scripts and returns the command's exit code.

### Phone control (optional)
Turned on in Settings > Phone control, and needs phone access. The agent uses the phone like a person: it reads the screen and taps, types, scrolls, pinches, rotates or drags (`PhoneTools.kt`, served by the shell helper at `/phone`).
- **Eyesight test.** The `setup` tool sends a picture of a random number. A model that reads it back gets screenshots plus the screen's text, any other gets text only. The result is remembered per model.
- **Assistant panel.** Opens over any app by voice or typing, from the Home button (as the default assistant), a quick settings button, or the app. It uses its own `phone` agent, which has the phone tools and web search but no shell and no file access.
- **The bar.** Shows each step, with Stop. The tools refuse to run unless the bar is on screen and answering.
- **Rules in the tools, not the prompt.** Payments, deletions and installs ask the user. Password fields, permission prompts and this app itself are off limits. `input` in `device_shell` is blocked, since it would get around all of that.

### Notifications
Finished, questions, approvals and errors are sent by native code. The helper follows the engine's event stream, because Android pauses the app itself in the background. Each kind can be switched off in Settings.

### What the agent is told
On start the app updates one marked block in `~/.config/opencode/AGENTS.md`, its own entry in `opencode.json`, and the `android-device` skill. Anything you add around them is kept, and a config that can't be parsed is left untouched.

### Proxy switching (off by default)
Based on [jekooo/opencode-infinite](https://gitlab.com/jekooo/opencode-infinite), under On-device engine > Advanced options.

## Building

Every workflow is manual. Run **Build Standalone OpenCode APK** from the Actions tab; it typechecks, runs the tests, downloads and checksums the engine, and uploads `opencode-mobile-standalone-arm64`.

**Signing.** Android installs an update only if it is signed with the same key. Create one once and add it as repository secrets:

```sh
keytool -genkeypair -keystore release.keystore -alias opencode -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 release.keystore   # value for ANDROID_KEYSTORE_BASE64
```

Also set `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`, and keep a copy of the file. Without these, a generated key is reused from the Actions cache, which GitHub drops after 7 days without a build.

### Releasing
Run **Publish release** from the Actions tab and give it a version such as `v0.5.0`. It publishes an APK that was already built and signed, which has to be waiting on a branch named `release-files/<version>`: `apk.part-*` pieces under 100 MB, with `apk.sha256`, `name.txt`, `title.txt` and `notes.md`. It creates the tag and deletes the branch.

An update only installs over an app signed with the same key, so keep using one key.

### Built-in reverse-engineering bundle (`re-tools.tar.gz`)

Every standalone build first runs the `build-re-tools` job on a native ARM64
GitHub runner (`ubuntu-24.04-arm`). It downloads pinned, SHA-256-verified
inputs (Alpine 3.22 minirootfs, static PRoot, JADX, apktool, GitHub CLI;
downloads are cached across runs), installs OpenJDK 17 headless, Python 3,
git, curl, ripgrep and jq into the rootfs with `apk`, smoke-tests every tool,
and packs `re-tools.tar.gz` (~190 MB). The APK job then embeds that bundle
plus `scripts/re-tools/install-re-tools.sh` into the APK as
`assets/re-tools.tar.gz` / `assets/re-tools-install.sh` and fails the build
if either asset is missing from the final APK. The bundle is also uploaded
as the separate `re-tools-arm64` artifact.

On device, install it from Settings > Phone access > Developer tools, or by hand:

```sh
adbsh 'unzip -p $(pm path cc.agentlabs.opencode | head -n 1 | sed "s/^package://") assets/re-tools-install.sh > /data/local/tmp/i.sh && sh /data/local/tmp/i.sh'
```

This creates wrappers in `/data/local/tmp/re-tools/bin` (`jadx`, `apktool`,
`python3`, `gh`, `git`, `curl`, `rg`, `jq`, `re-guest`). They start in your
current directory and see `/sdcard` and `/data/local/tmp` at the same paths
(also as `/host_sdcard` and `/host_tmp`).
`re-guest '<command>'` runs arbitrary guest shell commands (e.g. `apk add`
more packages or `pip3 install androguard`).

Known limit: `apktool b` (rebuild) needs an ARM64 `aapt2`, which upstream
apktool does not bundle for Linux ARM64, so on-device use is decode-only
(JADX + apktool decode, both verified); rebuild in CI or on a desktop.

## Credits
* Upstream client: [dzianisv/opencode-mobile](https://github.com/dzianisv/opencode-mobile)
* Native Bionic `opencode` binary: [bd-loser/opencode-bionic](https://github.com/bd-loser/opencode-bionic)
* Kotlin ADB & Wireless Debugging pairing: [flyfishxu/Kadb](https://github.com/flyfishxu/Kadb)
* Proxy-rotation recovery concept: [jekooo/opencode-infinite](https://gitlab.com/jekooo/opencode-infinite)
* Programs shipped for Claude Code and Codex: [musl](https://musl.libc.org) (MIT) with `scripts/native-tools/musl-android.patch`, and unmodified [GNU bash](https://www.gnu.org/software/bash/) 5.2.37 (GPL-3.0-or-later; source at https://ftp.gnu.org/gnu/bash/bash-5.2.37.tar.gz, built by `scripts/native-tools/build.sh`)
* Terminal: [xterm.js](https://github.com/xtermjs/xterm.js) (MIT)

Claude Code is a product of Anthropic and Codex a product of OpenAI. This app isn't made or endorsed by either.
