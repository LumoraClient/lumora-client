// Lumora Social (stage 5): the state of the connection that Rust keeps, the conversation on screen and what the page
// needs to show it. Kept for the whole launcher run, so the page comes back as it was left and the navigation badge
// stays up to date. Rust reports changes with `social` events; this side asks for the new state then.
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import type { UiError } from "./api";
import { chatFiles, type ChatFile, type Chosen, type LinkCard } from "./chatFiles.svelte";
import type { DevicesView } from "./devices";
import type { GroupEntry } from "./friendList";
import type { IconKind } from "./icons";
import { ago, playTime } from "./instanceUi";
import { dateTime, language, t, te } from "./i18n";

/** Lumora's own ranks (dev.lumora.social.model.Rank), given by the Lumora server only; "" is a normal user. */
export type Rank = "" | "lac_plus" | "gremium" | "team" | "founder";

export interface Profile {
  uuid: string;
  name: string;
  rank: Rank;
}

export interface Presence {
  state: "offline" | "launcher" | "menu" | "singleplayer" | "multiplayer";
  /** Server address, only if the friend shares it. */
  detail: string;
  version: string;
  mode: "online" | "busy" | "away";
  /** Since when nobody has touched the running game, 0 if somebody does. */
  afk: number;
  /** False: the friend is online but does not say what he is doing. */
  activity: boolean;
}

/** The world of a friend that can be joined; `players` with the host, `max` guests, `name` "" unless the host shows it. */
export interface FriendWorld {
  version: string;
  players: number;
  max: number;
  name: string;
  invited: boolean;
}

/** What a player wrote about himself; `emoji` is a gemoji name or "", `until` 0 = stays. */
export interface StatusText {
  text: string;
  emoji: string;
  until: number;
}

/** How the player sorted a friend; `color` 0 = none. */
export interface FriendMeta {
  favorite: boolean;
  pinned: boolean;
  position: number;
  color: number;
  folders: number[];
}

export interface Friend extends Profile {
  presence: Presence;
  since: number;
  statusText: StatusText | null;
  /** 0 = unknown or not to be told. */
  lastSeen: number;
  meta: FriendMeta;
  /** null: no world this player can join. */
  world: FriendWorld | null;
}

/** A folder for friends; its name is only in the notes of this computer. */
export interface Folder {
  id: number;
  position: number;
  color: number;
  icon: string;
}

export interface FriendRequest extends Profile {
  incoming: boolean;
  at: number;
  /** When it goes away by itself, 0 if the server does not say. */
  expires: number;
}

export type Level = "everyone" | "friends_of_friends" | "friends" | "nobody";

export interface PrivacySetting {
  key: string;
  level: Level;
  /** Those that can be chosen. */
  levels: Level[];
  standard: Level;
}

/** A rule for one player, which counts before the level. */
export interface PrivacyException {
  profile: Profile;
  key: string;
  allow: boolean;
}

export interface Privacy {
  settings: PrivacySetting[];
  exceptions: PrivacyException[];
}

/** Notes, tags and names of folders from the file on this computer, shared with the game. */
export interface Notes {
  revision: number;
  friends: Record<string, { note: string; tags: string[] }>;
  folders: Record<string, string>;
  /** Changes that are not in the file yet. */
  waiting: boolean;
  readOnly: boolean;
  unreadable: boolean;
}

/** What a server can do beyond the first version; older servers know none of it. */
export type Cap = "account" | "privacy" | "friend.meta" | "status" | "report" | "profile" | "notify" | "discover" | "worlds" | "e2ee.keys" | "e2ee.chat" | "e2ee.groups" | "files";

export interface Role {
  id: string;
  name: string;
  icon: string;
  color: number;
  manage: boolean;
}

export interface Member extends Profile {
  role: string;
}

/** A group from before encryption: it can only be read, left and deleted. */
export interface Group {
  id: string;
  conv: string;
  name: string;
  description: string;
  icon: string;
  color: number;
  owner: string;
  roles: Role[];
  members: Member[];
  created: number;
}

export interface ChatMessage {
  id: number;
  conv: string;
  sender: string;
  text: string;
  at: number;
  edited: number;
  deleted: boolean;
}

export interface Chat {
  messages: ChatMessage[];
  complete: boolean;
  loaded: boolean;
  /** The server refused the messages. */
  error: UiError | null;
}

export interface Conversation {
  conv: string;
  unread: number;
  lastRead: number;
  othersRead: number;
  muted: boolean;
}

/** A message of an encrypted chat, from the database on this computer. */
export interface Line {
  /** Its place in the order, to ask for older ones. */
  n: number;
  id: string;
  /** The other player of the chat, or the group. */
  uuid: string;
  sender: string | null;
  mine: boolean;
  at: number;
  kind: "text" | "newer" | "unreadable" | "deleted" | "event" | "invite";
  state: "waiting" | "sent" | "failed";
  /** The other one has read it. */
  read: boolean;
  text: string | null;
  /** `files`: how many are with it. */
  quote: { id: string; mine: boolean; sender: string | null; text: string | null; files: number } | null;
  forwarded: boolean;
  edited: boolean;
  pinned: boolean;
  /** `code`: a place in {@link REACTIONS} counted from 1. */
  reactions: { code: number; by: string[] }[];
  mentions: string[];
  /** This player is one of them. */
  mentioned: boolean;
  /** What a change of the group did. */
  events: { what: "created" | "joined" | "gone" | "renamed" | "owner"; who: string[]; text: string | null }[];
  /** The group of an invitation; its name is the text. */
  invite: string | null;
  files: ChatFile[];
  link: LinkCard | null;
  /** The Lumora team can be shown that it was written like this. */
  provable: boolean;
}

/** An encrypted chat in the overview; those of groups have more, see {@link GroupChat}. */
export interface DirectChat {
  uuid: string;
  group: boolean;
  last: Line | null;
  unread: number;
  /** Messages of devices that are not confirmed yet. */
  held: number;
  /** Why nothing can be sent right now. */
  problem: "outside" | "no_device" | "no_identity" | "changed" | "own" | null;
}

/** An encrypted group in the overview. Without `name` its members have not let this computer in yet. */
export interface GroupChat extends DirectChat {
  /** The player is not in it any more. */
  gone: boolean;
  mentions: number;
  /** The players the problem is about. */
  who: string[];
  name?: string;
  icon?: string;
  color?: number;
  members?: number;
  /** What this player may do, see {@link RIGHTS}. */
  rights?: number;
}

/** A role of an encrypted group; `under`: this player may change it and hand it out. */
export interface GroupRole {
  id: number;
  rights: number;
  name: string;
  icon: string;
  color: number;
  under: boolean;
}

/** Everything about an encrypted group that its members decide; the server knows none of it. */
export interface Roster {
  uuid: string;
  name: string;
  description: string;
  icon: string;
  color: number;
  owner: string | null;
  rights: number;
  roles: GroupRole[];
  /** `joined`: false for who is only invited. `under`: this player stands above. */
  players: { uuid: string; role: number; joined: boolean; under: boolean }[];
  /** `code`: only on the computer that made the link. */
  links: { id: string; code: string | null }[];
}

