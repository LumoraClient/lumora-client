// Skins for the player heads, shared by all heads of the window: each player is asked for once, a head that did not
// load (offline, no skin) is tried again after a few minutes.
import { api } from "./api";

const RETRY_MS = 5 * 60_000;
const skins = new Map<string, { at: number; skin: Promise<string | null> }>();

/** The skin of a profile UUID as a data URL, null when there is none. */
export function face(uuid: string): Promise<string | null> {
  const known = skins.get(uuid);
  if (known && Date.now() - known.at < RETRY_MS) return known.skin;
  const skin = api.playerSkin(uuid).catch(() => null);
  skins.set(uuid, { at: Date.now(), skin });
  skin.then((s) => {
    const e = skins.get(uuid);
    if (s && e) e.at = Infinity;
  });
  return skin;
}

/** After a skin change: every head is loaded again when it is shown next. */
export function forgetFaces() {
  skins.clear();
}
