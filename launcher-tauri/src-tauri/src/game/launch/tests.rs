use super::*;
use crate::game::mojang::{AssetIndexRef, Download, LoggingEntry, ResolvedLibrary};
use serde_json::json;

fn win() -> Os {
    Os { name: "windows", arch: "x86_64", version: "10.0".into(), arm64: false, bits64: true }
}

fn version(modern: bool) -> Resolved {
    let (jvm, game) = if modern {
        (
            vec![json!({"rules": [{"action": "allow", "os": {"name": "osx"}}], "value": ["-XstartOnFirstThread"]}), json!("-cp"), json!("${classpath}")],
            vec![
                json!("--username"), json!("${auth_player_name}"), json!("--accessToken"), json!("${auth_access_token}"),
                json!({"rules": [{"action": "allow", "features": {"has_custom_resolution": true}}], "value": ["--width", "${resolution_width}", "--height", "${resolution_height}"]}),
                json!({"rules": [{"action": "allow", "features": {"is_quick_play_singleplayer": true}}], "value": ["--quickPlaySingleplayer", "${quickPlaySingleplayer}"]}),
                json!("${unknown_only}"),
            ],
        )
    } else {
        (vec![json!("-cp"), json!("${classpath}")], vec![json!("--userProperties"), json!("${user_properties}")])
    };
    Resolved {
        id: "1.21.11".into(),
        vanilla_id: "1.21.11".into(),
        kind: Some("release".into()),
        main_class: "net.minecraft.client.main.Main".into(),
        jvm_args: jvm,
        game_args: game,
        libraries: vec![ResolvedLibrary { name: "a:b:1".into(), path: "a/b/1/b-1.jar".into(), url: None, sha1: None, size: 0 }],
        natives: vec![],
        asset_index: AssetIndexRef { id: "29".into(), sha1: String::new(), size: 0, url: String::new() },
        client_jar: Download::default(),
        java_version: None,
        logging: Some(LoggingEntry { argument: Some("-Dlog4j.configurationFile=${path}".into()), file: None }),
    }
}

fn identity() -> Identity {
    Identity { username: "Steve".into(), uuid: "0123".into(), access_token: "secret-token-123".into(), xuid: None, demo: false }
}

#[test]
fn builds_lumora_loader_command() {
    let v = version(true);
    let id = identity();
    let loader = Loader { jar: "bundled/lumora-loader.jar".into(), jars: vec!["c/lumora.jar".into()], mappings: Some("m.txt".into()) };
    let log_cfg = PathBuf::from("log.xml");
    let r = Request {
        version: &v,
        java: Path::new("java/bin/javaw.exe"),
        libraries: Path::new("libs"),
        client_jar: Path::new("versions/1.21.11/1.21.11.jar"),
        assets: Path::new("assets"),
        game_dir: Path::new("game"),
        natives: Path::new("natives"),
        logging_config: Some(&log_cfg),
        identity: &id,
        min_memory_mb: 1024,
        max_memory_mb: 4096,
        extra_jvm_args: vec!["-XX:+UseG1GC".into()],
        window: Some((1280, 720)),
        system_properties: vec!["-Dlumora.profile=1.21.11".into()],
        loader: Some(&loader),
        quick_play: None,
    };
    // LWJGL 3 on macOS: only with the option Mojang lists for it, on both architectures
    let mac = Os { name: "osx", arch: "arm64", version: String::new(), arm64: true, bits64: true };
    for os in [mac.as_intel(), mac] {
        assert_eq!(build(&r, &os).iter().filter(|a| *a == "-XstartOnFirstThread").count(), 1);
    }
    let cmd = build(&r, &win());
    let pos = |s: &str| cmd.iter().position(|a| a == s).unwrap_or_else(|| panic!("{s} missing in {cmd:?}"));
    assert_eq!(cmd[1], "-Xms1024M");
    assert_eq!(cmd[3], "-Dlumora.profile=1.21.11");
    assert!(cmd[4].starts_with("-Dlumora.loader.game=") && cmd[4].ends_with("1.21.11.jar"));
    assert!(cmd.iter().any(|a| a == "-Dlumora.loader.target=net.minecraft.client.main.Main"));
    assert!(cmd.iter().any(|a| a.starts_with("-Dlumora.loader.mappings=")));
    assert!(pos("-XX:+UseG1GC") < pos("-cp"));
    assert!(cmd.iter().any(|a| a.starts_with("-Dlog4j.configurationFile=") && a.ends_with("log.xml")));
    assert!(!cmd.iter().any(|a| a == "-XstartOnFirstThread"));
    let cp = &cmd[pos("-cp") + 1];
    assert!(cp.contains("lumora-loader.jar") && cp.contains("b-1.jar") && !cp.contains("1.21.11.jar"));
    assert!(pos(LOADER_MAIN) > pos("-cp"));
    assert_eq!(cmd[pos("--width") + 1], "1280");
    assert!(!cmd.iter().any(|a| a == "--quickPlaySingleplayer"));
    assert_eq!(cmd.last().unwrap(), "720", "unknown-only placeholder dropped");
    let logged = redact_command(&cmd, &id.access_token);
    assert!(!logged.contains("secret-token-123"));
    assert!(logged.contains("--accessToken <redacted>"));
}

