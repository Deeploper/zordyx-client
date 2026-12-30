# Zordyx Client

A Rust Windows launcher plus a Kotlin/Java placeholder overlay for **Minecraft 1.21.11 running Fabric Loader**. The overlay is a draggable, anti-aliased ClickGUI-style window with one section and one module — both named **Placeholder**. It contains no real modules, cheats, mixins, or gameplay changes.

## Download

Grab the latest Windows executable from GitHub Releases:

- https://github.com/Deeploper/zordyx-client/releases/latest

The release asset is `Zordyx-Client.exe`, built automatically by GitHub Actions on a Windows runner. The Kotlin/Java agent jar and a tiny Java attach runtime are embedded inside the exe, so the release is a single file.

## Usage

1. Launch **Minecraft 1.21.11 with Fabric** and join a world.
2. Run `Zordyx-Client.exe` on 64-bit Windows 10/11.
3. Select the `Minecraft 1.21.11 ...` window in the list (bedrock or other versions are rejected).
4. Click **Inject**.
5. Press **Right Alt** while Minecraft is focused to open the overlay.
6. Drag any empty area of the overlay to move it. Click the **Keybind** button in the right panel and press a new key to rebind it (`Escape` cancels).
7. Click the toggle or drag the slider to see placeholder config values update.
8. **Detach without closing Minecraft** in either of two ways:
   - Click **Detach** in `Zordyx-Client.exe` (the launcher detects the overlay is already injected, shows an **Injected** card and swaps Inject for Detach), or
   - Click the **Detach** button at the bottom of the overlay's left sidebar while in-game.

   Detaching disposes the overlay window, stops its key-poll thread and removes the attach marker; Minecraft keeps running normally. You can click **Inject** again at any time to reload the overlay. Closing Minecraft while attached clears the state automatically the next time the launcher scans.

## What the overlay shows

- Left sidebar: the active account's Minecraft skin head (downloaded from Mojang), the player's username, and `UID <username>`.
- One section named **Placeholder** (configurable in `config.json`).
- One module named **Placeholder** (configurable in `config.json`).
- Right panel: placeholder toggle, placeholder slider, placeholder mode box, **Keybind** button, and decorative placeholder rows.
- Sidebar bottom: a **Detach** button that unloads the overlay without closing Minecraft.
- Everything else is labelled Placeholder; there are no real features behind any control.

Rendering is done in Kotlin with Java2D vector drawing, anti-aliasing, fractional metrics and bicubic filtering, scaled by the Windows display scale factor so text and shapes stay crisp on HiDPI screens. The window itself is per-pixel transparent with rounded corners and a soft shadow.

## Config

`config.json` is created on first inject at:

```
%APPDATA%\ZordyxClient\config.json
```

Default contents:

```json
{
  "keybind": "Right Alt",
  "sectionName": "Placeholder",
  "moduleName": "Placeholder",
  "placeholderToggle": true,
  "placeholderSlider": 50,
  "placeholderMode": "Placeholder",
  "overlayX": null,
  "overlayY": null
}
```

