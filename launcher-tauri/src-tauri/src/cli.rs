//! Commands without a window, for CI and development (use `LUMORA_HOME` for a test folder):
//! - `--version`
//! - `--install-only [--profile <id>] [--repair]`: downloads and checks everything, does not start
//! - `--smoke-test [--profile <id>] [--timeout <seconds>]`: installs, starts the profile in Minecraft's official demo
//!   mode (no account) and waits until the client reports the title screen and quits; exit code 0 = passed

use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use tokio::sync::mpsc;

use crate::game::error::GResult;
use crate::game::launch::Identity;
use crate::game::{Emit, Game, PlayEvent};
use crate::paths::LauncherPaths;

fn option<'a>(args: &'a [String], name: &str) -> Option<&'a str> {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1)).map(String::as_str)
}

/// Runs the command in `args`, if there is one; its exit code.
pub fn run(args: &[String], paths: &LauncherPaths, bundled: &Path) -> Option<i32> {
    let has = |a: &str| args.iter().any(|x| x == a);
    if has("--version") {
        println!("Lumora Launcher {}", crate::VERSION);
        return Some(0);
    }
    let smoke = has("--smoke-test");
    if !smoke && !has("--install-only") {
        return None;
    }
    let timeout = option(args, "--timeout").and_then(|s| s.parse().ok()).unwrap_or(600);
    let runtime = match tokio::runtime::Runtime::new() {
        Ok(r) => r,
        Err(e) => {
            eprintln!("FAILED: {e}");
            return Some(1);
        }
    };
    let result = runtime.block_on(async {
        let mut game = Game::new(paths.clone(), crate::net::download_client(), bundled.to_path_buf());
        let profile = option(args, "--profile").map_or_else(|| game.catalog().default_profile.clone(), str::to_string);
        if smoke {
            smoke_test(&mut game, &profile, has("--repair"), Duration::from_secs(timeout)).await
        } else {
            game.install_only(&profile, has("--repair"), progress()).await.map(|java| format!("OK: {profile} installed, java={}", java.display())).map_err(|e| e.to_string())
        }
    });
    Some(match result {
        Ok(text) => {
            println!("{text}");
            0
        }
        Err(text) => {
            println!("FAILED: {text}");
            1
        }
    })
}

/// Prints every new stage once.
fn progress() -> Emit {
    let last = std::sync::Mutex::new(String::new());
    Arc::new(move |e: PlayEvent| {
        let mut last = last.lock().unwrap_or_else(|e| e.into_inner());
        if !e.stage.is_empty() && *last != e.stage {
            println!("[{}] {}", e.state, e.stage);
            *last = e.stage;
        }
    })
}

async fn smoke_test(game: &mut Game, profile: &str, repair: bool, timeout: Duration) -> Result<String, String> {
    let report = game.config().1.root().join("diagnostics").join(format!("smoke-{profile}.json"));
    let _ = std::fs::remove_file(&report);
    std::fs::create_dir_all(report.with_file_name("")).map_err(|e| e.to_string())?;
    game.smoke_report = Some(report.clone());
    let (tx, mut rx) = mpsc::unbounded_channel();
    let show = progress();
    let emit: Emit = Arc::new(move |e: PlayEvent| {
        if e.state == "exited" {
            let _ = tx.send(e.clone());
        }
        show(e);
    });
    let demo = || async {
        // no account: Minecraft's own demo mode needs none
        let id = "00000000000040008000000000000000".to_string();
        GResult::Ok(Identity { username: "LumoraSmoke".into(), uuid: id, access_token: "0".into(), xuid: None, demo: true })
    };
    let pid = game.play(profile, repair, None, emit, demo).await.map_err(|e| e.to_string())?;
    let exit = match tokio::time::timeout(timeout, rx.recv()).await {
        Ok(e) => e.ok_or("the game's end was not reported")?,
        Err(_) => {
            game.stop(pid);
            return Err(format!("no result after {} s, game stopped", timeout.as_secs()));
        }
    };
    let text = std::fs::read_to_string(&report).map_err(|_| format!("no report, exit code {:?}, see {}", exit.exit_code, exit.output_log.unwrap_or_default()))?;
    println!("{text}");
    let doc: serde_json::Value = serde_json::from_str(&text).map_err(|e| format!("unreadable report: {e}"))?;
    let verdict = doc["smokeTest"].as_str().unwrap_or("no verdict in the report");
    if exit.exit_code != Some(0) || !verdict.starts_with("PASSED") {
        return Err(format!("exit code {:?}, {verdict}", exit.exit_code));
    }
    Ok(format!("SMOKE TEST PASSED: {profile}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_known_commands_run_without_a_window() {
        let args = |s: &str| s.split(' ').map(str::to_string).collect::<Vec<_>>();
        let p = LauncherPaths::new("nowhere".into());
        assert_eq!(run(&args("x --tray"), &p, Path::new("b")), None);
        assert_eq!(run(&args("x --version"), &p, Path::new("b")), Some(0));
        assert_eq!(option(&args("x --profile 26.3 --timeout"), "--profile"), Some("26.3"));
        assert_eq!(option(&args("x --profile 26.3 --timeout"), "--timeout"), None);
    }
}
