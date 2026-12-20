//! Skins, ported from the Java launcher's `SkinService` and `SkinChanger`:
//! - any player's skin from Mojang's public profile services (sessionserver.mojang.com, a name resolved via
//!   api.mojang.com), the PNG only from textures.minecraft.net, cached for a day in `cache/skins`; no token involved;
//! - the default skin (Steve / Alex) from an installed Minecraft client jar;
//! - changing the signed-in account's skin and cape through api.minecraftservices.com (the endpoints the official
//!   launcher uses); the access token only goes to that host in the Authorization header, never into a log;
//! - the local skin library (`skins/library`: PNG files plus `library.json`, as the Java launcher writes it).

use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::Duration;

use base64::Engine;
use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::i18n::t;

const TEXTURE_HOST: &str = "textures.minecraft.net";
const MAX_SKIN_BYTES: usize = 1 << 20;
const PNG_SIGNATURE: &[u8] = b"\x89PNG\r\n\x1a\n";
/// Mojang accepts 64x64 (and old 64x32) PNGs up to 24 KB.
pub const MAX_UPLOAD: usize = 24 * 1024;
const CACHE: Duration = Duration::from_secs(24 * 3600);
const API: &str = "https://api.minecraftservices.com/minecraft/profile";

// ------------------------------------------------------------------------------------------------ public profiles

#[derive(Deserialize)]
struct SessionProfile {
    #[serde(default)]
    name: String,
    properties: Vec<Property>,
}

#[derive(Deserialize)]
struct Property {
    name: String,
    value: String,
}

#[derive(Deserialize)]
struct Textures {
    textures: TextureSet,
}

#[derive(Deserialize)]
#[serde(rename_all = "UPPERCASE")]
struct TextureSet {
    skin: Option<SkinTexture>,
}

#[derive(Deserialize)]
struct SkinTexture {
    url: String,
    #[serde(default)]
    metadata: Option<SkinMeta>,
}

#[derive(Deserialize)]
struct SkinMeta {
    #[serde(default)]
    model: String,
}

/// Name, skin URL (only https on the official texture host) and model of a session server profile.
fn parse_profile(profile: &str) -> Option<(String, Option<reqwest::Url>, bool)> {
    let p: SessionProfile = serde_json::from_str(profile).ok()?;
    let Some(prop) = p.properties.iter().find(|p| p.name == "textures") else { return Some((p.name, None, false)) };
    let decoded = base64::engine::general_purpose::STANDARD.decode(&prop.value).ok()?;
    let tex: Textures = serde_json::from_slice(&decoded).ok()?;
    let Some(skin) = tex.textures.skin else { return Some((p.name, None, false)) };
    let slim = skin.metadata.is_some_and(|m| m.model == "slim");
    let url = reqwest::Url::parse(&skin.url.replacen("http://", "https://", 1)).ok()?;
    let url = (url.scheme() == "https" && url.host_str() == Some(TEXTURE_HOST)).then_some(url);
    Some((p.name, url, slim))
}

/// The skin URL from a session server profile, only on the allowed texture host (https).
fn skin_url(profile: &str) -> Option<reqwest::Url> {
    parse_profile(profile)?.1
}

fn clean_uuid(uuid: &str) -> Option<String> {
    let id = uuid.replace('-', "").to_lowercase();
    (id.len() == 32 && id.bytes().all(|b| b.is_ascii_hexdigit())).then_some(id)
}

async fn texture(http: &reqwest::Client, url: reqwest::Url) -> Option<Vec<u8>> {
    let resp = http.get(url).send().await.ok().filter(|r| r.status().is_success())?;
    if resp.url().host_str() != Some(TEXTURE_HOST) {
        return None;
    }
    let bytes = resp.bytes().await.ok()?;
    (bytes.len() <= MAX_SKIN_BYTES && bytes.starts_with(PNG_SIGNATURE)).then(|| bytes.to_vec())
}

/// The player's skin as a `data:image/png` URL, None when it is not available (offline, no skin, other host).
pub async fn skin_data_url(http: &reqwest::Client, uuid: &str) -> Option<String> {
    let uuid = clean_uuid(uuid)?;
    let profile = http
        .get(format!("https://sessionserver.mojang.com/session/minecraft/profile/{uuid}"))
        .send()
        .await
        .ok()
        .filter(|r| r.status().is_success())?
        .text()
        .await
        .ok()?;
    let png = texture(http, skin_url(&profile)?).await?;
    Some(png_url(&png))
}

