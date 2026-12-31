// Reports, punishments and limits for the Lumora team (Rust: social/moderation.rs).
import { invoke } from "@tauri-apps/api/core";
import type { ProfileInfo } from "./social.svelte";

/** The name is empty where the server only knows the id. */
export interface Who {
  uuid: string;
  name: string;
}

export interface Report {
  id: number;
  /** null: that account is gone. */
  reporter: Who | null;
  target: Who;
  reason: string;
  text: string;
  /** What the reporter chose to show; `mine`: written by the reporter. Not proven. */
  messages: { mine: boolean; at: number; text: string }[];
  created: number;
}

/** A punishment, also one that is lifted or over. */
export interface Entry {
  id: number;
  kind: "warning" | "mute" | "ban";
  reason: string;
  by: Who | null;
  issued: number;
  /** 0 = for good. */
  expires: number;
  /** 0 = not lifted. */
  lifted: number;
  liftedBy: Who | null;
}

export interface Limit {
  key: string;
  value: number;
  standard: number;
  min: number;
  max: number;
}

/** Requests of the account `me`; when another one is active by now, nothing is sent. */
export const moderation = (me: string) => ({
  /** Open reports, the newest first; `before`: older than this one. */
  reports: (before: number | null) => invoke<Report[]>("social_reports", { me, before }),
  close: (id: number, note: string) => invoke<void>("social_report_close", { me, id, note }),
  sanctions: (uuid: string) => invoke<Entry[]>("social_sanctions", { me, uuid }),
  /** `minutes` null: for good. */
  punish: (p: { uuid: string; kind: Entry["kind"]; reason: string; minutes: number | null }) =>
    invoke<void>("social_punish", { me, ...p }),
  /** What a player wrote for the profile. */
  profile: (uuid: string) => invoke<ProfileInfo>("social_profile_of", { me, uuid }),
  /** Takes away the text, the links and the servers. */
  clearProfile: (uuid: string) => invoke<void>("social_profile_clear", { me, uuid }),
  lift: (id: number) => invoke<void>("social_lift", { me, id }),
  limits: () => invoke<Limit[]>("social_limits", { me }),
  setLimit: (key: string, value: number) => invoke<Limit[]>("social_limit_set", { me, key, value }),
});
