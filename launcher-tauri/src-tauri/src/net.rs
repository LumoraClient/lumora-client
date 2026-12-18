//! Shared HTTP client.

use std::time::Duration;

/// `LumoraLauncher/<version>`; distributors may append a contact via `LUMORA_UA_CONTACT` (as in the Java launcher).
pub fn user_agent() -> String {
    let base = format!("LumoraLauncher/{}", env!("CARGO_PKG_VERSION"));
    match std::env::var("LUMORA_UA_CONTACT") {
        Ok(c) if !c.trim().is_empty() => format!("{base} ({})", c.trim()),
        _ => base,
    }
}

pub fn client() -> reqwest::Client {
    reqwest::Client::builder()
        .user_agent(user_agent())
        .connect_timeout(Duration::from_secs(15))
        .timeout(Duration::from_secs(30))
        .https_only(!cfg!(test))
        .build()
        .expect("HTTP client")
}

/// Client for game downloads: no overall timeout (large files; every request sets its own), https only.
pub fn download_client() -> reqwest::Client {
    reqwest::Client::builder()
        .user_agent(user_agent())
        .connect_timeout(Duration::from_secs(15))
        .read_timeout(Duration::from_secs(60))
        .https_only(!cfg!(test))
        .build()
        .expect("HTTP client")
}
