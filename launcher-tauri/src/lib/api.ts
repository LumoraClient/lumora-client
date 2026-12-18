// Typed wrappers around the Rust commands. The web view never receives tokens.
import { invoke } from "@tauri-apps/api/core";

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

/** Error as sent by Rust: a language key plus an optional technical detail. */
export interface UiError {
  key: string;
  detail?: string | null;
}

export const api = {
  appInfo: () => invoke<AppInfo>("app_info"),
  accounts: () => invoke<AccountList>("accounts_list"),
  setActive: (uuid: string) => invoke<AccountList>("accounts_set_active", { uuid }),
  remove: (uuid: string) => invoke<AccountList>("accounts_remove", { uuid }),
  sessionReadable: () => invoke<boolean>("accounts_session_readable"),
};

export function isUiError(e: unknown): e is UiError {
  return typeof e === "object" && e !== null && typeof (e as UiError).key === "string";
}