/** An encrypted group as the server knows it. */
export interface Circle {
  id: string;
  owner: string | null;
  created: number;
  members: (Profile & { joined: number })[];
  invites: (Profile & { until: number })[];
  /** `uses`: 0 = any number. */
  links: { id: string; by: string; uses: number; used: number; until: number }[];
}

export interface GroupInvite {
  id: string;
  from: Profile | null;
  until: number;
  members: number;
}

/** The group behind a link. */
export interface GroupPreview extends GroupFields {
  id: string;
  members: number;
  member: boolean;
}

/** What the player changes in an encrypted group; role 0 hands it over. */
export type GroupChange =
  | { do: "info"; look: GroupFields }
  | { do: "invite"; who: string }
  | { do: "assign"; who: string; role: number }
  | { do: "role"; role: number | null; rights: number; look: Omit<GroupFields, "description"> }
  | { do: "dropRole"; role: number }
  | { do: "link"; uses: number; until: number }
  | { do: "unlink"; link: string };

/** The encrypted chat on screen. */
export interface Direct {
  uuid: string;
  /** null for a friend, and for a group that is not on this computer. */
  roster: Roster | null;
  messages: Line[];
  pins: Line[];
  complete: boolean;
}

/** What the player does in an encrypted chat. */
export type Write =
  | { do: "say"; text: string; quote: string | null; mentions?: string[]; link: LinkCard | null }
  /** A message of the chat `from` with its files. */
  | { do: "forward"; from: string; id: string }
  | { do: "edit"; id: string; text: string }
  | { do: "delete" | "retry"; id: string }
  | { do: "react"; id: string; code: number }
  | { do: "pin"; id: string; on: boolean }
  /** From this computer only; `id` null: the whole chat. */
  | { do: "forget"; id: string | null };

export type RequestPolicy = "everyone" | "friends_of_friends" | "nobody";
export type PresenceMode = "online" | "busy" | "away" | "invisible";

export type ServiceId = "discord" | "youtube" | "twitch" | "tiktok" | "instagram" | "x" | "github";

/** The name of a player at another service; nobody checks that it is this player. */
export interface ProfileLink {
  service: ServiceId;
  name: string;
}

/** What a player writes and chooses for the profile; `color` 0: the one of the name. */
export interface ProfileInfo {
  about: string;
  color: number;
  banner: string;
  links: ProfileLink[];
  servers: string[];
  /** Ids from INTERESTS. */
  interests: string[];
  /** The server counts the time in worlds. */
  count: boolean;
}

/** The profile as this player may see it, times in minutes; what is not to be seen is empty, 0 or null. */
export interface ProfileCard extends ProfileInfo {
  joined: number;
  total: number | null;
  stats: { multiplayer: number; sessions: number; longest: number } | null;
  /** On the same server as this player. */
  together: number;
  /** Since when the player is in the game (ms). */
  playing: number;
  /** null unless this player wants to see it; `percent` of the way to the next level, badges as "days_30", "hours_10". */
  friendship: { level: number; percent: number; badges: string[] } | null;
  /** Servers both were on together, most time (minutes) first; only while both want that. */
  shared: { address: string; minutes: number; first: number }[];
}

/** What a player shares beyond the privacy settings, and who follows whom. */
export interface Discover {
  /** Kinds of DEEDS others are told about. */
  feed: string[];
  levels: boolean;
  history: boolean;
  following: Profile[];
  followers: Profile[];
  /** How many players are not suggested any more. */
  hidden: number;
}

/** A player who wants to be discovered, with what both have in common. */
export interface Suggestion extends Profile {
  color: number;
  banner: string;
  mutual: number;
  interests: string[];
  servers: string[];
}

/** Something a player lets friends and followers know; `detail`: rank, address or hours. */
export interface Deed {
  at: number;
  kind: string;
  player: Profile;
  detail: string;
}

/** What the server tells about any player; `name` "" if there is no such account. */
export interface Card extends Profile {
  friend: boolean;
  request: "in" | "out" | "";
  blocked: boolean;
  presence: Presence | null;
  statusText: StatusText | null;
  lastSeen: number;
  mutual: Profile[];
  profile: ProfileCard | null;
  /** `offered`: the player lets this one follow. */
  follow: { following: boolean; follower: boolean; offered: boolean };
}

/** Something that happened; negative ids are only known to this launcher and gone when it ends. */
export interface HistoryEntry {
  id: number;
  at: number;
  kind: string;
  category: "messages" | "friends" | "groups";
  player: Profile | null;
  conv: string | null;
  /** The group. */
  name: string | null;
  notice: UiError | null;
  read: boolean;
  /** Nobody has to look at it. */
  passing: boolean;
}

/** What the player wants to be told about, from the file shared with the game; quiet hours in minutes of the day. */
export interface AlertSettings {
  mute: boolean;
  quiet: { on: boolean; from: number; to: number };
  kinds: { kind: string; category: string; desktop: boolean; game: boolean; sound: string }[];
}

export type AlertChange =
  | { do: "mute"; on: boolean }
  | { do: "quiet"; quiet: AlertSettings["quiet"] }
  | { do: "kind"; kind: string; desktop?: boolean; game?: boolean; sound?: string };

/** A deletion of the own account that was asked for; until `due` the player can keep it. */
export interface Deletion {
  requested: number;
  due: number;
}

/** How long texts may be on this server. */
export interface Limits {
  message: number;
  groupName: number;
  groupDescription: number;
  friends: number;
  /** Megabytes of one file. */
  fileSize: number;
  /** Days the server keeps files, 0 = unknown. */
  fileDays: number;
}

/** A punishment in force; `expires` 0 = for good. */
export interface Sanction {
  kind: "warning" | "mute" | "ban";
  reason: string;
  issued: number;
  expires: number;
}

/** The own account as the REST API tells it, loaded only for "Mein Social-Konto". */
export interface AccountDetails extends Profile {
  firstSeen: number;
  deletion: Deletion | null;
  sanctions: Sanction[];
}

export interface SocialState {
  status: "connecting" | "online" | "offline" | "rejected";
  statusText: UiError | null;
  server: string;
  me: Profile;
  /** `mutedUntil`: 0 = not muted, -1 = for good. */
  account: { deletion: Deletion | null; mutedUntil: number };
  limits: Limits;
  caps: Cap[];
  /** Online first, then by name. */
  friends: Friend[];
  folders: Folder[];
  /** null: not told yet. */
  privacy: Privacy | null;
  /** What the player wrote about himself; `statusText` belongs to the connection. */
  ownStatus: StatusText | null;
  /** null: not told yet. */
  profile: ProfileInfo | null;
  /** null: not told yet. */
  discover: Discover | null;
  /** What happened, newest first. */
  history: HistoryEntry[];
  requests: FriendRequest[];
  groups: Group[];
  circles: Record<string, Circle>;
  groupInvites: GroupInvite[];
  conversations: Record<string, Conversation>;
  chats: (DirectChat | GroupChat)[];
  /** Conversations the player put away. */
  archived: string[];
  requestPolicy: RequestPolicy;
  presenceMode: PresenceMode;
  blocked: Profile[];
  devices: DevicesView;
}

