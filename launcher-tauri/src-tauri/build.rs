fn main() {
    // one version number for launcher, client and releases: lumora.version in gradle.properties
    let props = "../../gradle.properties";
    println!("cargo:rerun-if-changed={props}");
    let text = std::fs::read_to_string(props).expect("gradle.properties of the project");
    let version = text.lines().find_map(|l| l.trim().strip_prefix("lumora.version=")).expect("lumora.version in gradle.properties").trim();
    println!("cargo:rustc-env=LUMORA_VERSION={version}");
    tauri_build::build()
}
