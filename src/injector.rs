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

/// Marker file the injected agent creates while it is attached. Its presence
/// is how the launcher detects that the window is already injected.
pub fn attach_marker_path(pid: u32) -> Result<PathBuf, String> {
    Ok(AppDirs::resolve()?
        .session_dir()
        .join(format!("attached-{pid}.json")))
}

/// Request file written by the launcher so the agent unloads its overlay.
pub fn detach_request_path(pid: u32) -> Result<PathBuf, String> {
    Ok(AppDirs::resolve()?
        .session_dir()
        .join(format!("detach-{pid}.flag")))
}

/// True when the agent attached to `pid` has written its marker file.
pub fn is_attached(pid: u32) -> bool {
    let Ok(path) = attach_marker_path(pid) else {
        return false;
    };
    let Ok(text) = fs::read_to_string(&path) else {
        return false;
    };
    text.contains(&format!("\"pid\": {pid}")) || text.contains(&format!("\"pid\":{pid}"))
}

/// Ask the overlay loaded into `window` to unload itself. Minecraft keeps
/// running; only the placeholder overlay window and its poll thread stop.
pub fn detach_placeholder(window: &MinecraftWindow) -> Result<String, String> {
    if !is_attached(window.pid) {
        return Err(
            "The Placeholder overlay is not currently injected into this window.".to_owned(),
        );
    }

    let dirs = AppDirs::resolve()?;
    let session_dir = dirs.session_dir();
    fs::create_dir_all(&session_dir)
        .map_err(|e| format!("Could not create {}: {e}", session_dir.display()))?;

    let request = detach_request_path(window.pid)?;
    fs::write(&request, format!("detach {}\n", window.pid))
        .map_err(|e| format!("Could not write {}: {e}", request.display()))?;

    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(4);
    while std::time::Instant::now() < deadline {
        if !is_attached(window.pid) {
            let _ = fs::remove_file(&request);
            return Ok(format!(
                "Detached the Placeholder overlay from PID {}. Minecraft keeps running.",
                window.pid
            ));
        }
        std::thread::sleep(std::time::Duration::from_millis(50));
    }

    Err(format!(
        "Detach was requested, but the overlay did not respond within 4 seconds. It will detach as soon as the game processes the request. See {} if the issue persists.",
        session_dir.join("agent.log").display()
    ))
}

/// Inject the placeholder overlay into a running Minecraft: Java Edition
/// window. Returns a user-facing success message on success.
pub fn inject_placeholder(window: &MinecraftWindow) -> Result<String, String> {
    if window.edition != Edition::Java {
        return Err(format!(
            "Zordyx Placeholder targets Minecraft {TARGET_MINECRAFT_VERSION} ({TARGET_LOADER}) only. Select a javaw.exe / java.exe window for that version."
        ));
    }

    // OneClient puts its own version in the window title, so the parsed
    // version can be the client version instead of the game version.
    // Accept its Java window without the version check.
    if !window.is_oneclient() {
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
    }

    if is_attached(window.pid) {
        return Err(format!(
            "The Placeholder overlay is already injected into this window (PID {}). Use Detach to unload it first.",
            window.pid
        ));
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
    let marker_path = attach_marker_path(window.pid)?;
    let detach_path = detach_request_path(window.pid)?;
    let _ = fs::remove_file(&marker_path);
    let _ = fs::remove_file(&detach_path);
    let session_json = format!(
        "{{\n  \"minecraftVersion\": \"{}\",\n  \"loader\": \"{}\",\n  \"username\": \"{}\",\n  \"uid\": \"{}\",\n  \"skinPath\": \"{}\",\n  \"configPath\": \"{}\",\n  \"logPath\": \"{}\",\n  \"attachMarkerPath\": \"{}\",\n  \"detachRequestPath\": \"{}\"\n}}\n",
        json_escape(TARGET_MINECRAFT_VERSION),
        json_escape(TARGET_LOADER),
        json_escape(&username),
        json_escape(&username),
        json_escape(&skin_path.to_string_lossy()),
        json_escape(&config_path.to_string_lossy()),
        json_escape(&session_dir.join("agent.log").to_string_lossy()),
        json_escape(&marker_path.to_string_lossy()),
        json_escape(&detach_path.to_string_lossy()),
    );
    fs::write(&session_path, session_json)
        .map_err(|e| format!("Could not write {}: {e}", session_path.display()))?;

    // Track log length so we can surface the new root cause if attach fails.
    let agent_log_path = session_dir.join("agent.log");
    let log_offset = fs::metadata(&agent_log_path).map(|m| m.len()).unwrap_or(0);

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
        if let Some(reason) = read_agent_failure(&agent_log_path, log_offset) {
            return Err(format!(
                "Attach failed: {reason}. See {} for details.",
                agent_log_path.display()
            ));
        }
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

    // The agent writes its attach marker before agentmain returns; wait
    // briefly so the launcher's "already injected" state is accurate.
    let mut attached = is_attached(window.pid);
    for _ in 0..40 {
        if attached {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(50));
        attached = is_attached(window.pid);
    }
    if !attached {
        return Err(format!(
            "Attach finished, but the overlay did not report in. See {} for details.",
            session_dir.join("agent.log").display()
        ));
    }

    Ok(format!(
        "Placeholder overlay injected into Minecraft {TARGET_MINECRAFT_VERSION} ({TARGET_LOADER}) \u{2022} PID {}. Press Right Alt while Minecraft is focused; Detach unloads it without closing the game.",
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
    // Compare the full contents, not only the length: a rebuilt agent jar can
    // have the same size as the previous one and still contain new code.
    if let Ok(existing) = fs::read(path) {
        if existing == bytes {
            return Ok(());
        }
    }
    fs::write(path, bytes).map_err(|e| format!("Could not write {}: {e}", path.display()))
}

fn read_agent_failure(path: &Path, offset: u64) -> Option<String> {
    let bytes = fs::read(path).ok()?;
    let slice = if (offset as usize) < bytes.len() {
        &bytes[offset as usize..]
    } else {
        return None;
    };
    let text = String::from_utf8_lossy(slice);
    let marker = "Agent start failed: ";
    let idx = text.rfind(marker)?;
    let line = text[idx + marker.len()..].lines().next()?.trim();
    if line.is_empty() {
        None
    } else {
        Some(tail(line, 240))
    }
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