export interface GroupFields {
  name: string;
  description: string;
  icon: string;
  color: number;
}

export interface RoleFields {
  name: string;
  icon: string;
  color: number;
  rights: number;
}

export type Action =
  | { do: "addFriend"; name: string }
  | { do: "acceptFriend" | "declineFriend" | "removeFriend" | "block" | "unblock"; uuid: string }
  | { do: "requestPolicy"; value: RequestPolicy }
  | { do: "presenceMode"; value: PresenceMode }
  | { do: "deleteGroup" | "leaveGroup" | "acceptInvite" | "declineInvite"; id: string }
  | { do: "kickMember" | "uninvite"; id: string; uuid: string }
  | { do: "mute"; conv: string; muted: boolean }
  | { do: "privacyLevel"; key: string; level: Level }
  /** `allow` null: no rule for this player any more. */
  | { do: "privacyException"; uuid: string; key: string; allow: boolean | null }
  | { do: "privacyReset" }
  | ({ do: "statusText" } & StatusText)
  /** `messages`: IDs in an encrypted chat, for the Lumora team as plain text; `chat`: the group they are in. */
  | { do: "report"; uuid: string; reason: string; text: string; chat: string | null; messages: string[] }
  | ({ do: "profile" } & Omit<ProfileInfo, "count">)
  /** Off deletes the time that was counted. */
  | { do: "countTime"; on: boolean }
  /** What is missing stays as it is. */
  | { do: "share"; feed?: string[]; levels?: boolean; history?: boolean }
  | { do: "follow"; uuid: string; on: boolean }
  | { do: "dropFollower" | "hideSuggestion"; uuid: string }
  | { do: "showSuggestions" }
  | { do: "deleteActivity"; at: number }
  | { do: "archive"; conv: string; on: boolean };

/** What takes the place of the chat. */
export type Panel = "account" | "profile" | "discover" | "alerts" | "privacy" | "devices" | "moderation";

type SocialEvent =
  | { kind: "state" }
  | { kind: "conversation"; conv: string }
  | { kind: "direct" }
  | { kind: "typing"; uuid: string; group: string | null }
  | { kind: "sending"; percent: number }
  | { kind: "notice"; notice: UiError }
  | { kind: "error"; error: UiError };

/** Limits, icons and colours of dev.lumora.social.Rules (the server enforces them); see also {@link Limits}. */
export const ROLE_NAME_MAX = 20;
export const ROLES_MAX = 12;
export const FOLDER_NAME_MAX = 32;
export const FOLDERS_MAX = 50;
export const STATUS_TEXT_MAX = 80;
export const NOTE_MAX = 500;
export const TAG_MAX = 24;
export const TAGS_MAX = 10;
export const REPORT_REASONS = ["spam", "insult", "cheating", "name", "skin", "profile", "other"];
export const PROFILE_ABOUT_MAX = 300;
export const PROFILE_SERVERS_MAX = 3;
/** What a player likes to play, and how much of it a profile holds; as in rules.rs. */
export const INTERESTS = [
  "survival", "hardcore", "building", "creative", "redstone", "technical", "exploring", "farming", "modded", "pvp",
  "bedwars", "skywars", "skyblock", "minigames", "parkour", "speedrun", "roleplay", "economy", "events", "streaming",
];
export const INTERESTS_MAX = 5;
export const interestText = (id: string) => t(`social.interest.${id}`);
/** What a player can let friends and followers know. */
export const DEEDS = ["rank", "cosmetic", "server", "milestone"];
/** So many servers are kept of two friends. */
export const SHARED_SERVERS_MAX = 10;
export const BANNERS = ["plain", "gradient", "waves", "blocks", "stars", "stripes"];
export const SOUNDS = ["none", "soft", "bright", "short"];
/** `page`: what stands in front of a name there; Rust puts the address together again before it opens it. */
export const SERVICES: Record<ServiceId, { name: string; page: string | null }> = {
  discord: { name: "Discord", page: null },
  youtube: { name: "YouTube", page: "https://www.youtube.com/@" },
  twitch: { name: "Twitch", page: "https://www.twitch.tv/" },
  tiktok: { name: "TikTok", page: "https://www.tiktok.com/@" },
  instagram: { name: "Instagram", page: "https://www.instagram.com/" },
  x: { name: "X", page: "https://x.com/" },
  github: { name: "GitHub", page: "https://github.com/" },
};
export const REPORT_TEXT_MAX = 1000;
export const REPORT_MESSAGES_MAX = 20;
/** The rights in an encrypted group, as bits. */
export const RIGHTS = { invite: 1, kick: 2, roles: 4, info: 8, links: 16, pin: 32, delete: 64 } as const;
const ALL_RIGHTS = 127;
/** The roles every encrypted group has, by their number; later ones are made by the players. */
export const FIXED_ROLES = ["owner", "admin", "moderator", "member"] as const;
/** Mentions in one message. */
export const MENTIONS_MAX = 20;
export const LINKS_MAX = 10;
/** Characters of an encrypted message. */
export const DIRECT_MAX = 500;
/** The reactions as gemoji names, the same in the game; their place is what is sent. */
export const REACTIONS = ["+1", "heart", "joy", "open_mouth", "cry", "angry", "fire", "tada"];
export const ICONS = ["circle", "crown", "shield", "sword", "star", "bow", "pickaxe", "heart", "flame", "bolt", "gem", "flag"];
export const COLORS = [0x18b4cc, 0x4f7cff, 0x8b5cf6, 0xec4899, 0xf2555a, 0xf5b342, 0x3dd68c, 0x22c3a6, 0x98a1ad, 0xe8eaed];
const NAME_COLORS = ["#a78bfa", "#f472b6", "#4ade80", "#fbbf24", "#38bdf8", "#818cf8", "#fb7185", "#2dd4bf"];

/** Colour and symbol of the ranks, the same as in the game. */
export const RANKS = {
  lac_plus: { color: "#3dd68c", icon: "r_bolt" },
  gremium: { color: "#8b5cf6", icon: "r_gem" },
  team: { color: "#f2555a", icon: "r_shield" },
  founder: { color: "#f5b342", icon: "r_crown" },
} as const;

