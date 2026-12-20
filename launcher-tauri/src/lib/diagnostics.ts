// Diagnose, Logs and Abstürze: the commands of src-tauri/src/diagnostics.rs.
import { invoke } from "@tauri-apps/api/core";

export type CheckItem = { name: string; status: "ok" | "warn" | "fail"; detail: string };

export type LogChunk = { next: number; lines: string[]; reset: boolean; file: string };

export type Suspect = {
  modId: string;
  name: string;
  file: string | null;
  reason: string;
  score: number;
  /** core: part of Lumora (a repair helps); user: the player's own mod (can be disabled) */
  kind: "core" | "user";
};

export type CrashReport = {
  instance: string;
  file: string;
  fileName: string;
  launcher: boolean;
  time: number;
  description: string;
  exception: string | null;
  exitCode: number | null;
  suspects: Suspect[];
  hints: { title: string; advice: string }[];
};

export type CrashInstance = { key: string; name: string; minecraftVersion: string };

export type Fix = {
  action: "more_memory" | "less_memory" | "graphics_backend" | "repair" | "disable_suspect" | "sign_in" | "open_library" | "none";
  memoryMb: number;
  backend: "vulkan" | "opengl" | null;
  suspect: Suspect | null;
};

export type Diagnosis = { key: string; what: string; why: string; steps: string[]; evidence: string; fix: Fix };

export const diagnostics = {
  logsSince: (from: number) => invoke<LogChunk>("logs_since", { from }),
  check: () => invoke<{ items: CheckItem[] }>("diagnostics_check"),
  open: (which: "logs" | "game" | "diagnostics") => invoke<void>("diagnostics_open", { which }),
  crashInstances: () => invoke<CrashInstance[]>("crash_instances"),
  crashes: (instance: string | null) => invoke<CrashReport[]>("crashes_list", { instance }),
  crashLoad: (instance: string, file: string) => invoke<CrashReport>("crash_load", { instance, file }),
  crashText: (r: CrashReport) => invoke<string>("crash_text", { instance: r.instance, file: r.file }),
  crashOpenFile: (r: CrashReport) => invoke<void>("crash_open_file", { instance: r.instance, file: r.file }),
  crashZip: (r: CrashReport) => invoke<string | null>("crash_zip", { instance: r.instance, file: r.file }),
  crashAnalyze: (r: CrashReport) => invoke<Diagnosis>("crash_analyze", { instance: r.instance, file: r.file }),
  crashDisableMod: (instance: string, file: string) => invoke<void>("crash_disable_mod", { instance, file }),
};

/** "6.0 GB" as the Java launcher's CrashPage.gb */
export const gb = (mb: number) => `${(mb / 1024).toFixed(1)} GB`;

export const backendName = (b: string | null) => (b === "vulkan" ? "Vulkan" : "OpenGL");
