// Typed wrappers around the Rust commands. The web view never receives tokens.
import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";

export interface Account {
  uuid: string;
  username: string;
  added: number;
  lastUsed: number;
}

export interface AccountList {
  active: string | null;
  accounts: Account[];
}

/** Look from the settings (Einstellungen › Darstellung). */
export interface Appearance {
  accentColor: string;
  pixelStyle: boolean;
  reduceMotion: boolean;
  quickPlay: boolean;
}

export interface AppInfo {
  version: string;
  dataDir: string;
  /** The sign-in is stored encrypted; on Linux only with a keyring. */
  encrypted: boolean;
}

/** Code sign-in: open `verificationUri` and enter `userCode`. */
export interface DevicePrompt {
  userCode: string;
  verificationUri: string;
  expiresIn: number;
}

/** Error as sent by Rust: a language key plus its arguments. */
export interface UiError {
  key: string;
  args: string[];
}

export interface InstanceInfo {
  key: string;
  id: string;
  name: string;
  kind: "lumora" | "vanilla" | "fabric" | "quilt" | "forge" | "neoforge";
  kindLabel: string;
  minecraftVersion: string;
  loaderVersion: string | null;
  loaderPinned: boolean;
  lumoraClient: boolean;
  builtIn: boolean;
  profileId: string | null;
  /** Own icon as a data URL. */
  icon: string | null;
  source: string | null;
  author: string | null;
  group: string | null;
  created: string | null;
  javaPath: string | null;
  minMemoryMb: number | null;
  maxMemoryMb: number | null;
  windowWidth: number | null;
  windowHeight: number | null;
  jvmArgs: string[];
  /** Epoch ms of the last start, 0 = never. */
  lastPlayed: number;
  playSeconds: number;
  launches: number;
  folder: string | null;
}

/** Fields for creating or changing an own instance (the instance.json format). */
export interface InstanceSpec {
  name: string;
  kind: string;
  minecraftVersion: string;
  loaderVersion?: string | null;
  loaderPinned?: boolean;
  lumoraClient?: boolean;
  javaPath?: string | null;
  minMemoryMb?: number | null;
  maxMemoryMb?: number | null;
  windowWidth?: number | null;
  windowHeight?: number | null;
  jvmArgs?: string[];
  group?: string | null;
}

export interface GameVersion {
  id: string;
  type: string;
}

/** Game folder of a built-in instance: the standard folder or its own; Lumora settings shared or its own. */
export interface FolderChoice {
  own: boolean;
  sharedSettings: boolean;
  gameDir: string;
  configDir: string;
}

/** A Minecraft version the Lumora Client runs on and its built-in profile. */
export interface LumoraVersion {
  minecraftVersion: string;
  profile: string;
}

export interface LoaderVersion {
  version: string;
  label: string;
  stable: boolean;
  recommended: boolean;
}

export interface Selection {
  selected: InstanceInfo;
  multipleInstances: boolean;
}

/** A server of the start page's Quick Play bar (icon: PNG data URL). */
export interface QuickPlayServer {
  name: string;
  address: string;
  icon: string | null;
}

/** Start straight into a world (folder name) or onto a server ("host[:port]"). */
export type QuickPlay = { kind: "singleplayer" | "multiplayer"; target: string };

export interface RunningGame {
  instanceId: string;
  pid: number;
}

/** Progress of a start and the state of a running game (event `play`). */
export interface PlayEvent {
  instanceId: string;
  state: "preparing" | "signing_in" | "launching" | "running" | "exited" | "failed" | "cancelled";
  stage: string;
  fraction: number;
  detail: string;
  pid: number | null;
  exitCode: number | null;
  crashReport: string | null;
  outputLog: string | null;
  error: [string, string[]] | null;
  /** Several failed starts in a row: a Lumora build to go back to. */
  fallback: string | null;
}

