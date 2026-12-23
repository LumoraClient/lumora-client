//! Going back to an earlier build.

use crate::api::{BuildInfo, Status};
use crate::error::Result;
use crate::manager::BuildManager;
use crate::manifest::{Channel, Selection};
use crate::state::Mode;

/// A build to go back to.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Fallback {
    pub build_id: String,
    /// Usable without a download.
    pub installed: bool,
}

impl BuildManager {
    /// The best replacement for a build that is blocked or does not start: the installed build that worked last, then
    /// the one used before, then the newest installed one, and only then one from the server's list.
    pub fn fallback(&self, channel: Channel, bad: &str, available: &[BuildInfo]) -> Option<Fallback> {
        let previous = self.channel(channel).previous;
        let usable = |s: Status| matches!(s, Status::Active | Status::Deprecated);
        let installed = self
            .installed(channel)
            .into_iter()
            .filter(|b| b.manifest.build_id != bad && b.state.info.status != Status::Blocked)
            .max_by_key(|b| (usable(b.state.info.status), b.state.last_worked, previous.as_ref() == Some(&b.manifest.build_id), b.manifest.build_number))
            .map(|b| Fallback { build_id: b.manifest.build_id, installed: true });
        installed.or_else(|| {
            let others = available.iter().filter(|b| b.build_id != bad && usable(b.status));
            others.max_by_key(|b| b.build_number).map(|b| Fallback { build_id: b.build_id.clone(), installed: false })
        })
    }

    /// The player chose this installed build: it becomes the default and automatic updates no longer replace it.
    pub async fn choose(&self, channel: Channel, id: &str, selection: &Selection) -> Result<()> {
        self.activate(channel, id, selection).await?;
        self.set_mode(channel, Mode::Manual)
    }
}
