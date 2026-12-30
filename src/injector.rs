//! Injection pipeline for the placeholder overlay.
//!
//! The Rust executable embeds the Kotlin/Java agent jar and a tiny
//! `jlink`-built attach runtime. On Inject it:
//!   1. creates the placeholder config if it does not exist,
//!   2. resolves the active Minecraft account and downloads the player's skin,
//!   3. unpacks the embedded agent/runtime,
//!   4. asks the Attach API helper to load the agent into the selected
//!      Minecraft Java process.
//!
//! The agent only renders a draggable placeholder GUI; it contains no mods or
//! gameplay changes.

use std::fs;
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use crate::minecraft::{Edition, MinecraftWindow};
use crate::profile;

const CREATE_NO_WINDOW: u32 = 0x0800_0000;

/// The single Minecraft version/loader this release targets.
/// When moving to a newer Minecraft version, update these two constants, the
/// `minecraft` dependency in `agent/src/main/resources/fabric.mod.json`, and
/// the README upgrade checklist.
pub const TARGET_MINECRAFT_VERSION: &str = "1.21.11";
pub const TARGET_LOADER: &str = "Fabric";

/// Built by Gradle in CI and copied into `embedded/` before `cargo build`.
const AGENT_JAR: &[u8] = include_bytes!("../embedded/zordyx-agent.jar");
/// Tiny Java runtime containing `java.base` + `jdk.attach`, built with jlink in CI.
const RUNTIME_ZIP: &[u8] = include_bytes!("../embedded/attach-runtime.zip");

const DEFAULT_CONFIG: &str = "{\n  \"keybind\": \"Right Alt\",\n  \"sectionName\": \"Placeholder\",\n  \"moduleName\": \"Placeholder\",\n  \"placeholderToggle\": true,\n  \"placeholderSlider\": 50,\n  \"placeholderMode\": \"Placeholder\",\n  \"overlayX\": null,\n  \"overlayY\": null\n}\n";

struct AppDirs {
    data_dir: PathBuf,
    config_dir: PathBuf,
}

impl AppDirs {
    fn resolve() -> Result<Self, String> {
        let local = std::env::var_os("LOCALAPPDATA")
            .map(PathBuf::from)
            .ok_or_else(|| "LOCALAPPDATA is not set".to_owned())?;
        let roaming = std::env::var_os("APPDATA")
            .map(PathBuf::from)
            .ok_or_else(|| "APPDATA is not set".to_owned())?;
        Ok(Self {
            data_dir: local.join("ZordyxClient"),
            config_dir: roaming.join("ZordyxClient"),
        })
    }

    fn config_path(&self) -> PathBuf {
        self.config_dir.join("config.json")
    }

    fn session_dir(&self) -> PathBuf {
        self.data_dir.join("session")
    }
}

