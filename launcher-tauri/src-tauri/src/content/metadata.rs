//! What a mod jar or pack zip says about itself (Java `ModMetadata`, `PackMeta`): `fabric.mod.json`,
//! `quilt.mod.json`, `META-INF/mods.toml` (Forge), `META-INF/neoforge.mods.toml` (NeoForge), the old `mcmod.info`,
//! and `pack.mcmeta`/`pack.png` of resource and data packs. Read-only; nothing in a jar is executed. Bundled jars
//! (jar-in-jar) count as provided by the outer jar.

use std::io::{Cursor, Read, Seek};
use std::path::Path;

use serde_json::Value;

const MAX_JSON: u64 = 512 * 1024;
const MAX_ICON: u64 = 256 * 1024;

/// Dependency ids that are the game, the loader or Java, not mods.
pub const PLATFORM_IDS: &[&str] =
    &["minecraft", "java", "fabricloader", "fabric-loader", "quilt_loader", "quilt_base", "forge", "neoforge", "fml", "javafml", "mixinextras", "mixin"];

#[derive(Clone, Debug, Default)]
pub struct ModMetadata {
    /// Mod ids the jar provides (first = its main id; includes "provides" aliases and bundled jars).
    pub ids: Vec<String>,
    pub name: Option<String>,
    pub version: Option<String>,
    pub description: Option<String>,
    pub authors: Vec<String>,
    /// "fabric", "quilt", "forge", "neoforge"
    pub loaders: Vec<String>,
    /// Required mod ids with their version range as written.
    pub depends: Vec<(String, String)>,
    pub breaks: Vec<String>,
    pub icon: Option<Vec<u8>>,
}

impl ModMetadata {
    pub fn main_id(&self) -> Option<&str> {
        self.ids.first().map(String::as_str)
    }

    /// Reads a jar; None if it carries no known metadata (not a mod, or a library without metadata).
    pub fn read(jar: &Path) -> std::io::Result<Option<Self>> {
        let file = std::fs::File::open(jar)?;
        let mut zip = zip::ZipArchive::new(file).map_err(|e| std::io::Error::other(format!("not a valid jar: {e}")))?;
        let mut b = Builder::default();
        if let Some(s) = text(&mut zip, "fabric.mod.json")? {
            b.fabric(&s);
        }
        if let Some(s) = text(&mut zip, "quilt.mod.json")? {
            b.quilt(&s);
        }
        let jar_version = implementation_version(&mut zip);
        if let Some(s) = text(&mut zip, "META-INF/neoforge.mods.toml")? {
            b.toml(&s, "neoforge", jar_version.as_deref());
        }
        if let Some(s) = text(&mut zip, "META-INF/mods.toml")? {
            b.toml(&s, "forge", jar_version.as_deref());
        }
        if b.loaders.is_empty() {
            if let Some(s) = text(&mut zip, "mcmod.info")? {
                b.mcmod(&s);
            }
        }
        if b.loaders.is_empty() {
            return Ok(None);
        }
        nested(&mut zip, &mut b);
        let icon = b.icon_path.as_deref().and_then(|p| small_entry(&mut zip, p.trim_start_matches('/'), MAX_ICON));
        Ok(Some(ModMetadata {
            ids: b.ids,
            name: b.name,
            version: b.version,
            description: b.description,
            authors: b.authors,
            loaders: b.loaders,
            depends: b.depends,
            breaks: b.breaks,
            icon,
        }))
    }
}

/// Description, format and icon of a resource or data pack zip.
#[derive(Clone, Debug, Default)]
pub struct PackMeta {
    pub description: Option<String>,
    pub format: i64,
    pub icon: Option<Vec<u8>>,
}

