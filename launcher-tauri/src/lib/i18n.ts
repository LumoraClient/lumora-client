// Language texts come from the launcher's shared language files; no UI text is written in code.
import de from "../../resources/lang/de_de.json";
import en from "../../resources/lang/en_us.json";

type Table = Record<string, string>;

const tables: Record<string, Table> = { de_de: de as Table, en_us: en as Table };

/** The interface language of the settings, set by Rust before the page loads (German unless English was chosen). */
export const language: string = (window as { __LUMORA_LANG?: string }).__LUMORA_LANG === "en_us" ? "en_us" : "de_de";

function pick(): Table {
  return tables[language];
}

const table = pick();

/** "windows", "macos" or "linux" (set by Rust like the language). */
const os = (window as { __LUMORA_OS?: string }).__LUMORA_OS ?? "windows";

/** The launcher runs on a Mac. */
export const isMac = os === "macos";

/**
 * The unfilled text; on a Mac `key.macos` and on Linux `key.linux` come first where they exist. English, then the key
 * itself as fallback.
 */
function text(key: string): string {
  const own = `${key}.${os}`;
  return table[own] ?? table[key] ?? tables.en_us[key] ?? key;
}

/** Text for `key` with `{0}`, `{1}` … replaced; falls back to English, then to the key itself. */
export function t(key: string, ...args: (string | number)[]): string {
  return text(key).replace(/\{(\d+)\}/g, (m, i) => (args[Number(i)] !== undefined ? String(args[Number(i)]) : m));
}

/** Plural form `key.one` / `key.other`, as used by the Java launcher. */
export function tn(key: string, n: number, ...more: (string | number)[]): string {
  return t(n === 1 ? `${key}.one` : `${key}.other`, n, ...more);
}

function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);
}

/**
 * For the few language texts that contain simple markup (`<b>`, `<br>`): the text itself comes from our own
 * language files, every argument is escaped.
 */
export function th(key: string, ...args: (string | number)[]): string {
  return t(key, ...args.map((a) => escapeHtml(String(a))));
}

/** "27. Dez. 2026, 18:30" in the local time. */
export const dateTime = (ms: number) =>
  new Date(ms).toLocaleString(language.replace("_", "-"), { day: "numeric", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit" });

/** Errors whose argument is a point in time (epoch ms). */
const WITH_TIME = new Set(["social.server.account.muted_until"]);

/** Errors whose argument is how long to wait (ms). */
const WITH_DURATION = new Set(["social.server.friend.cooldown"]);

/** "45 Min.", "23 Std. 10 Min." as the server writes it: rounded up, so that it is never too early. */
function duration(ms: number): string {
  const minutes = Math.max(1, Math.ceil(ms / 60_000));
  const hours = Math.floor(minutes / 60);
  const parts = [
    hours > 0 && t("social.server.duration.hours", hours),
    minutes % 60 > 0 && t("social.server.duration.minutes", minutes % 60),
  ];
  return parts.filter(Boolean).join(" ");
}

/** Text of an error from Rust; with the waiting time where the server named one. */
export function te(e: unknown, fallback = "common.failed"): string {
  if (typeof e === "object" && e !== null && typeof (e as { key?: unknown }).key === "string") {
    const err = e as { key: string; args?: string[]; retryAfter?: number };
    const args = err.args ?? [];
    const wait = WITH_DURATION.has(err.key);
    const shown = WITH_TIME.has(err.key) ? dateTime : wait ? duration : null;
    const text = t(err.key, ...(shown ? args.map((a) => (/^\d{1,15}$/.test(a) ? shown(Number(a)) : a)) : args));
    if (!err.retryAfter || wait) return text;
    if (err.retryAfter > 2 * 3_600_000) return `${text} ${t("social.retry_after.long", duration(err.retryAfter))}`;
    const seconds = Math.ceil(err.retryAfter / 1000);
    return `${text} ${seconds < 120 ? tn("social.retry_after.seconds", seconds) : tn("social.retry_after.minutes", Math.ceil(seconds / 60))}`;
  }
  return t(fallback);
}

/** Texts with Java format patterns (`%s`, `%.1f`, `%+.0f`, `%%`), as String.format(Lang.locale(), …) fills them. */
export function tf(key: string, ...args: (string | number)[]): string {
  const locale = language.replace("_", "-");
  let next = 0;
  return text(key).replace(/%(\+)?(?:\.(\d+))?([sf%])/g, (_m, plus: string | undefined, digits: string | undefined, kind: string) => {
    if (kind === "%") return "%";
    const a = args[next++];
    if (kind === "s") return a === undefined ? "" : String(a);
    const n = Number(a);
    const d = digits === undefined ? 6 : Number(digits);
    const s = n.toLocaleString(locale, { minimumFractionDigits: d, maximumFractionDigits: d, useGrouping: false });
    return plus && n >= 0 ? `+${s}` : s;
  });
}
