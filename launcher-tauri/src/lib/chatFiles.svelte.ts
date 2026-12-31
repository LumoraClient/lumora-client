// Files and link cards of encrypted chats (Rust: social/files.rs and links.rs). What was chosen waits in Rust under a
// number; keys of files never come to the page.
import { invoke } from "@tauri-apps/api/core";
import type { Line } from "./social.svelte";

export type FileKind = "file" | "png" | "jpeg" | "gif" | "webp";

/** A file of a message; `width` and `height` only of pictures. */
export interface ChatFile {
  id: string;
  name: string;
  size: number;
  kind: FileKind;
  width: number;
  height: number;
}

/** What the sender saw behind a link. */
export interface LinkCard {
  url: string;
  title: string;
  description: string;
}

/** A file that is chosen but not sent; `preview`: a small picture of it. */
export interface Chosen {
  token: number;
  name: string;
  size: number;
  kind: FileKind;
  preview: string | null;
}

export const FILES_MAX = 10;
/** Pictures up to this size are loaded when they come into sight, bigger ones when the player wants to. */
export const LOAD_ALONE = 10 << 20;
/** A picture in a chat is never kept bigger than this, in pixels of its longer side. */
const SHOWN = 1000;
const PREVIEW = 128;

const picture = (kind: FileKind) => kind !== "file";

/** The same picture with at most `side` pixels; moving ones and small ones stay as they are. */
async function smaller(url: string, side: number): Promise<string> {
  const img = new Image();
  img.src = url;
  await img.decode();
  const scale = side / Math.max(img.naturalWidth, img.naturalHeight);
  if (scale >= 1) return url;
  const canvas = document.createElement("canvas");
  canvas.width = Math.max(1, Math.round(img.naturalWidth * scale));
  canvas.height = Math.max(1, Math.round(img.naturalHeight * scale));
  canvas.getContext("2d")!.drawImage(img, 0, 0, canvas.width, canvas.height);
  return canvas.toDataURL("image/webp", 0.9);
}

/** The full pictures would lie in memory until the message is sent. */
async function ready(all: Chosen[]): Promise<Chosen[]> {
  for (const c of all) if (c.preview) c.preview = await smaller(c.preview, PREVIEW).catch(() => null);
  return all;
}

export const chatFiles = {
  pick: (me: string) => invoke<Chosen[]>("social_files_pick", { me }).then(ready),
  add: (me: string, paths: string[]) => invoke<Chosen[]>("social_files_add", { me, paths }).then(ready),
  /** A picture out of the clipboard. */
  async paste(me: string, file: File): Promise<Chosen[]> {
    const url = await new Promise<string>((done, failed) => {
      const reader = new FileReader();
      reader.onload = () => done(reader.result as string);
      reader.onerror = () => failed(reader.error);
      reader.readAsDataURL(file);
    });
    return ready([await invoke<Chosen>("social_files_paste", { me, name: file.name, data: url.slice(url.indexOf(",") + 1) })]);
  },
  leave: (me: string, tokens: number[]) => invoke<void>("social_files_leave", { me, tokens }),
  stop: (me: string) => invoke<void>("social_files_stop", { me }),
  send: (
    me: string,
    uuid: string,
    message: { tokens: number[]; text: string; quote: string | null; mentions: string[]; link: LinkCard | null },
  ) => invoke<void>("social_files_send", { me, uuid, ...message }),
  /** Where it was saved, null if the player did not want to. */
  save: (me: string, m: Line, index: number) => invoke<string | null>("social_file_save", { me, uuid: m.uuid, id: m.id, index }),
  /** The picture as it is. */
  whole: (me: string, m: Line, index: number) => invoke<string>("social_file_show", { me, uuid: m.uuid, id: m.id, index }),
  /** The picture as the chat shows it. */
  async show(me: string, m: Line, index: number): Promise<string> {
    const url = await this.whole(me, m, index);
    return m.files[index].kind === "gif" ? url : smaller(url, SHOWN);
  },
  /** Asks the page behind the link for its title; only when the player wants to. */
  look: (me: string, url: string) => invoke<LinkCard>("social_link_look", { me, url }),
  openLink: (url: string) => invoke<void>("social_link_open", { url }),
};

export const isPicture = (f: ChatFile) => picture(f.kind) && f.width > 0 && f.height > 0;

/** The first address in a text a card can be made of. */
export const addressIn = (text: string) => /(?:^|\s)(https:\/\/[^\s"<>\\]+\.[^\s"<>\\]*[^\s"<>\\.,;:!?)])/.exec(text)?.[1] ?? null;

/** Where a link really leads. */
export function hostOf(url: string): string {
  try {
    return new URL(url).host;
  } catch {
    return "";
  }
}