export const OWNER = "owner";
export const MEMBER = "member";
export const OFFLINE: Presence = { state: "offline", detail: "", version: "", mode: "online", afk: 0, activity: true };
export const LAUNCHER: Presence = { ...OFFLINE, state: "launcher" };
const NO_CHAT: Chat = { messages: [], complete: false, loaded: false, error: null };
const TOAST_MS = 6000;
/** So many notices wait for the player at most. */
const NOTICES_MAX = 20;
/** The longest time setTimeout can wait. */
const TIMER_MAX = 2 ** 31 - 1;
/** So often the page looks whether the game changed a note. */
const NOTES_MS = 2000;
/** Messages of an encrypted chat that are loaded at once. */
const DIRECT_PAGE = 50;
/** So often the other side hears that this player is typing, and so long it is shown. */
const TYPING_EVERY_MS = 3000;
const TYPING_SHOWN_MS = 6000;
/** So often times like "vor 5 Min." and the end of a status text are looked at again. */
const NOW_MS = 20_000;

class Social {
  /** null: no account signed in. */
  state = $state.raw<SocialState | null>(null);
  selected = $state<string | null>(null);
  chat = $state.raw<Chat>(NO_CHAT);
  /** The encrypted chat on screen, null until it is loaded. */
  direct = $state.raw<Direct | null>(null);
  /** Why it cannot be read here. */
  directError = $state("");
  /** The old messages from before encryption are on screen instead of the encrypted chat. */
  plain = $state(false);
  /** Who is writing in which chat, with the newest message there at that time. */
  typing = $state.raw<{ chat: string; uuid: string; n: number }[]>([]);
  infoTab = $state<"overview" | "members" | "settings">("overview");
  infoWanted = $state(true);
  toast = $state<string | null>(null);
  /** Einstellungen › Chat: count unread messages at the navigation entry. */
  unreadBadge = $state(true);
  /** The text being typed, per conversation. */
  drafts = $state<Record<string, string>>({});
  /** Files that wait to be sent, per conversation. */
  attached = $state<Record<string, Chosen[]>>({});
  /** Percent of the files of a message that are at the server. */
  sending = $state(0);
  /** Takes files that are dropped onto the open chat; null while it takes none. */
  dropped = $state.raw<((paths: string[]) => void) | null>(null);
  /** Open instead of the chat. */
  panel = $state<Panel | null>(null);
  /** Whose profile is open in front of the page. */
  viewed = $state<string | null>(null);
  /** What was typed for the own profile and not saved, as JSON. */
  profileDraft: { me: string; draft: string } | null = null;
  /** null: not loaded yet. */
  notes = $state.raw<Notes | null>(null);
  /** What waits for an answer of this player: requests and invitations into groups. */
  get waiting(): number {
    return (this.state?.requests.filter((r) => r.incoming).length ?? 0) + (this.state?.groupInvites.length ?? 0);
  }

  /** Entries of the history the player should look at. */
  get news(): number {
    return this.state?.history.filter((e) => !e.read && !e.passing).length ?? 0;
  }

  /** What this account may do for the Lumora team; the server checks every request again. */
  rights = $state.raw({ moderate: false, limits: false });
  /** The time as the page shows it. */
  now = $state(Date.now());
  /** The friends list as the player left it. */
  search = $state("");
  closed = $state.raw<ReadonlySet<string>>(new Set());
  /** null: not loaded yet. */
  details = $state.raw<AccountDetails | null>(null);
  /** The export of the own data: running, saved as `file`, or why not. */
  exported = $state.raw<{ busy: boolean; file?: string; error?: string } | null>(null);
  /** End of the own mute, 0 = not muted (any more), -1 = for good. */
  mutedUntil = $state(0);
  #muteTimer: ReturnType<typeof setTimeout> | undefined;
  #notesTimer: ReturnType<typeof setTimeout> | undefined;
  #clock: ReturnType<typeof setInterval> | undefined;
  /** The account whose rights were asked for. */
  #rightsOf = "";
  #shown = false;
  #loading: Promise<void> | null = null;
  #again = false;
  /** The encrypted chat on screen may look different by now. */
  #stale = false;
  #count = DIRECT_PAGE;
  #typed = { uuid: "", at: 0 };
  #typingTimers: Record<string, ReturnType<typeof setTimeout>> = {};
  #toastTimer: ReturnType<typeof setTimeout> | undefined;
  /** Notices of the server the player has not seen for their time yet, the oldest first. */
  #notices: string[] = [];

  async init() {
    await listen<SocialEvent>("social", ({ payload: e }) => {
      if (e.kind === "notice") this.#notice(te(e.notice));
      else if (e.kind === "error") this.say(te(e.error));
      else if (e.kind === "typing") this.#types(e.group ?? e.uuid, e.uuid);
      else if (e.kind === "sending") this.sending = e.percent;
      else {
        if (e.kind === "direct") this.#stale = true;
        this.refresh();
      }
    });
    const focus = () => this.#attention();
    window.addEventListener("focus", focus);
    window.addEventListener("blur", focus);
    await this.refresh();
  }

  /** Page shown or hidden; while shown (and the window in front) the open conversation counts as read. */
  show(shown: boolean) {
    this.#shown = shown;
    this.#attention();
    clearInterval(this.#clock);
    if (!shown) return;
    this.now = Date.now();
    this.#clock = setInterval(() => (this.now = Date.now()), NOW_MS);
    this.#watchNotes();
    this.#loadRights();
  }

  #focus() {
    const seen = this.#shown && !this.panel && document.hasFocus() ? this.selected : null;
    const direct = (seen && !this.plain && this.secret(seen)) || null;
    invoke("social_focus", { conv: direct ? null : seen, direct });
  }

  open(panel: Panel | null) {
    if (panel === this.panel) return;
    this.panel = panel;
    this.#focus();
  }

  /** Page or window came or went: a notice waits until it can be seen. */
  #attention() {
    this.#focus();
    this.#watchMute(); // timers stand still while the computer sleeps
    if (!this.toast || this.toast === this.#notices[0]) this.#nextNotice();
  }

