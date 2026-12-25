// Live log: the commands of src-tauri/src/livelog.rs.
import { invoke } from "@tauri-apps/api/core";
import type { PlayEvent } from "./api";

/** Level (0 step of the launcher, 1 debug, 2 info, 3 warning, 4 error) and text. */
export type LogLine = [level: number, text: string];

export const WARN = 3;
export const ERROR = 4;
/** Number of the launcher's own log. */
export const LAUNCHER = 0;

/** One start of an instance. */
export interface LogSession {
  id: number;
  instance: string;
  state: PlayEvent["state"];
  stage: string;
  detail: string;
  /** 0..1, or -1 while unknown */
  fraction: number;
  pid: number | null;
  exitCode: number | null;
  /** Epoch ms. */
  started: number;
  ended: number | null;
  /** Where the player is, as far as the game reports it. */
  place: string | null;
  file: string | null;
}

export interface LogChunk {
  sessions: LogSession[];
  lines: LogLine[];
  next: number;
  /** The view starts over with `lines`. */
  reset: boolean;
  file: string | null;
}

/** A log file of an earlier run. */
export interface OldLog {
  name: string;
  /** Epoch ms of its last line. */
  written: number;
}

export const livelog = {
  read: (session: number, from: number) => invoke<LogChunk>("live_log", { session, from }),
  older: (instance: string) => invoke<OldLog[]>("old_logs", { instance }),
  readOlder: (instance: string, name: string) => invoke<LogLine[]>("old_log", { instance, name }),
  openOlder: (instance: string) => invoke<void>("old_logs_folder", { instance }),
  openFolder: (session: number) => invoke<void>("live_log_folder", { session }),
};
