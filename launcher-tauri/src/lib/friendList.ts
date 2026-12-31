// The chats as rows: friends by section (pinned, favourites, folders) and all others together with the groups, the newest
// chat first; and what moving a friend to another place means. A server without folders gives one plain list.
import type { Folder, Friend, FriendMeta, Notes } from "./social.svelte";

/** "pinned", "favorites", "rest" or "folder:3"; "" for the plain list. */
export type Section = "" | "pinned" | "favorites" | "rest" | `folder:${number}`;

/** A group among the chats; `at`: its newest message. */
export interface GroupEntry {
  conv: string;
  name: string;
  at: number;
}

export type Row =
  /** `convs`: the groups in it. */
  | { kind: "section"; key: string; section: Section; folder: Folder | null; friends: Friend[]; convs: string[]; online: number; open: boolean }
  /** `pos` of `count`: the place in its section, for the keyboard and screen readers. */
  | { kind: "friend"; key: string; section: Section; friend: Friend; pos: number; count: number }
  | { kind: "group"; key: string; section: Section; conv: string; pos: number; count: number }
  | { kind: "empty"; key: string; section: Section };

export interface ListOptions {
  /** The server keeps sections and places. */
  sections: boolean;
  onlineFirst: boolean;
  search: string;
  closed: ReadonlySet<string>;
  notes: Notes | null;
  groups: GroupEntry[];
  /** When a friend's chat had its newest message, 0 for never. */
  last: (uuid: string) => number;
}

/** Sorted by the newest message instead of by the player. */
export const byTime = (s: Section): boolean => s === "" || s === "rest";

export const folderOf = (s: Section): number | null => (s.startsWith("folder:") ? Number(s.slice(7)) : null);

const lower = (s: string) => s.toLocaleLowerCase();

/** Name, note and tags; the notes never leave this computer, so the search does not either. */
export function matches(f: Friend, search: string, notes: Notes | null): boolean {
  const own = notes?.friends[f.uuid];
  return [f.name, own?.note ?? "", ...(own?.tags ?? [])].some((s) => lower(s).includes(search));
}

/** A friend shows up once under pinned or favourites, else in each of his folders, else in the rest. */
function sectionsOf(m: FriendMeta, known: ReadonlySet<number>): Section[] {
  if (m.pinned) return ["pinned"];
  if (m.favorite) return ["favorites"];
  const folders = m.folders.filter((id) => known.has(id));
  return folders.length ? folders.map((id) => `folder:${id}` as const) : ["rest"];
}

/** `friends` come online first and by name, which stays the order of those with the same position or without a chat. */
export function rows(friends: Friend[], folders: Folder[], o: ListOptions): Row[] {
  const search = lower(o.search.trim());
  const shown = search ? friends.filter((f) => matches(f, search, o.notes)) : friends;
  const groups = search ? o.groups.filter((g) => lower(g.name).includes(search)) : o.groups;
  const out: Row[] = [];
  const add = (section: Section, list: Friend[]) =>
    list.forEach((friend, i) => {
      out.push({ kind: "friend", key: `${section}/${friend.uuid}`, section, friend, pos: i + 1, count: list.length });
    });
  const addByTime = (section: Section, list: Friend[]) => {
    const all = [
      ...list.map((friend) => ({ friend, conv: "", at: o.last(friend.uuid), off: o.onlineFirst && friend.presence.state === "offline" })),
      ...groups.map((g) => ({ friend: null, conv: g.conv, at: g.at, off: false })),
    ].sort((a, b) => Number(a.off) - Number(b.off) || b.at - a.at);
    all.forEach(({ friend, conv }, i) => {
      const place = { section, pos: i + 1, count: all.length };
      out.push(friend ? { kind: "friend", key: `${section}/${friend.uuid}`, friend, ...place } : { kind: "group", key: `g/${conv}`, conv, ...place });
    });
  };
  if (!o.sections) {
    addByTime("", shown);
    return out;
  }
  const sorted = o.onlineFirst ? shown : [...shown].sort((a, b) => a.meta.position - b.meta.position);
  const known = new Set(folders.map((f) => f.id));
  const by = new Map<Section, Friend[]>();
  for (const f of sorted) {
    for (const s of sectionsOf(f.meta, known)) {
      const list = by.get(s);
      if (list) list.push(f);
      else by.set(s, [f]);
    }
  }
  const all: [Section, Folder | null][] = [
    ["pinned", null],
    ["favorites", null],
    ...folders.map((f): [Section, Folder] => [`folder:${f.id}`, f]),
    ["rest", null],
  ];
  const only = folders.length === 0 && !by.has("pinned") && !by.has("favorites");
  for (const [section, folder] of all) {
    const list = by.get(section) ?? [];
    const convs = section === "rest" ? groups.map((g) => g.conv) : [];
    if (list.length + convs.length === 0 && (!folder || search)) continue;
    const open = !!search || !o.closed.has(section);
    if (!only) {
      const online = list.filter((f) => f.presence.state !== "offline").length;
      out.push({ kind: "section", key: `s/${section}`, section, folder, friends: list, convs, online, open });
    }
    if (!open && !only) continue;
    if (section === "rest") addByTime(section, list);
    else add(section, list);
    if (list.length + convs.length === 0) out.push({ kind: "empty", key: `e/${section}`, section });
  }
  return out;
}

/** What changes for a friend who goes from one section to another. */
export function moved(m: FriendMeta, from: Section, to: Section): Partial<Omit<FriendMeta, "position">> {
  if (from === to) return {};
  if (to === "pinned") return { pinned: true };
  if (to === "favorites") return { pinned: false, favorite: true };
  const target = folderOf(to);
  if (target === null) return { pinned: false, favorite: false, folders: [] };
  const source = folderOf(from);
  return { pinned: false, favorite: false, folders: [...m.folders.filter((id) => id !== source && id !== target), target] };
}

export interface Place {
  after: string | null;
  before: string | null;
}

/** The neighbours of a friend put before the place `at` (0 = first) among the others of a section; null: nobody there. */
export function between(list: readonly string[], uuid: string, at: number): Place | null {
  const others = list.filter((u) => u !== uuid);
  const i = at - list.slice(0, at).filter((u) => u === uuid).length;
  const place = { after: others[i - 1] ?? null, before: others[i] ?? null };
  return place.after || place.before ? place : null;
}