pub fn png_url(png: &[u8]) -> String {
    format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(png))
}

/// A player's skin for the 3D preview.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayerSkin {
    pub uuid: String,
    pub name: String,
    /// data URL; None = the player has no skin (Steve/Alex as Mojang assigns it)
    pub png: Option<String>,
    pub slim: bool,
}

#[derive(Serialize, Deserialize)]
struct Cached {
    name: String,
    slim: bool,
}

/// A skin error for the UI (already a readable text).
#[derive(Debug)]
pub struct SkinError(pub String);

/// The skin of a profile UUID, cached for a day.
pub async fn by_uuid(http: &reqwest::Client, cache: &Path, uuid: &str) -> Result<PlayerSkin, SkinError> {
    let id = clean_uuid(uuid).ok_or_else(|| SkinError(t("skin.error.bad_uuid", &[])))?;
    let (png_file, meta_file) = (cache.join(format!("{id}.png")), cache.join(format!("{id}.json")));
    let fresh = std::fs::metadata(&png_file).and_then(|m| m.modified()).is_ok_and(|m| m.elapsed().is_ok_and(|e| e < CACHE));
    if fresh {
        if let (Ok(png), Some(c)) = (std::fs::read(&png_file), std::fs::read(&meta_file).ok().and_then(|b| serde_json::from_slice::<Cached>(&b).ok())) {
            return Ok(PlayerSkin { uuid: id, name: c.name, png: Some(png_url(&png)), slim: c.slim });
        }
    }
    let resp = http
        .get(format!("https://sessionserver.mojang.com/session/minecraft/profile/{id}"))
        .send()
        .await
        .map_err(|e| SkinError(t("skin.error.profile", &[&e.without_url().to_string()])))?;
    if !resp.status().is_success() {
        return Err(SkinError(t("skin.error.profile", &[&format!("HTTP {}", resp.status().as_u16())])));
    }
    let body = resp.text().await.map_err(|e| SkinError(t("skin.error.profile", &[&e.without_url().to_string()])))?;
    let (name, url, slim) = parse_profile(&body).ok_or_else(|| SkinError(t("skin.error.profile", &["JSON"])))?;
    let Some(url) = url else { return Ok(PlayerSkin { uuid: id, name, png: None, slim }) };
    let png = texture(http, url).await.ok_or_else(|| SkinError(t("skin.error.profile", &[TEXTURE_HOST])))?;
    let _ = std::fs::create_dir_all(cache);
    if crate::fsutil::write_atomically(&png_file, &png).is_ok() {
        let meta = serde_json::to_vec(&Cached { name: name.clone(), slim }).unwrap_or_default();
        let _ = crate::fsutil::write_atomically(&meta_file, &meta);
    }
    Ok(PlayerSkin { uuid: id, name, png: Some(png_url(&png)), slim })
}

/// The skin of a player name (resolved via api.mojang.com).
pub async fn by_name(http: &reqwest::Client, cache: &Path, name: &str) -> Result<PlayerSkin, SkinError> {
    static NAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[A-Za-z0-9_]{1,16}$").expect("valid regex"));
    let name = name.trim();
    if !NAME.is_match(name) {
        return Err(SkinError(t("skin.error.bad_name", &[])));
    }
    let resp = http
        .get(format!("https://api.mojang.com/users/profiles/minecraft/{name}"))
        .send()
        .await
        .map_err(|e| SkinError(t("skin.error.profile", &[&e.without_url().to_string()])))?;
    if matches!(resp.status().as_u16(), 204 | 404) {
        return Err(SkinError(t("skin.error.player_not_found", &[name])));
    }
    #[derive(Deserialize)]
    struct Id {
        id: String,
    }
    let id: Id = resp.json().await.map_err(|_| SkinError(t("skin.error.player_not_found", &[name])))?;
    by_uuid(http, cache, &id.id).await
}

