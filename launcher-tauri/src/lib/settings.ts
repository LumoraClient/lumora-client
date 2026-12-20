// Einstellungen (stage 5): typed wrappers around the Rust commands. Every change is saved by Rust right away and
// checked there; the page only shows what Rust returns.
import { invoke } from "@tauri-apps/api/core";

export interface ProfileChip {
  id: string;
  minecraftVersion: string;
}

export interface SettingsValues {
  [key: string]: unknown;
  portableSelfUpdate: boolean;
  checkForUpdates: boolean;
  prereleases: boolean;
  minimizeToTray: boolean;
  showSnapshots: boolean;
  quickPlay: boolean;
  reduceMotion: boolean;
  hardwareAcceleration: boolean;
  multipleInstances: boolean;
  forceFullscreen: boolean;
  performanceFlags: boolean;
  rememberPatch: boolean;
  socialShareServer: boolean;
  unreadBadge: boolean;
  discordShowServer: boolean;
  anonymousStats: boolean;
  heapDumpOnOom: boolean;
  hangDump: boolean;
  advancedSettings: boolean;
  pixelStyle: boolean;
  language: string;
  startPage: string;
  afterLaunch: string;
  graphicsBackend: string;
  notificationLevel: string;
  debugMode: string;
  parallelDownloads: number;
  downloadCacheGb: number;
  logRetentionDays: number;
  maxMemoryMb: number;
  minMemoryMb: number;
  windowWidth: number | null;
  windowHeight: number | null;
  accentColor: string;
  javaPath: string | null;
  extraJvmArgs: string[];
  environmentVariables: string[];
  debugAddress: string;
  visibleProfiles: string[];
}

export interface Settings {
  values: SettingsValues;
  version: string;
  dataDir: string;
  installDir: string;
  standardDir: string;
  launcherDir: string;
  totalRamMb: number;
  profiles: ProfileChip[];
  /** null: only the installed launcher can start with Windows. */
  autostart: boolean | null;
  curseforge: boolean;
}

export type StorageKind =
  | "runtimes"
  | "cache"
  | "libraries"
  | "assets"
  | "versions"
  | "logs"
  | "crashes"
  | "worlds"
  | "mods"
  | "packs"
  | "screenshots"
  | "configs"
  | "other";

export interface StorageCategory {
  kind: StorageKind;
  bytes: number;
  files: number;
  clearable: boolean;
}

export interface StorageReport {
  categories: StorageCategory[];
  total: number;
  diskFree: number;
  diskTotal: number;
  unusedBytes: number;
  unusedFiles: number;
}

export interface LauncherRelease {
  version: string;
  notes: string;
}

export const settings = {
  get: () => invoke<Settings>("settings_get"),
  set: (key: string, value: unknown) => invoke<Settings>("settings_set", { key, value }),
  pickFolder: (which: "data" | "game") => invoke<Settings | null>("settings_pick_folder", { which }),
  pickJava: () => invoke<Settings | null>("settings_pick_java"),
  openFolder: (which: "data" | "game" | "launcher" | "logs") => invoke<void>("settings_open_folder", { which }),
  openPage: (which: "curseforge_console" | "ms_two_step" | "ms_activity") => invoke<void>("open_known_page", { which }),
  curseforgeSet: (key: string) => invoke<boolean>("curseforge_key_set", { key }),
  curseforgeTest: () => invoke<void>("curseforge_key_test"),
  autostart: (on: boolean) => invoke<boolean>("autostart_set", { on }),
  ingameTheme: (lumora: boolean) => invoke<void>("settings_ingame_theme", { lumora }),
  resetClient: () => invoke<number>("settings_reset_client"),
  restoreInstances: () => invoke<string[]>("settings_restore_instances"),
  resetDefaults: () => invoke<Settings>("settings_reset_defaults"),
  storageScan: () => invoke<StorageReport>("storage_scan"),
  storageClear: (kind: StorageKind) => invoke<number>("storage_clear", { kind }),
  storageClearUnused: () => invoke<number>("storage_clear_unused"),
  storageOpen: (kind: StorageKind) => invoke<void>("storage_open", { kind }),
  updateCheck: () => invoke<LauncherRelease | null>("launcher_update_check"),
  updateOpen: () => invoke<void>("launcher_update_open"),
  quit: () => invoke<void>("app_quit"),
};

/** StorageUsage.format: "9.00 GB", "710.1 MB", "993 kB", "0 B" (decimal units). */
export function formatBytes(bytes: number): string {
  if (bytes < 1000) return `${bytes} B`;
  if (bytes < 1_000_000) return `${Math.round(bytes / 1000)} kB`;
  if (bytes < 1_000_000_000) return `${(bytes / 1e6).toFixed(1)} MB`;
  return `${(bytes / 1e9).toFixed(2)} GB`;
}

/** Theme.PRESETS: the accent colours offered as tiles. */
export const ACCENT_PRESETS: { name: string; hex: string }[] = [
  { name: "blue", hex: "#3B82F6" },
  { name: "ice_blue", hex: "#38BDF8" },
  { name: "turquoise", hex: "#18B4CC" },
  { name: "indigo", hex: "#6366F1" },
  { name: "purple", hex: "#8B5CF6" },
  { name: "violet", hex: "#A855F7" },
  { name: "pink", hex: "#EC4899" },
  { name: "green", hex: "#22C55E" },
  { name: "emerald", hex: "#10B981" },
  { name: "orange", hex: "#F97316" },
  { name: "yellow", hex: "#F59E0B" },
  { name: "red", hex: "#EF4444" },
  { name: "slate", hex: "#64748B" },
  { name: "white", hex: "#E5E7EB" },
];
