//! Minimal, dependency-free helpers for reading the active Minecraft account
//! and downloading that player's skin from Mojang's public profile endpoint.

use std::fs;
use std::os::windows::process::CommandExt;
use std::path::Path;
use std::process::{Command, Stdio};

const CREATE_NO_WINDOW: u32 = 0x0800_0000;

#[derive(Clone, Debug)]
pub struct Account {
    pub name: String,
    /// Undashed profile UUID.
    pub id: String,
    /// "Premium / Online" for authenticated accounts, "Cracked / Offline" otherwise.
    pub account_type: String,
}

const PREMIUM_ONLINE: &str = "Premium / Online";
const CRACKED_OFFLINE: &str = "Cracked / Offline";

/// Resolve the active account from the launchers installed on this PC.
/// OneClient (Polyfrost) is checked first, then the official Minecraft Launcher.
pub fn active_account() -> Option<Account> {
    oneclient_account().or_else(official_account)
}

fn appdata_dir() -> Option<std::path::PathBuf> {
    std::env::var_os("APPDATA").map(std::path::PathBuf::from)
}

/// Reads `%APPDATA%\Polyfrost\OneClient\auth.json`.
fn oneclient_account() -> Option<Account> {
    let appdata = appdata_dir()?;
    let path = appdata
        .join("Polyfrost")
        .join("OneClient")
        .join("auth.json");
    let text = fs::read_to_string(path).ok()?;
    let root = parse_json(&text).ok()?;
    let users = root.get("users")?.as_object()?;
    let default_id = root
        .get("default_user")
        .and_then(Json::as_str)
        .unwrap_or("");

    let mut fallback = None;
    for (key, user) in users {
        if user.get("signed_out").and_then(Json::as_bool) == Some(true) {
            continue;
        }
        let Some(name) = user.get("username").and_then(Json::as_str) else {
            continue;
        };
        let name = name.trim().to_owned();
        if name.is_empty() {
            continue;
        }
        let raw_id = user.get("id").and_then(Json::as_str).unwrap_or("");
        let id = (if raw_id.trim().is_empty() {
            key.as_str()
        } else {
            raw_id
        })
        .replace('-', "");
        let kind = user
            .get("kind")
            .and_then(Json::as_str)
            .unwrap_or("")
            .trim();
        let has_token = user
            .get("access_token")
            .and_then(Json::as_str)
            .map(|token| !token.trim().is_empty())
            .unwrap_or(false);
        let offline = kind.eq_ignore_ascii_case("offline")
            || kind.eq_ignore_ascii_case("legacy")
            || kind.eq_ignore_ascii_case("cracked");
        let account_type = if offline || (kind.is_empty() && !has_token) {
            CRACKED_OFFLINE
        } else {
            PREMIUM_ONLINE
        };
        let found = Account {
            name,
            id,
            account_type: account_type.to_owned(),
        };
        if key.as_str() == default_id {
            return Some(found);
        }
        if fallback.is_none() {
            fallback = Some(found);
        }
    }
    fallback
}

/// Reads the official Minecraft Launcher's `launcher_accounts.json`.
fn official_account() -> Option<Account> {
    let appdata = appdata_dir()?;
    let path = appdata
        .join(".minecraft")
        .join("launcher_accounts.json");
    let text = fs::read_to_string(path).ok()?;
    let root = parse_json(&text).ok()?;

    let accounts = root.get("accounts")?.as_object()?;
    let active_id = root
        .get("activeAccountLocalId")
        .and_then(Json::as_str)
        .unwrap_or("");

    let mut fallback = None;
    for (key, account) in accounts {
        let Some(profile) = account.get("minecraftProfile") else {
            continue;
        };
        let Some(name) = profile.get("name").and_then(Json::as_str) else {
            continue;
        };
        let name = name.trim().to_owned();
        if name.is_empty() {
            continue;
        }
        let id = profile
            .get("id")
            .and_then(Json::as_str)
            .unwrap_or("")
            .replace('-', "");
        let raw_type = account
            .get("type")
            .and_then(Json::as_str)
            .unwrap_or("")
            .trim();
        let has_token = account
            .get("accessToken")
            .and_then(Json::as_str)
            .map(|token| !token.trim().is_empty())
            .unwrap_or(false);
        let offline = raw_type.eq_ignore_ascii_case("offline")
            || raw_type.eq_ignore_ascii_case("legacy")
            || raw_type.eq_ignore_ascii_case("cracked");
        let account_type = if offline {
            CRACKED_OFFLINE
        } else if has_token || !raw_type.is_empty() {
            PREMIUM_ONLINE
        } else {
            CRACKED_OFFLINE
        };
        let found = Account {
            name,
            id,
            account_type: account_type.to_owned(),
        };
        if key.as_str() == active_id {
            return Some(found);
        }
        if fallback.is_none() {
            fallback = Some(found);
        }
    }
    fallback
}

/// Downloads the player's skin PNG. Mojang's session server is tried first;
/// name-based skin services are a fallback for cracked/offline accounts.
/// Returns `true` only when a valid PNG was written.
pub fn download_skin(uuid: &str, username: &str, out_path: &Path) -> bool {
    if let Some(bytes) = skin_from_session(uuid) {
        return write_skin(&bytes, out_path);
    }
    if let Some(bytes) = skin_from_name(username) {
        return write_skin(&bytes, out_path);
    }
    false
}

