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
use super::mojang::{self, inside, Os, Resolved};
use super::natives;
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

    pub async fn prepare(&self, profile: &Profile, lumora: bool, layout: Layout, config: &Config, repair: bool) -> GResult<Prepared> {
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

        let java = self.resolve_java(&version, if lumora { profile.java_component.as_deref() } else { None }, config, verify).await?;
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
        // resource packs of own instances follow with the Modrinth downloads (stage 4)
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

    async fn resolve_java(&self, version: &Resolved, profile_component: Option<&str>, config: &Config, verify: Verify) -> GResult<PathBuf> {
        let custom = config.java_path();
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
                    return Err(GameError::new("install.custom_java_old", &[&major, &version.id, &required]));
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
