//! `state/builds.json`: which build is used, what the player chose and what the server last said about each build.
//! It never decides alone whether a build may start: files and signature are checked again every time.

use std::collections::BTreeMap;
use std::path::Path;

use serde::{Deserialize, Serialize};

use crate::api::BuildInfo;
use crate::error::Result;
use crate::layout::write_atomically;
use crate::manifest::Channel;

const SCHEMA: u32 = 1;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Mode {
    /// Always the build the server recommends.
    #[default]
    Automatic,
    /// The build the player chose, until the player changes it.
    Manual,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct ChannelState {
    pub mode: Mode,
    pub active: Option<String>,
    /// Active before that: the first choice when going back.
    pub previous: Option<String>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct BuildState {
    pub info: BuildInfo,
    /// Never removed by the automatic clean-up.
    pub protected: bool,
    /// Last successful game start, seconds since 1970; 0: never.
    pub last_worked: u64,
    /// Failed game starts in a row.
    pub failures: u32,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct State {
    schema: u32,
    #[serde(default)]
    pub channels: BTreeMap<Channel, ChannelState>,
    /// Key: `<channel>/<build id>`.
    #[serde(default)]
    pub builds: BTreeMap<String, BuildState>,
}

impl Default for State {
    fn default() -> Self {
        Self { schema: SCHEMA, channels: BTreeMap::new(), builds: BTreeMap::new() }
    }
}

impl State {
    /// A damaged file (or one of a newer launcher) is kept next to the new one; the installed builds are found again
    /// from their folders.
    pub fn load(file: &Path) -> Self {
        let Ok(text) = std::fs::read(file) else { return Self::default() };
        match serde_json::from_slice::<State>(&text) {
            Ok(s) if s.schema == SCHEMA => s,
            _ => {
                log::warn!("State of the builds not readable, starting a new one");
                let _ = std::fs::rename(file, file.with_extension("json.broken"));
                Self::default()
            }
        }
    }

    pub fn save(&self, file: &Path) -> Result<()> {
        write_atomically(file, &serde_json::to_vec_pretty(self).map_err(std::io::Error::other)?)
    }

    pub fn key(channel: Channel, id: &str) -> String {
        format!("{}/{id}", channel.id())
    }

    pub fn build(&self, channel: Channel, id: &str) -> Option<&BuildState> {
        self.builds.get(&Self::key(channel, id))
    }

    pub fn channel(&self, channel: Channel) -> ChannelState {
        self.channels.get(&channel).cloned().unwrap_or_default()
    }
}