The overlay writes back keybind changes, toggle/slider changes and the dragged window position. Runtime files (embedded agent, attach runtime, downloaded skin, `agent.log`) live in `%LOCALAPPDATA%\ZordyxClient\`.

## How injection works

1. **Rust launcher (`src/injector.rs`)**
   - Detects visible Minecraft windows with Win32 `EnumWindows` + `QueryFullProcessImageNameW` (`src/minecraft.rs`).
   - Accepts only a `javaw.exe` / `java.exe` window whose title version is exactly `1.21.11`.
   - Reads the active account from `%APPDATA%\.minecraft\launcher_accounts.json` (`src/profile.rs`), resolves the skin through Mojang's session server and downloads it with `curl.exe`.
   - Writes `config.json` defaults, unpacks the embedded agent jar and embedded `jlink` attach runtime to `%LOCALAPPDATA%\ZordyxClient\`, then runs a small Java `AttachHelper` with the embedded Java 21 runtime.
   - Existing-injection detection: the agent writes `session\attached-<pid>.json` while loaded. The launcher checks this marker on every scan (and after Inject/Detach) to show **Injected** and the **Detach** button instead of Inject.
   - Detach: the launcher writes `session\detach-<pid>.flag`; the agent's poll loop sees it (about every 250 ms), disposes the overlay, stops its thread and deletes the marker. The Detach button inside the overlay calls the same shutdown path directly. Either way Minecraft keeps running, and the launcher can inject again afterwards.
2. **Java/Attach helper (`agent/src/main/java/.../AttachHelper.java`, `Agent.java`)**
   - Uses the JVM Attach API (`jdk.attach`) to call `loadAgent` on the selected Minecraft PID.
   - `Agent` checks via `Instrumentation` that Fabric Loader classes are loaded in the target JVM before starting the UI.
3. **Kotlin overlay (`agent/src/main/kotlin/...`)**
   - `PlaceholderAgent.kt` sets up the Swing overlay and a daemon key-poll thread using JNA (`GetAsyncKeyState`, `GetForegroundWindow`).
   - `Config.kt` load/saves config; `KeyPoll.kt` defines supported keys; `OverlayWindow.kt` draws and handles the GUI.
   - `fabric.mod.json` declares the target dependency (`minecraft` `1.21.11`) in case the jar is inspected by Fabric tooling; the jar is loaded dynamically as a Java agent rather than at game startup.

No actual Minecraft classes, mixins, packets, or gameplay logic are touched.

## Build and release

GitHub Actions workflow: `.github/workflows/release.yml`.

- Automatic: push a tag such as `v0.2.0`.
- Manual: **Actions → Build and Release Windows EXE → Run workflow**, enter a version tag.

Pipeline steps:

1. Install Temurin JDK 21 and Gradle 8.10.2.
2. `gradle --no-daemon clean jar` in `agent/` builds the fat agent jar (Kotlin stdlib + Gson + JNA, `Agent-Class` manifest).
3. `jlink` creates a minimal Java runtime with `java.base,jdk.attach`; both jar and runtime zip are placed in `embedded/` before Cargo compiles so `include_bytes!` can embed them.
4. `cargo test --locked` and `cargo build --release --locked` build the Rust launcher on `x86_64-pc-windows-msvc`.
5. The exe is staged as `Zordyx-Client.exe` and published to GitHub Releases.

To build locally with JDK 21, Gradle, and a normal Rust MSVC toolchain:

```powershell
cd agent
gradle --no-daemon clean jar
cd ..
New-Item -ItemType Directory -Force embedded | Out-Null
Copy-Item agent\build\libs\zordyx-agent.jar embedded\zordyx-agent.jar
# create embedded\attach-runtime.zip using jlink as in the workflow
cargo test --locked
cargo build --release --locked
```

## Updating to a newer Minecraft version

This release intentionally targets **Minecraft 1.21.11 + Fabric** only. When moving to a newer version (for example `1.22` or another `1.21.x`), update these places and push a new tag:

1. `src/injector.rs` — `TARGET_MINECRAFT_VERSION` and `TARGET_LOADER` constants.
2. `agent/src/main/resources/fabric.mod.json` — `depends.minecraft` and any `fabricloader` minimum.
3. `src/main.rs` — visible wording that mentions `Minecraft 1.21.11 Fabric` (title bar, target hint).
4. `.github/workflows/release.yml` — release notes/target wording and default version input (optional).
5. `README.md` — this document.
6. If Fabric changes package names or the JVM attach API changes, adjust `Agent.java`'s `fabricDetected` prefixes and `agent/build.gradle.kts`'s Java/Kotlin toolchain.

The overlay code itself (`OverlayWindow.kt`) does not depend on Minecraft internals, so it normally needs no changes for a new game version.

## Project layout

- `src/main.rs` — Rust egui launcher UI: custom title bar, window list, target panel, Inject button.
- `src/minecraft.rs` — Win32 window/process detection, version parsing, tests.
- `src/profile.rs` — launcher account JSON reader, Mojang skin resolver, tiny JSON/base64 helpers.
- `src/injector.rs` — version gate, config defaults, embedded asset extraction, attach invocation.
- `agent/` — Gradle Kotlin/Java project for the placeholder overlay agent.
- `.github/workflows/release.yml` — Windows build, test, and GitHub Release pipeline.

## Scope note

There is no DLL shellcode, memory writing, packet manipulation, combat logic, or other game modification in this repository. The injected agent only opens a transparent placeholder window and reads/writes its own config file.
