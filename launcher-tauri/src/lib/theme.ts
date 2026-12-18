// Design tokens of the Swing launcher's Theme.java: the accent from the settings and the colours derived from it,
// the pixel design (stepped corners, Silkscreen for titles/navigation/buttons) and reduced motion.
import type { Appearance } from "./api";

export type Rgb = [number, number, number];

const DEFAULT_ACCENT = "#3B82F6";

export function parseHex(hex: string | null | undefined): Rgb | null {
  if (!hex || !/^#[0-9a-fA-F]{6}$/.test(hex)) return null;
  const v = parseInt(hex.slice(1), 16);
  return [(v >> 16) & 255, (v >> 8) & 255, v & 255];
}

/** Theme.mix: a + (b - a) · t per channel. */
export function mix(a: Rgb, b: Rgb, t: number): Rgb {
  return [0, 1, 2].map((i) => Math.round(a[i] + (b[i] - a[i]) * t)) as Rgb;
}

export function hex(c: Rgb): string {
  return "#" + c.map((v) => v.toString(16).padStart(2, "0")).join("");
}

/** rgba() with a Java alpha 0..255. */
export function rgba(c: Rgb, alpha255: number): string {
  return `rgba(${c[0]}, ${c[1]}, ${c[2]}, ${+(alpha255 / 255).toFixed(4)})`;
}

const WHITE: Rgb = [255, 255, 255];
const BLACK: Rgb = [0, 0, 0];

export const BG: Rgb = [0x07, 0x0b, 0x14];
export const SURFACE: Rgb = [0x0d, 0x14, 0x24];
export const SURFACE_2: Rgb = [0x16, 0x21, 0x3a];
export const BORDER: Rgb = [0x22, 0x31, 0x4f];
export const TEXT: Rgb = [0xe8, 0xee, 0xfa];
export const MUTED: Rgb = [0x8d, 0x9b, 0xb8];

/** The current accent colours (kept for canvas drawings such as the hero scene). */
export const theme = {
  accent: parseHex(DEFAULT_ACCENT)!,
  accent2: [0x22, 0xc3, 0xee] as Rgb,
  accentDeep: [0x2d, 0x4b, 0xd8] as Rgb,
  accentHover: [0x5e, 0x9b, 0xf8] as Rgb,
  pixel: true,
  calm: false,
  quickPlay: true,
};

/** Theme.onAccent: dark text on light accents (e.g. white), otherwise white. */
export function onAccent(c: Rgb): Rgb {
  const l = (0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2]) / 255;
  return l > 0.7 ? SURFACE : WHITE;
}

/** Applies the look from the settings to the document (CSS variables and the classes `pixel` / `calm`). */
export function applyAppearance(a: Appearance): void {
  const c = parseHex(a.accentColor) ?? parseHex(DEFAULT_ACCENT)!;
  theme.accent = c;
  theme.accent2 = mix(c, [0x22, 0xd3, 0xee], 0.55);
  theme.accentDeep = mix(c, [0x31, 0x2e, 0x81], 0.45);
  theme.accentHover = mix(c, WHITE, 0.18);
  theme.pixel = a.pixelStyle;
  theme.calm = a.reduceMotion;
  theme.quickPlay = a.quickPlay;
  const root = document.documentElement;
  const set = (k: string, v: string) => root.style.setProperty(k, v);
  set("--accent", hex(c));
  set("--accent-2", hex(theme.accent2));
  set("--accent-deep", hex(theme.accentDeep));
  set("--accent-hover", hex(theme.accentHover));
  set("--accent-pressed", hex(mix(c, BLACK, 0.18)));
  set("--accent-text", hex(mix(c, WHITE, 0.72)));
  set("--on-accent", hex(onAccent(c)));
  set("--button-hover", hex(mix(SURFACE_2, c, 0.18)));
  set("--button-pressed", hex(mix(SURFACE_2, c, 0.3)));
  set("--card-hover", hex(mix(BORDER, TEXT, 0.35)));
  set("--nav-label", hex(mix(MUTED, TEXT, 0.15)));
  root.classList.toggle("pixel", a.pixelStyle);
  root.classList.toggle("calm", a.reduceMotion);
}