impl PackMeta {
    /// None if the zip has no pack.mcmeta (e.g. a shader pack).
    pub fn read(zip_file: &Path) -> std::io::Result<Option<Self>> {
        let file = std::fs::File::open(zip_file)?;
        let mut zip = zip::ZipArchive::new(file).map_err(|e| std::io::Error::other(format!("not a valid zip: {e}")))?;
        let Some(meta) = small_entry(&mut zip, "pack.mcmeta", MAX_ICON) else { return Ok(None) };
        let mut out = PackMeta::default();
        if let Ok(v) = serde_json::from_slice::<Value>(strip_bom(&meta)) {
            if let Some(p) = v.get("pack") {
                out.description = p.get("description").map(chat_text).filter(|s| !s.is_empty());
                out.format = p.get("pack_format").and_then(Value::as_i64).unwrap_or(0);
            }
        }
        out.icon = small_entry(&mut zip, "pack.png", MAX_ICON);
        Ok(Some(out))
    }
}

fn strip_bom(b: &[u8]) -> &[u8] {
    b.strip_prefix(b"\xEF\xBB\xBF").unwrap_or(b)
}

/// Chat component (string, object with text/extra, or array) as plain text without formatting codes.
pub fn chat_text(e: &Value) -> String {
    fn append(sb: &mut String, e: &Value, depth: u32) {
        if depth > 8 {
            return;
        }
        match e {
            Value::String(s) => sb.push_str(s),
            Value::Number(n) => sb.push_str(&n.to_string()),
            Value::Bool(b) => sb.push_str(&b.to_string()),
            Value::Array(a) => a.iter().for_each(|x| append(sb, x, depth + 1)),
            Value::Object(o) => {
                if let Some(t) = o.get("text") {
                    append(sb, t, depth + 1);
                }
                if let Some(x) = o.get("extra") {
                    append(sb, x, depth + 1);
                }
            }
            Value::Null => {}
        }
    }
    let mut sb = String::new();
    append(&mut sb, e, 0);
    let mut out = String::with_capacity(sb.len());
    let mut chars = sb.chars();
    while let Some(c) = chars.next() {
        if c == '§' {
            chars.next();
        } else {
            out.push(c);
        }
    }
    out.trim().to_string()
}

/// An entry of at most `max` bytes, else None.
fn small_entry<R: Read + Seek>(zip: &mut zip::ZipArchive<R>, name: &str, max: u64) -> Option<Vec<u8>> {
    let e = zip.by_name(name).ok()?;
    if e.size() > max {
        return None;
    }
    let mut data = Vec::new();
    e.take(max + 1).read_to_end(&mut data).ok()?;
    (data.len() as u64 <= max).then_some(data)
}

/// A text entry; an error if it is larger than the limit (broken or hostile jar).
fn text<R: Read + Seek>(zip: &mut zip::ZipArchive<R>, name: &str) -> std::io::Result<Option<String>> {
    let Ok(e) = zip.by_name(name) else { return Ok(None) };
    if e.size() > MAX_JSON {
        return Err(std::io::Error::other(format!("{name} too large")));
    }
    let mut data = Vec::new();
    e.take(MAX_JSON + 1).read_to_end(&mut data)?;
    if data.len() as u64 > MAX_JSON {
        return Err(std::io::Error::other(format!("{name} too large")));
    }
    Ok(Some(String::from_utf8_lossy(strip_bom(&data)).into_owned()))
}

fn implementation_version<R: Read + Seek>(zip: &mut zip::ZipArchive<R>) -> Option<String> {
    let mf = small_entry(zip, "META-INF/MANIFEST.MF", MAX_JSON)?;
    String::from_utf8_lossy(&mf)
        .lines()
        .find_map(|l| l.strip_prefix("Implementation-Version:").map(|v| v.trim().to_string()))
        .filter(|v| !v.is_empty())
}

