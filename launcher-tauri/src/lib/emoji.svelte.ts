// The emoji of the Lumora client: one list and the same picture sheets for launcher and game, taken from the client's
// resources when the launcher is built. The list is large, so it is loaded only when an emoji is shown the first time.
const sheets = import.meta.glob<string>("../../../lumora-core/src/main/resources/assets/lumora/textures/font/emoji_*.png", {
  eager: true,
  query: "?url",
  import: "default",
});
/** emoji_0 … emoji_7 */
const SHEETS = Object.keys(sheets)
  .sort()
  .map((k) => sheets[k]);

interface Entry {
  name: string;
  aliases: string[];
  tags: string[];
  category: string;
}

export interface Emoji {
  key: string;
  index: number;
  words: string;
}

/** Cells per row and column of a sheet. */
export const COLUMNS = 16;

class EmojiTable {
  list = $state.raw<Emoji[]>([]);
  #names = $state.raw<ReadonlyMap<string, number>>(new Map());
  #loading: Promise<void> | null = null;

  load(): Promise<void> {
    this.#loading ??= import("../../../lumora-core/src/main/resources/assets/lumora/emoji/emojis.json").then(
      ({ default: table }) => {
        const all: Entry[] = table.emojis;
        const names = new Map<string, number>();
        all.forEach((e, i) => e.aliases.forEach((a) => names.set(a, i)));
        all.forEach((e, i) => names.set(e.name, i));
        this.#names = names;
        const words = (e: Entry) => [e.name, ...e.aliases, ...e.tags].join(" ").replaceAll("_", " ");
        const list = all.map((e, index) => ({ key: e.name, index, words: words(e) }));
        // the own emotes are the last in the sheets and the first to choose from
        const own = all.findIndex((e) => e.category === "lumora");
        this.list = own < 0 ? list : [...list.slice(own), ...list.slice(0, own)];
      },
      () => {
        this.#loading = null;
      },
    );
    return this.#loading;
  }

  /** The place of an emoji in the sheets, undefined for an unknown name. */
  index(name: string): number | undefined {
    return this.#names.get(name);
  }
}

export const emoji = new EmojiTable();

/** A text in parts: `name` for those that may be an emoji, like `:lumi:`. */
export const emojiParts = (text: string): { text: string; name: string }[] =>
  text.split(/(:[a-z0-9_+-]{1,40}:)/).filter(Boolean).map((part) => ({ text: part, name: /^:[a-z0-9_+-]+:$/.test(part) ? part.slice(1, -1) : "" }));

/** Sheet, column and row of an emoji. */
export function cell(index: number): { sheet: string; x: number; y: number } {
  const n = index % (COLUMNS * COLUMNS);
  return { sheet: SHEETS[Math.floor(index / (COLUMNS * COLUMNS))], x: n % COLUMNS, y: Math.floor(n / COLUMNS) };
}
