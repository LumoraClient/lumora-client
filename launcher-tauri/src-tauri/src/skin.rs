//! Skin of the signed-in player for the account head (as the Swing launcher's Avatar): the public profile from
//! Mojang's official session server, the skin itself only from textures.minecraft.net. Only the public profile
//! UUID is sent; no token is involved.

use base64::Engine;
use serde::Deserialize;

const TEXTURE_HOST: &str = "textures.minecraft.net";
const MAX_SKIN_BYTES: usize = 1 << 20;
const PNG_SIGNATURE: &[u8] = b"\x89PNG\r\n\x1a\n";

#[derive(Deserialize)]
struct Profile {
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
    skin: Option<Texture>,
}

#[derive(Deserialize)]
struct Texture {
    url: String,
}

/// The skin URL from a session server profile, only on the allowed texture host (https).
fn skin_url(profile: &str) -> Option<reqwest::Url> {
    let p: Profile = serde_json::from_str(profile).ok()?;
    let value = &p.properties.iter().find(|p| p.name == "textures")?.value;
    let decoded = base64::engine::general_purpose::STANDARD.decode(value).ok()?;
    let tex: Textures = serde_json::from_slice(&decoded).ok()?;
    let url = tex.textures.skin?.url.replacen("http://", "https://", 1);
    let url = reqwest::Url::parse(&url).ok()?;
    (url.scheme() == "https" && url.host_str() == Some(TEXTURE_HOST)).then_some(url)
}

/// The player's skin as a `data:image/png` URL, None when it is not available (offline, no skin, other host).
pub async fn skin_data_url(http: &reqwest::Client, uuid: &str) -> Option<String> {
    let uuid = uuid.replace('-', "");
    if uuid.len() != 32 || !uuid.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let profile = http
        .get(format!("https://sessionserver.mojang.com/session/minecraft/profile/{uuid}"))
        .send()
        .await
        .ok()
        .filter(|r| r.status().is_success())?
        .text()
        .await
        .ok()?;
    let url = skin_url(&profile)?;
    let resp = http.get(url).send().await.ok().filter(|r| r.status().is_success())?;
    if resp.url().host_str() != Some(TEXTURE_HOST) {
        return None;
    }
    let bytes = resp.bytes().await.ok()?;
    if bytes.len() > MAX_SKIN_BYTES || !bytes.starts_with(PNG_SIGNATURE) {
        return None;
    }
    Some(format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(&bytes)))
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
        let ok = profile(r#"{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/abc"}}}"#);
        assert_eq!(skin_url(&ok).unwrap().as_str(), "https://textures.minecraft.net/texture/abc");
        let other = profile(r#"{"textures":{"SKIN":{"url":"https://example.com/texture/abc"}}}"#);
        assert!(skin_url(&other).is_none());
        let none = profile(r#"{"textures":{}}"#);
        assert!(skin_url(&none).is_none());
        assert!(skin_url("not json").is_none());
    }
}
