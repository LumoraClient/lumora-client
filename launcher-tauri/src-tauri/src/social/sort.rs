//! The order of the friends list. Every friend has one position for all views; moving one changes only that one as long as
//! there is a gap between its neighbours.

use std::cmp::Reverse;
use std::collections::HashMap;

use serde::{Deserialize, Serialize};

use super::model::{Folder, Friend, FriendMeta};
use super::rules;

/// Changes to one friend; what is None stays as it is.
#[derive(Clone, Debug, Default, PartialEq, Deserialize, Serialize)]
pub struct MetaPatch {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub favorite: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub pinned: Option<bool>,
    #[serde(skip_deserializing, skip_serializing_if = "Option::is_none")]
    pub position: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub color: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub folders: Option<Vec<u32>>,
}

/// The new neighbours of a friend as the player sees them; None at the end of a section.
#[derive(Clone, Debug, Default, Deserialize)]
pub struct Place {
    pub after: Option<String>,
    pub before: Option<String>,
}

#[derive(Debug, PartialEq)]
pub enum Placing {
    Position(i64),
    /// No gap left: everybody in the new order.
    Renumber(Vec<String>),
}

/// By position; those with the same one (at first everybody) online first, then by name. The page sorts the same way.
pub fn order(friends: &HashMap<String, Friend>, metas: &HashMap<String, FriendMeta>) -> Vec<String> {
    let mut l: Vec<&Friend> = friends.values().collect();
    l.sort_by_cached_key(|f| {
        let position = metas.get(&f.profile.uuid).map_or(0, |m| m.position);
        (position, Reverse(f.presence.state), f.profile.name.to_lowercase())
    });
    l.into_iter().map(|f| f.profile.uuid.clone()).collect()
}

/// Where `uuid` goes; None when the neighbours are unknown (a friend was removed meanwhile).
pub fn place(order: &[String], position: impl Fn(&str) -> i64, uuid: &str, to: &Place) -> Option<Placing> {
    let known = |n: &Option<String>| n.clone().filter(|n| n != uuid && order.contains(n));
    let (after, before) = (known(&to.after), known(&to.before));
    let free = match (after.as_deref().map(&position), before.as_deref().map(&position)) {
        (None, None) => return None,
        (Some(a), Some(b)) => (b - a >= 2).then(|| a + (b - a) / 2),
        (Some(a), None) => Some(a + rules::POSITION_STEP),
        (None, Some(b)) => Some(b - rules::POSITION_STEP),
    };
    if let Some(p) = free.filter(|p| rules::position(*p) == *p) {
        return Some(Placing::Position(p));
    }
    let mut all: Vec<String> = order.iter().filter(|u| *u != uuid).cloned().collect();
    let index = |n: &String| all.iter().position(|u| u == n);
    let at = after.as_ref().and_then(index).map(|i| i + 1).or_else(|| before.as_ref().and_then(index))?;
    all.insert(at, uuid.to_string());
    Some(Placing::Renumber(all))
}

