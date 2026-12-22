// Bibliothek page (stage 5): content of one instance and live server status.
import { invoke } from "@tauri-apps/api/core";

export interface World {
  folder: string;
  name: string;
  lastPlayed: number | null;
  mode: string;
  hardcore: boolean;
  icon: string | null;
}

export interface BenchmarkRun {
  time: number;
  avgFps: number;
  onePercentLowFps: number;
  p99Ms: number;
  frames: number;
  seconds: number;
  renderer: string | null;
}

export interface LibraryData {
  playSeconds: number;
  launches: number;
  lastPlayed: number;
  benchmarks: BenchmarkRun[];
  worlds: World[];
  servers: { name: string; address: string; icon: string | null }[];
  screenshots: { file: string; taken: number; size: number }[];
  packs: { name: string; folder: boolean }[];
}

export interface ServerStatus {
  motd: string;
  online: number;
  max: number;
  version: string;
  pingMs: number;
  favicon: string | null;
}

export const library = {
  recent: (instance: string) => invoke<{ image: string | null; world: { folder: string; name: string } | null }>("library_recent", { instance }),
  installed: (instance: string) => invoke<boolean>("library_installed", { instance }),
  data: (instance: string) => invoke<LibraryData>("library_data", { instance }),
  ping: (address: string) => invoke<ServerStatus>("server_ping", { address }),
  thumbnail: (instance: string, file: string) => invoke<string | null>("library_thumbnail", { instance, file }),
  open: (instance: string, which: string, name: string | null = null) => invoke<void>("library_open", { instance, which, name }),
  backup: (instance: string, world: string) => invoke<{ file: string; size: number; dir: string }>("library_backup_world", { instance, world }),
};