/// Inject the placeholder overlay into a running Minecraft: Java Edition
/// window. Returns a user-facing success message on success.
pub fn inject_placeholder(window: &MinecraftWindow) -> Result<String, String> {
    if window.edition != Edition::Java {
        return Err(format!(
            "Zordyx Placeholder targets Minecraft {TARGET_MINECRAFT_VERSION} ({TARGET_LOADER}) only. Select a javaw.exe / java.exe window for that version."
        ));
    }

    match window.version.as_deref() {
        Some(version) if version == TARGET_MINECRAFT_VERSION => {}
        Some(version) => {
            return Err(format!(
                "Zordyx Placeholder targets Minecraft {TARGET_MINECRAFT_VERSION} ({TARGET_LOADER}) only. The selected window is Minecraft {version}."
            ));
        }
        None => {
            return Err(format!(
                "Could not read a Minecraft version from the window title. Zordyx Placeholder targets Minecraft {TARGET_MINECRAFT_VERSION} ({TARGET_LOADER}) only."
            ));
        }
    }

    let dirs = AppDirs::resolve()?;
    let session_dir = dirs.session_dir();
    fs::create_dir_all(&dirs.data_dir)
        .map_err(|e| format!("Could not create {}: {e}", dirs.data_dir.display()))?;
    fs::create_dir_all(&dirs.config_dir)
        .map_err(|e| format!("Could not create {}: {e}", dirs.config_dir.display()))?;
    fs::create_dir_all(&session_dir)
        .map_err(|e| format!("Could not create {}: {e}", session_dir.display()))?;

    ensure_config(&dirs.config_path())?;

    // Resolve the active Minecraft account. If no account is found the overlay
    // still opens with "Player" and a generated fallback avatar.
    let account = profile::active_account();
    let username = account
        .as_ref()
        .map(|a| a.name.clone())
        .unwrap_or_else(|| "Player".to_owned());

    let skin_path = session_dir.join("skin.png");
    let _ = fs::remove_file(&skin_path);
    if let Some(account) = &account {
        let _ = profile::download_skin(&account.id, &skin_path);
    }

    // Materialise embedded assets.
    let agent_path = dirs.data_dir.join("zordyx-agent.jar");
    write_if_changed(&agent_path, AGENT_JAR)?;

    let runtime_dir = dirs.data_dir.join("attach-runtime");
    let java_exe = runtime_dir.join("bin").join("java.exe");
    if !java_exe.is_file() {
        if runtime_dir.exists() {
            let _ = fs::remove_dir_all(&runtime_dir);
        }
        fs::create_dir_all(&runtime_dir)
            .map_err(|e| format!("Could not create {}: {e}", runtime_dir.display()))?;
        let zip_path = dirs.data_dir.join("attach-runtime.zip");
        write_if_changed(&zip_path, RUNTIME_ZIP)?;

        let status = Command::new("tar.exe")
            .arg("-xf")
            .arg(&zip_path)
            .arg("-C")
            .arg(&runtime_dir)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .creation_flags(CREATE_NO_WINDOW)
            .status()
            .map_err(|e| format!("Could not start tar.exe to unpack the attach runtime: {e}"))?;
        if !status.success() || !java_exe.is_file() {
            return Err(
                "Could not unpack the embedded attach runtime (tar.exe failed).".to_owned(),
            );
        }
    }

    // Session file consumed by the injected agent.
    let config_path = dirs.config_path();
    let session_path = session_dir.join("session.json");
    let session_json = format!(
        "{{\n  \"minecraftVersion\": \"{}\",\n  \"loader\": \"{}\",\n  \"username\": \"{}\",\n  \"uid\": \"{}\",\n  \"skinPath\": \"{}\",\n  \"configPath\": \"{}\",\n  \"logPath\": \"{}\"\n}}\n",
        json_escape(TARGET_MINECRAFT_VERSION),
        json_escape(TARGET_LOADER),
        json_escape(&username),
        json_escape(&username),
        json_escape(&skin_path.to_string_lossy()),
        json_escape(&config_path.to_string_lossy()),
        json_escape(&session_dir.join("agent.log").to_string_lossy()),
    );
    fs::write(&session_path, session_json)
        .map_err(|e| format!("Could not write {}: {e}", session_path.display()))?;

    // Ask the JVM Attach API helper to load the agent into the game process.
    let output = Command::new(&java_exe)
        .arg("--add-modules")
        .arg("jdk.attach")
        .arg("-cp")
        .arg(&agent_path)
        .arg("dev.zordyx.agent.AttachHelper")
        .arg(window.pid.to_string())
        .arg(&agent_path)
        .arg(&session_path)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map_err(|e| format!("Could not start the attach helper: {e}"))?;

    if !output.status.success() {
        let stdout = String::from_utf8_lossy(&output.stdout);
        let stderr = String::from_utf8_lossy(&output.stderr);
        let combined = format!("{stdout} {stderr}");
        let detail = combined.trim();
        let detail = if detail.is_empty() {
            format!("helper exited with {}", output.status)
        } else {
            tail(detail, 320)
        };
        return Err(format!(
            "Attach failed: {detail}. Make sure Minecraft: Java Edition is fully loaded and try again."
        ));
    }

    Ok(format!(
        "Placeholder overlay injected into Minecraft {TARGET_MINECRAFT_VERSION} ({TARGET_LOADER}) \u{2022} PID {}. Press Right Alt while Minecraft is focused to open it.",
        window.pid
    ))
}

fn ensure_config(path: &Path) -> Result<(), String> {
    if !path.exists() {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)
                .map_err(|e| format!("Could not create {}: {e}", parent.display()))?;
        }
        fs::write(path, DEFAULT_CONFIG)
            .map_err(|e| format!("Could not write {}: {e}", path.display()))?;
    }
    Ok(())
}

fn write_if_changed(path: &Path, bytes: &[u8]) -> Result<(), String> {
    if let Ok(meta) = fs::metadata(path) {
        if meta.len() == bytes.len() as u64 {
            return Ok(());
        }
    }
    fs::write(path, bytes).map_err(|e| format!("Could not write {}: {e}", path.display()))
}

fn tail(text: &str, max_chars: usize) -> String {
    let chars: Vec<char> = text.chars().collect();
    if chars.len() <= max_chars {
        return text.to_owned();
    }
    chars[chars.len() - max_chars..].iter().collect()
}

pub(crate) fn json_escape(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 8);
    for ch in value.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}