/// The folders whose position has to change so that `id` moves one place up or down; `folders` is sorted.
pub fn move_folder(folders: &[Folder], id: u32, up: bool) -> Vec<Folder> {
    let Some(from) = folders.iter().position(|f| f.id == id) else { return Vec::new() };
    let to = if up { from.checked_sub(1) } else { Some(from + 1).filter(|t| *t < folders.len()) };
    let Some(to) = to else { return Vec::new() };
    let mut now = folders.to_vec();
    let mine = now.remove(from);
    now.insert(to, mine);
    let mut changed = Vec::new();
    let mut last = i64::MIN;
    for i in 0..now.len() {
        let next = now.get(i + 1).map(|f| f.position);
        let f = &mut now[i];
        let fits = f.position > last && (f.id != id || next.is_none_or(|n| f.position < n));
        if !fits {
            f.position = match next {
                _ if last == i64::MIN => next.unwrap_or(0) - rules::POSITION_STEP,
                Some(n) if f.id == id && n - last >= 2 => last + (n - last) / 2,
                _ => last + rules::POSITION_STEP,
            };
            changed.push(f.clone());
        }
        last = f.position;
    }
    changed
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn friend(n: usize, state: &str) -> Friend {
        let uuid = format!("{n:032x}");
        let profile = json!({"uuid": uuid, "name": format!("Player{n:03}")});
        Friend::read(&json!({"profile": profile, "presence": {"state": state}, "since": 1})).unwrap()
    }

    fn at(p: i64) -> FriendMeta {
        FriendMeta { position: p, ..FriendMeta::default() }
    }

    #[test]
    fn position_comes_before_online_and_name() {
        let friends: HashMap<String, Friend> = [friend(1, "OFFLINE"), friend(2, "OFFLINE"), friend(3, "MENU"), friend(4, "MENU")]
            .into_iter()
            .map(|f| (f.profile.uuid.clone(), f))
            .collect();
        let id = |n: usize| format!("{n:032x}");
        assert_eq!(order(&friends, &HashMap::new()), [id(3), id(4), id(1), id(2)]);
        let metas = HashMap::from([(id(2), at(-1024)), (id(3), at(1024))]);
        assert_eq!(order(&friends, &metas), [id(2), id(4), id(1), id(3)]);
    }

    #[test]
    fn a_move_changes_only_one_friend_while_there_is_a_gap() {
        let order: Vec<String> = ["a", "b", "c", "d"].map(String::from).to_vec();
        let position = |u: &str| match u {
            "a" => 0,
            "b" => 1024,
            "c" => 1025,
            _ => 2048,
        };
        let to = |after: Option<&str>, before: Option<&str>| Place { after: after.map(String::from), before: before.map(String::from) };
        let put = |uuid: &str, after, before| place(&order, position, uuid, &to(after, before));
        assert_eq!(put("d", Some("a"), Some("b")), Some(Placing::Position(512)));
        assert_eq!(put("d", None, Some("a")), Some(Placing::Position(-1024)));
        assert_eq!(put("a", Some("d"), None), Some(Placing::Position(3072)));
        let renumbered = ["b", "a", "c", "d"].map(String::from).to_vec();
        assert_eq!(put("a", Some("b"), Some("c")), Some(Placing::Renumber(renumbered)));
        assert_eq!(put("a", None, None), None);
        assert_eq!(put("a", Some("gone"), Some("a")), None);
        // at first everybody has the same position
        let first = place(&order, |_| 0, "d", &to(Some("a"), Some("b")));
        assert_eq!(first, Some(Placing::Renumber(["a", "d", "b", "c"].map(String::from).to_vec())));
        let far = place(&order, |_| 1_000_000_000, "a", &to(Some("d"), None));
        assert!(matches!(far, Some(Placing::Renumber(_))));
    }

    #[test]
    fn folders_move_one_place() {
        let folder = |id: u32, position: i64| Folder { id, position, color: 0, icon: "flag" };
        let ids = |l: &[Folder], changed: &[Folder]| -> Vec<u32> {
            let mut l = l.to_vec();
            for c in changed {
                l.iter_mut().find(|f| f.id == c.id).unwrap().position = c.position;
            }
            l.sort_by_key(|f| (f.position, f.id));
            l.iter().map(|f| f.id).collect()
        };
        let l = [folder(1, 0), folder(2, 1024), folder(3, 2048)];
        let up = move_folder(&l, 3, true);
        assert_eq!((up.len(), ids(&l, &up)), (1, vec![1, 3, 2]));
        assert_eq!(ids(&l, &move_folder(&l, 2, true)), [2, 1, 3]);
        assert_eq!(ids(&l, &move_folder(&l, 1, false)), [2, 1, 3]);
        assert!(move_folder(&l, 1, true).is_empty() && move_folder(&l, 3, false).is_empty() && move_folder(&l, 9, true).is_empty());
        let same = [folder(1, 0), folder(2, 0), folder(3, 0)];
        assert_eq!(ids(&same, &move_folder(&same, 3, true)), [1, 3, 2]);
        assert_eq!(ids(&same, &move_folder(&same, 1, false)), [2, 1, 3]);
    }
}
