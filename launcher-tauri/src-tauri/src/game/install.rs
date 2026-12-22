//! Makes a profile ready to start, as the Java launcher's `ClientInstaller.prepare`: metadata, client jar, libraries,
//! natives, assets, logging config, Java, then (Lumora only) the client jar, loader and mappings. Running it again only
//! repairs what is missing or broken; after a verified install routine starts only compare file sizes.

use std::path::PathBuf;
use std::sync::Arc;

use super::bundled::{self, Bundled};
use super::catalog::{Catalog, Profile};
use super::config::Config;
use super::download::{Downloader, Progress, ProgressFn, Task, Verify};
use super::error::{GResult, GameError};
use super::hashing::Expected;
use super::java;
use super::launch::{Layout, Loader};
use super::loader;
use super::mojang::{self, inside, Os, Resolved};
use super::natives;
use super::resource_packs;
use crate::fsutil;
use crate::i18n::t;
use crate::paths::LauncherPaths;

pub struct Prepared {
    pub version: Resolved,
    pub minecraft_version: String,
    pub java: PathBuf,
    pub client_jar: PathBuf,
    pub layout: Layout,
    pub logging_config: Option<PathBuf>,
    pub loader: Option<Loader>,
}

/// Stage text and progress for the UI (fraction -1 = unknown).
pub type Report = Arc<dyn Fn(Option<String>, f64, String) + Send + Sync>;

pub struct Install<'a> {
    pub paths: &'a LauncherPaths,
    pub dl: &'a Downloader,
    pub catalog: &'a Catalog,
    pub bundled_dir: &'a std::path::Path,
    pub os: &'a Os,
    pub report: Report,
}

fn sha1(hex: &Option<String>, what: &str) -> GResult<Expected> {
    Expected::sha1(hex.as_deref().unwrap_or("")).map_err(|_| GameError::tech(format!("{what}: missing or invalid SHA-1")))
}

