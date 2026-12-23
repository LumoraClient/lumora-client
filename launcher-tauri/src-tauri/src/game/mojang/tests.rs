use super::*;
use serde_json::json;

fn win() -> Os {
    Os { name: "windows", arch: "x86_64", version: "10.0".into(), arm64: false, bits64: true }
}

fn rule(v: Value) -> Rule {
    serde_json::from_value(v).unwrap()
}

#[test]
fn rules_follow_mojang_semantics() {
    let os = win();
    let none = HashMap::new();
    assert!(allowed(None, &os, &none));
    let only_osx = vec![rule(json!({"action": "allow", "os": {"name": "osx"}}))];
    assert!(!allowed(Some(&only_osx), &os, &none));
    let not_osx = vec![rule(json!({"action": "allow"})), rule(json!({"action": "disallow", "os": {"name": "osx"}}))];
    assert!(allowed(Some(&not_osx), &os, &none));
    let x86 = vec![rule(json!({"action": "allow", "os": {"arch": "x86"}}))];
    assert!(!allowed(Some(&x86), &os, &none));
    let win10 = vec![rule(json!({"action": "allow", "os": {"name": "windows", "version": "^10\\."}}))];
    assert!(allowed(Some(&win10), &os, &none));
    let demo = vec![rule(json!({"action": "allow", "features": {"is_demo_user": true}}))];
    assert!(!allowed(Some(&demo), &os, &none));
    assert!(allowed(Some(&demo), &os, &HashMap::from([("is_demo_user", true)])));
}

#[test]
fn maven_paths() {
    let m = Maven::parse("org.lwjgl:lwjgl:3.3.3:natives-windows").unwrap();
    assert_eq!(m.path(), "org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3-natives-windows.jar");
    assert_eq!(Maven::parse("a.b:c:1@zip").unwrap().file_name(), "c-1.zip");
    assert!(Maven::parse("a:../b:1").is_err());
    assert!(Maven::parse("a:b").is_err());
}

fn dl(path: &str) -> Value {
    json!({"path": path, "sha1": "a9993e364706816aba3e25717850c26c9cd0d89d", "size": 3, "url": format!("https://libraries.minecraft.net/{path}")})
}

#[test]
fn resolves_legacy_version_with_natives() {
    let v: VersionJson = serde_json::from_value(json!({
        "id": "1.8.9", "type": "release", "mainClass": "net.minecraft.client.main.Main",
        "minecraftArguments": "--username ${auth_player_name} --version ${version_name}",
        "assetIndex": {"id": "1.8", "sha1": "a9993e364706816aba3e25717850c26c9cd0d89d", "size": 1, "url": "https://piston-meta.mojang.com/1.8.json"},
        "downloads": {"client": {"sha1": "a9993e364706816aba3e25717850c26c9cd0d89d", "size": 3, "url": "https://piston-data.mojang.com/client.jar"}},
        "libraries": [
            {"name": "com.mojang:netty:1.6", "downloads": {"artifact": dl("com/mojang/netty/1.6/netty-1.6.jar")}},
            {"name": "org.lwjgl.lwjgl:lwjgl-platform:2.9.4", "natives": {"windows": "natives-windows-${arch}", "osx": "natives-osx"},
             "extract": {"exclude": ["META-INF/"]},
             "downloads": {"classifiers": {"natives-windows-64": dl("org/lwjgl/lwjgl/lwjgl-platform/2.9.4/lwjgl-platform-2.9.4-natives-windows-64.jar")}}},
            {"name": "ca.weblite:java-objc-bridge:1.0.0", "rules": [{"action": "allow", "os": {"name": "osx"}}], "downloads": {"artifact": dl("x.jar")}},
            {"name": "com.mojang:netty:1.6", "downloads": {"artifact": dl("dup.jar")}}
        ]
    })).unwrap();
    let r = Resolved::new(&v, &win()).unwrap();
    assert_eq!(r.libraries.len(), 1, "osx-only and duplicate dropped");
    assert_eq!(r.natives.len(), 1);
    assert!(r.natives[0].path.ends_with("natives-windows-64.jar"));
    assert_eq!(r.natives[0].excludes, vec!["META-INF/".to_string()]);
    assert_eq!(r.jvm_args.len(), 5, "legacy JVM defaults");
    assert_eq!(r.game_args.len(), 4);
}

