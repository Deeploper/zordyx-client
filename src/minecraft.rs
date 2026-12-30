//! Real detection of open Minecraft windows using the Win32 API.
//!
//! A window is reported only when its visible top-level title looks like a
//! Minecraft game window AND (when the process can be queried) the owning
//! process is the Java runtime or the Bedrock `Minecraft.Windows.exe`.
//! Launcher, Dungeons and Legends windows are deliberately ignored.

use std::ffi::OsString;
use std::os::windows::ffi::OsStringExt;
use std::path::Path;

use windows_sys::Win32::Foundation::{CloseHandle, BOOL, HWND, LPARAM};
use windows_sys::Win32::System::Threading::{
    OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{
    EnumWindows, GetWindowTextLengthW, GetWindowTextW, GetWindowThreadProcessId, IsWindowVisible,
};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Edition {
    Java,
    Bedrock,
    Unknown,
}

impl Edition {
    pub fn label(self) -> &'static str {
        match self {
            Edition::Java => "Java Edition",
            Edition::Bedrock => "Bedrock Edition",
            Edition::Unknown => "Minecraft",
        }
    }
}

#[derive(Clone, Debug)]
pub struct MinecraftWindow {
    /// Raw HWND value, used as the stable identity of a window.
    pub hwnd: isize,
    pub pid: u32,
    /// Full, original window title.
    pub title: String,
    /// Version parsed from the title, e.g. `1.21.11`.
    pub version: Option<String>,
    /// Executable file name, e.g. `javaw.exe`, when it could be queried.
    pub process: Option<String>,
    pub edition: Edition,
}

impl MinecraftWindow {
    /// Heading shown in the UI, e.g. `Minecraft 1.21.11`.
    pub fn heading(&self) -> String {
        match &self.version {
            Some(version) => format!("Minecraft {version}"),
            None => "Minecraft".to_owned(),
        }
    }

    /// True when the window belongs to the OneClient third-party client.
    pub fn is_oneclient(&self) -> bool {
        self.title
            .trim()
            .to_ascii_lowercase()
            .starts_with("oneclient")
    }

    /// Short process + PID description for the card footer.
    pub fn process_line(&self) -> String {
        let process = self.process.as_deref().unwrap_or("process unavailable");
        format!("{}  \u{2022}  PID {}", process, self.pid)
    }
}

/// Enumerate all visible top-level windows and return the Minecraft ones,
/// newest/highest version first.
pub fn detect_minecraft_windows() -> Vec<MinecraftWindow> {
    let mut hwnds: Vec<HWND> = Vec::new();
    unsafe {
        EnumWindows(
            Some(enum_windows_proc),
            &mut hwnds as *mut Vec<HWND> as LPARAM,
        );
    }

    let mut found = Vec::new();
    for hwnd in hwnds {
        if let Some(window) = inspect_window(hwnd) {
            found.push(window);
        }
    }

    // Highest version first; unknown versions last, then alphabetical.
    found.sort_by(|a, b| {
        version_key(b.version.as_deref())
            .cmp(&version_key(a.version.as_deref()))
            .then_with(|| a.title.to_lowercase().cmp(&b.title.to_lowercase()))
    });
    found
}

unsafe extern "system" fn enum_windows_proc(hwnd: HWND, lparam: LPARAM) -> BOOL {
    let hwnds = &mut *(lparam as *mut Vec<HWND>);
    hwnds.push(hwnd);
    1
}

