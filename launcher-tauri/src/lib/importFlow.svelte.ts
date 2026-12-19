// Where a chosen or dropped file goes, as the Swing ImportFlow: modpacks (.mrpack, CurseForge zip) and Lumora archives
// become a new instance after a preview, a folder of another launcher opens the launcher import, mods and packs go into
// an instance (the given one, else the player picks one). Rust recognises every file by its content.
import { content, type Platform } from "./content";
import { t } from "./i18n";

export type ImportStep =
  | { kind: "pack"; path: string; origin: { platform: Platform; project: string; version: string; author: string | null; iconUrl?: string | null } | null }
  | { kind: "download"; platform: Platform; project: string; version: string | null; title: string; iconUrl?: string | null }
  | { kind: "archive"; path: string }
  | { kind: "launcher"; folder: string | null }
  | { kind: "choose"; paths: string[] };

class ImportFlow {
  /** The dialog of the flow that is open (one at a time). */
  step = $state<ImportStep | null>(null);
  /** Mods and packs waiting for the content tab of `instance`. */
  pending = $state<{ instance: string; paths: string[] } | null>(null);
  /** Files nobody could take ("name: kind"). */
  refused = $state<string[]>([]);

  /** @param target instance for mods and packs, null = the player picks one */
  async open(paths: string[], target: string | null) {
    if (!paths.length) return;
    const kinds = await content.classify(paths).catch(() => []);
    const files: string[] = [];
    const unknown: string[] = [];
    let pack: string | null = null;
    let archive: string | null = null;
    let folder: string | null = null;
    for (const k of kinds) {
      if (k.folder) folder ??= k.path;
      else if (k.kind === "modpack") pack ??= k.path;
      else if (k.kind === "instance_archive") archive ??= k.path;
      else if (k.kind === "mod" || k.kind === "resource_pack" || k.kind === "shader" || k.kind === "datapack") files.push(k.path);
      else unknown.push(t("instance.add_file.refused", k.name, t(`instance.file_kind.${k.kind}`)));
    }
    this.refused = unknown;
    if (pack) this.step = { kind: "pack", path: pack, origin: null };
    else if (archive) this.step = { kind: "archive", path: archive };
    else if (folder) this.step = { kind: "launcher", folder };
    if (files.length) {
      if (target) this.pending = { instance: target, paths: files };
      else if (!this.step) this.step = { kind: "choose", paths: files };
    }
  }
}

export const importFlow = new ImportFlow();