fn skin_from_session(uuid: &str) -> Option<Vec<u8>> {
    if uuid.is_empty() {
        return None;
    }
    let profile_url = format!(
        "https://sessionserver.mojang.com/session/minecraft/profile/{uuid}"
    );
    let body = curl_bytes(&["-fsSL", "--max-time", "8", &profile_url])?;
    let text = String::from_utf8(body).ok()?;
    let root = parse_json(&text).ok()?;

    let properties = root.get("properties").and_then(Json::as_array)?;
    let mut textures_b64: Option<&str> = None;
    for property in properties {
        if property.get("name").and_then(Json::as_str) == Some("textures") {
            textures_b64 = property.get("value").and_then(Json::as_str);
            if textures_b64.is_some() {
                break;
            }
        }
    }
    let textures_b64 = textures_b64?;
    let decoded = base64_decode(textures_b64)?;
    let textures_json = String::from_utf8(decoded).ok()?;
    let textures_root = parse_json(&textures_json).ok()?;
    let skin_url = textures_root
        .get("textures")
        .and_then(|t| t.get("SKIN"))
        .and_then(|s| s.get("url"))
        .and_then(Json::as_str)?;
    let skin_url = if let Some(rest) = skin_url.strip_prefix("http://") {
        format!("https://{rest}")
    } else {
        skin_url.to_owned()
    };
    let bytes = curl_bytes(&["-fsSL", "--max-time", "10", &skin_url])?;
    if is_png(&bytes) {
        Some(bytes)
    } else {
        None
    }
}

fn skin_from_name(username: &str) -> Option<Vec<u8>> {
    let username = username.trim();
    if username.is_empty() {
        return None;
    }
    if !username
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_')
    {
        return None;
    }
    for base in ["https://minotar.net/skin/", "https://mc-heads.net/skin/"] {
        let url = format!("{base}{username}");
        if let Some(bytes) = curl_bytes(&["-fsSL", "--max-time", "6", &url]) {
            if is_png(&bytes) {
                return Some(bytes);
            }
        }
    }
    None
}

fn is_png(bytes: &[u8]) -> bool {
    const PNG_SIGNATURE: [u8; 8] = [0x89, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a];
    bytes.len() >= PNG_SIGNATURE.len() && bytes[..PNG_SIGNATURE.len()] == PNG_SIGNATURE[..]
}

fn write_skin(bytes: &[u8], out_path: &Path) -> bool {
    if let Some(parent) = out_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    fs::write(out_path, bytes).is_ok()
}

fn curl_bytes(args: &[&str]) -> Option<Vec<u8>> {
    let output = Command::new("curl.exe")
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .ok()?;
    if !output.status.success() {
        return None;
    }
    Some(output.stdout)
}

fn base64_decode(input: &str) -> Option<Vec<u8>> {
    let mut out = Vec::new();
    let mut buffer: u32 = 0;
    let mut bits: u32 = 0;
    for byte in input.bytes() {
        let value = match byte {
            b'A'..=b'Z' => byte - b'A',
            b'a'..=b'z' => byte - b'a' + 26,
            b'0'..=b'9' => byte - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            b'=' => break,
            b'\r' | b'\n' | b' ' | b'\t' => continue,
            _ => return None,
        };
        buffer = (buffer << 6) | value as u32;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((buffer >> bits) as u8);
            buffer &= (1u32 << bits) - 1;
        }
    }
    Some(out)
}

// ---------------------------------------------------------------------------
// Tiny JSON reader (enough for launcher_accounts.json and Mojang profiles)
// ---------------------------------------------------------------------------

#[derive(Clone, Debug)]
enum Json {
    Null,
    Bool(bool),
    Number(f64),
    Str(String),
    Array(Vec<Json>),
    Object(Vec<(String, Json)>),
}

impl Json {
    fn get(&self, key: &str) -> Option<&Json> {
        match self {
            Json::Object(entries) => entries
                .iter()
                .find(|(name, _)| name == key)
                .map(|(_, value)| value),
            _ => None,
        }
    }

    fn as_str(&self) -> Option<&str> {
        match self {
            Json::Str(value) => Some(value),
            _ => None,
        }
    }

    fn as_bool(&self) -> Option<bool> {
        match self {
            Json::Bool(value) => Some(*value),
            _ => None,
        }
    }

    fn as_array(&self) -> Option<&[Json]> {
        match self {
            Json::Array(values) => Some(values),
            _ => None,
        }
    }

    fn as_object(&self) -> Option<&[(String, Json)]> {
        match self {
            Json::Object(entries) => Some(entries),
            _ => None,
        }
    }
}

struct Parser<'a> {
    src: &'a str,
    bytes: &'a [u8],
    pos: usize,
}

fn parse_json(text: &str) -> Result<Json, String> {
    let text = text.strip_prefix('\u{feff}').unwrap_or(text);
    let mut parser = Parser {
        src: text,
        bytes: text.as_bytes(),
        pos: 0,
    };
    parser.skip_ws();
    let value = parser.parse_value()?;
    Ok(value)
}