/// Default skin (Steve / Alex) from an installed Minecraft client jar, if available.
pub fn default_skin(client_jar: &Path, slim: bool) -> Option<Vec<u8>> {
    let mut zip = zip::ZipArchive::new(std::fs::File::open(client_jar).ok()?).ok()?;
    let paths: &[&str] = if slim {
        &["assets/minecraft/textures/entity/player/slim/alex.png", "assets/minecraft/textures/entity/alex.png"]
    } else {
        &["assets/minecraft/textures/entity/player/wide/steve.png", "assets/minecraft/textures/entity/steve.png"]
    };
    for p in paths {
        if let Ok(mut e) = zip.by_name(p) {
            let mut buf = Vec::new();
            (&mut e).take(MAX_SKIN_BYTES as u64).read_to_end(&mut buf).ok()?;
            return Some(buf);
        }
    }
    None
}

// ------------------------------------------------------------------------------------------------ skin & cape changes

/// A skin or cape of the signed-in profile.
#[derive(Serialize, Clone, Debug)]
pub struct Texture {
    pub id: String,
    pub state: String,
    pub url: Option<String>,
    pub variant: Option<String>,
    pub alias: Option<String>,
}

#[derive(Serialize, Clone, Debug)]
pub struct Profile {
    pub name: String,
    pub skins: Vec<Texture>,
    pub capes: Vec<Texture>,
}

/// A skin PNG Minecraft accepts: PNG signature, 64x64 or 64x32 pixels (from the IHDR chunk), at most 24 KB.
pub fn check_skin(png: &[u8]) -> Result<(), SkinError> {
    if png.len() < 33 || png.len() > MAX_UPLOAD {
        return Err(SkinError(t("skin.error.size", &[])));
    }
    if !png.starts_with(PNG_SIGNATURE) {
        return Err(SkinError(t("skin.error.not_png", &[])));
    }
    let w = u32::from_be_bytes([png[16], png[17], png[18], png[19]]);
    let h = u32::from_be_bytes([png[20], png[21], png[22], png[23]]);
    if w != 64 || (h != 64 && h != 32) {
        return Err(SkinError(t("skin.error.dimensions", &[&w.to_string(), &h.to_string()])));
    }
    Ok(())
}

fn parse_changer_profile(json: &str) -> Result<Profile, SkinError> {
    let v: serde_json::Value = serde_json::from_str(json).map_err(|e| SkinError(t("skin.error.unexpected", &[&e.to_string()])))?;
    let list = |key: &str| -> Vec<Texture> {
        v.get(key)
            .and_then(|a| a.as_array())
            .map(|a| {
                a.iter()
                    .filter_map(|t| {
                        let s = |k: &str| t.get(k).and_then(|x| x.as_str()).map(str::to_string);
                        let url = s("url").map(|u| u.replacen("http://textures.minecraft.net/", "https://textures.minecraft.net/", 1));
                        let url = url.filter(|u| u.starts_with("https://textures.minecraft.net/"));
                        Some(Texture { id: s("id")?, state: s("state").unwrap_or_default(), url, variant: s("variant"), alias: s("alias") })
                    })
                    .collect()
            })
            .unwrap_or_default()
    };
    Ok(Profile { name: v.get("name").and_then(|n| n.as_str()).unwrap_or("").into(), skins: list("skins"), capes: list("capes") })
}

/// The Minecraft profile API with the access token; redirects are not followed (the token stays on that host).
pub struct Changer {
    http: reqwest::Client,
    api: String,
}

impl Default for Changer {
    fn default() -> Self {
        let http = reqwest::Client::builder()
            .user_agent(crate::net::user_agent())
            .connect_timeout(Duration::from_secs(15))
            .timeout(Duration::from_secs(30))
            .redirect(reqwest::redirect::Policy::none())
            .https_only(!cfg!(test))
            .build()
            .expect("HTTP client");
        Self { http, api: API.into() }
    }
}