#[test]
fn mac_versions_bring_the_natives_of_the_architecture_they_run_as() {
    let arm = Os { name: "osx", arch: "arm64", version: String::new(), arm64: true, bits64: true };
    let osx = json!([{"action": "allow", "os": {"name": "osx"}}]);
    let version = |id: &str, libraries: Value| -> VersionJson {
        let hash = "a9993e364706816aba3e25717850c26c9cd0d89d";
        serde_json::from_value(json!({
            "id": id, "mainClass": "m", "minecraftArguments": "--username x", "libraries": libraries,
            "assetIndex": {"id": "1", "sha1": hash, "url": "https://piston-meta.mojang.com/1.json"},
            "downloads": {"client": {"sha1": hash, "url": "https://piston-data.mojang.com/client.jar"}}
        }))
        .unwrap()
    };
    // 1.19 and newer: both architectures are on the class path, LWJGL picks the one of the running Java
    let jar = |c: &str| json!({"name": format!("org.lwjgl:lwjgl:3.3.3:{c}"), "rules": osx, "downloads": {"artifact": dl(&format!("{c}.jar"))}});
    let new = version("1.21.1", json!([jar("natives-macos"), jar("natives-macos-arm64")]));
    assert!(new.runs_on_apple_silicon());
    for os in [arm.clone(), arm.as_intel()] {
        assert_eq!(Resolved::new(&new, &os).unwrap().libraries.len(), 2);
    }
    // 1.13 to 1.18 and LWJGL 2: Intel only
    let natives = |name: &str, c: &str| json!([{"name": name, "natives": {"osx": c}, "rules": osx, "downloads": {"classifiers": {c: dl(&format!("{c}.jar"))}}}]);
    for (id, name, classifier) in [("1.18.2", "org.lwjgl:lwjgl:3.2.1", "natives-macos"), ("1.8.9", "org.lwjgl.lwjgl:lwjgl-platform:2.9.2", "natives-osx")] {
        let old = version(id, natives(name, classifier));
        assert!(!old.runs_on_apple_silicon());
        let r = Resolved::new(&old, &arm.as_intel()).unwrap();
        assert_eq!((r.natives.len(), r.natives[0].path.as_str()), (1, format!("{classifier}.jar").as_str()));
        assert!(!r.jvm_args.iter().any(|a| a == "-XstartOnFirstThread"), "LWJGL 2 must not get it, newer versions list it themselves");
    }
    assert_eq!((arm.java_runtime_platform(), arm.as_intel().java_runtime_platform()), ("mac-os-arm64", "mac-os"));
    assert!(arm.apple_silicon() && !arm.as_intel().apple_silicon() && !win().apple_silicon());
}

#[test]
fn rejects_unsafe_metadata_paths() {
    let b = Path::new("base");
    assert!(inside(b, "a/b.jar").is_ok());
    assert!(inside(b, "../x").is_err());
    assert!(inside(b, "C:/x").is_err() || cfg!(not(windows)));
    assert!(inside(b, "").is_err());
}

#[test]
fn asset_tasks_dedupe_and_validate() {
    let d = tempfile::tempdir().unwrap();
    let idx = d.path().join("i.json");
    let h = "a9993e364706816aba3e25717850c26c9cd0d89d";
    std::fs::write(&idx, json!({"objects": {"a": {"hash": h, "size": 3}, "b": {"hash": h, "size": 3}}}).to_string()).unwrap();
    let t = asset_tasks(&idx, d.path()).unwrap();
    assert_eq!(t.len(), 1);
    assert_eq!(t[0].url, format!("{RESOURCES}a9/{h}"));
    std::fs::write(&idx, json!({"objects": {"a": {"hash": "../../x", "size": 3}}}).to_string()).unwrap();
    assert!(asset_tasks(&idx, d.path()).is_err());
}

#[test]
fn merges_loader_profile_over_vanilla() {
    let lib = |name: &str, path: &str| json!({"name": name, "downloads": {"artifact": {"path": path, "url": format!("https://libraries.minecraft.net/{path}"), "sha1": "0123456789012345678901234567890123456789", "size": 1}}});
    let parent: VersionJson = serde_json::from_value(json!({
        "id": "1.21.1", "mainClass": "net.minecraft.client.main.Main",
        "arguments": {"game": ["--username", "${auth_player_name}"], "jvm": ["-cp", "${classpath}"]},
        "libraries": [lib("org.ow2.asm:asm:9.6", "org/ow2/asm/asm/9.6/asm-9.6.jar"), lib("com.mojang:brigadier:1.3.10", "b.jar")],
        "assetIndex": {"id": "17", "sha1": "0123456789012345678901234567890123456789", "size": 1, "url": "https://piston-meta.mojang.com/x.json"},
        "downloads": {"client": {"sha1": "0123456789012345678901234567890123456789", "size": 1, "url": "https://piston-data.mojang.com/c.jar"}}
    }))
    .unwrap();
    let child: VersionJson = serde_json::from_value(json!({
        "id": "fabric-loader-0.16.9-1.21.1", "inheritsFrom": "1.21.1", "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
        "arguments": {"game": [], "jvm": ["-DFabricMcEmu= net.minecraft.client.main.Main "]},
        "libraries": [{"name": "org.ow2.asm:asm:9.7", "url": "https://maven.fabricmc.net/"}, {"name": "net.fabricmc:fabric-loader:0.16.9", "url": "https://maven.fabricmc.net/"}]
    }))
    .unwrap();
    let r = Resolved::merge(Some(&child), &parent, &win()).unwrap();
    assert_eq!(r.id, "fabric-loader-0.16.9-1.21.1");
    assert_eq!(r.vanilla_id, "1.21.1");
    assert_eq!(r.main_class, "net.fabricmc.loader.impl.launch.knot.KnotClient");
    let names: Vec<_> = r.libraries.iter().map(|l| l.name.as_str()).collect();
    assert_eq!(names, ["org.ow2.asm:asm:9.7", "net.fabricmc:fabric-loader:0.16.9", "com.mojang:brigadier:1.3.10"]);
    assert_eq!(r.libraries[0].url.as_deref(), Some("https://maven.fabricmc.net/org/ow2/asm/asm/9.7/asm-9.7.jar"));
    assert!(r.libraries[0].sha1.is_none());
    assert_eq!(r.jvm_args.len(), 3);
    let mut wrong = child.clone();
    wrong.inherits_from = Some("1.20.1".into());
    assert!(Resolved::merge(Some(&wrong), &parent, &win()).is_err());
}
