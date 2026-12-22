// News page (stage 5): the feeds, their pictures and the opened article. Kept for the whole launcher run, so the page
// comes back as it was left (NewsPage.java is created once, too).
import { invoke } from "@tauri-apps/api/core";
import { language, t } from "./i18n";

export type Source = "lumora" | "minecraft";

export interface NewsItem {
  source: Source;
  id: string;
  title: string;
  text: string;
  /** yyyy-MM-dd */
  date: string | null;
  image: string | null;
  author: string | null;
}

export interface Change {
  source: Source;
  id: string;
  title: string;
  version: string;
  snapshot: boolean;
  date: string | null;
  image: string | null;
  items: string[];
  article: boolean;
}

export type Block =
  | { kind: "heading"; text: string }
  | { kind: "paragraph"; text: string }
  | { kind: "section"; text: string }
  | { kind: "list"; items: string[] }
  | { kind: "image"; image: string; caption: string | null }
  | { kind: "html"; html: string };

export interface Article {
  source: Source;
  id: string;
  title: string;
  subtitle: string | null;
  date: string | null;
  author: string;
  badge: string | null;
  hero: string | null;
  link: string | null;
  blocks: Block[];
}

interface Feed {
  items: NewsItem[];
  changes: Change[];
}

/** Pictures shipped with the launcher ("bundled:<name>.png"). */
const BUNDLED = import.meta.glob<string>("../../../launcher-core/src/main/resources/lumora/news/*.png", {
  query: "?url",
  import: "default",
  eager: true,
});
const bundled = new Map(Object.entries(BUNDLED).map(([path, url]) => [path.slice(path.lastIndexOf("/") + 1), url]));
const pictures = new Map<string, Promise<string | null>>();

/** Address or data URL of a news picture; null when there is none (offline). */
export function newsPicture(image: string | null): Promise<string | null> {
  if (!image) return Promise.resolve(null);
  if (image.startsWith("bundled:")) return Promise.resolve(bundled.get(image.slice(8)) ?? null);
  let p = pictures.get(image);
  if (!p) {
    p = invoke<string | null>("news_image", { url: image }).catch(() => null);
    pictures.set(image, p);
    // a picture that did not load is tried again the next time it is shown
    p.then((d) => d ?? pictures.delete(image));
  }
  return p;
}

class News {
  lumora = $state.raw<Feed>({ items: [], changes: [] });
  /** null until loaded; empty lists when Mojang's service was never reachable. */
  minecraft = $state.raw<Feed | null>(null);
  loading = $state(false);
  view = $state<"news" | "changelog">("news");
  filter = $state<"all" | Source>("all");
  article = $state.raw<Article | null>(null);
  /** There is Lumora news the player has not opened yet. */
  unseen = $state(false);
  #request = 0;

  /** Loads the feeds when the page is shown; a feed that stayed empty is tried again on the next visit. */
  async load() {
    if (this.loading) return;
    this.loading = true;
    try {
      if (this.lumora.items.length === 0) this.lumora = await invoke<Feed>("news_lumora");
      if (!this.minecraft || this.minecraft.items.length === 0) this.minecraft = await invoke<Feed>("news_minecraft");
    } finally {
      this.loading = false;
    }
  }

  async checkUnseen() {
    this.unseen = await invoke<boolean>("news_unseen").catch(() => false);
  }

  markSeen() {
    this.unseen = false;
    invoke("news_mark_seen").catch(() => {});
  }

  /** The newest `n` entries of Lumora and (once loaded) Minecraft for the start page. */
  latest(n: number): NewsItem[] {
    return newest([...this.lumora.items, ...(this.minecraft?.items.slice(0, 10) ?? [])]).slice(0, n);
  }

  async open(entry: NewsItem | Change) {
    const request = ++this.#request;
    const a = await invoke<Article | null>("news_article", { change: "items" in entry, id: entry.id });
    if (request === this.#request) this.article = a;
  }

  /** Closes the article (also one that is still loading). */
  close() {
    this.#request++;
    this.article = null;
  }

  openLink(a: Article) {
    return invoke<void>("news_open_link", { id: a.id });
  }
}

export const news = new News();

/** Newest first, entries without a date last (sorts the given list). */
export function newest<T extends { date: string | null }>(list: T[]): T[] {
  return list.sort((a, b) => (b.date ?? "").localeCompare(a.date ?? ""));
}

export const sourceLabel = (s: Source) => (s === "lumora" ? "Lumora" : "Minecraft");

function local(day: string): Date {
  const [y, m, d] = day.split("-").map(Number);
  return new Date(y, m - 1, d);
}

/** "27. November 2026" (format.date_long) */
export function longDate(day: string): string {
  return local(day).toLocaleDateString(language.replace("_", "-"), { day: "numeric", month: "long", year: "numeric" });
}

/** "Heute", "Gestern" or the date. */
export function dayText(day: string): string {
  const now = new Date();
  const ago = (days: number) => new Date(now.getFullYear(), now.getMonth(), now.getDate() - days).getTime();
  const time = local(day).getTime();
  return time === ago(0) ? t("chat.today") : time === ago(1) ? t("chat.yesterday") : longDate(day);
}
