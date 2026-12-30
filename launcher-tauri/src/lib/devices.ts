// "Geräte und Schlüssel": what Rust tells about the keys of this PC, and the commands for it. Private keys never come
// here; only a new recovery key does, once, to be written down.
import { invoke } from "@tauri-apps/api/core";
import type { UiError } from "./api";

export interface DevicesView {
  /** False: this system cannot keep the keys safely. */
  available: boolean;
  /**
   * How this PC stands to the account: confirmed but a game still runs ("waiting"), no identity yet, one without this PC,
   * a device of it, blocked by the server, no longer in the signed list ("removed"), another identity than before, the known
   * one again after that ("back"), an outdated one, one that is not signed, none although this PC knows one ("missing"),
   * files on this PC that cannot be read.
   */
  standing:
    | "unknown"
    | "waiting"
    | "none"
    | "missing"
    | "unreadable"
    | "other"
    | "active"
    | "blocked"
    | "removed"
    | "changed"
    | "back"
    | "rollback"
    | "invalid";
  error: UiError | null;
  /** This PC can approve and remove others. */
  manages: boolean;
  signedIn: boolean;
  /** There is a backup that a recovery key opens. */
  recovery: boolean;
  /** When a new identity takes effect. */
  reset: number | null;
  /** It was made on this PC. */
  resetHere: boolean;
  /** One was made on this PC, but another one took its place. */
  resetLost: boolean;
  code: { code: string; expires: number } | null;
  /** This PC asked to be let in, also when it cannot show the code any more. */
  joining: boolean;
  pending: { name: string; expires: number } | null;
  waitsForGame: boolean;
  /** This PC has the private key of the identity the server shows, also when it is blocked or removed. */
  ownKey: boolean;
  /** An identity from before that is kept here is the one the server shows. */
  oldKey: boolean;
  /** Identities from before are kept here. */
  old: boolean;
  /** Let in with a code: the player has not said yet that he typed it. */
  joined: boolean;
  /** "rollback": the server shows an identity that was replaced here, not only an older list. */
  replaced: boolean;
  /** "back": the other identity in between was the new one made on this PC. */
  ownNew: boolean;
  /** PCs that neither this one nor its player let in. */
  strangers: Stranger[];
  pcs: number;
  /** Counts up when something about the keys changed. */
  revision: number;
}

export interface Pc {
  pc: string;
  name: string;
  own: boolean;
  blocked: boolean;
  since: number;
  /** The beginning of the day, 0 = unknown. */
  lastActive: number;
}

export interface Stranger {
  pc: string;
  name: string;
  /** Those the player answers for. */
  devices: string[];
}

export interface Session {
  id: string;
  kind: string;
  since: number;
  pc: string | null;
  own: boolean;
}

/** A new recovery key in groups; `asked`: which of them the player types to show that he has it. */
export interface RecoveryKey {
  groups: string[];
  asked: number[];
  /** The clipboard of this system can keep it to itself. */
  copy: boolean;
}

export interface Safety {
  /** "back": after another identity the server shows the known one again. "hidden": known, but the server shows none now. */
  state: "none" | "same" | "changed" | "back" | "rollback" | "invalid" | "hidden";
  /** 60 digits; null while the own identity is not in order. */
  number: string | null;
  verified: boolean;
  wasVerified: boolean;
  since: number;
}

/** What the player decides about a number; "kept" stays with the keys known before. */
export type Decision = "compared" | "notCompared" | "accepted" | "kept";

export const PC_NAME_MAX = 32;

/** Commands of the account `me`; when another one is active by now, nothing happens. */
export const devices = (me: string) => ({
  all: () => invoke<Pc[]>("social_devices", { me }),
  /** `replace`: the player was told that this PC already knows an identity. */
  setUp: (name: string, replace = false) => invoke<void>("social_devices_set_up", { me, name, replace }),
  join: (name: string) => invoke<void>("social_devices_join", { me, name }),
  cancelJoin: () => invoke<void>("social_devices_join_cancel", { me }),
  /** `dropped`: the blocked PCs the player was shown, here and below. */
  restore: (name: string, key: string, dropped: string[]) => invoke<void>("social_devices_restore", { me, name, key, dropped }),
  /** A PC that still has the identity the server shows comes back with new device keys. */
  reclaim: (name: string, dropped: string[]) => invoke<void>("social_devices_reclaim", { me, name, dropped }),
  /** The player typed the code of this PC himself. */
  confirmJoined: () => invoke<void>("social_devices_joined", { me }),
  /** He did not: this PC stops being a device and keeps its keys. */
  notJoined: () => invoke<void>("social_devices_not_joined", { me }),
  /** The player knows the PCs with these devices. */
  recognize: (devices: string[]) => invoke<void>("social_devices_recognize", { me, devices }),
  giveUp: () => invoke<void>("social_devices_give_up", { me }),
  /** The blocked PCs that approving a new one removes for good, or (`itself`) letting this one in. */
  dropped: (itself: boolean) => invoke<Pc[]>("social_devices_dropped", { me, itself }),
  approve: (code: string, dropped: string[]) => invoke<void>("social_devices_approve", { me, code, dropped }),
  reject: () => invoke<void>("social_devices_reject", { me }),
  rename: (pc: string, name: string) => invoke<void>("social_devices_rename", { me, pc, name }),
  remove: (pc: string) => invoke<void>("social_devices_remove", { me, pc }),
  /** When it takes effect, null: at once. */
  newIdentity: (name: string) => invoke<number | null>("social_identity_new", { me, name }),
  refuseIdentity: () => invoke<void>("social_identity_refuse", { me }),
  /** Stays with the known identity, which the server shows again. */
  keepIdentity: () => invoke<void>("social_identity_keep", { me }),
  /** Back to an identity from before that is kept here. */
  useOld: (name: string, dropped: string[]) => invoke<void>("social_identity_old_use", { me, name, dropped }),
  forgetOld: () => invoke<void>("social_identity_old_forget", { me }),
  newRecovery: () => invoke<RecoveryKey>("social_recovery_new", { me }),
  copyRecovery: () => invoke<void>("social_recovery_copy", { me }),
  printRecovery: () => invoke<void>("social_recovery_print"),
  dropRecovery: () => invoke<void>("social_recovery_drop", { me }),
  /** `old`: the player was told that the identities from before go with it. */
  confirmRecovery: (groups: string[], old: boolean) => invoke<void>("social_recovery_confirm", { me, groups, old }),
  safety: (uuid: string) => invoke<Safety>("social_safety", { me, uuid }),
  decide: (uuid: string, number: string, decision: Decision) =>
    invoke<Safety>("social_safety_decide", { me, uuid, number, decision }),
  sessions: () => invoke<Session[]>("social_sessions", { me }),
  endSession: (id: string) => invoke<void>("social_session_end", { me, id }),
});
