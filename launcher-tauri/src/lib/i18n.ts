// Language texts come from the launcher's shared language files; no UI text is written in code.
import de from "../../../launcher-core/src/main/resources/lumora/lang/de_de.json";
import en from "../../../launcher-core/src/main/resources/lumora/lang/en_us.json";

type Table = Record<string, string>;

const tables: Record<string, Table> = { de_de: de as Table, en_us: en as Table };

function pick(): Table {
  const lang = (navigator.language || "en").toLowerCase();
  return lang.startsWith("de") ? tables.de_de : tables.en_us;
}

const table = pick();

/** Text for `key` with `{0}`, `{1}` … replaced; falls back to English, then to the key itself. */
export function t(key: string, ...args: (string | number)[]): string {
  const raw = table[key] ?? tables.en_us[key] ?? key;
  return raw.replace(/\{(\d+)\}/g, (m, i) => (args[Number(i)] !== undefined ? String(args[Number(i)]) : m));
}

/** Plural form `key.one` / `key.other`, as used by the Java launcher. */
export function tn(key: string, n: number): string {
  return t(n === 1 ? `${key}.one` : `${key}.other`, n);
}
