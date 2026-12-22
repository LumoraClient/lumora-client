// State of the server page, kept outside the page so the measured values stay when the player looks elsewhere.
import { invoke } from "@tauri-apps/api/core";
import { language, t } from "./i18n";
import type { ServerStatus } from "./library";

export interface Server {
  name: string;
  address: string;
  modes: string[];
  languages: string[];
  custom: boolean;
  /** Own rating, 1-5; 0 = none. */
  rating: number;
  /** Players per hour of the last 24 hours, null without a measurement. */
  day: (number | null)[];
}

/** Last answer of a server; "offline" when it did not answer. */
export type Live = { status: ServerStatus; week: number | null } | "offline";

export const REFRESH_MS = 3 * 60_000;
const PARALLEL = 6;

const key = (address: string) => address.toLowerCase();

class Servers {
  list = $state<Server[]>([]);
  private answers = $state<Record<string, Live>>({});
  /** "Wird aktualisiert …" / "Aktualisiert 14:32" */
  updated = $state(" ");
  refreshing = $state(false);
  private lastRefresh = 0;

  live(address: string): Live | undefined {
    return this.answers[key(address)];
  }

  /** Page opened: the list, and new values when the last ones are old. */
  async show() {
    if (this.list.length === 0) this.list = await invoke<Server[]>("servers_list");
    if (Date.now() - this.lastRefresh > REFRESH_MS - 5000) await this.refresh();
  }

  /** Asks every server (6 at a time); the rows change as the answers arrive. */
  async refresh() {
    if (this.refreshing) return;
    this.refreshing = true;
    this.lastRefresh = Date.now();
    this.updated = t("servers.updating");
    const todo = this.list.map((s) => s.address);
    const worker = async () => {
      for (let a = todo.shift(); a !== undefined; a = todo.shift()) await this.ping(a);
    };
    await Promise.all(Array.from({ length: PARALLEL }, worker));
    this.updated = t("servers.updated", new Date().toLocaleTimeString(language.replace("_", "-"), { hour: "2-digit", minute: "2-digit" }));
    this.refreshing = false;
  }

  private async ping(address: string) {
    const k = key(address);
    try {
      const r = await invoke<{ status: ServerStatus; day: Server["day"]; week: number | null }>("servers_ping", { address });
      const old = this.answers[k];
      // a server that leaves its icon out once keeps the known one
      if (!r.status.favicon && old && old !== "offline") r.status.favicon = old.status.favicon;
      this.answers[k] = { status: r.status, week: r.week };
      const s = this.list.find((s) => key(s.address) === k);
      if (s) s.day = r.day;
    } catch {
      this.answers[k] = "offline";
    }
  }

  async rate(s: Server, stars: number) {
    const before = s.rating;
    s.rating = before === stars ? 0 : stars;
    try {
      await invoke("servers_rate", { address: s.address, stars: s.rating });
    } catch (e) {
      s.rating = before;
      throw e;
    }
  }

  async add(address: string) {
    this.list = await invoke<Server[]>("servers_add", { address });
    this.ping(address.trim());
  }

  async remove(address: string) {
    this.list = await invoke<Server[]>("servers_remove", { address });
  }
}

export const servers = new Servers();
