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

/** The launcher runs on a Mac (set by Rust like the language). */
export const isMac = (window as { __LUMORA_OS?: string }).__LUMORA_OS === "macos";

/** The unfilled text; on a Mac `key.macos` comes first where it exists. English, then the key itself as fallback. */
function text(key: string): string {
  const own = isMac ? `${key}.macos` : key;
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

/** Text of an error from Rust. */
export function te(e: unknown, fallback = "common.failed"): string {
  if (typeof e === "object" && e !== null && typeof (e as { key?: unknown }).key === "string") {
    const err = e as { key: string; args?: string[] };
    return t(err.key, ...(err.args ?? []));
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
