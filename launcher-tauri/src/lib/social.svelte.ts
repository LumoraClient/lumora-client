// Lumora Social (stage 5): the state of the connection that Rust keeps, the conversation on screen and what the page
// needs to show it. Kept for the whole launcher run, so the page comes back as it was left and the navigation badge
// stays up to date. Rust reports changes with `social` events; this side asks for the new state then.
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import type { UiError } from "./api";
import type { IconKind } from "./icons";
import { language, t, te } from "./i18n";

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
}

export interface Friend extends Profile {
  presence: Presence;
  since: number;
}

export interface FriendRequest extends Profile {
  incoming: boolean;
  at: number;
}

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

export interface Pending {
  nonce: string;
  text: string;
  at: number;
  error: UiError | null;
}

export interface Chat {
  messages: ChatMessage[];
  pending: Pending[];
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

export type RequestPolicy = "everyone" | "friends_of_friends" | "nobody";
export type PresenceMode = "online" | "busy" | "away" | "invisible";

export interface SocialState {
  status: "connecting" | "online" | "offline" | "rejected";
  statusText: UiError | null;
  server: string;
  me: Profile;
  friends: Friend[];
  requests: FriendRequest[];
  groups: Group[];
  conversations: Record<string, Conversation>;
  requestPolicy: RequestPolicy;
  presenceMode: PresenceMode;
  blocked: Profile[];
}

export interface GroupFields {
  name: string;
  description: string;
  icon: string;
  color: number;
}

export interface RoleFields {
  id: string | null;
  name: string;
  icon: string;
  color: number;
  manage: boolean;
}

export type Action =
  | { do: "addFriend"; name: string }
  | { do: "acceptFriend" | "declineFriend" | "removeFriend" | "block" | "unblock"; uuid: string }
  | { do: "requestPolicy"; value: RequestPolicy }
  | { do: "presenceMode"; value: PresenceMode }
  | { do: "createGroup"; group: GroupFields }
  | { do: "updateGroup"; id: string; group: GroupFields }
  | { do: "deleteGroup" | "leaveGroup"; id: string }
  | { do: "addMember" | "kickMember"; id: string; uuid: string }
  | { do: "memberRole"; id: string; uuid: string; role: string }
  | { do: "saveRole"; id: string; role: RoleFields }
  | { do: "mute"; conv: string; muted: boolean };

type SocialEvent =
  | { kind: "state" }
  | { kind: "conversation"; conv: string }
  | { kind: "notice"; notice: UiError }
  | { kind: "error"; error: UiError };

/** Limits, icons and colours of dev.lumora.social.Rules (the server enforces them). */
export const MESSAGE_MAX = 500;
export const GROUP_NAME_MAX = 32;
export const GROUP_DESCRIPTION_MAX = 300;
export const ROLE_NAME_MAX = 20;
export const ROLES_MAX = 12;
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
const OFFLINE: Presence = { state: "offline", detail: "", version: "", mode: "online" };
const LAUNCHER: Presence = { ...OFFLINE, state: "launcher" };
const NO_CHAT: Chat = { messages: [], pending: [], complete: false, loaded: false, error: null };
const TOAST_MS = 6000;
/** So many notices wait for the player at most. */
const NOTICES_MAX = 20;

class Social {
  /** null: no account signed in. */
  state = $state.raw<SocialState | null>(null);
  selected = $state<string | null>(null);
  chat = $state.raw<Chat>(NO_CHAT);
  infoTab = $state<"overview" | "members" | "settings">("overview");
  infoWanted = $state(true);
  toast = $state<string | null>(null);
  /** Einstellungen › Chat: count unread messages at the navigation entry. */
  unreadBadge = $state(true);
  /** The text being typed, per conversation. */
  drafts = $state<Record<string, string>>({});
  #shown = false;
  #loading = false;
  #again = false;
  #toastTimer: ReturnType<typeof setTimeout> | undefined;
  /** Notices of the server the player has not seen for their time yet, the oldest first. */
  #notices: string[] = [];