/// Ids of jars bundled inside the mod (one level deep, at most 64 jars of 16 MB each).
fn nested<R: Read + Seek>(zip: &mut zip::ZipArchive<R>, b: &mut Builder) {
    let mut paths = b.nested_jars.clone();
    if let Ok(Some(jarjar)) = text(zip, "META-INF/jarjar/metadata.json") {
        if let Ok(v) = serde_json::from_str::<Value>(&jarjar) {
            for j in v.get("jars").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]) {
                if let Some(p) = j.get("path").and_then(Value::as_str) {
                    paths.push(p.to_string());
                }
            }
        }
    }
    for p in paths.iter().take(64) {
        let Some(bytes) = small_entry(zip, p.trim_start_matches('/'), 16 * 1024 * 1024) else { continue };
        let Ok(mut inner) = zip::ZipArchive::new(Cursor::new(bytes)) else { continue };
        let mut sub = Builder::default();
        for (name, loader) in [("fabric.mod.json", "fabric"), ("quilt.mod.json", "quilt"), ("META-INF/mods.toml", "forge"), ("META-INF/neoforge.mods.toml", "forge")] {
            if let Ok(Some(s)) = text(&mut inner, name) {
                match loader {
                    "fabric" => sub.fabric(&s),
                    "quilt" => sub.quilt(&s),
                    _ => sub.toml(&s, "forge", None),
                }
            }
        }
        for id in sub.ids {
            b.id(Some(&id));
        }
    }
}

#[derive(Default)]
struct Builder {
    ids: Vec<String>,
    loaders: Vec<String>,
    depends: Vec<(String, String)>,
    breaks: Vec<String>,
    authors: Vec<String>,
    nested_jars: Vec<String>,
    name: Option<String>,
    version: Option<String>,
    description: Option<String>,
    icon_path: Option<String>,
}

