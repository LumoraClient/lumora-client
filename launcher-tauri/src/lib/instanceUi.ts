// Shared presentation of instances, as the Swing launcher's InstanceUi: colours per loader, the one-line summary,
// origin groups, play time texts.
import type { InstanceInfo } from "./api";
import { t } from "./i18n";
import { theme, type Rgb } from "./theme";

export function kindColor(kind: string): Rgb {
  switch (kind) {
    case "lumora":
      return theme.accent;
    case "vanilla":
      return [0x5b, 0xa8, 0x4a];
    case "fabric":
      return [0xd8, 0xb4, 0x7a];
    case "quilt":
      return [0xa7, 0x7b, 0xf3];
    case "forge":
      return [0x7f, 0x93, 0xb5];
    case "neoforge":
      return [0xf0, 0x9a, 0x3e];
    default:
      return theme.accent;
  }
}

/** java.awt.Color.brighter(). */
export function brighter(c: Rgb): Rgb {
  const i = Math.floor(1 / 0.3);
  if (c.every((v) => v === 0)) return [i, i, i];
  return c.map((v) => (v > 0 && v < i ? i : Math.min(Math.floor(v / 0.7), 255))) as Rgb;
}

export function modded(kind: string): boolean {
  return kind !== "lumora" && kind !== "vanilla";
}

/** " + Lumora" when the Lumora Client runs next to the mod loader, else empty. */
export function lumoraSuffix(i: InstanceInfo): string {
  return i.lumoraClient && modded(i.kind) ? " + Lumora" : "";
}

/** "Fabric 0.16.9 · 1.21.4" / "Lumora · 26.3". */
export function summary(i: InstanceInfo): string {
  const loader = i.kindLabel + (modded(i.kind) && i.loaderVersion ? ` ${i.loaderVersion}` : "") + lumoraSuffix(i);
  return `${loader} · ${i.minecraftVersion}`;
}

/** "import:prism" -> "Prism Launcher". */
export function importSource(source: string | null): string {
  const s = source == null ? "" : source.startsWith("import:") ? source.substring(7) : source;
  return /^[a-z_]{1,24}$/.test(s) ? t(`import.source.${s}`) : s;
}

/** Origin group in the picker and on the instance page: null for own instances and the Lumora versions. */
export function importGroup(i: InstanceInfo): string | null {
  if (i.builtIn || i.source == null || i.source === "archive") return null;
  if (i.source.startsWith("import:")) return importSource(i.source);
  if (i.source === "curseforge") return "CurseForge";
  if (i.source === "modrinth" || i.source === "mrpack") return "Modrinth";
  return null;
}

/** PlayStats.ago */
export function ago(thenMs: number, nowMs = Date.now()): string {
  if (!thenMs) return t("time.never");
  const minutes = Math.max(0, Math.floor((nowMs - thenMs) / 60000));
  if (minutes < 1) return t("time.just_now");
  if (minutes < 60) return t("time.minutes_ago", minutes);
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return t("time.hours_ago", hours);
  const days = Math.floor(hours / 24);
  return days === 1 ? t("time.yesterday") : t("time.days_ago", days);
}

/** PlayStats.format */
export function playTime(seconds: number): string {
  const minutes = Math.floor(seconds / 60);
  if (minutes < 1) return seconds === 0 ? "–" : t("time.under_minute");
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h === 0 ? t("time.minutes", m) : t("time.hours_minutes", h, m);
}

export function lastPlayed(i: InstanceInfo): string {
  return i.lastPlayed ? t("instances.last_played", ago(i.lastPlayed)) : t("instances.never_played");
}

/** "Meine Erstellung", "Von ElocinDev", "Lumora", "Importiert aus Prism" … (InstanceTile.creator) */
export function creator(i: InstanceInfo): string {
  if (i.builtIn) return t("instances.creator.lumora");
  if (i.author != null) return t("instances.creator.by", i.author);
  if (i.source != null && i.source.startsWith("import:")) return t("instances.creator.imported", importSource(i.source));
  if (i.source != null && i.source !== "archive") return t("instances.origin.modpack");
  return t("instances.creator.own");
}

/** Sortable form of a version ("1.21.4" -> "00001.00021.00004."; "26.3" sorts after "1.21"). */
export function versionKey(v: string): string {
  return v
    .split(/[.-]/)
    .map((p) => (/^\d{1,5}$/.test(p) ? p.padStart(5, "0") : p) + ".")
    .join("");
}

/** Order of the instance kinds (InstanceKind.ordinal). */
export const KIND_ORDER = ["lumora", "vanilla", "fabric", "quilt", "forge", "neoforge"];