  /** Several events in a row (a sign-in sends many) lead to one more look, not to one each. Ends when that is done. */
  refresh(): Promise<void> {
    if (this.#loading) this.#again = true;
    else this.#loading = this.#load();
    return this.#loading;
  }

  async #load() {
    try {
      do {
        this.#again = false;
        const me = this.me;
        this.state = await invoke<SocialState | null>("social_state");
        this.#watchMute();
        if (this.me !== me) {
          this.details = null;
          this.notes = null;
          this.search = "";
          this.viewed = null;
          this.closed = new Set();
          this.typing = [];
          this.direct = null;
          this.attached = {};
          this.rights = { moderate: false, limits: false };
          this.#rightsOf = "";
          this.#watchNotes();
          if (!this.exported?.busy) this.exported = null;
        }
        if (me && this.me !== me) {
          this.#notices = []; // they were for the other account
          this.#nextNotice();
        }
        if (this.panel === "privacy" && !this.state?.privacy) this.open(null); // another account or server
        if (this.panel === "moderation" && !this.team) this.open(null);
        if (this.panel === "profile" && !this.state?.profile) this.open(null);
        if (this.panel === "discover" && this.online && !this.can("discover")) this.open(null);
        this.#loadRights();
        await this.#loadChat();
        if (this.selected && !this.#exists(this.selected)) this.select(null);
      } while (this.#again);
    } finally {
      this.#loading = null;
    }
  }

  async #loadChat() {
    const partner = this.partner;
    if (partner) return this.#loadDirect(partner);
    const conv = this.selected;
    const chat = (conv && (await invoke<Chat | null>("social_chat", { conv }))) || NO_CHAT;
    if (conv !== this.selected) return;
    this.chat = chat;
    if (conv && !chat.loaded && !chat.error && this.online) invoke("social_history", { conv });
  }

  /** Only when something changed there: the state comes with every friend who does something. */
  async #loadDirect(uuid: string) {
    if (this.direct?.uuid === uuid && !this.#stale) return;
    this.#stale = false;
    const me = this.me;
    try {
      const group = this.groupOf(uuid);
      const [chat, roster] = await Promise.all([
        invoke<Omit<Direct, "uuid" | "roster">>("social_direct", { me, uuid, count: this.#count }),
        group ? invoke<Roster | null>("social_group", { me, uuid }) : null,
      ]);
      if (uuid !== this.partner || me !== this.me) return;
      this.direct = { uuid, roster, ...chat };
      this.directError = "";
    } catch (e) {
      if (uuid !== this.partner || me !== this.me) return;
      this.direct = null;
      this.directError = te(e);
    }
  }

  #exists(conv: string): boolean {
    if (!this.state) return false;
    const secret = this.secret(conv);
    return !!this.group(conv) || !!this.friend(secret) || !!this.directOf(secret) || !!this.state.circles[secret] || this.chat.messages.length > 0;
  }


  select(conv: string | null) {
    if (conv !== this.selected) {
      this.selected = conv;
      this.infoTab = "overview";
      this.#show(false);
    }
    this.#focus();
  }

  #show(plain: boolean) {
    this.plain = plain;
    this.chat = NO_CHAT;
    this.direct = null;
    this.directError = "";
    this.#count = DIRECT_PAGE;
    this.#loadChat();
  }

  /** The messages from before encryption, or back to the chat. */
  showPlain(plain: boolean) {
    if (plain === this.plain) return;
    this.#show(plain);
    this.#focus();
  }

  older() {
    if (this.partner) {
      if (!this.direct || this.direct.complete || this.direct.messages.length < this.#count) return;
      this.#count += DIRECT_PAGE;
      this.#stale = true;
      this.#loadChat();
      return;
    }
    if (this.selected && this.chat.loaded && !this.chat.complete) invoke("social_history", { conv: this.selected });
  }

  /** Does something in an encrypted chat. A failure shows above the chat; true if it worked. */
  async write(uuid: string, what: Write): Promise<boolean> {
    try {
      await invoke("social_direct_write", { me: this.me, uuid, what });
      return true;
    } catch (e) {
      this.say(te(e));
      return false;
    }
  }

  /** Sends chosen files with or without a text; true if it worked. */
  async sendFiles(uuid: string, message: Parameters<typeof chatFiles.send>[2]): Promise<boolean> {
    this.sending = 0;
    try {
      await chatFiles.send(this.me, uuid, message);
      return true;
    } catch (e) {
      this.say(te(e));
      return false;
    }
  }

  /** Looks on this computer only; `before`: only older ones than this {@link Line.n}, 0 for all. */
  searchDirect(uuid: string, text: string, before = 0): Promise<Line[]> {
    return invoke("social_direct_search", { me: this.me, uuid, text, before });
  }

  /** Makes an encrypted group; its ID once it is there. */
  foundGroup(look: GroupFields): Promise<string> {
    return invoke("social_group_found", { me: this.me, look });
  }

  /** Ends when all members see the change, or fails with the reason. */
  changeGroup(uuid: string, what: GroupChange): Promise<void> {
    return invoke("social_group_edit", { me: this.me, uuid, what });
  }

  /** Changes a group from a menu or button: a failure shows above the chat. */
  runGroup(uuid: string, what: GroupChange) {
    this.changeGroup(uuid, what).catch((e) => this.say(te(e)));
  }

  previewGroup(code: string): Promise<GroupPreview> {
    return invoke("social_group_preview", { me: this.me, code });
  }

  joinGroup(code: string): Promise<string> {
    return invoke("social_group_join", { me: this.me, code });
  }

  /** The text for a player or group changed; may be called with every key. */
  typed(uuid: string) {
    const now = Date.now();
    if (this.#typed.uuid === uuid && now - this.#typed.at < TYPING_EVERY_MS) return;
    this.#typed = { uuid, at: now };
    invoke("social_typing", { me: this.me, uuid });
  }

  #types(chat: string, uuid: string) {
    const key = `${chat} ${uuid}`;
    const others = () => this.typing.filter((x) => x.chat !== chat || x.uuid !== uuid);
    this.typing = [...others(), { chat, uuid, n: this.directOf(chat)?.last?.n ?? 0 }];
    clearTimeout(this.#typingTimers[key]);
    this.#typingTimers[key] = setTimeout(() => {
      delete this.#typingTimers[key];
      this.typing = others();
    }, TYPING_SHOWN_MS);
  }

  /** Who is writing in a chat right now, "" for nobody; what came from them since then was it. */
  typingText(chat: string): string {
    const last = this.directOf(chat)?.last;
    const who = this.typing.filter((x) => x.chat === chat && (x.n === (last?.n ?? 0) || last?.sender !== x.uuid)).map((x) => x.uuid);
    if (who.length === 0) return "";
    if (who[0] === chat) return t("chat.typing");
    if (who.length > 2) return t("chat.typing.many");
    return t(who.length === 1 ? "chat.typing.one" : "chat.typing.two", ...who.map((uuid) => this.nameOf(uuid)));
  }

  // ---- notes and order of the friends. `me`: the account it is meant for; when it changed, nothing happens

  /** The game writes into the same file: looked at again while the page is shown or a change waits to be written. */
  #watchNotes() {
    clearTimeout(this.#notesTimer);
    if (!this.me || !(this.#shown || this.notes?.waiting)) return;
    const me = this.me;
    const seen = this.notes?.revision ?? null;
    invoke<Notes | null>("social_notes", { me, seen })
      .catch(() => null)
      .then((notes) => {
        if (this.me !== me) return;
        if (notes && (this.notes?.revision ?? null) === seen) this.notes = notes;
        clearTimeout(this.#notesTimer);
        this.#notesTimer = setTimeout(() => this.#watchNotes(), NOTES_MS);
      });
  }

  /** What is in the file is known: only then may it be edited, else the new text would replace one nobody saw. */
  get notesKnown(): boolean {
    return !!this.notes && !this.notes.unreadable;
  }

  #changed(me: string, notes: Notes) {
    if (this.me === me) this.notes = notes;
  }

  /** Only what is given changes. */
  async setNote(uuid: string, change: { note?: string; tags?: string[] }, me = this.me) {
    this.#changed(me, await invoke<Notes>("social_note_set", { me, uuid, ...change }));
  }

  /** The number of the folder. */
  async saveFolder(id: number | null, name: string, icon: string, color: number, me = this.me): Promise<number> {
    const saved = await invoke<{ id: number; notes: Notes }>("social_folder_save", { me, id, name, icon, color });
    this.#changed(me, saved.notes);
    return saved.id;
  }

  async deleteFolder(id: number, me = this.me) {
    this.#changed(me, await invoke<Notes>("social_folder_delete", { me, id }));
  }

  moveFolder(id: number, up: boolean) {
    invoke("social_folder_move", { me: this.me, id, up }).catch((e) => this.say(te(e)));
  }

  /** Changes how a friend is sorted; `place`: the new neighbours, null keeps the position. */
  sort(
    uuid: string,
    meta: Partial<Omit<FriendMeta, "position">>,
    place: { after: string | null; before: string | null } | null = null,
    me = this.me,
  ) {
    return invoke<void>("social_friend_sort", { me, uuid, meta, place });
  }

  /** The name the player gave a folder, else "Ordner 3". */
  folderName(id: number): string {
    return this.notes?.folders[id] || t("social.folder.unnamed", id);
  }

  toggle(section: string) {
    const closed = new Set(this.closed);
    if (!closed.delete(section)) closed.add(section);
    this.closed = closed;
  }

  card(uuid: string): Promise<Card> {
    return invoke("social_card", { uuid });
  }

  /** By the full name, the UUID or a link; null if nobody wants to be found with that. */
  find(text: string): Promise<Profile | null> {
    return invoke("social_find", { me: this.me, text });
  }

  suggestions(): Promise<Suggestion[]> {
    return invoke("social_suggestions", { me: this.me });
  }

  /** Newest first; `before` (ms): only older ones, 0 = the newest. */
  activities(before: number): Promise<{ list: Deed[]; more: boolean }> {
    return invoke("social_activities", { me: this.me, before });
  }

  /** Opens the page of a name in the browser. */
  openLink(l: ProfileLink): Promise<void> {
    return invoke("social_open_link", { service: l.service, name: l.name });
  }

  /** Copies the link to a profile, which works in a chat and in the search; what to say about it. */
  copyProfile(p: Profile): Promise<string> {
    return navigator.clipboard.writeText(`${p.name} (lumora:player/${p.uuid})`).then(
      () => t("social.profile.link.copied"),
      () => t("common.failed"),
    );
  }

  // ---- notifications

  /** `ids` null: all. */
  markAlerts(ids: number[] | null, remove: boolean): Promise<void> {
    return invoke("social_alerts_mark", { me: this.me, ids, delete: remove });
  }

  alertSettings(): Promise<AlertSettings> {
    return invoke("social_alert_settings");
  }

  changeAlerts(change: AlertChange): Promise<AlertSettings> {
    return invoke("social_alert_change", { change });
  }

  trySound(sound: string) {
    invoke("social_alert_try", { sound });
  }

  // ---- own account

  /** Asked once per account, and again when it failed and the page is opened the next time. */
  async #loadRights() {
    const me = this.me;
    if (!this.#shown || !this.online || !this.team || this.#rightsOf === me) return;
    this.#rightsOf = me;
    try {
      const rights = await invoke<{ moderate: boolean; limits: boolean }>("social_rights");
      if (this.me === me) this.rights = rights;
    } catch {
      if (this.#rightsOf === me) this.#rightsOf = "";
    }
  }

  /** The mute ends by itself at its time. */
  #watchMute() {
    clearTimeout(this.#muteTimer);
    const until = this.state?.account.mutedUntil ?? 0;
    const left = until - Date.now();
    this.mutedUntil = until < 0 || left > 0 ? until : 0;
    if (left > 0) this.#muteTimer = setTimeout(() => this.#watchMute(), Math.min(left, TIMER_MAX));
  }

  /** Why the player cannot write and until when; the reason once the details are loaded. */
  get muteText(): string {
    const until = this.mutedUntil;
    const text = until < 0 ? t("social.server.account.muted") : t("social.server.account.muted_until", dateTime(until));
    const reason = this.details?.sanctions.find((s) => s.kind === "mute" && (s.expires || -1) === until)?.reason;
    return reason ? `${text} ${t("social.account.reason", reason)}` : text;
  }

  async loadDetails() {
    const me = this.me;
    const details = await invoke<AccountDetails>("social_account");
    if (this.me === me && details.uuid === me) this.details = details;
  }

  /** Asks where to save; the result stays visible when the player comes back later. */
  async exportData() {
    if (this.exported?.busy) return;
    this.exported = { busy: true };
    try {
      const file = await invoke<string | null>("social_account_export");
      this.exported = file ? { busy: false, file } : null;
    } catch (e) {
      this.exported = { busy: false, error: te(e) };
    }
  }

  /** `name`: typed by the player, checked again before anything is sent. */
  deleteAccount(name: string): Promise<void> {
    return invoke("social_account_delete", { name });
  }

  keepAccount(): Promise<void> {
    return invoke("social_account_keep", { me: this.me });
  }

  reconnect() {
    invoke("social_reconnect");
  }

  /** Runs an action. Fails with a UiError. */
  act(action: Action): Promise<void> {
    return invoke("social_action", { me: this.me, action });
  }

  /** Runs an action from a menu or button: a failure shows above the chat. */
  run(action: Action) {
    this.act(action).catch((e) => this.say(te(e)));
  }

  say(text: string) {
    clearTimeout(this.#toastTimer);
    this.toast = text;
    this.#toastTimer = setTimeout(() => this.#nextNotice(), TOAST_MS);
  }

  #notice(text: string) {
    this.#notices.push(text);
    if (this.#notices.length > NOTICES_MAX) this.#notices.splice(1, 1); // the first one may be on screen
    if (!this.toast) this.#nextNotice();
  }

  /** Shows the next notice on the page, one after the other; its time runs only while the window is in front. */
  #nextNotice() {
    clearTimeout(this.#toastTimer);
    this.toast = (this.#shown && this.#notices[0]) || null;
    if (!this.toast || !document.hasFocus()) return;
    this.#toastTimer = setTimeout(() => {
      this.#notices.shift();
      this.#nextNotice();
    }, TOAST_MS);
  }

  // ---- questions about the state

  get online(): boolean {
    return this.state?.status === "online";
  }

  get me(): string {
    return this.state?.me.uuid ?? "";
  }

  /** The own rank belongs to the Lumora team. */
  get team(): boolean {
    const rank = this.state?.me.rank;
    return rank === "team" || rank === "founder";
  }

  /** The server can do this; false for an older one. */
  can(cap: Cap): boolean {
    return this.state?.caps.includes(cap) ?? false;
  }

  /** A status text that is still in force. */
  valid(s: StatusText | null | undefined): StatusText | null {
    return s && (!s.until || s.until > this.now) ? s : null;
  }

  /** Conversation id of the direct chat with a player: both UUIDs sorted, so both sides use the same id. */
  dm(uuid: string): string {
    return this.me <= uuid ? `dm:${this.me}:${uuid}` : `dm:${uuid}:${this.me}`;
  }

  /** The other participant of a direct chat, "" for a group. */
  other(conv: string): string {
    if (!conv.startsWith("dm:")) return "";
    const [, a, b] = conv.split(":");
    return a === this.me ? b : a;
  }

  /** The player or group of the encrypted chat that belongs to a conversation, "" for a group from before encryption. */
  secret(conv: string): string {
    return this.other(conv) || (/^g:[0-9a-f]{32}$/.exec(conv)?.[0].slice(2) ?? "");
  }

  convOf(c: DirectChat): string {
    return c.group ? `g:${c.uuid}` : this.dm(c.uuid);
  }

  /** An encrypted group. */
  groupOf(uuid: string): GroupChat | undefined {
    const chat = this.directOf(uuid);
    return chat?.group ? (chat as GroupChat) : undefined;
  }

  /** The encrypted groups the player is in, the newest message first. */
  get myGroups(): GroupChat[] {
    return (this.state?.chats ?? []).filter((c): c is GroupChat => c.group && !(c as GroupChat).gone);
  }

  /** The groups among the chats: encrypted ones and those from before encryption. */
  get groupChats(): GroupEntry[] {
    const entry = (g: GroupChat) => ({
      conv: this.convOf(g),
      name: this.groupName(g),
      at: g.last?.at ?? this.state?.circles[g.uuid]?.created ?? 0,
    });
    return [...this.myGroups.map(entry), ...(this.state?.groups ?? []).map((g) => ({ conv: g.conv, name: g.name, at: 0 }))].filter(
      (g) => !this.archived(g.conv),
    );
  }

  /** When the newest message of an encrypted chat came, 0 for never. */
  lastAt(uuid: string): number {
    return this.directOf(uuid)?.last?.at ?? 0;
  }

  /** What an encrypted group is called; it has no name here before its members let this computer in. */
  groupName(g: GroupChat | undefined): string {
    return g?.name ?? t("chat.group.unnamed");
  }

  group(conv: string): Group | undefined {
    return this.state?.groups.find((g) => g.conv === conv);
  }

  friend(uuid: string): Friend | undefined {
    return this.state?.friends.find((f) => f.uuid === uuid);
  }

  muted(conv: string): boolean {
    return this.state?.conversations[conv]?.muted ?? false;
  }

  unread(conv: string): number {
    return this.plainUnread(conv) + (this.directOf(this.secret(conv))?.unread ?? 0);
  }

  /** Unread messages that are not encrypted. */
  plainUnread(conv: string): number {
    return this.state?.conversations[conv]?.unread ?? 0;
  }

  /** The player or group of the encrypted chat on screen, "" for old messages. */
  get partner(): string {
    return this.selected && !this.plain ? this.secret(this.selected) : "";
  }

  directOf(uuid: string): DirectChat | GroupChat | undefined {
    return uuid ? this.state?.chats.find((c) => c.uuid === uuid) : undefined;
  }

  /** Put away; a conversation with something unread is shown all the same. */
  archived(conv: string): boolean {
    return (this.state?.archived.includes(conv) ?? false) && this.unread(conv) === 0;
  }

  /** Name of a player known from friends, requests or groups, else a short UUID. */
  nameOf(uuid: string): string {
    const s = this.state;
    if (!s) return "?";
    const known =
      [s.me, ...s.friends, ...s.requests].find((p) => p.uuid === uuid) ??
      Object.values(s.circles).flatMap((c) => [...c.members, ...c.invites]).find((m) => m.uuid === uuid) ??
      s.groups.flatMap((g) => g.members).find((m) => m.uuid === uuid);
    return known?.name ?? uuid.slice(0, 8);
  }

  /** What a friend is doing; only friends share it, everyone else counts as offline. */
  presenceOf(uuid: string): Presence {
    return uuid === this.me ? LAUNCHER : (this.friend(uuid)?.presence ?? OFFLINE);
  }

  /** Navigation badge: unread messages and requests, else (quiet) how many friends are online. */
  get badge(): { count: number; quiet: boolean } {
    const s = this.state;
    if (!s) return { count: 0, quiet: true };
    const plain = Object.values(s.conversations).reduce((n, c) => n + (c.muted ? 0 : c.unread), 0);
    // a mention counts in a muted group, too
    const direct = s.chats.reduce((n, c) => n + (this.muted(this.convOf(c)) ? ("mentions" in c ? c.mentions : 0) : c.unread), 0);
    const unread = plain + direct + s.requests.filter((r) => r.incoming).length + s.groupInvites.length;
    if (this.unreadBadge && unread > 0) return { count: unread, quiet: false };
    return { count: s.friends.filter((f) => f.presence.state !== "offline").length, quiet: true };
  }
}

export const social = new Social();

// ---- encrypted groups

/** The name of a role; the ones every group has are called as in the language of the launcher until somebody renames them. */
export const roleName = (r: Pick<GroupRole, "id" | "name">) => r.name || t(`social.role.${FIXED_ROLES[r.id] ?? "member"}`);

/** Whether somebody with these rights may give away `rights`: only less than they have. The owner may do everything. */
export const mayGive = (own: number, owner: boolean, rights: number) =>
  (rights & ALL_RIGHTS) === rights && (owner || ((rights & own) === rights && rights !== own));

/** Text of a message in parts, so that the mentioned names can stand out. */
export function mentionParts(text: string, names: string[]): { text: string; name: boolean }[] {
  if (names.length === 0) return [{ text, name: false }];
  // a name has only letters, digits and underscores
  const parts = text.split(new RegExp(`(@(?:${names.join("|")})(?![A-Za-z0-9_]))`, "i"));
  return parts.map((part, i) => ({ text: part, name: i % 2 === 1 })).filter((part) => part.text);
}

/** The player a link to a profile leads to, null for any other text. */
export const linkedPlayer = (text: string) => /lumora:player\/([0-9a-f]{32})(?![0-9a-z])/.exec(text)?.[1] ?? null;

/** Text of a message in parts: links to profiles have their `player`. */
export const profileParts = (text: string): { text: string; player: string | null }[] =>
  text.split(/(lumora:player\/[0-9a-f]{32}(?![0-9a-z]))/).filter(Boolean).map((part) => ({ text: part, player: linkedPlayer(part) }));

/** The players whose name stands behind an @ in the text. */
export function mentionsIn(text: string, players: Profile[]): string[] {
  const names = new Set([...text.matchAll(/@([A-Za-z0-9_]{1,16})(?![A-Za-z0-9_])/g)].map((m) => m[1].toLowerCase()));
  return players.filter((p) => names.has(p.name.toLowerCase())).slice(0, MENTIONS_MAX).map((p) => p.uuid);
}

// ---- groups and roles from before encryption

/** The role with this id; unknown ids fall back to the member role. */
export function roleById(g: Group, id: string): Role {
  return (
    g.roles.find((r) => r.id === id) ??
    g.roles.find((r) => r.id === MEMBER) ?? { id: MEMBER, name: t("social.group.tab.members"), icon: "circle", color: COLORS[8], manage: false }
  );
}

export function roleOf(g: Group, uuid: string): Role {
  return roleById(g, g.members.find((m) => m.uuid === uuid)?.role ?? MEMBER);
}

/** Owner, or a member whose role may manage. */
export function canManage(g: Group, uuid: string): boolean {
  return g.members.some((m) => m.uuid === uuid) && (g.owner === uuid || roleOf(g, uuid).manage);
}

/** Members in the order of their roles, the owner first. */
export function sortedMembers(g: Group): Member[] {
  const rank = (m: Member) => (m.uuid === g.owner ? -1 : g.roles.findIndex((r) => r.id === roleById(g, m.role).id));
  return [...g.members].sort((a, b) => rank(a) - rank(b) || a.name.toLowerCase().localeCompare(b.name.toLowerCase()));
}

// ---- colours and texts

export const symbol = (icon: string) => `r_${ICONS.includes(icon) ? icon : "circle"}` as IconKind;

export const rgb = (color: number) => `#${(color & 0xffffff).toString(16).padStart(6, "0")}`;

/** Stable colour of a player (String.hashCode), the same in launcher and game. */
export function nameColor(uuid: string): string {
  let h = 0;
  for (let i = 0; i < uuid.length; i++) h = (Math.imul(31, h) + uuid.charCodeAt(i)) | 0;
  return NAME_COLORS[((h % 8) + 8) % 8];
}


/** Chosen, or because nobody touches the game. */
const isAway = (p: Presence) => p.state !== "offline" && (p.mode === "away" || p.afk > 0);

/** Colour of the status a friend chose: online, away or busy. */
export const MODE_COLORS: Record<PresenceMode, string> = { online: "var(--ok)", away: "var(--warn)", busy: "var(--fail)", invisible: "#6b7280" };

export function modeColor(p: Presence): string {
  if (p.state === "offline") return MODE_COLORS.invisible;
  return MODE_COLORS[p.mode === "online" && isAway(p) ? "away" : p.mode];
}

/** What a friend is doing, for the start page: "spielt auf" and the server, "Im Launcher aktiv", "abwesend" … */
export function activity(p: Presence): { text: string; server: string | null } {
  const server = p.activity ? sharedServer(p) : null;
  if (isAway(p)) return { text: t(server ? "friends.sidebar.away_on" : "friends.sidebar.away"), server };
  return { text: p.state === "launcher" && p.activity ? t("friends.sidebar.launcher") : listText(p), server };
}

/** Runs the game, as far as the friend tells it. */
export const playing = (p: Presence) => p.activity && ["menu", "singleplayer", "multiplayer"].includes(p.state);

const RANK_ORDER: Rank[] = ["founder", "team", "gremium", "lac_plus", ""];

/** Highest rank first, then by name (a new list). */
export const byRank = <T extends Profile>(list: T[]): T[] =>
  [...list].sort((a, b) => RANK_ORDER.indexOf(a.rank) - RANK_ORDER.indexOf(b.rank) || a.name.localeCompare(b.name, undefined, { sensitivity: "base" }));

const version = (p: Presence) => (p.version ? ` · ${p.version}` : "");

/** "Online", "Im Hauptmenü · 1.8.9", "Auf hypixel.net", "Offline" … */
export function presenceText(p: Presence): string {
  if (p.state !== "offline" && !p.activity) return t("presence.online");
  switch (p.state) {
    case "offline":
      return t("presence.offline");
    case "launcher":
      return t("presence.online");
    case "menu":
      return t("presence.menu") + version(p);
    case "singleplayer":
      return t("presence.singleplayer") + version(p);
    case "multiplayer":
      return (p.detail ? t("presence.on_server", p.detail) : t("presence.multiplayer")) + version(p);
  }
}

/** Line in the friends list; for a shared server only the beginning (the address follows in bold). */
export function listText(p: Presence): string {
  if (p.state !== "offline" && !p.activity) return t("presence.list.online");
  if (p.state === "multiplayer" && p.detail) return t("presence.list.playing_on");
  const text = t(`presence.list.${p.state}`);
  return p.state === "offline" || p.state === "launcher" ? text : text + version(p);
}

/** "abwesend seit 12 Min." while nobody touches the game, else "". */
export const afkText = (p: Presence, now: number) =>
  p.afk && p.state !== "offline" ? t("presence.afk", playTime(Math.max(1, (now - p.afk) / 1000))) : "";

/** "zuletzt online vor 3 Std.", "" while online or when the friend does not tell it. */
export const lastSeenText = (f: Friend, now: number) =>
  f.lastSeen && f.presence.state === "offline" ? t("social.last_seen", ago(f.lastSeen, now)) : "";

/** "Welt offen · 1.21.4 · 2/8", with the name if the host shows it. */
export const worldText = (w: FriendWorld) => [w.name || t("social.world.open"), w.version, `${w.players}/${w.max + 1}`].filter(Boolean).join(" · ");

/** Everybody the host lets in is there. */
export const worldFull = (w: FriendWorld) => w.players > w.max;

/** The server a friend plays on and shares, else null. */
export const sharedServer = (p: Presence) => (p.state === "multiplayer" && p.detail ? p.detail : null);

const locale = language.replace("_", "-");
const time = new Intl.DateTimeFormat(locale, { hour: "2-digit", minute: "2-digit" });

export const clock = (at: number) => time.format(at);

/** When a chat had its newest message: the time today, "Gestern", "29. Dez." or with the year; "" for never. */
export function chatDate(at: number, now: number): string {
  if (!at) return "";
  const [d, today] = [new Date(at), new Date(now)];
  if (d.toDateString() === today.toDateString()) return clock(at);
  if (d.toDateString() === new Date(today.getFullYear(), today.getMonth(), today.getDate() - 1).toDateString()) return upperFirst(t("time.yesterday"));
  const year = d.getFullYear() === today.getFullYear() ? undefined : "2-digit";
  return d.toLocaleDateString(locale, year ? { day: "2-digit", month: "2-digit", year } : { day: "numeric", month: "short" });
}

export const upperFirst = (s: string) => s.slice(0, 1).toLocaleUpperCase(locale) + s.slice(1);

/** "27. November 2026" (format.date_long) */
export const longDay = (at: number) => new Date(at).toLocaleDateString(locale, { day: "numeric", month: "long", year: "numeric" });

/** "HEUTE", "GESTERN" or the day for the separators in a chat. */
export function dayLabel(at: number): string {
  const now = new Date();
  const day = new Date(at).toDateString();
  if (day === now.toDateString()) return t("chat.day.today");
  if (day === new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1).toDateString()) return t("chat.day.yesterday");
  const d = new Date(at);
  const year = d.getFullYear() === now.getFullYear() ? undefined : "numeric";
  return d
    .toLocaleDateString(locale, { weekday: year ? undefined : "long", day: "numeric", month: "long", year })
    .toLocaleUpperCase(locale);
}