fn s(o: &Value, k: &str) -> Option<String> {
    match o.get(k)? {
        Value::String(s) => Some(s.clone()),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

fn arr(e: Option<&Value>) -> &[Value] {
    e.and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[])
}

fn first(current: &mut Option<String>, candidate: Option<String>) {
    if current.as_deref().is_none_or(|c| c.trim().is_empty()) {
        if let Some(c) = candidate {
            *current = Some(c);
        }
    }
}

fn push_unique(list: &mut Vec<String>, v: &str) {
    if !list.iter().any(|x| x == v) {
        list.push(v.to_string());
    }
}

impl Builder {
    fn id(&mut self, id: Option<&str>) {
        if let Some(id) = id.map(str::trim).filter(|i| !i.is_empty()) {
            push_unique(&mut self.ids, id);
        }
    }

    fn depend(&mut self, id: &str, range: String) {
        if !self.depends.iter().any(|(d, _)| d == id) {
            self.depends.push((id.to_string(), range));
        }
    }

    fn fabric(&mut self, json: &str) {
        let Ok(o) = serde_json::from_str::<Value>(json) else { return };
        if !o.is_object() {
            return;
        }
        push_unique(&mut self.loaders, "fabric");
        self.id(s(&o, "id").as_deref());
        for p in arr(o.get("provides")).iter().filter_map(Value::as_str) {
            self.id(Some(p));
        }
        first(&mut self.name, s(&o, "name"));
        first(&mut self.version, s(&o, "version"));
        first(&mut self.description, s(&o, "description"));
        self.authors_from(o.get("authors"));
        first(&mut self.icon_path, icon(o.get("icon")));
        if let Some(d) = o.get("depends").and_then(Value::as_object) {
            for (k, v) in d {
                let range = v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string());
                self.depend(k, range);
            }
        }
        if let Some(b) = o.get("breaks").and_then(Value::as_object) {
            for k in b.keys() {
                push_unique(&mut self.breaks, k);
            }
        }
        for j in arr(o.get("jars")) {
            if let Some(f) = s(j, "file") {
                self.nested_jars.push(f);
            }
        }
    }

    fn quilt(&mut self, json: &str) {
        let Ok(root) = serde_json::from_str::<Value>(json) else { return };
        let Some(o) = root.get("quilt_loader").filter(|o| o.is_object()) else { return };
        push_unique(&mut self.loaders, "quilt");
        self.id(s(o, "id").as_deref());
        first(&mut self.version, s(o, "version"));
        for p in arr(o.get("provides")) {
            let id = if p.is_object() { s(p, "id") } else { p.as_str().map(str::to_string) };
            self.id(id.as_deref());
        }
        if let Some(meta) = o.get("metadata") {
            first(&mut self.name, s(meta, "name"));
            first(&mut self.description, s(meta, "description"));
            if let Some(c) = meta.get("contributors").and_then(Value::as_object) {
                for k in c.keys() {
                    push_unique(&mut self.authors, k);
                }
            }
            first(&mut self.icon_path, icon(meta.get("icon")));
        }
        for d in arr(o.get("depends")) {
            match d {
                Value::String(id) => self.depend(id, "*".into()),
                Value::Object(_) if !d.get("optional").and_then(Value::as_bool).unwrap_or(false) => {
                    if let Some(id) = s(d, "id") {
                        let range = d.get("versions").map(|v| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string())).unwrap_or_else(|| "*".into());
                        self.depend(&id, range);
                    }
                }
                _ => {}
            }
        }
        for d in arr(o.get("breaks")) {
            let id = if d.is_object() { s(d, "id") } else { d.as_str().map(str::to_string) };
            if let Some(id) = id {
                push_unique(&mut self.breaks, &id);
            }
        }
    }

    /// The parts of a Forge/NeoForge mods.toml the launcher needs, without a TOML library: the first `[[mods]]`
    /// table (modId, version, displayName, description, authors, logoFile) and the `[[dependencies.*]]` tables.
    fn toml(&mut self, toml: &str, loader: &str, jar_version: Option<&str>) {
        push_unique(&mut self.loaders, loader);
        #[derive(PartialEq)]
        enum Sec {
            Top,
            Mods,
            Dep,
            Other,
        }
        let mut section = Sec::Top;
        let mut mods: Vec<Vec<(String, String)>> = Vec::new();
        let mut deps: Vec<Vec<(String, String)>> = Vec::new();
        let (mut logo, mut authors_top) = (None, None);
        let normalized = toml.replace('\r', "");
        let lines: Vec<&str> = normalized.split('\n').collect();
        let mut i = 0;
        while i < lines.len() {
            let line = strip_comment(lines[i]).trim().to_string();
            i += 1;
            if line.is_empty() {
                continue;
            }
            if line.starts_with('[') {
                if line == "[[mods]]" {
                    section = Sec::Mods;
                    mods.push(Vec::new());
                } else if let Some(rest) = line.strip_prefix("[[dependencies.") {
                    section = Sec::Dep;
                    let owner = rest.trim_end_matches("]]").replace('"', "");
                    deps.push(vec![("@owner".into(), owner)]);
                } else {
                    section = Sec::Other;
                }
                continue;
            }
            let Some(eq) = line.find('=') else { continue };
            let key = line[..eq].trim().to_string();
            let mut value = line[eq + 1..].trim().to_string();
            if value.starts_with("'''") || value.starts_with("\"\"\"") {
                let quote = value[..3].to_string();
                let mut sb = value[3..].to_string();
                while !sb.contains(&quote) && i < lines.len() {
                    sb.push('\n');
                    sb.push_str(lines[i]);
                    i += 1;
                }
                value = match sb.find(&quote) {
                    Some(end) => sb[..end].to_string(),
                    None => sb,
                };
            } else {
                value = unquote(&value).to_string();
            }
            match section {
                Sec::Mods => mods.last_mut().unwrap().push((key, value)),
                Sec::Dep => deps.last_mut().unwrap().push((key, value)),
                Sec::Top if key == "logoFile" => logo = Some(value),
                Sec::Top if key == "authors" => authors_top = Some(value),
                _ => {}
            }
        }
        let get = |t: &[(String, String)], k: &str| t.iter().find(|(x, _)| x == k).map(|(_, v)| v.clone());
        let mut main_seen = false;
        for m in &mods {
            self.id(get(m, "modId").as_deref());
            if !main_seen {
                main_seen = true;
                first(&mut self.name, get(m, "displayName"));
                let v = get(m, "version").and_then(|v| if v.contains("${file.jarVersion}") { jar_version.map(str::to_string) } else { Some(v) });
                first(&mut self.version, v);
                first(&mut self.description, get(m, "description").map(|d| d.trim().to_string()));
                if self.authors.is_empty() {
                    if let Some(a) = get(m, "authors").or_else(|| authors_top.clone()) {
                        self.authors.extend(a.split(',').map(str::trim).filter(|p| !p.is_empty()).map(str::to_string));
                    }
                }
                first(&mut self.icon_path, get(m, "logoFile").or_else(|| logo.clone()));
            }
        }
        for d in &deps {
            let Some(id) = get(d, "modId") else { continue };
            if self.ids.contains(&id) {
                continue;
            }
            let kind = get(d, "type");
            let required = match &kind {
                Some(t) => t.eq_ignore_ascii_case("required"),
                None => get(d, "mandatory").as_deref() == Some("true"),
            };
            if kind.as_deref().is_some_and(|t| t.eq_ignore_ascii_case("incompatible")) {
                push_unique(&mut self.breaks, &id);
            } else if required {
                self.depend(&id, get(d, "versionRange").unwrap_or_else(|| "*".into()));
            }
        }
    }

    fn mcmod(&mut self, json: &str) {
        let Ok(root) = serde_json::from_str::<Value>(json) else { return };
        let list = if root.is_array() { root.as_array() } else { root.get("modList").and_then(Value::as_array) };
        let Some(o) = list.and_then(|l| l.first()).filter(|o| o.is_object()) else { return };
        push_unique(&mut self.loaders, "forge");
        self.id(s(o, "modid").as_deref());
        first(&mut self.name, s(o, "name"));
        first(&mut self.version, s(o, "version"));
        first(&mut self.description, s(o, "description"));
        self.authors.extend(arr(o.get("authorList")).iter().filter_map(Value::as_str).map(str::to_string));
        first(&mut self.icon_path, s(o, "logoFile"));
    }

    fn authors_from(&mut self, e: Option<&Value>) {
        for a in arr(e) {
            let n = if a.is_object() { s(a, "name") } else { a.as_str().map(str::to_string) };
            if let Some(n) = n {
                push_unique(&mut self.authors, &n);
            }
        }
    }
}