  async init() {
    await listen<SocialEvent>("social", ({ payload: e }) => {
      if (e.kind === "notice") this.#notice(te(e.notice));
      else if (e.kind === "error") this.say(te(e.error));
      else this.refresh();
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
  }

  #focus() {
    invoke("social_focus", { conv: this.#shown && document.hasFocus() ? this.selected : null });
  }

  /** Page or window came or went: a notice waits until it can be seen. */
  #attention() {
    this.#focus();
    if (!this.toast || this.toast === this.#notices[0]) this.#nextNotice();
  }

  /** Several events in a row (a sign-in sends many) lead to one more look, not to one each. */
  async refresh() {
    if (this.#loading) {
      this.#again = true;
      return;
    }
    this.#loading = true;
    try {
      do {
        this.#again = false;
        const me = this.me;
        this.state = await invoke<SocialState | null>("social_state");
        if (me && this.me !== me) {
          this.#notices = []; // they were for the other account
          this.#nextNotice();
        }
        await this.#loadChat();
        if (this.selected && !this.#exists(this.selected)) this.select(null);
        if (!this.selected) this.#selectFirst();
      } while (this.#again);
    } finally {
      this.#loading = false;
    }
  }

  async #loadChat() {
    const conv = this.selected;
    const chat = (conv && (await invoke<Chat | null>("social_chat", { conv }))) || NO_CHAT;
    if (conv !== this.selected) return;
    this.chat = chat;
    if (conv && !chat.loaded && !chat.error && this.online) invoke("social_history", { conv });
  }

  #exists(conv: string): boolean {
    if (!this.state) return false;
    return !!this.group(conv) || !!this.friend(this.other(conv)) || this.chat.messages.length > 0;
  }

  #selectFirst() {
    if (!this.state || !this.online) return;
    const first = this.state.groups[0]?.conv ?? (this.state.friends[0] && this.dm(this.state.friends[0].uuid));
    if (first) this.select(first);
  }

  select(conv: string | null) {
    if (conv !== this.selected) {
      this.selected = conv;
      this.infoTab = "overview";
      this.chat = NO_CHAT;
      this.#loadChat();
    }
    this.#focus();
  }

  older() {
    if (this.selected && this.chat.loaded && !this.chat.complete) invoke("social_history", { conv: this.selected });
  }

  send(text: string) {
    if (this.selected) invoke("social_send", { conv: this.selected, text });
  }

  retry(nonce: string) {
    invoke("social_retry", { nonce });
  }

  reconnect() {
    invoke("social_reconnect");
  }

  /** Runs an action; the id of a new group, else null. Fails with a UiError. */
  act(action: Action): Promise<string | null> {
    return invoke<string | null>("social_action", { action });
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
    return this.state?.conversations[conv]?.unread ?? 0;
  }

  /** Name of a player known from friends, requests or groups, else a short UUID. */
  nameOf(uuid: string): string {
    const s = this.state;
    if (!s) return "?";
    const known =
      [s.me, ...s.friends, ...s.requests].find((p) => p.uuid === uuid) ?? s.groups.flatMap((g) => g.members).find((m) => m.uuid === uuid);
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
    const unread = Object.values(s.conversations).reduce((n, c) => n + (c.muted ? 0 : c.unread), 0) + s.requests.filter((r) => r.incoming).length;
    if (this.unreadBadge && unread > 0) return { count: unread, quiet: false };
    return { count: s.friends.filter((f) => f.presence.state !== "offline").length, quiet: true };
  }
}

export const social = new Social();

// ---- groups and roles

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

export function presenceColor(p: Presence): string {
  if (p.state === "offline") return "#6b7280";
  return p.state === "launcher" || p.state === "menu" ? "var(--ok)" : "var(--warn)";
}

const version = (p: Presence) => (p.version ? ` · ${p.version}` : "");

/** "Online", "Im Hauptmenü · 1.8.9", "Auf hypixel.net", "Offline" … */
export function presenceText(p: Presence): string {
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
  if (p.state === "multiplayer" && p.detail) return t("presence.list.playing_on");
  const text = t(`presence.list.${p.state}`);
  return p.state === "offline" || p.state === "launcher" ? text : text + version(p);
}

/** The server a friend plays on and shares, else null. */
export const sharedServer = (p: Presence) => (p.state === "multiplayer" && p.detail ? p.detail : null);

const locale = language.replace("_", "-");
const time = new Intl.DateTimeFormat(locale, { hour: "2-digit", minute: "2-digit" });

export const clock = (at: number) => time.format(at);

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
