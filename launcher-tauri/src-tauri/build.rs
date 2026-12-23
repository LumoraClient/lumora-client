fn main() {
    // one version number for launcher, client and releases: lumora.version in gradle.properties
    let props = "../../gradle.properties";
    println!("cargo:rerun-if-changed={props}");
    let text = std::fs::read_to_string(props).expect("gradle.properties of the project");
    let get = |key: &str| {
        let line = text.lines().find_map(|l| l.trim().strip_prefix(key)?.strip_prefix('='));
        line.unwrap_or_else(|| panic!("{key} in gradle.properties")).trim().to_string()
    };
    println!("cargo:rustc-env=LUMORA_VERSION={}", get("lumora.version"));
    // data format of the client shipped in `bundled/`
    println!("cargo:rustc-env=LUMORA_DATA_SCHEMA={}", get("lumora.dataSchemaVersion"));
    tauri_build::build()
}
