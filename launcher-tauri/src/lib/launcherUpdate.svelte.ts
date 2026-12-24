// Updates: the launcher itself (from Lumora's server or GitHub, installed by its setup) and the resource packs of the selected
// instance. One place for the check at start, the settings page and the start page's menu; App shows the dialog and the
// play bar the download.
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { t, te } from "./i18n";

interface LauncherRelease {
  version: string;
  current: string;
  notes: string;
  /** The launcher installs it itself; else only the release page can be opened. */
  installable: boolean;
}

export interface ComponentUpdate {
  name: string;
  from: string;
  to: string;
}

export interface UpdateDialog {
  title: string;
  text: string;
  kind: "info" | "error";
  options: string[];
  onchoose: (index: number) => void;
}

/** Release notes are Markdown: shown as plain text. */
function plain(notes: string): string {
  const text = notes
    .trim()
    .replace(/^#{1,6}\s*/gm, "")
    .replaceAll("**", "")
    .replaceAll("`", "")
    .replace(/^\|.*\|\s*$\n?/gm, "");
  return text.length > 2000 ? text.slice(0, 1998) + "…" : text;
}

class LauncherUpdate {
  dialog = $state<UpdateDialog | null>(null);
  checking = $state(false);
  /** The download in progress: its text and fraction (-1: not known yet). */
  loading = $state<{ text: string; fraction: number } | null>(null);
  /** Newer resource packs of the selected instance. */
  components = $state<ComponentUpdate[]>([]);

  private show(title: string, text: string, kind: "info" | "error", options: string[], first?: () => void) {
    this.dialog = {
      title,
      text,
      kind,
      options,
      onchoose: (i) => {
        this.dialog = null;
        if (i === 0) first?.();
      },
    };
  }

  /** `interactive` also reports "up to date" and errors. */
  async check(interactive: boolean) {
    if (this.checking || this.loading) return;
    this.checking = true;
    const title = t("update.launcher.title");
    try {
      const r = await invoke<LauncherRelease | null>("launcher_update_check");
      if (r) {
        const text = [t("update.launcher.available", r.version, r.current), plain(r.notes), t(r.installable ? "update.launcher.portable" : "update.launcher.manual")];
        this.show(title, text.filter(Boolean).join("\n\n"), "info", [t(r.installable ? "update.launcher.now" : "update.launcher.open_release"), t("common.later")], () =>
          r.installable ? this.install(r.version) : this.openPage(),
        );
      } else if (interactive) {
        this.show(title, t("update.launcher.up_to_date", (await invoke<{ version: string }>("app_info")).version), "info", [t("common.ok")]);
      }
    } catch (e) {
      if (interactive) this.show(t("update.check_failed"), te(e), "error", [t("common.ok")]);
    } finally {
      this.checking = false;
    }
  }

  private openPage() {
    invoke("launcher_update_open").catch((e) => this.show(t("update.check_failed"), te(e), "error", [t("common.ok")]));
  }

  /** Downloads and starts the setup; the launcher ends when that worked. */
  private async install(version: string) {
    const text = t("update.launcher.downloading", version);
    this.loading = { text, fraction: -1 };
    const stop = await listen<{ done: number; total: number }>("launcher-update", (e) => {
      this.loading = { text, fraction: e.payload.total > 0 ? Math.min(1, e.payload.done / e.payload.total) : -1 };
    });
    try {
      await invoke("launcher_update_install");
    } catch (e) {
      const waiting = typeof e === "object" && e !== null && (e as { key?: string }).key === "update.launcher.quit_game";
      this.show(t(waiting ? "update.launcher.title" : "update.launcher.failed"), te(e), waiting ? "info" : "error", [t("common.ok")]);
    } finally {
      stop();
      this.loading = null;
    }
  }

  async checkComponents() {
    try {
      this.components = await invoke<ComponentUpdate[]>("component_updates_check");
    } catch {
      this.components = [];
    }
  }

  /** The list of newer packs and the question whether to take them over. */
  offerComponents() {
    const title = t("library.packs");
    const lines = this.components.map((u) => `• ${u.name}: ${u.from} → ${u.to}`);
    this.show(title, `${t("update.components.list")}\n\n${lines.join("\n")}\n\n${t("update.components.apply")}`, "info", [t("update.launcher.now"), t("common.later")], async () => {
      try {
        await invoke("component_updates_apply");
        this.components = [];
        this.show(title, t("update.components.queued"), "info", [t("common.ok")]);
      } catch (e) {
        this.show(t("update.failed"), te(e), "error", [t("common.ok")]);
      }
    });
  }
}

export const launcherUpdate = new LauncherUpdate();
