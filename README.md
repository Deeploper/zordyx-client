# Zordyx Client

A Rust/egui Windows desktop app for picking an open Minecraft window. The Inject button is deliberately a placeholder — **this build does not inject anything into any process**.

## Download

Grab the latest Windows executable from the GitHub Releases page:

- https://github.com/Deeploper/zordyx-client/releases/latest

The release asset is `Zordyx-Client.exe`, built automatically by GitHub Actions on a Windows runner.

## What it does

- Dark, custom-decorated window with its own working **minimize** and **close (X)** buttons in the title bar.
- Live Minecraft window detection every second, plus a manual **Refresh** button.
- Lists every visible Minecraft game window, including its detected version (for example `Minecraft 1.21.11` or `Minecraft 1.26.2`), full window title, process name, and PID.
- Click a window card to select it; the selected window is highlighted with a check mark.
- The **Inject** button enables once a window is selected. Clicking it only shows a notice that injection is not wired up yet — no process is opened, written to, or modified.
- Closed games disappear from the list automatically on the next scan.

## How Minecraft windows are detected

Detection is real, using `EnumWindows` and `QueryFullProcessImageNameW` from Win32 (`src/minecraft.rs`):

1. Enumerate visible top-level windows with a title.
2. Keep titles that start with `Minecraft` (including the `Minecraft*` in-game variant) and ignore `Launcher`, `Dungeons`, and `Legends`.
3. Query the owning process. It must be `javaw.exe` / `java.exe` (Java Edition) or `Minecraft.Windows.exe` (Bedrock Edition). If the process cannot be queried (for example, the game is elevated), the app falls back to a strict title match.
4. Parse the version from the title: `Minecraft 1.21.11`, `Minecraft* 1.26.2`, `Minecraft 1.21.11 - Singleplayer`, etc.
5. Sort highest version first and update the list on every scan.

This rejects browser tabs, Discord, the Minecraft Launcher, and other windows that merely mention "Minecraft".

## Build and release

The app is built and published by GitHub Actions using `.github/workflows/release.yml` on `windows-latest` with the stable MSVC Rust toolchain.

- Automatic: push a tag such as `v0.1.0`.
- Manual: open **Actions → Build and Release Windows EXE → Run workflow** and enter a version tag.
- The workflow runs `cargo test --locked`, builds `target/x86_64-pc-windows-msvc/release/zordyx-client.exe`, renames it to `Zordyx-Client.exe`, and attaches it to a GitHub Release.

To build locally with a normal Rust MSVC installation:

```powershell
cargo test --locked
cargo build --release --locked
```

## Project layout

- `src/main.rs` — egui/eframe app: custom title bar, window list, target panel, placeholder Inject flow.
- `src/minecraft.rs` — Win32 window/process enumeration, title/version parsing, and unit tests.
- `Cargo.toml` / `Cargo.lock` — dependencies (`eframe`, `windows-sys`).
- `.github/workflows/release.yml` — Windows build, test, and GitHub Release pipeline.
- `.cargo/config.toml` — optional static GNU-target linking flags (not used by the MSVC CI build).

## Scope note

There is no DLL, shellcode, handle-opening, memory-writing, or other injection logic in this repository. The Inject button exists as UI only and currently reports that the feature is not wired up.