impl Changer {
    async fn send(&self, req: reqwest::RequestBuilder, token: &str) -> Result<Profile, SkinError> {
        if token.trim().is_empty() {
            return Err(SkinError(t("account.signed_out", &[])));
        }
        let resp = req
            .bearer_auth(token)
            .header("Accept", "application/json")
            .send()
            .await
            .map_err(|e| SkinError(t("skin.error.unexpected", &[&e.without_url().to_string()])))?;
        let code = resp.status().as_u16();
        if code != 200 {
            log::warn!("Minecraft profile API: HTTP {code}");
            let key = match code {
                400 => "skin.error.400",
                401 | 403 => "skin.error.401",
                404 => "skin.error.404",
                429 => "skin.error.429",
                _ => return Err(SkinError(t("skin.error.http", &[&code.to_string()]))),
            };
            return Err(SkinError(t(key, &[])));
        }
        let body = resp.text().await.map_err(|e| SkinError(t("skin.error.unexpected", &[&e.without_url().to_string()])))?;
        parse_changer_profile(&body)
    }

    pub async fn profile(&self, token: &str) -> Result<Profile, SkinError> {
        self.send(self.http.get(&self.api), token).await
    }

    /// Uploads a skin PNG (multipart: model and file).
    pub async fn upload(&self, token: &str, png: Vec<u8>, slim: bool) -> Result<Profile, SkinError> {
        check_skin(&png)?;
        let file = reqwest::multipart::Part::bytes(png).file_name("skin.png").mime_str("image/png").map_err(|e| SkinError(e.to_string()))?;
        let form = reqwest::multipart::Form::new().text("variant", if slim { "slim" } else { "classic" }).part("file", file);
        self.send(self.http.post(format!("{}/skins", self.api)).multipart(form), token).await
    }

    /// Back to the default skin (Steve/Alex as Mojang assigns it).
    pub async fn reset_skin(&self, token: &str) -> Result<Profile, SkinError> {
        self.send(self.http.delete(format!("{}/skins/active", self.api)), token).await
    }

    /// Shows one of the owned capes, or hides the cape with None.
    pub async fn set_cape(&self, token: &str, cape: Option<&str>) -> Result<Profile, SkinError> {
        static ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9a-fA-F-]{8,64}$").expect("valid regex"));
        match cape {
            None => self.send(self.http.delete(format!("{}/capes/active", self.api)), token).await,
            Some(id) if ID.is_match(id) => {
                self.send(self.http.put(format!("{}/capes/active", self.api)).json(&serde_json::json!({ "capeId": id })), token).await
            }
            Some(_) => Err(SkinError("invalid cape id".into())),
        }
    }
}

// ------------------------------------------------------------------------------------------------ local library

#[derive(Serialize, Deserialize, Clone, Default)]
#[serde(default)]
struct Entry {
    id: String,
    name: String,
    slim: bool,
}

#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
struct Index {
    skins: Vec<Entry>,
}

/// A skin of the local library (the PNG as a data URL).
#[derive(Serialize)]
pub struct Saved {
    pub id: String,
    pub name: String,
    pub slim: bool,
    pub png: String,
}

pub struct Library {
    dir: PathBuf,
}