export const api = {
  appInfo: () => invoke<AppInfo>("app_info"),
  appearance: () => invoke<Appearance>("appearance"),
  /** The player's skin as a data URL (public profile, Mojang servers only), null when not available. */
  playerSkin: (uuid: string) => invoke<string | null>("player_skin", { uuid }),
  accounts: () => invoke<AccountList>("accounts_list"),
  setActive: (uuid: string) => invoke<AccountList>("accounts_set_active", { uuid }),
  remove: (uuid: string) => invoke<AccountList>("accounts_remove", { uuid }),
  sessionReadable: () => invoke<boolean>("accounts_session_readable"),
  ensureSession: () => invoke<boolean>("accounts_ensure_session"),
  loginBrowser: () => invoke<AccountList>("login_browser"),
  loginDevice: () => invoke<AccountList>("login_device"),
  loginCancel: () => invoke<void>("login_cancel"),
  loginReopenBrowser: () => invoke<void>("login_reopen_browser"),
  loginOpenVerification: () => invoke<void>("login_open_verification"),
  playSelection: () => invoke<Selection>("play_selection"),
  playSelect: (key: string) => invoke<void>("play_select", { key }),
  instances: () => invoke<InstanceInfo[]>("instances_list"),
  instancesAddable: () => invoke<InstanceInfo[]>("instances_addable"),
  instanceAddBuiltIn: (profile: string, lumora: boolean) => invoke<InstanceInfo>("instances_add_built_in", { profile, lumora }),
  instanceRemoveBuiltIn: (key: string) => invoke<void>("instances_remove_built_in", { key }),
  instanceCreate: (spec: InstanceSpec) => invoke<InstanceInfo>("instances_create", { spec }),
  instanceRename: (key: string, name: string) => invoke<InstanceInfo>("instances_rename", { key, name }),
  instanceUpdate: (key: string, changes: InstanceSpec) => invoke<InstanceInfo>("instances_update", { key, changes }),
  instanceDuplicate: (key: string, name: string) => invoke<InstanceInfo>("instances_duplicate", { key, name }),
  instanceDelete: (key: string) => invoke<void>("instances_delete", { key }),
  instanceOpenFolder: (key: string) => invoke<void>("instances_open_folder", { key }),
  /** Native file dialog for a PNG/JPEG; null when cancelled. */
  instanceChooseIcon: (key: string) => invoke<InstanceInfo | null>("instances_choose_icon", { key }),
  instancesView: () => invoke<{ sort: string; view: string; defaultMaxMemoryMb: number; defaultMinMemoryMb: number }>("instances_view"),
  instancesSetView: (sort: string, view: string) => invoke<void>("instances_set_view", { sort, view }),
  instanceFolderChoice: (key: string) => invoke<FolderChoice>("instances_folder_choice", { key }),
  instanceSetFolderChoice: (key: string, own: boolean, shared: boolean) =>
    invoke<FolderChoice>("instances_set_folder_choice", { key, own, shared }),
  /** Native file dialog for a Java executable; null when cancelled. */
  pickJava: () => invoke<string | null>("pick_java"),
  gameVersions: (snapshots: boolean, loader: string | null = null) => invoke<GameVersion[]>("game_versions", { snapshots, loader }),
  loaderVersions: (loader: string, minecraft: string) => invoke<LoaderVersion[]>("loader_versions", { loader, minecraft }),
  lumoraVersions: () => invoke<LumoraVersion[]>("lumora_versions"),
  lumoraOnLoader: (loader: string, minecraft: string) => invoke<boolean>("lumora_on_loader", { loader, minecraft }),
  playRunning: () => invoke<RunningGame[]>("play_running"),
  /** Starts an instance (null = the selected one). */
  playStart: (instance: string | null, repair: boolean, quickPlay: QuickPlay | null = null) =>
    invoke<number>("play_start", { instance, repair, quickPlay }),
  quickPlayServers: () => invoke<QuickPlayServer[]>("quick_play_servers"),
  playCancel: () => invoke<void>("play_cancel"),
  playStop: (pid: number) => invoke<void>("play_stop", { pid }),
  onPlay: (f: (e: PlayEvent) => void): Promise<UnlistenFn> => listen<PlayEvent>("play", (e) => f(e.payload)),
  onDevicePrompt: (f: (p: DevicePrompt) => void): Promise<UnlistenFn> =>
    listen<DevicePrompt>("login-device", (e) => f(e.payload)),
};

export function isUiError(e: unknown): e is UiError {
  return typeof e === "object" && e !== null && typeof (e as UiError).key === "string";
}
