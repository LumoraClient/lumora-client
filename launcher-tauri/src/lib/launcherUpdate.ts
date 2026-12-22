// "Nach Updates suchen": asks GitHub for a newer launcher release and words the answer for a message dialog
// (settings and the start page's menu).
import { t } from "./i18n";
import { settings } from "./settings";

export interface UpdateAnswer {
  title: string;
  text: string;
  /** A newer release: its page can be opened with settings.updateOpen(). */
  available: boolean;
}

export async function checkLauncherUpdate(version: string): Promise<UpdateAnswer> {
  const title = t("update.launcher.title");
  const r = await settings.updateCheck();
  if (!r) return { title, text: t("update.launcher.up_to_date", version), available: false };
  const notes = r.notes
    .trim()
    .replace(/^#{1,6}\s*/gm, "")
    .replaceAll("**", "")
    .replaceAll("`", "")
    .replace(/^\|.*\|\s*$\n?/gm, "");
  const parts = [t("update.launcher.available", r.version, version), notes.slice(0, 2000), t("update.launcher.manual")];
  return { title, text: parts.filter(Boolean).join("\n\n"), available: true };
}