fn inspect_window(hwnd: HWND) -> Option<MinecraftWindow> {
    unsafe {
        if IsWindowVisible(hwnd) == 0 {
            return None;
        }

        let title_len = GetWindowTextLengthW(hwnd);
        if title_len <= 0 {
            return None;
        }

        let mut buffer = vec![0u16; title_len as usize + 1];
        let copied = GetWindowTextW(hwnd, buffer.as_mut_ptr(), buffer.len() as i32);
        if copied <= 0 {
            return None;
        }
        buffer.truncate(copied as usize);
        let title = String::from_utf16_lossy(&buffer);

        // Cheap title pre-filter so we do not open a process for every window.
        // Some clients (such as OneClient) replace the Minecraft title with
        // their own name, so accept those prefixes too.
        let title_lower = title.trim().to_ascii_lowercase();
        if !title_lower.starts_with("minecraft") && !title_lower.starts_with("oneclient") {
            return None;
        }

        let mut pid: u32 = 0;
        GetWindowThreadProcessId(hwnd, &mut pid);
        if pid == 0 {
            return None;
        }

        let process = process_image_path(pid)
            .and_then(|path| {
                Path::new(&path)
                    .file_name()
                    .map(|name| name.to_string_lossy().into_owned())
            });

        let classification = classify_window(&title, process.as_deref())?;

        Some(MinecraftWindow {
            hwnd: hwnd as isize,
            pid,
            title,
            version: classification.version,
            process,
            edition: classification.edition,
        })
    }
}

struct Classification {
    version: Option<String>,
    edition: Edition,
}

/// Decide whether a window title + process name belongs to a running
/// Minecraft game window, and extract its version/edition.
///
/// `process` is `None` when the process could not be queried (for example an
/// elevated game); in that case the title alone is used, which is still
/// strict enough to reject browsers, launchers and other applications.
fn classify_window(title: &str, process: Option<&str>) -> Option<Classification> {
    let lower = title.trim().to_ascii_lowercase();
    if !lower.starts_with("minecraft") && !lower.starts_with("oneclient") {
        return None;
    }
    if lower.contains("launcher") || lower.contains("dungeons") || lower.contains("legends") {
        return None;
    }

    // Without a process name we only trust titles that follow the exact shape
    // of a Minecraft game title: `Minecraft`, `Minecraft <version>...`, or
    // `Minecraft* <version>...`. This rejects things like a browser tab called
    // "Minecraft Wiki - Chrome".
    if process.is_none() && !is_strict_game_title(title) {
        return None;
    }

    let process_lower = process.map(|p| p.to_ascii_lowercase());
    let is_java = matches!(process_lower.as_deref(), Some("javaw.exe" | "java.exe"));
    let is_bedrock = matches!(process_lower.as_deref(), Some("minecraft.windows.exe"));

    // If we know the process and it is not a Minecraft runtime, reject it
    // (this filters out launchers, browsers and chat apps).
    if process.is_some() && !is_java && !is_bedrock {
        return None;
    }

    let edition = if is_bedrock {
        Edition::Bedrock
    } else if is_java {
        Edition::Java
    } else {
        Edition::Unknown
    };

    Some(Classification {
        version: extract_version(title),
        edition,
    })
}

/// Title-only fallback used when the owning process cannot be queried.
///
/// Accepts only `Minecraft`, `Minecraft*` or `Minecraft[ *] <version>` followed
/// by the end of the title, a prerelease suffix like `-pre1`, or a ` - ...`
/// session description.
fn is_strict_game_title(title: &str) -> bool {
    let lower = title.trim().to_ascii_lowercase();
    let Some(rest) = lower
        .strip_prefix("minecraft")
        .or_else(|| lower.strip_prefix("oneclient"))
    else {
        return false;
    };
    if rest.is_empty() {
        return true;
    }
    let mut chars = rest.chars();
    let first = chars.next().unwrap();
    if first == '*' {
        let after = rest[1..].trim_start();
        return after.is_empty() || is_version_prefixed_title(after);
    }
    if first.is_ascii_whitespace() {
        return is_version_prefixed_title(rest.trim_start());
    }
    false
}

fn is_version_prefixed_title(rest: &str) -> bool {
    let token: String = rest
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == '.')
        .collect();
    if !is_version_token(&token) {
        return false;
    }
    let tail = &rest[token.len()..];
    tail.is_empty() || tail.starts_with(" -") || tail.starts_with('-')
}