impl Install<'_> {
    fn stage(&self, text: String) {
        (self.report)(Some(text), -1.0, String::new());
    }

    fn progress(&self, label: String) -> ProgressFn {
        let report = self.report.clone();
        Arc::new(move |p: Progress| {
            let f = if p.bytes_total > 0 { p.bytes_done as f64 / p.bytes_total as f64 } else { p.files_done as f64 / p.files_total.max(1) as f64 };
            let mb = |b: u64| b as f64 / 1_048_576.0;
            let detail = if p.bytes_total > 0 {
                format!("{label}: {}/{} ({:.1} / {:.1} MB)", p.files_done, p.files_total, mb(p.bytes_done), mb(p.bytes_total))
            } else {
                format!("{label}: {}/{}", p.files_done, p.files_total)
            };
            report(None, f.min(1.0), detail);
        })
    }

    pub async fn prepare(&self, profile: &Profile, lumora: bool, layout: Layout, java_override: Option<&str>, config: &Config, repair: bool) -> GResult<Prepared> {
        let mc = &profile.minecraft_version;
        self.stage(t("install.stage.version_info", &[mc, if lumora { "Lumora Loader" } else { "Vanilla" }]));
        let vanilla = mojang::vanilla(self.dl, &self.paths.versions(), mc).await?;
        let version = Resolved::new(&vanilla, self.os)?;
        let marker = inside(&self.paths.versions(), &format!("{}/.lumora-verified", version.id))?;
        let verify = if !repair && marker.is_file() { Verify::Quick } else { Verify::Full };
        if repair {
            let _ = std::fs::remove_file(&marker);
        }
        log::info!("Preparing profile {} ({}), verification {verify:?}", profile.id, version.id);

        self.stage(t("install.stage.check_files", &[]));
        let libs = self.paths.libraries();
        let client_jar = inside(&self.paths.versions(), &format!("{0}/{0}.jar", vanilla.id))?;
        let cj = &version.client_jar;
        let mut tasks = vec![Task { url: cj.url.clone().unwrap_or_default(), target: client_jar.clone(), expected: sha1(&cj.sha1, "client jar")?, size: cj.size }];
        for lib in &version.libraries {
            let Some(url) = &lib.url else { continue };
            tasks.push(Task { url: url.clone(), target: inside(&libs, &lib.path)?, expected: sha1(&lib.sha1, &lib.name)?, size: lib.size });
        }
        self.dl.download_all(tasks, verify, Some(self.progress(t("storage.kind.libraries", &[])))).await?;
        let mut native_tasks = Vec::new();
        for n in &version.natives {
            native_tasks.push(Task { url: n.url.clone(), target: inside(&libs, &n.path)?, expected: sha1(&n.sha1, &n.name)?, size: n.size });
        }
        self.dl.download_all(native_tasks, verify, Some(self.progress(t("install.native_libraries", &[])))).await?;

        self.stage(t("install.stage.assets", &[]));
        let assets = self.paths.assets();
        let idx = &version.asset_index;
        let index_file = inside(&assets, &format!("indexes/{}.json", idx.id))?;
        let index_task = Task { url: idx.url.clone(), target: index_file.clone(), expected: sha1(&Some(idx.sha1.clone()), "asset index")?, size: idx.size };
        self.dl.download(&index_task, Verify::Full, &Default::default()).await?;
        self.dl.download_all(mojang::asset_tasks(&index_file, &assets)?, verify, Some(self.progress("Assets".into()))).await?;

        let mut logging_config = None;
        if let Some(f) = version.logging.as_ref().and_then(|l| l.file.as_ref()) {
            let target = inside(&assets, &format!("log_configs/{}", f.id.as_deref().unwrap_or("")))?;
            let task = Task { url: f.url.clone().unwrap_or_default(), target: target.clone(), expected: sha1(&f.sha1, "logging config")?, size: f.size };
            self.dl.download(&task, verify, &Default::default()).await?;
            logging_config = Some(target);
        }

        let java = self.resolve_java(&version, if lumora { profile.java_component.as_deref() } else { None }, java_override, config, verify).await?;
        let natives_dir = layout.natives_dir();
        std::fs::create_dir_all(&layout.game_dir)?;
        if !lumora {
            fsutil::write_atomically(&marker, version.id.as_bytes())?;
            natives::extract(&version.natives, &libs, &natives_dir)?;
            (self.report)(None, 1.0, String::new());
            return Ok(Prepared { version, minecraft_version: mc.clone(), java, client_jar, layout, logging_config, loader: None });
        }

        // addon jars there are offered in the hub (Addons) for installing
        std::fs::create_dir_all(self.paths.addon_library())?;
        self.stage(t("install.stage.client", &[&profile.display_name]));
        let bundled = Bundled::open(self.bundled_dir)?;
        let mods = bundled::install_mods(&bundled, &self.catalog.resolve_mods(profile), &layout.client_dir())?;
        // only in an own instance: the standard folder is shared, its resourcepacks/ and options.txt stay the player's own
        if layout.own() {
            let packs = self.catalog.packs(profile, &config.list("disabledResourcePacks"));
            self.stage(t("install.stage.packs", &[&packs.len().to_string()]));
            let mut tasks = Vec::new();
            for a in &packs {
                let expected = Expected::sha512(a.sha512.as_deref().unwrap_or("")).map_err(GameError::tech)?;
                let target = inside(&self.paths.mod_cache(), &format!("{}/{}", a.id, a.file_name))?;
                tasks.push(Task { url: a.url.clone().unwrap_or_default(), target, expected, size: a.size });
            }
            let sources = packs.iter().zip(&tasks).map(|(a, t)| (a.file_name.clone(), t.target.clone())).collect();
            self.dl.download_all(tasks, Verify::Full, Some(self.progress(t("library.packs", &[])))).await?;
            bundled::place(sources, &layout.game_dir.join("resourcepacks"))?;
            resource_packs::apply(&layout.game_dir, &packs)?;
        }
        let loader_jar = bundled.verified(bundled::LOADER_JAR)?;
        // obfuscated versions (1.16.5 - 1.21.11): Mojang's official client mappings
        let mut mappings = None;
        if let Some(cm) = vanilla.downloads.get("client_mappings").filter(|d| d.url.is_some()) {
            let target = inside(&self.paths.versions(), &format!("{0}/{0}-client-mappings.txt", vanilla.id))?;
            let task = Task { url: cm.url.clone().unwrap_or_default(), target: target.clone(), expected: sha1(&cm.sha1, "client mappings")?, size: cm.size };
            self.dl.download(&task, verify, &Default::default()).await?;
            mappings = Some(target);
        }
        fsutil::write_atomically(&marker, version.id.as_bytes())?;
        natives::extract(&version.natives, &libs, &natives_dir)?;
        (self.report)(None, 1.0, String::new());
        Ok(Prepared {
            version,
            minecraft_version: mc.clone(),
            java,
            client_jar,
            layout,
            logging_config,
            loader: Some(Loader { jar: loader_jar, jars: mods, mappings }),
        })
    }

    /// Makes Minecraft `mc` ready with a mod loader (or plain Vanilla) for an own instance, as the Java launcher's
    /// `ClientInstaller.prepareGame`: loader profile, merged libraries, natives, assets, logging config and Java.
    /// `loader_version` None = the loader's recommended version; `java_component` is the official runtime to use
    /// instead of the version's own (the Lumora Client next to a loader needs the Java of its Lumora version).
    #[allow(clippy::too_many_arguments)]
    pub async fn prepare_game(
        &self,
        mc: &str,
        kind: Option<loader::Kind>,
        loader_version: Option<&str>,
        layout: Layout,
        java_override: Option<&str>,
        config: &Config,
        repair: bool,
        java_component: Option<&str>,
    ) -> GResult<Prepared> {
        let versions = self.paths.versions();
        let libs = self.paths.libraries();
        let loader_version = match (kind, loader_version) {
            (Some(k), None) => Some(
                loader::recommended(self.dl, &versions, k, mc)
                    .await?
                    .map(|v| v.version)
                    .ok_or_else(|| GameError::new("loader.error.not_available", &[&k.display_name(), &mc]))?,
            ),
            (_, v) => v.map(str::to_string),
        };
        let what = match (kind, &loader_version) {
            (Some(k), Some(v)) => format!("{} {v}", k.display_name()),
            _ => "Vanilla".into(),
        };
        self.stage(t("install.stage.version_info", &[mc, &what]));
        let vanilla = mojang::vanilla(self.dl, &versions, mc).await?;
        let quick = if repair { Verify::Full } else { Verify::Quick };
        let mut client_jar = inside(&versions, &format!("{0}/{0}.jar", vanilla.id))?;
        let mut java = None;
        let mut child = None;
        if let (Some(k), Some(v)) = (kind, &loader_version) {
            if k.needs_own_client_jar() {
                // Forge / NeoForge patch the vanilla jar with their own tools: jar and Java first
                let base = Resolved::new(&vanilla, self.os)?;
                let cj = &base.client_jar;
                let task = Task { url: cj.url.clone().unwrap_or_default(), target: client_jar.clone(), expected: sha1(&cj.sha1, "client jar")?, size: cj.size };
                self.dl.download(&task, quick, &Default::default()).await?;
                java = Some(self.resolve_java(&base, None, java_override, config, quick).await?);
            }
            let req = loader::InstallRequest { minecraft_version: mc, loader_version: v, vanilla: &vanilla, vanilla_jar: &client_jar, java: java.as_deref(), repair };
            child = Some(loader::install(self.dl, &libs, &versions, k, &req, &self.report).await?);
        }
        let version = Resolved::merge(child.as_ref(), &vanilla, self.os)?;
        let marker = inside(&versions, &format!("{}/.lumora-verified", version.id))?;
        let verify = if !repair && marker.is_file() { Verify::Quick } else { Verify::Full };
        if repair {
            let _ = std::fs::remove_file(&marker);
        }
        log::info!("Preparing {what} {mc} for {}, verification {verify:?}", layout.version_dir.display());

        self.stage(t("install.stage.check_files", &[]));
        let cj = &version.client_jar;
        let mut tasks = vec![Task { url: cj.url.clone().unwrap_or_default(), target: client_jar.clone(), expected: sha1(&cj.sha1, "client jar")?, size: cj.size }];
        for lib in &version.libraries {
            let target = inside(&libs, &lib.path)?;
            let Some(url) = &lib.url else {
                // created by the loader installer (no download source)
                if !target.is_file() {
                    return Err(GameError::new("loader.error.library_missing", &[&lib.name, &kind.map_or("?", |k| k.display_name())]));
                }
                continue;
            };
            // loader profiles omit the hash for some artifacts (e.g. fabric-loader itself): the Maven's .sha1
            let expected = match &lib.sha1 {
                Some(_) => sha1(&lib.sha1, &lib.name)?,
                None => self.dl.maven_sha1(url).await?,
            };
            tasks.push(Task { url: url.clone(), target, expected, size: lib.size });
        }
        self.dl.download_all(tasks, verify, Some(self.progress(t("storage.kind.libraries", &[])))).await?;
        if kind.is_some_and(loader::Kind::needs_own_client_jar) {
            // like the official launcher: the vanilla jar under the loader's id, which Forge leaves out of its module layer
            let own = inside(&versions, &format!("{0}/{0}.jar", version.id))?;
            let expected = sha1(&cj.sha1, "client jar")?;
            if !super::hashing::matches(&own, &expected) {
                let data = std::fs::read(&client_jar)?;
                fsutil::write_atomically(&own, &data)?;
            }
            client_jar = own;
        }
        let mut native_tasks = Vec::new();
        for n in &version.natives {
            let expected = match &n.sha1 {
                Some(_) => sha1(&n.sha1, &n.name)?,
                None => self.dl.maven_sha1(&n.url).await?,
            };
            native_tasks.push(Task { url: n.url.clone(), target: inside(&libs, &n.path)?, expected, size: n.size });
        }
        self.dl.download_all(native_tasks, verify, Some(self.progress(t("install.native_libraries", &[])))).await?;

        self.stage(t("install.stage.assets", &[]));
        let assets = self.paths.assets();
        let idx = &version.asset_index;
        let index_file = inside(&assets, &format!("indexes/{}.json", idx.id))?;
        let index_task = Task { url: idx.url.clone(), target: index_file.clone(), expected: sha1(&Some(idx.sha1.clone()), "asset index")?, size: idx.size };
        self.dl.download(&index_task, Verify::Full, &Default::default()).await?;
        self.dl.download_all(mojang::asset_tasks(&index_file, &assets)?, verify, Some(self.progress("Assets".into()))).await?;

        let mut logging_config = None;
        if let Some(f) = version.logging.as_ref().and_then(|l| l.file.as_ref()) {
            let target = inside(&assets, &format!("log_configs/{}", f.id.as_deref().unwrap_or("")))?;
            let task = Task { url: f.url.clone().unwrap_or_default(), target: target.clone(), expected: sha1(&f.sha1, "logging config")?, size: f.size };
            self.dl.download(&task, verify, &Default::default()).await?;
            logging_config = Some(target);
        }
        let java = match java {
            Some(j) => j,
            None => self.resolve_java(&version, java_component, java_override, config, verify).await?,
        };
        std::fs::create_dir_all(&layout.game_dir)?;
        if kind.is_some() {
            std::fs::create_dir_all(layout.game_dir.join("mods"))?;
        }
        fsutil::write_atomically(&marker, version.id.as_bytes())?;
        natives::extract(&version.natives, &libs, &layout.natives_dir())?;
        (self.report)(None, 1.0, String::new());
        Ok(Prepared { version, minecraft_version: mc.to_string(), java, client_jar, layout, logging_config, loader: None })
    }

    /// The loader variant of the Lumora Client (shipped in the bundled folder) if the launcher has it for `mc`.
    pub fn has_lumora_for(&self, kind: loader::Kind, mc: &str) -> bool {
        Bundled::open(self.bundled_dir).is_ok_and(|b| b.contains(&variant_jar_name(mc, kind.lumora_variant())))
    }

    /// The loader variant of the Lumora Client, checked against its SHA-512 from the bundled index.
    pub fn lumora_for(&self, kind: loader::Kind, mc: &str) -> GResult<PathBuf> {
        Bundled::open(self.bundled_dir)?.verified(&variant_jar_name(mc, kind.lumora_variant()))
    }

    async fn resolve_java(&self, version: &Resolved, profile_component: Option<&str>, java_override: Option<&str>, config: &Config, verify: Verify) -> GResult<PathBuf> {
        let custom = java_override.map(str::trim).filter(|j| !j.is_empty()).map(str::to_string).or_else(|| config.java_path());
        let required = version.java_version.as_ref().map(|j| j.major_version).filter(|m| *m > 0).unwrap_or(25);
        let component = match (profile_component, &custom) {
            // newer official runtime than the version asks for (the profile needs it, e.g. for the Lumora client)
            (Some(c), None) => {
                let major = java::component_major(c).unwrap_or(0);
                if major < required {
                    return Err(GameError::new("install.java_too_old", &[&c, &required]));
                }
                c.to_string()
            }
            (_, Some(path)) => {
                let path = PathBuf::from(path);
                let major = java::probe_major(&path).await?;
                if major < required {
                    return Err(GameError::new("install.custom_java_old", &[&major, &version.vanilla_id, &required]));
                }
                return Ok(path);
            }
            (None, None) => version.java_version.as_ref().and_then(|j| j.component.clone()).unwrap_or_else(|| "java-runtime-epsilon".into()),
        };
        let major = java::component_major(&component).unwrap_or(required);
        self.stage(t("install.stage.java", &[&component, &major.to_string()]));
        java::install(self.dl, &self.paths.runtimes(), &component, self.os, verify, Some(self.progress("Java".into()))).await
    }
}

