// Konto page (stage 5): skins, capes, skin library, sessions and connection history. Tokens never reach the web view:
// every change runs in Rust with the account's fresh session.
import { invoke } from "@tauri-apps/api/core";
import { forgetFaces } from "./faces";

export interface PlayerSkin {
  uuid: string;
  name: string;
  /** data URL; null = no own skin (Steve/Alex as Mojang assigns it) */
  png: string | null;
  slim: boolean;
}

export interface Texture {
  id: string;
  state: string;
  url: string | null;
  variant: string | null;
  alias: string | null;
}

export interface SkinProfile {
  name: string;
  skins: Texture[];
  capes: Texture[];
}

export interface SavedSkin {
  id: string;
  name: string;
  slim: boolean;
  png: string;
}

export interface SessionRow {
  uuid: string;
  username: string;
  active: boolean;
  first: number;
  last: number;
}

export interface HistoryEvent {
  time: number;
  kind: string;
  uuid: string;
  username: string;
  detail: string;
}

export interface HistoryServer {
  address: string;
  first: number;
  last: number;
  visits: number;
  username: string;
  version: string;
}

export interface HistoryView {
  enabled: boolean;
  events: HistoryEvent[];
  servers: HistoryServer[];
}

/** The heads show the new skin the next time they appear. */
function changed(p: Promise<SkinProfile>): Promise<SkinProfile> {
  return p.finally(forgetFaces);
}

export const account = {
  skinOf: (uuid: string) => invoke<PlayerSkin>("skin_of", { uuid }),
  skinLookup: (name: string) => invoke<PlayerSkin>("skin_lookup", { name }),
  skinDefault: (slim: boolean) => invoke<string | null>("skin_default", { slim }),
  profile: () => invoke<SkinProfile>("skin_profile"),
  pickFile: () => invoke<{ name: string; png: string } | null>("skin_pick_file"),
  upload: (png: string, slim: boolean, keep: string | null) => changed(invoke<SkinProfile>("skin_upload", { png, slim, keep })),
  reset: () => changed(invoke<SkinProfile>("skin_reset")),
  cape: (cape: string | null) => invoke<SkinProfile>("skin_cape", { cape }),
  library: () => invoke<SavedSkin[]>("skin_library"),
  libraryApply: (id: string) => changed(invoke<SkinProfile>("skin_library_apply", { id })),
  libraryDelete: (id: string) => invoke<SavedSkin[]>("skin_library_delete", { id }),
  sessions: () => invoke<SessionRow[]>("security_sessions"),
  history: () => invoke<HistoryView>("history_get"),
  historyEnabled: (on: boolean) => invoke<HistoryView>("history_set_enabled", { on }),
  historyClear: (which: "events" | "servers") => invoke<HistoryView>("history_clear", { which }),
  historyRemoveServer: (address: string) => invoke<HistoryView>("history_remove_server", { address }),
};

const defaults = new Map<boolean, Promise<string | null>>();

/** Steve or Alex (`slim`) from an installed Minecraft as a data URL, null when there is none yet. */
export function defaultSkin(slim: boolean): Promise<string | null> {
  let skin = defaults.get(slim);
  if (!skin) {
    skin = account.skinDefault(slim).catch(() => null);
    defaults.set(slim, skin);
    // none yet: asked for again the next time, a version may be installed by then
    skin.then((s) => s ?? defaults.delete(slim));
  }
  return skin;
}

/** "d. MMM yyyy, HH:mm" as format.date_time in the language of the launcher. */
export function dateTime(ms: number, lang: string): string {
  return new Date(ms).toLocaleString(lang.replace("_", "-"), { day: "numeric", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit" });
}