/// Parse a version such as `1.21.11` or `1.26.2` from a Minecraft title.
///
/// Supported shapes:
/// - `Minecraft 1.21.11`
/// - `Minecraft* 1.21.11 - Singleplayer`
/// - `Minecraft 1.26.2 - Multiplayer (3rd-party Server)`
/// - `Minecraft 1.21.11 - Singleplayer` (with a trailing `-pre1`-style suffix
///   the numeric `x.y.z` prefix is returned)
fn extract_version(title: &str) -> Option<String> {
    let trimmed = title.trim();
    // Compare bytes so a title starting with a multi-byte character can never
    // panic on a non-char-boundary slice.
    let is_minecraft = trimmed.len() >= "minecraft".len()
        && trimmed.as_bytes()[.."minecraft".len()].eq_ignore_ascii_case(b"minecraft");
    let is_oneclient = trimmed.len() >= "oneclient".len()
        && trimmed.as_bytes()[.."oneclient".len()].eq_ignore_ascii_case(b"oneclient");
    if !is_minecraft && !is_oneclient {
        return None;
    }

    let prefix_len = if is_minecraft {
        "minecraft".len()
    } else {
        "oneclient".len()
    };
    let mut rest = trimmed[prefix_len..].trim_start();
    // Modded / in-game titles are often `Minecraft* 1.21.11`.
    if let Some(after_star) = rest.strip_prefix('*') {
        rest = after_star.trim_start();
    }

    let version: String = rest
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == '.')
        .collect();

    if is_version_token(&version) {
        return Some(version);
    }

    // OneClient can put its own name and version before the game version, for
    // example `OneClient v2.0 | Minecraft 1.21.11`. Prefer the version that
    // follows "Minecraft", then fall back to any x.y.z token in the title.
    if is_oneclient {
        return scan_version(trimmed);
    }

    None
}

fn scan_version(title: &str) -> Option<String> {
    let lower = title.to_ascii_lowercase();
    if let Some(index) = lower.find("minecraft") {
        let after = title[index + "minecraft".len()..].trim_start();
        let after = after.strip_prefix('*').unwrap_or(after).trim_start();
        let token: String = after
            .chars()
            .take_while(|c| c.is_ascii_digit() || *c == '.')
            .collect();
        if is_version_token(&token) {
            return Some(token);
        }
    }

    let mut fallback: Option<String> = None;
    for token in title.split(|c: char| !(c.is_ascii_digit() || c == '.')) {
        if is_version_token(token) {
            if token.matches('.').count() >= 2 {
                return Some(token.to_owned());
            }
            if fallback.is_none() {
                fallback = Some(token.to_owned());
            }
        }
    }
    fallback
}

fn is_version_token(value: &str) -> bool {
    if !value.contains('.') {
        return false;
    }
    let mut segments = 0usize;
    for segment in value.split('.') {
        if segment.is_empty() || !segment.chars().all(|c| c.is_ascii_digit()) {
            return false;
        }
        segments += 1;
    }
    segments >= 2
}

fn version_key(version: Option<&str>) -> Vec<u64> {
    version
        .map(|value| {
            value
                .split('.')
                .filter_map(|part| part.parse::<u64>().ok())
                .collect()
        })
        .unwrap_or_default()
}