/// File name of a loader variant of the Lumora Client, e.g. `lumora-client-mc1.21.11-fabric.jar`.
pub fn variant_jar_name(mc: &str, variant: &str) -> String {
    format!("lumora-client-mc{mc}-{variant}.jar")
}

/// Brings the Lumora Client into an instance with a mod loader (Java: `LumoraAddon.apply`):
/// - Fabric / Quilt: the bundled jar is added with `-Dfabric.addMods` / `-Dloader.addMods`; nothing is copied.
/// - Forge / NeoForge: a managed copy `mods/lumora-client-mc<v>-forge.jar`, replaced when the launcher brings a new
///   one and removed when the option is off. Only files with exactly this name pattern are touched.
///
/// `jar` None = Lumora is not wanted (managed copies go). Returns the system properties for the game command.
pub fn lumora_addon(game_dir: &std::path::Path, kind: loader::Kind, jar: Option<&std::path::Path>) -> GResult<Vec<String>> {
    static MANAGED: std::sync::LazyLock<regex::Regex> =
        std::sync::LazyLock::new(|| regex::Regex::new(r"^lumora-client-mc[0-9.]+-forge\.jar$").expect("valid regex"));
    let mods = game_dir.join("mods");
    let copy = jar.is_some() && kind.lumora_variant() == "forge";
    let keep = jar.filter(|_| copy).and_then(|j| j.file_name()).map(|n| n.to_string_lossy().to_string());
    if let Ok(entries) = std::fs::read_dir(&mods) {
        for e in entries.flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            if MANAGED.is_match(&name) && Some(&name) != keep.as_ref() {
                std::fs::remove_file(e.path())?;
                log::info!("Removed the Lumora Client copy {name} from {}", mods.display());
            }
        }
    }
    let Some(jar) = jar else { return Ok(Vec::new()) };
    if copy {
        let target = mods.join(keep.unwrap_or_default());
        let same = std::fs::read(&target).ok().zip(std::fs::read(jar).ok()).is_some_and(|(a, b)| a == b);
        if !same {
            fsutil::write_atomically(&target, &std::fs::read(jar)?)?;
            log::info!("Lumora Client for {} placed in {}", kind.id(), target.display());
        }
        return Ok(Vec::new());
    }
    let path = std::path::absolute(jar).unwrap_or_else(|_| jar.to_path_buf()).display().to_string();
    let mut props = vec![format!("-Dfabric.addMods={path}")];
    if kind == loader::Kind::Quilt {
        props.push(format!("-Dloader.addMods={path}")); // Quilt's own name for it
    }
    Ok(props)
}