fn valid_id(id: &str) -> bool {
    id.len() == 12 && id.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

impl Library {
    pub fn new(data_root: &Path) -> Self {
        Self { dir: data_root.join("skins").join("library") }
    }

    fn index(&self) -> Index {
        let mut i: Index = std::fs::read(self.dir.join("library.json")).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        i.skins.retain(|e| valid_id(&e.id));
        i
    }

    fn write_index(&self, i: &Index) -> std::io::Result<()> {
        crate::fsutil::write_atomically(&self.dir.join("library.json"), &serde_json::to_vec_pretty(i).map_err(std::io::Error::other)?)
    }

    pub fn list(&self) -> Vec<Saved> {
        self.index()
            .skins
            .into_iter()
            .filter_map(|e| {
                let png = std::fs::read(self.dir.join(format!("{}.png", e.id))).ok()?;
                Some(Saved { png: png_url(&png), id: e.id, name: e.name, slim: e.slim })
            })
            .collect()
    }

    /// The PNG and model of a saved skin.
    pub fn get(&self, id: &str) -> Option<(Vec<u8>, bool)> {
        if !valid_id(id) {
            return None;
        }
        let e = self.index().skins.into_iter().find(|e| e.id == id)?;
        Some((std::fs::read(self.dir.join(format!("{id}.png"))).ok()?, e.slim))
    }

    pub fn save(&self, name: &str, png: &[u8], slim: bool) -> Result<(), SkinError> {
        check_skin(png)?;
        let clean: String = name.trim().chars().filter(|c| !c.is_control()).take(40).collect();
        let clean = if clean.is_empty() { "Skin".to_string() } else { clean };
        let mut raw = [0u8; 6];
        rand::RngExt::fill(&mut rand::rng(), &mut raw[..]);
        let id = hex::encode(raw);
        let io = |e: std::io::Error| SkinError(e.to_string());
        std::fs::create_dir_all(&self.dir).map_err(io)?;
        crate::fsutil::write_atomically(&self.dir.join(format!("{id}.png")), png).map_err(io)?;
        let mut i = self.index();
        i.skins.insert(0, Entry { id, name: clean, slim });
        self.write_index(&i).map_err(io)
    }

    pub fn delete(&self, id: &str) -> Result<(), SkinError> {
        if !valid_id(id) {
            return Ok(());
        }
        let io = |e: std::io::Error| SkinError(e.to_string());
        let mut i = self.index();
        i.skins.retain(|e| e.id != id);
        self.write_index(&i).map_err(io)?;
        match std::fs::remove_file(self.dir.join(format!("{id}.png"))) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(io(e)),
            _ => Ok(()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn profile(textures_json: &str) -> String {
        let v = base64::engine::general_purpose::STANDARD.encode(textures_json);
        format!(r#"{{"id":"x","name":"y","properties":[{{"name":"textures","value":"{v}"}}]}}"#)
    }

    #[test]
    fn takes_only_the_official_texture_host() {
        let ok = profile(r#"{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/abc","metadata":{"model":"slim"}}}}"#);
        assert_eq!(skin_url(&ok).unwrap().as_str(), "https://textures.minecraft.net/texture/abc");
        assert!(parse_profile(&ok).unwrap().2, "slim model");
        let other = profile(r#"{"textures":{"SKIN":{"url":"https://example.com/texture/abc"}}}"#);
        assert!(skin_url(&other).is_none());
        let none = profile(r#"{"textures":{}}"#);
        assert!(skin_url(&none).is_none());
        assert!(skin_url("not json").is_none());
    }

    fn png(w: u32, h: u32) -> Vec<u8> {
        let mut p = PNG_SIGNATURE.to_vec();
        p.extend_from_slice(&[0, 0, 0, 13]);
        p.extend_from_slice(b"IHDR");
        p.extend_from_slice(&w.to_be_bytes());
        p.extend_from_slice(&h.to_be_bytes());
        p.extend_from_slice(&[8, 6, 0, 0, 0, 0, 0, 0, 0]);
        p
    }

    #[test]
    fn checks_skins_and_keeps_a_library() {
        assert!(check_skin(&png(64, 64)).is_ok());
        assert!(check_skin(&png(64, 32)).is_ok());
        assert!(check_skin(&png(128, 128)).is_err());
        assert!(check_skin(b"not a png at all, definitely not one").is_err());
        let d = tempfile::tempdir().unwrap();
        let lib = Library::new(d.path());
        lib.save("  My\u{7}Skin ", &png(64, 64), true).unwrap();
        let all = lib.list();
        assert_eq!(all.len(), 1);
        assert_eq!((all[0].name.as_str(), all[0].slim), ("MySkin", true));
        assert!(lib.get(&all[0].id).is_some());
        assert!(lib.get("../evil").is_none());
        lib.delete(&all[0].id).unwrap();
        assert!(lib.list().is_empty());
    }

    #[test]
    fn reads_the_changer_profile() {
        let p = parse_changer_profile(
            r#"{"name":"Jar","skins":[{"id":"s1","state":"ACTIVE","url":"http://textures.minecraft.net/texture/a","variant":"SLIM"}],
                "capes":[{"id":"c1","state":"INACTIVE","url":"https://evil.example/x","alias":"Migrator"}]}"#,
        )
        .unwrap();
        assert_eq!(p.name, "Jar");
        assert_eq!(p.skins[0].url.as_deref(), Some("https://textures.minecraft.net/texture/a"));
        assert_eq!(p.capes[0].url, None);
        assert_eq!(p.capes[0].alias.as_deref(), Some("Migrator"));
    }
}
