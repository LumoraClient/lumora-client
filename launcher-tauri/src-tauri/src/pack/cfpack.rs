//! CurseForge modpacks (a zip with `manifest.json`, "minecraftModpack"), as the Java launcher's
//! `CurseForgePackImporter`: the manifest names project and file ids, which are resolved through the CurseForge API
//! with the player's own key. The result is the same [`Preview`] the .mrpack import shows. Files whose author does
//! not allow downloads through other apps are listed by name and page and left out.

use std::collections::{BTreeMap, HashMap};
use std::path::Path;

use serde_json::Value;

use super::mrpack::{self, count_overrides, icon_of, read_error, str_of, PackFile, Preview};
use super::safezip;
use crate::content::compat::{msg, Msg};
use crate::content::curseforge::{self, CurseForge};
use crate::content::model::ProjectType;
use crate::game::instances::Kind;
use crate::game::loader;

/// "forge-47.2.0" → kind and version as the loaders install it.
pub fn loader_of(id: &str, mc: &str) -> (Option<loader::Kind>, Option<String>) {
    let (name, version) = match id.split_once('-') {
        Some((n, v)) => (n.to_lowercase(), Some(v.to_string())),
        None => (id.to_lowercase(), None),
    };
    let kind = match name.as_str() {
        "forge" => Some(loader::Kind::Forge),
        "neoforge" => Some(loader::Kind::NeoForge),
        "fabric" => Some(loader::Kind::Fabric),
        "quilt" => Some(loader::Kind::Quilt),
        _ => None,
    };
    let mut version = version;
    if let (Some(loader::Kind::Fabric | loader::Kind::Quilt), Some(v)) = (kind, &version) {
        if !mc.is_empty() && v.ends_with(&format!("-{mc}")) {
            version = Some(v[..v.len() - mc.len() - 1].to_string()); // CurseForge app: "fabric-0.18.4-1.20.1"
        }
    }
    if let (Some(loader::Kind::Forge), Some(v)) = (kind, &version) {
        if !v.starts_with(&format!("{mc}-")) {
            version = Some(format!("{mc}-{v}"));
        }
    }
    if let (Some(loader::Kind::NeoForge), Some(v)) = (kind, &version) {
        if mc == "1.20.1" && !v.starts_with(&format!("{mc}-")) {
            version = Some(format!("{mc}-{v}")); // NeoForge for 1.20.1 still uses Forge's artifact naming
        }
    }
    (kind, version)
}

/// What the manifest says, before the API is asked.
pub struct Manifest {
    preview: Preview,
    file_ids: Vec<u64>,
    required: HashMap<u64, bool>,
}

/// Reads `manifest.json` and the archive listing.
pub fn read(file: &Path) -> Result<Manifest, Msg> {
    let mut zip = safezip::open(file).map_err(|e| read_error(&e))?;
    let raw = safezip::read(&mut zip, "manifest.json", 4 * 1024 * 1024).map_err(|e| read_error(&e))?.ok_or_else(|| msg("cfpack.error.no_manifest", &[]))?;
    let o: Value = serde_json::from_slice(&raw).map_err(|e| msg("mrpack.error.index", &[&e.to_string()]))?;
    let mut problems = Vec::new();
    let mc_obj = o.get("minecraft").cloned().unwrap_or(Value::Null);
    let mc = str_of(&mc_obj, "version").map(str::to_string);
    if !mc.as_deref().is_some_and(|m| !m.is_empty() && m.len() <= 32 && m.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))) {
        problems.push(msg("mrpack.error.no_minecraft", &[]));
    }
    let mut kind = Kind::Vanilla;
    let mut loader_version = None;
    for l in mc_obj.get("modLoaders").and_then(Value::as_array).into_iter().flatten() {
        let primary = l.get("primary").and_then(Value::as_bool).unwrap_or(true);
        let id = str_of(l, "id").unwrap_or("");
        let (k, v) = loader_of(id, mc.as_deref().unwrap_or(""));
        match k {
            Some(k) if primary => {
                kind = Kind::Loader(k);
                loader_version = v;
            }
            None if primary => problems.push(msg("mrpack.error.dependency", &[id])),
            _ => {}
        }
    }
    if let Some(lv) = loader_version.clone() {
        if !loader::valid_version(&lv) {
            problems.push(msg("mrpack.error.loader_version", &[&lv]));
            loader_version = None;
        }
    }
    let overrides = str_of(&o, "overrides").map(str::trim).filter(|s| !s.is_empty()).unwrap_or("overrides");
    let overrides = safezip::checked_name(overrides).map_err(|e| msg("mrpack.error.index", &[&e.to_string()]))?.trim_end_matches('/').to_string();
    let mut file_ids = Vec::new();
    let mut required = HashMap::new();
    for f in o.get("files").and_then(Value::as_array).into_iter().flatten() {
        let Some(id) = f.get("fileID").and_then(Value::as_u64) else {
            return Err(msg("mrpack.error.index", &["fileID"]));
        };
        file_ids.push(id);
        required.insert(id, f.get("required").and_then(Value::as_bool).unwrap_or(true));
    }
    let (override_files, override_bytes) = count_overrides(&mut zip, &[&format!("{overrides}/")]).map_err(|e| read_error(&e))?;
    let icon = icon_of(&mut zip, &format!("{overrides}/icon.png"));
    let author = str_of(&o, "author").map(str::trim).filter(|a| !a.is_empty()).map(str::to_string);
    let preview = Preview {
        file: file.to_path_buf(),
        name: str_of(&o, "name").map(str::trim).filter(|n| !n.is_empty()).map(str::to_string).unwrap_or_else(|| mrpack::file_name(file)),
        version: str_of(&o, "version").map(str::to_string),
        summary: author.as_ref().map(|a| crate::i18n::t("cfpack.by", &[a.as_str()])),
        minecraft_version: mc,
        kind,
        loader_version,
        files: vec![],
        folders: BTreeMap::new(),
        override_files,
        download_bytes: 0,
        override_bytes,
        icon,
        problems,
        skipped_server_only: 0,
        overrides,
        manual: vec![],
        format: "curseforge",
        author,
    };
    Ok(Manifest { preview, file_ids, required })
}

