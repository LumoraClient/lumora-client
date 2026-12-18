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

export interface AppInfo {
  version: string;
  dataDir: string;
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

export interface ProfileInfo {
  id: string;
  displayName: string;
  minecraftVersion: string;
}

export interface Selection {
  profiles: ProfileInfo[];
  selected: string;
  flavor: "lumora" | "vanilla";
}

export interface RunningGame {
  instanceId: string;
  pid: number;
}

/** Progress of a start and the state of a running game (event `play`). */
export interface PlayEvent {
  instanceId: string;
  state: "preparing" | "signing_in" | "launching" | "running" | "exited" | "failed";
  stage: string;
  fraction: number;
  detail: string;
  pid: number | null;
  exitCode: number | null;
  crashReport: string | null;
  outputLog: string | null;
  error: [string, string[]] | null;
}

export const api = {
  appInfo: () => invoke<AppInfo>("app_info"),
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
  playSelect: (profile: string, flavor: string) => invoke<void>("play_select", { profile, flavor }),
  playRunning: () => invoke<RunningGame[]>("play_running"),
  playStart: (profile: string, flavor: string, repair: boolean) =>
    invoke<number>("play_start", { profile, flavor, repair }),
  playCancel: () => invoke<void>("play_cancel"),
  playStop: (pid: number) => invoke<void>("play_stop", { pid }),
  onPlay: (f: (e: PlayEvent) => void): Promise<UnlistenFn> => listen<PlayEvent>("play", (e) => f(e.payload)),
  onDevicePrompt: (f: (p: DevicePrompt) => void): Promise<UnlistenFn> =>
    listen<DevicePrompt>("login-device", (e) => f(e.payload)),
};

export function isUiError(e: unknown): e is UiError {
  return typeof e === "object" && e !== null && typeof (e as UiError).key === "string";
}