#[cfg(windows)]
fn process_image_path(pid: u32) -> Option<String> {
    unsafe {
        let handle = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if handle.is_null() {
            return None;
        }

        // 32K UTF-16 code units covers the maximum extended path length.
        let mut buffer = vec![0u16; 32 * 1024];
        let mut len = buffer.len() as u32;
        let ok = QueryFullProcessImageNameW(handle, PROCESS_NAME_WIN32, buffer.as_mut_ptr(), &mut len);
        CloseHandle(handle);

        if ok == 0 || len == 0 {
            return None;
        }
        buffer.truncate(len as usize);
        Some(OsString::from_wide(&buffer).to_string_lossy().into_owned())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_common_java_titles() {
        assert_eq!(
            extract_version("Minecraft 1.21.11 - Singleplayer").as_deref(),
            Some("1.21.11")
        );
        assert_eq!(
            extract_version("Minecraft 1.26.2 - Multiplayer (3rd-party Server)").as_deref(),
            Some("1.26.2")
        );
        assert_eq!(
            extract_version("Minecraft* 1.21.11").as_deref(),
            Some("1.21.11")
        );
        assert_eq!(
            extract_version("Minecraft 1.21.11-pre1 - Singleplayer").as_deref(),
            Some("1.21.11")
        );
        assert_eq!(
            extract_version("OneClient 1.21.11 - Singleplayer").as_deref(),
            Some("1.21.11")
        );
        assert_eq!(
            extract_version("OneClient v2.0 | Minecraft 1.21.11").as_deref(),
            Some("1.21.11")
        );
        assert_eq!(
            extract_version("OneClient - Singleplayer (1.21.11)").as_deref(),
            Some("1.21.11")
        );
        assert_eq!(extract_version("Minecraft").as_deref(), None);
        assert_eq!(extract_version("Minecraft Launcher 3.20.10"), None);
        // Must not panic when a non-ASCII title is shorter than or straddles the prefix.
        assert_eq!(extract_version("★ Minecraft 1.21.11"), None);
        assert_eq!(extract_version("é"), None);
    }

    #[test]
    fn accepts_java_and_bedrock_windows() {
        let java = classify_window("Minecraft 1.21.11 - Singleplayer", Some("javaw.exe")).unwrap();
        assert_eq!(java.version.as_deref(), Some("1.21.11"));
        assert_eq!(java.edition, Edition::Java);

        let java_alt = classify_window("Minecraft* 1.26.2", Some("JAVA.EXE")).unwrap();
        assert_eq!(java_alt.version.as_deref(), Some("1.26.2"));
        assert_eq!(java_alt.edition, Edition::Java);

        let bedrock = classify_window("Minecraft", Some("Minecraft.Windows.exe")).unwrap();
        assert_eq!(bedrock.version, None);
        assert_eq!(bedrock.edition, Edition::Bedrock);

        let oneclient = classify_window("OneClient 1.21.11 - Singleplayer", Some("javaw.exe")).unwrap();
        assert_eq!(oneclient.version.as_deref(), Some("1.21.11"));
        assert_eq!(oneclient.edition, Edition::Java);
    }

    #[test]
    fn rejects_non_game_windows() {
        // Launchers and other Minecraft titles.
        assert!(classify_window("Minecraft Launcher 3.20.10", Some("MinecraftLauncher.exe")).is_none());
        assert!(classify_window("Minecraft Dungeons", Some("Dungeons.exe")).is_none());
        // Browsers, chat clients and similar windows that mention Minecraft.
        assert!(classify_window("Minecraft Wiki - Google Chrome", Some("chrome.exe")).is_none());
        assert!(classify_window("Minecraft - Discord", Some("Discord.exe")).is_none());
        // Java process that is not showing a Minecraft game window.
        assert!(classify_window("Some other Java app", Some("javaw.exe")).is_none());
        // Launcher title even if a Java process somehow owns it.
        assert!(classify_window("Minecraft Launcher 3.20.10", Some("javaw.exe")).is_none());
    }

    #[test]
    fn falls_back_to_strict_title_when_process_is_unavailable() {
        let window = classify_window("Minecraft 1.21.11 - Singleplayer", None).unwrap();
        assert_eq!(window.version.as_deref(), Some("1.21.11"));
        assert_eq!(window.edition, Edition::Unknown);
        assert!(classify_window("Minecraft Wiki - Chrome", None).is_none());
    }

    #[test]
    fn sorts_versions_numerically() {
        let mut versions = vec![
            Some("1.8.9".to_owned()),
            Some("1.21.11".to_owned()),
            Some("1.26.2".to_owned()),
            None,
        ];
        versions.sort_by(|a, b| version_key(b.as_deref()).cmp(&version_key(a.as_deref())));
        assert_eq!(
            versions,
            vec![
                Some("1.26.2".to_owned()),
                Some("1.21.11".to_owned()),
                Some("1.8.9".to_owned()),
                None
            ]
        );
    }
}