/// Resolves the manifest's files through the CurseForge API (needs the player's key).
pub async fn resolve(m: Manifest, cf: &CurseForge) -> Preview {
    let Manifest { mut preview, file_ids, required } = m;
    if file_ids.is_empty() {
        return preview;
    }
    if !cf.available() {
        preview.problems.push(msg("cfpack.error.no_key", &[]));
        return preview;
    }
    let resolved = match cf.files(&file_ids).await {
        Ok(r) => r,
        Err(e) => {
            preview.problems.push(msg("mrpack.error.read", &[&crate::i18n::t(e.key, &e.args.iter().map(String::as_str).collect::<Vec<_>>())]));
            return preview;
        }
    };
    let mut ids: Vec<String> = resolved.iter().map(|v| v.project_id.clone()).collect();
    ids.sort();
    ids.dedup();
    let mut projects = HashMap::new();
    for chunk in ids.chunks(100) {
        if let Ok(list) = cf.projects(chunk).await {
            for s in list {
                projects.insert(s.id.clone(), s);
            }
        }
    }
    for v in &resolved {
        let Some(pf) = v.primary_file() else { continue };
        let s = projects.get(&v.project_id);
        let t = s.and_then(|s| s.project_type).unwrap_or(ProjectType::Mod);
        let folder = t.folder().unwrap_or("mods");
        let title = s.map(|s| s.title.clone()).unwrap_or_else(|| pf.file_name.clone());
        let Some(url) = pf.url.clone() else {
            let page = s.map(|s| curseforge::page_url(Some(t), s.slug.as_deref().unwrap_or(&s.id))).unwrap_or_else(|| "https://www.curseforge.com/minecraft".into());
            preview.manual.push(format!("{title} ({}) – {page}", pf.file_name));
            continue;
        };
        let Ok(name) = safezip::checked_name(&pf.file_name.replace('/', "_")) else { continue };
        let optional = !v.id.parse::<u64>().ok().and_then(|id| required.get(&id).copied()).unwrap_or(true);
        let size = pf.size.max(0) as u64;
        preview.download_bytes += size;
        *preview.folders.entry(folder.to_string()).or_insert(0) += 1;
        preview.files.push(PackFile {
            path: format!("{folder}/{name}"),
            url,
            sha1: pf.sha1.clone(),
            sha512: None,
            size,
            optional,
            platform: Some("curseforge".into()),
            project_id: Some(v.project_id.clone()),
            version_id: Some(v.id.clone()),
        });
    }
    if resolved.len() < file_ids.len() {
        preview.problems.push(msg("cfpack.error.missing", &[&(file_ids.len() - resolved.len()).to_string()]));
    }
    preview
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pack::mrpack::tests::write_zip;

    #[test]
    fn maps_loader_ids() {
        assert_eq!(loader_of("forge-47.2.0", "1.20.1"), (Some(loader::Kind::Forge), Some("1.20.1-47.2.0".into())));
        assert_eq!(loader_of("fabric-0.18.4-1.20.1", "1.20.1"), (Some(loader::Kind::Fabric), Some("0.18.4".into())));
        assert_eq!(loader_of("neoforge-47.1.84", "1.20.1"), (Some(loader::Kind::NeoForge), Some("1.20.1-47.1.84".into())));
        assert_eq!(loader_of("neoforge-21.1.1", "1.21.1"), (Some(loader::Kind::NeoForge), Some("21.1.1".into())));
        assert_eq!(loader_of("liteloader-1", "1.12.2").0, None);
    }

    #[test]
    fn reads_the_manifest_and_needs_a_key() {
        let dir = tempfile::tempdir().unwrap();
        let f = dir.path().join("cf.zip");
        let manifest = r#"{"minecraft":{"version":"1.20.1","modLoaders":[{"id":"forge-47.2.0","primary":true}]},"manifestType":"minecraftModpack",
            "name":"CF Pack","version":"1.0","author":"someone","files":[{"projectID":1,"fileID":2,"required":true}],"overrides":"overrides"}"#;
        write_zip(&f, &[("manifest.json", manifest.as_bytes()), ("overrides/config/a.cfg", b"a")]);
        let m = read(&f).unwrap();
        assert_eq!(m.file_ids, vec![2]);
        assert_eq!(m.preview.override_files, 1);
        assert_eq!(m.preview.loader_version.as_deref(), Some("1.20.1-47.2.0"));
        let cf = CurseForge::for_tests("http://127.0.0.1:9", "");
        let p = tauri::async_runtime::block_on(resolve(m, &cf));
        assert!(p.problems.iter().any(|m| m.key == "cfpack.error.no_key"));
    }
}
