// A simple skin of our own for the start page, for as long as there is neither the player's skin nor an installed
// Minecraft with Steve and Alex: a dark hoodie with a mark in the accent colour.
import { theme } from "./theme";

const SKIN = "#d3a07e";
const HAIR = "#2a2230";
const HOODIE = "#262b3b";
const TROUSERS = "#1a1e2b";

/** The skin (64 × 64, classic arms) as a data URL. */
export function plainSkin(): string {
  const c = document.createElement("canvas");
  c.width = c.height = 64;
  const g = c.getContext("2d")!;
  const box = (x: number, y: number, w: number, h: number, color: string) => {
    g.fillStyle = color;
    g.fillRect(x, y, w, h);
  };
  const accent = `rgb(${theme.accent.join(", ")})`;
  // head: hair all around, the face in front
  box(0, 0, 32, 16, HAIR);
  box(16, 0, 8, 8, SKIN);
  box(8, 10, 8, 6, SKIN);
  for (const x of [9, 13]) box(x, 12, 2, 1, "#ffffff");
  for (const x of [10, 13]) box(x, 12, 1, 1, "#39466b");
  box(11, 14, 2, 1, "#a8705a");
  // body with the mark on the chest
  box(16, 16, 24, 16, HOODIE);
  box(20, 20, 8, 1, accent);
  box(22, 22, 4, 4, accent);
  // legs with shoes, arms with hands
  for (const [x, y] of [[0, 16], [16, 48]]) {
    box(x, y, 16, 16, TROUSERS);
    box(x, y + 13, 16, 3, "#e4e8f2");
  }
  for (const [x, y] of [[40, 16], [32, 48]]) {
    box(x, y, 16, 16, HOODIE);
    box(x, y + 11, 16, 1, accent);
    box(x, y + 12, 16, 4, SKIN);
    box(x + 8, y, 4, 4, SKIN);
  }
  return c.toDataURL();
}