#[test]
fn vanilla_classpath_ends_with_client_jar() {
    let v = version(false);
    let id = identity();
    let r = Request {
        version: &v,
        java: Path::new("j"),
        libraries: Path::new("libs"),
        client_jar: Path::new("client.jar"),
        assets: Path::new("a"),
        game_dir: Path::new("g"),
        natives: Path::new("n"),
        logging_config: None,
        identity: &id,
        min_memory_mb: 512,
        max_memory_mb: 1024,
        extra_jvm_args: vec![],
        window: None,
        system_properties: vec![],
        loader: None,
        quick_play: None,
    };
    let cmd = build(&r, &win());
    let cp = cmd.iter().position(|a| a == "-cp").map(|i| &cmd[i + 1]).unwrap();
    assert!(cp.ends_with("client.jar"));
    assert!(cmd.contains(&"net.minecraft.client.main.Main".to_string()));
    assert_eq!(cmd.last().unwrap(), "{}");
}

#[test]
fn graphics_backend_only_for_new_versions() {
    let d = tempfile::tempdir().unwrap();
    assert!(!apply_graphics_backend(d.path(), "26.1.2", "vulkan").unwrap());
    assert!(!apply_graphics_backend(d.path(), "26.3", "default").unwrap());
    std::fs::write(d.path().join("options.txt"), "fov:0.5\npreferredGraphicsBackend:\"opengl\"\n").unwrap();
    assert!(apply_graphics_backend(d.path(), "26.3", "vulkan").unwrap());
    assert_eq!(std::fs::read_to_string(d.path().join("options.txt")).unwrap(), "fov:0.5\npreferredGraphicsBackend:\"vulkan\"\n");
    assert!(!apply_graphics_backend(d.path(), "26.3", "vulkan").unwrap());
    assert!(graphics_backend_supported("27.0") && !graphics_backend_supported("1.21.11"));
}

