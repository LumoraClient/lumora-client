//! Which build a channel offers, and the update to it.

use crate::api::{BuildInfo, ReleaseApi, Status};
use crate::error::{Error, Result};
use crate::manager::{BuildManager, Sources};
use crate::manifest::{Channel, Selection};
use crate::state::{Mode, State};

/// The build new players get: the recommended one, otherwise the active one with the highest number. The id says
/// nothing about the order.
pub fn newest(builds: &[BuildInfo]) -> Option<&BuildInfo> {
    builds.iter().filter(|b| b.status == Status::Active).max_by_key(|b| (b.recommended, b.build_number))
}

impl BuildManager {
    /// The open snapshot keeps its id until it is released, new content comes with a higher number: whether the server
    /// has newer content for this installed build. Released versions never change.
    pub fn replaced(&self, channel: Channel, offered: &BuildInfo) -> bool {
        channel == Channel::Snapshot && self.manifest(channel, &offered.build_id).is_ok_and(|have| have.build_number < offered.build_number)
    }

    /// Whether games start with exactly this build.
    pub fn in_use(&self, channel: Channel, offered: &BuildInfo) -> bool {
        self.channel(channel).active.as_ref() == Some(&offered.build_id) && !self.replaced(channel, offered)
    }

    /// Asks the server for the builds of a channel and remembers what it says about the installed ones (withdrawn,
    /// blocked, known bugs), so that also counts without a connection.
    pub async fn refresh(&self, api: &ReleaseApi, channel: Channel) -> Result<Vec<BuildInfo>> {
        let builds = api.builds(channel).await?;
        // what it says about newer content does not describe the installed one
        let same: Vec<&BuildInfo> = builds.iter().filter(|b| !self.replaced(channel, b)).collect();
        let changed = {
            let s = self.state();
            same.iter().any(|b| s.build(channel, &b.build_id).is_some_and(|have| have.info != **b))
        };
        if changed {
            self.change(|s| {
                for b in &same {
                    if let Some(have) = s.builds.get_mut(&State::key(channel, &b.build_id)) {
                        have.info = (*b).clone();
                    }
                }
            })?;
        }
        Ok(builds)
    }

    /// Loads, checks and installs one build; it is not activated.
    pub async fn install_from_server(&self, channel: Channel, info: &BuildInfo, selection: &Selection, from: &Sources<'_>) -> Result<()> {
        if info.status == Status::Blocked {
            return Err(Error::Blocked(info.build_id.clone()));
        }
        let api = from.api.ok_or(Error::NotFound)?;
        let (bytes, signature) = api.manifest(channel, &info.build_id).await?;
        self.install(channel, &info.build_id, (&bytes, &signature), selection, from).await?;
        self.change(|s| s.builds.entry(State::key(channel, &info.build_id)).or_default().info = info.clone())
    }

    /// The automatic update: installs the newest build completely and only then activates it. The build used so far
    /// stays installed. Returns the new build id, or none if nothing changed. In manual mode the player's choice stays, also
    /// the choice to use no installed build but the one shipped with the launcher.
    pub async fn update(&self, channel: Channel, selection: &Selection, from: &Sources<'_>) -> Result<Option<String>> {
        let api = from.api.ok_or(Error::NotFound)?;
        let builds = self.refresh(api, channel).await?;
        let now = self.channel(channel);
        let Some(target) = newest(&builds).filter(|b| !self.in_use(channel, b)) else { return Ok(None) };
        if now.mode == Mode::Manual {
            return Ok(None);
        }
        self.install_from_server(channel, target, selection, from).await?;
        // the player may have chosen a build while this one was loading
        if self.channel(channel).mode == Mode::Manual {
            return Ok(None);
        }
        self.activate(channel, &target.build_id, selection).await?;
        Ok(Some(target.build_id.clone()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn b(id: &str, n: u64, status: Status, recommended: bool) -> BuildInfo {
        BuildInfo { build_id: id.into(), build_number: n, status, recommended, ..Default::default() }
    }

    #[test]
    fn newest_goes_by_number_and_recommendation() {
        use Status::*;
        let list = [b("z1", 1, Active, false), b("a9", 3, Active, false), b("m5", 4, Withdrawn, false), b("k2", 5, Blocked, true), b("d1", 6, Draft, false)];
        assert_eq!(newest(&list).unwrap().build_id, "a9");
        let central_rollback = [b("0.3.4", 4, Active, false), b("0.3.3", 3, Active, true)];
        assert_eq!(newest(&central_rollback).unwrap().build_id, "0.3.3");
        assert!(newest(&[b("x", 1, Withdrawn, true)]).is_none());
    }
}
