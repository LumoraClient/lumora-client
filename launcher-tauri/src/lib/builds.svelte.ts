// The Lumora builds (page "Builds"): what is installed, what the release server offers, and the download in progress.
// Rust decides everything; whether snapshots appear comes from the server.
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";

export type BuildStatus = "draft" | "active" | "deprecated" | "withdrawn" | "blocked" | "archived";

export interface Build {
  buildId: string;
  buildNumber: number;
  version: string;
  status: BuildStatus;
  recommended: boolean;
  commit: string;
  created: string;
  minecraftVersions: string[];
  description: string;
  notes: string;
  knownBugs: string[];
  installed: boolean;
  listed: boolean;
  active: boolean;
  protected: boolean;
  running: boolean;
  newest: boolean;
  failures: number;
}

export type ChannelId = "production" | "snapshot";

export interface Channel {
  id: ChannelId;
  automatic: boolean;
  active: string | null;
  builds: Build[];
  online: boolean;
}

export interface BuildsState {
  channel: ChannelId;
  shipped: string;
  keep: number;
  channels: Channel[];
  loading: [ChannelId, string] | null;
}

class Builds {
  state = $state<BuildsState | null>(null);
  refreshing = $state(false);
  /** Bytes of the download in progress. */
  progress = $state<{ done: number; total: number } | null>(null);
  private started = false;

  private readonly current = $derived(this.state?.channels.find((c) => c.id === this.state?.channel));
  /** The build games start with, as the player knows it: the version, for snapshots the build id. */
  readonly label = $derived.by(() => {
    if (!this.state) return "";
    return this.state.channel === "snapshot" ? `Snapshot ${this.current?.active ?? "–"}` : (this.current?.active ?? this.state.shipped);
  });
  /** A newer build the player can install (manual mode, or the download is still to come). */
  readonly update = $derived.by(() => {
    const newest = this.current?.builds.find((b) => b.newest);
    const active = this.current?.builds.find((b) => b.active);
    if (!newest || newest.active || (active && active.buildNumber >= newest.buildNumber)) return null;
    return newest.buildId === this.state?.shipped && !active ? null : newest.buildId;
  });

  /** Follows changes and downloads, wherever they were started. */
  async init() {
    if (this.started) return;
    this.started = true;
    await listen("builds-changed", () => this.load());
    await listen<{ done: number; total: number }>("builds-progress", (e) => (this.progress = e.payload));
    await this.load();
  }

  async load() {
    this.state = await invoke<BuildsState>("builds_state");
    if (!this.state.loading) this.progress = null;
  }

  async refresh() {
    if (this.refreshing) return;
    this.refreshing = true;
    try {
      this.state = await invoke<BuildsState>("builds_refresh");
    } finally {
      this.refreshing = false;
    }
  }

  /** The check at the start of the launcher; a server that does not answer is no error then. */
  auto() {
    return invoke("builds_auto").catch(() => {});
  }

  install = (channel: ChannelId, id: string) => invoke("builds_install", { channel, id });
  cancel = () => invoke("builds_cancel");
  /** pin: stay with it; otherwise automatic updates go on (in place of a blocked build). */
  use = (channel: ChannelId, id: string, pin = true) => invoke("builds_use", { channel, id, pin });
  useShipped = () => invoke("builds_use_shipped");
  automatic = (channel: ChannelId, on: boolean) => invoke("builds_automatic", { channel, on });
  protect = (channel: ChannelId, id: string, on: boolean) => invoke("builds_protect", { channel, id, on });
  remove = (channel: ChannelId, id: string) => invoke("builds_remove", { channel, id });
  setChannel = (channel: ChannelId) => invoke("builds_set_channel", { channel });
  setKeep = (keep: number) => invoke("builds_set_keep", { keep });
  dataChoice = (backup: boolean) => invoke("builds_data_choice", { backup });
}

export const builds = new Builds();