impl<'a> Parser<'a> {
    fn skip_ws(&mut self) {
        while self.pos < self.bytes.len()
            && matches!(self.bytes[self.pos], b' ' | b'\t' | b'\r' | b'\n')
        {
            self.pos += 1;
        }
    }

    fn peek(&self) -> Option<u8> {
        self.bytes.get(self.pos).copied()
    }

    fn parse_value(&mut self) -> Result<Json, String> {
        self.skip_ws();
        match self.peek() {
            Some(b'{') => self.parse_object(),
            Some(b'[') => self.parse_array(),
            Some(b'"') => self.parse_string().map(Json::Str),
            Some(b't') => self.parse_literal("true", Json::Bool(true)),
            Some(b'f') => self.parse_literal("false", Json::Bool(false)),
            Some(b'n') => self.parse_literal("null", Json::Null),
            Some(b'-') | Some(b'0'..=b'9') => self.parse_number(),
            other => Err(format!("unexpected byte {:?} at {}", other, self.pos)),
        }
    }

    fn parse_literal(&mut self, literal: &str, value: Json) -> Result<Json, String> {
        if self.src[self.pos..].starts_with(literal) {
            self.pos += literal.len();
            Ok(value)
        } else {
            Err(format!("bad literal at {}", self.pos))
        }
    }

    fn parse_number(&mut self) -> Result<Json, String> {
        let start = self.pos;
        while let Some(b) = self.peek() {
            if b.is_ascii_digit() || matches!(b, b'-' | b'+' | b'.' | b'e' | b'E') {
                self.pos += 1;
            } else {
                break;
            }
        }
        self.src[start..self.pos]
            .parse::<f64>()
            .map(Json::Number)
            .map_err(|_| format!("bad number at {start}"))
    }

    fn parse_string(&mut self) -> Result<String, String> {
        if self.peek() != Some(b'"') {
            return Err(format!("expected string at {}", self.pos));
        }
        self.pos += 1;
        let mut out = String::new();
        while self.pos < self.bytes.len() {
            let b = self.bytes[self.pos];
            match b {
                b'"' => {
                    self.pos += 1;
                    return Ok(out);
                }
                b'\\' => {
                    self.pos += 1;
                    let Some(esc) = self.peek() else {
                        return Err("unfinished escape".to_owned());
                    };
                    self.pos += 1;
                    match esc {
                        b'"' => out.push('"'),
                        b'\\' => out.push('\\'),
                        b'/' => out.push('/'),
                        b'b' => out.push('\u{0008}'),
                        b'f' => out.push('\u{000c}'),
                        b'n' => out.push('\n'),
                        b'r' => out.push('\r'),
                        b't' => out.push('\t'),
                        b'u' => {
                            let hex = self
                                .bytes
                                .get(self.pos..self.pos + 4)
                                .ok_or_else(|| "short unicode escape".to_owned())?;
                            let hex = std::str::from_utf8(hex)
                                .map_err(|_| "bad unicode escape".to_owned())?;
                            let code = u32::from_str_radix(hex, 16)
                                .map_err(|_| "bad unicode escape".to_owned())?;
                            self.pos += 4;
                            out.push(char::from_u32(code).unwrap_or('\u{fffd}'));
                        }
                        other => out.push(other as char),
                    }
                }
                b if b < 0x80 => {
                    out.push(b as char);
                    self.pos += 1;
                }
                _ => {
                    let ch = self.src[self.pos..]
                        .chars()
                        .next()
                        .ok_or_else(|| "bad utf-8".to_owned())?;
                    out.push(ch);
                    self.pos += ch.len_utf8();
                }
            }
        }
        Err("unterminated string".to_owned())
    }

    fn parse_array(&mut self) -> Result<Json, String> {
        self.pos += 1; // [
        let mut items = Vec::new();
        loop {
            self.skip_ws();
            match self.peek() {
                Some(b']') => {
                    self.pos += 1;
                    return Ok(Json::Array(items));
                }
                Some(b',') => {
                    self.pos += 1;
                }
                Some(_) => items.push(self.parse_value()?),
                None => return Err("unterminated array".to_owned()),
            }
        }
    }

    fn parse_object(&mut self) -> Result<Json, String> {
        self.pos += 1; // {
        let mut entries = Vec::new();
        loop {
            self.skip_ws();
            match self.peek() {
                Some(b'}') => {
                    self.pos += 1;
                    return Ok(Json::Object(entries));
                }
                Some(b',') => {
                    self.pos += 1;
                }
                Some(b'"') => {
                    let key = self.parse_string()?;
                    self.skip_ws();
                    if self.peek() != Some(b':') {
                        return Err(format!("expected ':' at {}", self.pos));
                    }
                    self.pos += 1;
                    let value = self.parse_value()?;
                    entries.push((key, value));
                }
                Some(other) => {
                    return Err(format!("unexpected byte {other} in object at {}", self.pos))
                }
                None => return Err("unterminated object".to_owned()),
            }
        }
    }
}