#[test]
fn layout_follows_instance_choice() {
    let d = tempfile::tempdir().unwrap();
    let f = d.path().join("launcher.json");
    std::fs::write(&f, r#"{"standardGameDir":"STD","instances":{"own":{"own":true,"sharedSettings":false}}}"#).unwrap();
    let c = Config::load(&f);
    let p = LauncherPaths::new(PathBuf::from("R"));
    let shared = Layout::of(&p, &c, "26.3");
    assert_eq!(shared.game_dir, PathBuf::from("STD"));
    assert_eq!(shared.version_dir, PathBuf::from("R").join("data").join("26.3"));
    assert_eq!(shared.lumora_dir, PathBuf::from("R").join("data").join("shared"));
    let own = Layout::of(&p, &c, "own");
    assert_eq!(own.game_dir, PathBuf::from("R").join("instances").join("own"));
    assert_eq!(own.lumora_dir, own.version_dir);
    assert_eq!(own.status_file("-2"), own.version_dir.join(".lumora").join("status-2.json"));
}

#[test]
fn performance_flags_respect_own_collector() {
    let d = tempfile::tempdir().unwrap();
    let f = d.path().join("launcher.json");
    std::fs::write(&f, r#"{"extraJvmArgs":["-XX:+UseZGC"],"heapDumpOnOom":true,"debugMode":"listen"}"#).unwrap();
    let a = option_jvm_args(&Config::load(&f), Path::new("diag"));
    assert!(!a.iter().any(|x| x == "-XX:+UseG1GC"));
    assert!(a.iter().any(|x| x == "-XX:+HeapDumpOnOutOfMemoryError"));
    assert!(a.iter().any(|x| x.contains("server=y") && x.ends_with("address=127.0.0.1:5005")));
}

#[test]
fn theme_seed_applies_once() {
    let d = tempfile::tempdir().unwrap();
    let f = d.path().join("launcher.json");
    std::fs::write(&f, r#"{"gameTheme":"vanilla","gameThemeSeed":"run-1"}"#).unwrap();
    let lumora = d.path().join("lumora");
    std::fs::create_dir_all(lumora.join("config").join("lumora")).unwrap();
    std::fs::write(lumora.join("config").join("lumora").join("addons.json"), r#"{"disabled":["other"],"x":1}"#).unwrap();
    seed_theme(&lumora, &Config::load(&f));
    let addons: Value = serde_json::from_str(&std::fs::read_to_string(lumora.join("config/lumora/addons.json")).unwrap()).unwrap();
    assert_eq!(addons["disabled"].as_array().unwrap().len(), 4);
    assert_eq!(addons["x"], 1);
    let client: Value = serde_json::from_str(&std::fs::read_to_string(lumora.join("config/lumora-client.json")).unwrap()).unwrap();
    assert_eq!(client["theme"], "vanilla");
    // the player changes it in the game; the same seed is not applied again
    std::fs::write(lumora.join("config/lumora-client.json"), r#"{"theme":"lumora"}"#).unwrap();
    seed_theme(&lumora, &Config::load(&f));
    assert!(std::fs::read_to_string(lumora.join("config/lumora-client.json")).unwrap().contains("\"lumora\""));
}

#[test]
fn carries_lumora_settings_into_an_empty_folder_only() {
    let dir = tempfile::tempdir().unwrap();
    let from = Layout { game_dir: dir.path().join("g"), version_dir: dir.path().join("v"), lumora_dir: dir.path().join("shared") };
    let to = Layout { lumora_dir: dir.path().join("own"), ..from.clone() };
    std::fs::create_dir_all(from.lumora_dir.join("config/hud")).unwrap();
    std::fs::write(from.lumora_dir.join("config/hud/layout.json"), "{}").unwrap();
    std::fs::create_dir_all(to.lumora_dir.join("addons")).unwrap();
    std::fs::create_dir_all(to.lumora_dir.join("config.copying/stale")).unwrap();
    std::fs::create_dir_all(from.lumora_dir.join("addons")).unwrap();
    std::fs::write(from.lumora_dir.join("addons/a.jar"), "x").unwrap();

    let copied = carry_settings(&from, &to).unwrap();
    assert_eq!(copied, vec!["config"]);
    assert_eq!(std::fs::read_to_string(to.lumora_dir.join("config/hud/layout.json")).unwrap(), "{}");
    assert!(!to.lumora_dir.join("config.copying").exists());
    // an existing folder is never overwritten
    assert!(!to.lumora_dir.join("addons/a.jar").exists());
    assert!(carry_settings(&from, &from).unwrap().is_empty());
}

#[test]
fn the_world_of_a_friend_is_joined_by_the_game() {
    const FRIEND: &str = "069a79f444e94726a5befca90e38aaf5";
    let d = tempfile::tempdir().unwrap();
    let p = d.path();
    let v = version(true);
    let q = QuickPlay::World(FRIEND.into());
    let identity = Identity { username: "Steve".into(), uuid: "u".into(), access_token: "t".into(), xuid: None, demo: false };
    let r = Request {
        version: &v,
        java: p,
        libraries: p,
        client_jar: p,
        assets: p,
        game_dir: p,
        natives: p,
        logging_config: None,
        identity: &identity,
        min_memory_mb: 512,
        max_memory_mb: 1024,
        extra_jvm_args: vec![],
        window: None,
        system_properties: vec![],
        loader: None,
        quick_play: Some(&q),
    };
    let cmd = build(&r, &win());
    let main = cmd.iter().position(|a| *a == v.main_class).unwrap();
    assert!(cmd[..main].contains(&format!("-Dlumora.joinWorld={FRIEND}")));
    assert!(!cmd.iter().any(|a| a.starts_with("--quickPlay") || a == "--server"));
    assert!(q.valid());
    assert!(!QuickPlay::World("play.example.net".into()).valid());
    assert!(serde_json::from_value::<QuickPlay>(json!({"kind": "world", "target": FRIEND})).unwrap() == q);
}