/// An icon path, or of several sizes the largest up to 128.
fn icon(e: Option<&Value>) -> Option<String> {
    match e? {
        Value::String(s) => Some(s.clone()),
        Value::Object(o) => o
            .iter()
            .filter_map(|(k, v)| Some((k.parse::<u32>().ok()?, v.as_str()?)))
            .filter(|(size, _)| *size <= 128)
            .max_by_key(|(size, _)| *size)
            .map(|(_, v)| v.to_string()),
        _ => None,
    }
}

fn strip_comment(line: &str) -> &str {
    let mut quote: Option<char> = None;
    for (i, c) in line.char_indices() {
        match quote {
            Some(q) if c == q => quote = None,
            Some(_) => {}
            None if c == '"' || c == '\'' => quote = Some(c),
            None if c == '#' => return &line[..i],
            None => {}
        }
    }
    line
}

fn unquote(v: &str) -> &str {
    if v.len() >= 2 && ((v.starts_with('"') && v.ends_with('"')) || (v.starts_with('\'') && v.ends_with('\''))) {
        &v[1..v.len() - 1]
    } else {
        v
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::io::Write;

    pub fn jar(path: &Path, entries: &[(&str, &[u8])]) {
        let mut z = zip::ZipWriter::new(std::fs::File::create(path).unwrap());
        for (name, data) in entries {
            z.start_file(*name, zip::write::SimpleFileOptions::default()).unwrap();
            z.write_all(data).unwrap();
        }
        z.finish().unwrap();
    }

    fn jar_bytes(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut z = zip::ZipWriter::new(Cursor::new(Vec::new()));
        for (name, data) in entries {
            z.start_file(*name, zip::write::SimpleFileOptions::default()).unwrap();
            z.write_all(data).unwrap();
        }
        z.finish().unwrap().into_inner()
    }

    #[test]
    fn reads_fabric_with_nested_jars() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("sodium.jar");
        let inner = jar_bytes(&[("fabric.mod.json", br#"{"id":"bundled-lib"}"#)]);
        jar(
            &p,
            &[
                ("fabric.mod.json", br#"{"id":"sodium","name":"Sodium","version":"0.6.0","authors":["jelly",{"name":"other"}],
                   "icon":{"64":"a.png","256":"big.png"},"depends":{"fabricloader":">=0.15","fabric-api":"*"},"breaks":{"optifabric":"*"},
                   "jars":[{"file":"META-INF/jars/lib.jar"}],"provides":["rubidium"]}"#),
                ("a.png", b"PNG"),
                ("META-INF/jars/lib.jar", &inner),
            ],
        );
        let m = ModMetadata::read(&p).unwrap().unwrap();
        assert_eq!(m.ids, vec!["sodium", "rubidium", "bundled-lib"]);
        assert_eq!(m.authors, vec!["jelly", "other"]);
        assert_eq!(m.icon.as_deref(), Some(&b"PNG"[..]));
        let mut deps: Vec<&str> = m.depends.iter().map(|d| d.0.as_str()).collect();
        deps.sort_unstable();
        assert_eq!(deps, vec!["fabric-api", "fabricloader"]);
        assert_eq!(m.breaks, vec!["optifabric"]);
    }

    #[test]
    fn reads_forge_toml_without_a_library() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path().join("jei.jar");
        let toml = "modLoader=\"javafml\" # comment\nlogoFile=\"logo.png\"\n[[mods]]\nmodId=\"jei\"\nversion=\"${file.jarVersion}\"\ndisplayName='Just Enough Items'\ndescription='''\nShows items\nand recipes\n'''\nauthors=\"mezz, x\"\n[[dependencies.jei]]\nmodId=\"forge\"\nmandatory=true\nversionRange=\"[47,)\"\n[[dependencies.jei]]\nmodId=\"badmod\"\ntype=\"incompatible\"\n";
        jar(&p, &[("META-INF/mods.toml", toml.as_bytes()), ("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\nImplementation-Version: 15.2.0\r\n")]);
        let m = ModMetadata::read(&p).unwrap().unwrap();
        assert_eq!(m.main_id(), Some("jei"));
        assert_eq!(m.version.as_deref(), Some("15.2.0"));
        assert_eq!(m.name.as_deref(), Some("Just Enough Items"));
        assert_eq!(m.description.as_deref(), Some("Shows items\nand recipes"));
        assert_eq!(m.authors, vec!["mezz", "x"]);
        assert_eq!(m.depends, vec![("forge".to_string(), "[47,)".to_string())]);
        assert_eq!(m.breaks, vec!["badmod"]);
        assert_eq!(m.loaders, vec!["forge"]);
    }

    #[test]
    fn jars_without_metadata_and_packs() {
        let dir = tempfile::tempdir().unwrap();
        let lib = dir.path().join("lib.jar");
        jar(&lib, &[("a/B.class", b"x")]);
        assert!(ModMetadata::read(&lib).unwrap().is_none());
        let pack = dir.path().join("pack.zip");
        jar(&pack, &[("pack.mcmeta", "{\"pack\":{\"pack_format\":34,\"description\":[{\"text\":\"§aFaithful\"},\" 32x\"]}}".as_bytes()), ("pack.png", b"PNG")]);
        let p = PackMeta::read(&pack).unwrap().unwrap();
        assert_eq!((p.description.as_deref(), p.format), (Some("Faithful 32x"), 34));
        assert!(PackMeta::read(&lib).unwrap().is_none());
        let broken = dir.path().join("broken.jar");
        std::fs::write(&broken, b"not a zip").unwrap();
        assert!(ModMetadata::read(&broken).is_err());
    }
}
