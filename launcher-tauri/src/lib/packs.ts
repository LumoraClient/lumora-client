// Modpacks, Lumora archives, instances of other launchers, export and backups (stage 4c): typed wrappers around the
// Rust commands. Paths come from the player (chosen or dropped); Rust reads and checks every file itself.
import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import type { InstanceInfo } from "./api";
import type { FilesResult, Msg, Platform } from "./content";

export interface PackFile {
  path: string;
  size: number;
  optional: boolean;
}

export interface PackPreview {
  name: string;
  version: string | null;
  summary: string | null;
  minecraftVersion: string | null;
  kind: string;
  kindLabel: string;
  loaderVersion: string | null;
  files: PackFile[];
  folders: Record<string, number>;
  overrideFiles: number;
  downloadBytes: number;
  overrideBytes: number;
  icon: string | null;
  problems: Msg[];
  skippedServerOnly: number;
  manual: string[];
  format: "mrpack" | "curseforge";
  author: string | null;
  importable: boolean;
}

export interface PackImportRequest {
  path: string;
  name: string;
  skip: string[];
  platform: Platform | null;
  project: string | null;
  version: string | null;
  author: string | null;
}

export interface PackProgress {
  bytesDone: number;
  bytesTotal: number;
  filesDone: number;
  filesTotal: number;
}

export interface DownloadedPack {
  path: string;
  project: string;
  version: string;
  author: string | null;
  title: string;
}

export type LauncherSource = "prism" | "multimc" | "curseforge" | "modrinth_app" | "official" | "folder";

export interface Found {
  index: number;
  source: LauncherSource;
  name: string;
  minecraftVersion: string;
  kindId: string;
  kindLabel: string;
  loaderVersion: string | null;
  gameDir: string;
  icon: string | null;
}

export interface SourceView {
  source: LauncherSource;
  found: Found[];
}

export interface ImportProgress {
  name: string;
  index: number;
  count: number;
  done: number;
  total: number;
}

export interface Backup {
  name: string;
  created: number;
  size: number;
}

export interface ExportOptions {
  config: boolean;
  options: boolean;
  servers: boolean;
}

export const packs = {
  pickFile: () => invoke<string | null>("pack_pick_file"),
  analyze: (path: string) => invoke<PackPreview>("pack_analyze", { path }),
  import: (request: PackImportRequest) => invoke<InstanceInfo>("pack_import", { request }),
  download: (platform: Platform, projectId: string, versionId: string | null) => invoke<DownloadedPack>("modpack_download", { platform, projectId, versionId }),
  importArchive: (path: string, name: string) => invoke<InstanceInfo>("archive_import", { path, name }),
  sources: () => invoke<SourceView[]>("import_sources"),
  scan: (folder: string | null) => invoke<Found[] | null>("import_scan", { folder }),
  size: (index: number) => invoke<number>("import_size", { index }),
  importFound: (indices: number[], worlds: boolean) => invoke<{ imported: InstanceInfo[]; failed: string[] }>("import_found", { indices, worlds }),
  cancel: () => invoke<void>("import_cancel"),
  export: (request: { instance: string; format: "mrpack" | "archive"; name: string; version: string; options: ExportOptions }) =>
    invoke<{ file: string; downloads: number; overrides: number } | null>("instance_export", { request }),
  backupSupported: (instance: string) => invoke<boolean>("backup_supported", { instance }),
  backups: (instance: string) => invoke<Backup[]>("backup_list", { instance }),
  backup: (instance: string) => invoke<Backup>("backup_create", { instance }),
  restore: (instance: string, name: string) => invoke<void>("backup_restore", { instance, name }),
  deleteBackup: (instance: string, name: string) => invoke<void>("backup_delete", { instance, name }),
  openBackups: (instance: string) => invoke<void>("backup_open_folder", { instance }),
  mergeOverwrites: (from: string, to: string) => invoke<string[]>("merge_settings_overwrites", { from, to }),
  mergeSettings: (from: string, to: string) => invoke<void>("merge_settings", { from, to }),
  mergeContent: (from: string, to: string) => invoke<FilesResult>("merge_content", { from, to }),
  onPackProgress: (f: (p: PackProgress) => void): Promise<UnlistenFn> => listen<PackProgress>("pack-progress", (e) => f(e.payload)),
  onImportProgress: (f: (p: ImportProgress) => void): Promise<UnlistenFn> => listen<ImportProgress>("import-progress", (e) => f(e.payload)),
};
