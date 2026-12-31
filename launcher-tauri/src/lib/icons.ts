// The launcher's vector icons, ported 1:1 from the Swing launcher's Icons.java (24×24 grid, stroke 2, round caps
// and joins). Every shape is an SVG element; the component Icon.svelte puts them into an <svg>.

export type IconKind =
  | "play" | "puzzle" | "sliders" | "pulse" | "terminal" | "folder" | "refresh" | "user" | "check" | "chip" | "memory"
  | "globe" | "monitor" | "library" | "image" | "server" | "clock" | "lock" | "plus" | "search" | "cube" | "alert"
  | "copy" | "archive" | "users" | "user_plus" | "news" | "chat" | "send" | "info" | "bell" | "bell_off" | "more" | "x"
  | "trash" | "edit" | "logout" | "home" | "gear" | "bolt" | "palette" | "bug" | "chevron_down" | "chart" | "discord"
  | "broom" | "harddrive" | "rocket" | "shirt" | "download" | "calendar" | "timer" | "compass" | "flame"
  | "folder_open" | "flask" | "cloud_download" | "power" | "minimize" | "gears" | "users_plus" | "chats" | "gamepad"
  | "r_circle" | "r_crown" | "r_shield" | "r_sword" | "r_star" | "r_bow" | "r_pickaxe" | "r_heart" | "r_flame"
  | "r_bolt" | "r_gem" | "r_flag";

const n = (v: number) => +v.toFixed(3);

/** Stroked shape (the default of the <svg>). */
const s = (d: string, extra = "") => `<path d="${d}"${extra}/>`;
/** Filled shape without outline. */
const f = (d: string, extra = "") => `<path d="${d}" fill="currentColor" stroke="none"${extra}/>`;
/** Filled and outlined (Icons.solid: rounded corners like the outline icons). */
const sf = (d: string) => `<path d="${d}" fill="currentColor"/>`;

function poly(...xy: number[]): string {
  let d = `M${n(xy[0])} ${n(xy[1])}`;
  for (let i = 2; i < xy.length; i += 2) d += `L${n(xy[i])} ${n(xy[i + 1])}`;
  return d + "Z";
}

function line(x1: number, y1: number, x2: number, y2: number): string {
  return `M${n(x1)} ${n(y1)}L${n(x2)} ${n(y2)}`;
}

/** RoundRectangle2D: arc width/height are diameters. */
function rr(x: number, y: number, w: number, h: number, aw: number, ah = aw): string {
  const rx = Math.min(aw / 2, w / 2);
  const ry = Math.min(ah / 2, h / 2);
  return (
    `M${n(x + rx)} ${n(y)}H${n(x + w - rx)}A${n(rx)} ${n(ry)} 0 0 1 ${n(x + w)} ${n(y + ry)}` +
    `V${n(y + h - ry)}A${n(rx)} ${n(ry)} 0 0 1 ${n(x + w - rx)} ${n(y + h)}` +
    `H${n(x + rx)}A${n(rx)} ${n(ry)} 0 0 1 ${n(x)} ${n(y + h - ry)}` +
    `V${n(y + ry)}A${n(rx)} ${n(ry)} 0 0 1 ${n(x + rx)} ${n(y)}Z`
  );
}

function el(x: number, y: number, w: number, h: number): string {
  const rx = w / 2;
  const ry = h / 2;
  const cx = x + rx;
  const cy = y + ry;
  return `M${n(cx - rx)} ${n(cy)}A${n(rx)} ${n(ry)} 0 1 0 ${n(cx + rx)} ${n(cy)}A${n(rx)} ${n(ry)} 0 1 0 ${n(cx - rx)} ${n(cy)}Z`;
}

/** Arc2D / drawArc: angles in degrees, 0 = 3 o'clock, positive = counter-clockwise on screen. */
function arc(x: number, y: number, w: number, h: number, start: number, extent: number): string {
  const rx = w / 2;
  const ry = h / 2;
  const cx = x + rx;
  const cy = y + ry;
  const pt = (deg: number) => {
    const a = (deg * Math.PI) / 180;
    return [cx + rx * Math.cos(a), cy - ry * Math.sin(a)];
  };
  const [x0, y0] = pt(start);
  const [x1, y1] = pt(start + extent);
  const large = Math.abs(extent) > 180 ? 1 : 0;
  const sweep = extent > 0 ? 0 : 1;
  return `M${n(x0)} ${n(y0)}A${n(rx)} ${n(ry)} 0 ${large} ${sweep} ${n(x1)} ${n(y1)}`;
}

function rotated(deg: number, inner: string): string {
  return `<g transform="rotate(${deg} 12 12)">${inner}</g>`;
}

const BELL =
  "M6 16.5L6 11Q6 5 12 5Q18 5 18 11L18 16.5L19.5 17.5L4.5 17.5Z";

const CLOUD = "M7 19C4.2 19 2.5 17.1 2.5 14.7C2.5 12.6 3.9 11 5.9 10.6C6.2 7.3 8.8 5 12 5C14.8 5 17 6.8 17.8 9.4C20 9.7 21.5 11.5 21.5 14C21.5 16.8 19.5 19 17 19Z";
const FLASK = "M9.5 4L9.5 9.5L4.8 18Q4 20.5 6.5 20.5L17.5 20.5Q20 20.5 19.2 18L14.5 9.5L14.5 4";
const FOLDER_BACK = "M3.5 17.5L3.5 7Q3.5 5.5 5 5.5L9.5 5.5L11.5 8L17 8Q18.5 8 18.5 9.5L18.5 11";
const FOLDER_FRONT = "M3.5 19L6.5 11.5L22 11.5L19 19Z";

/** Gear with 8 teeth around (x, y); the hole is left out by the caller. */
function cog(x: number, y: number, r: number): string {
  let d = "";
  for (let i = 0; i < 16; i++) {
    const a = (Math.PI / 8) * (i - 0.5);
    const b = (Math.PI / 8) * (i + 0.5);
    const k = i % 2 ? r * 0.74 : r;
    d += `${d ? "L" : "M"}${n(x + Math.cos(a) * k)} ${n(y + Math.sin(a) * k)}L${n(x + Math.cos(b) * k)} ${n(y + Math.sin(b) * k)}`;
  }
  return `${d}Z${el(x - r * 0.34, y - r * 0.34, r * 0.68, r * 0.68)}`;
}

const OUTLINE: Record<IconKind, () => string> = {
  // ---- settings
  folder_open: () => s(FOLDER_BACK) + s(FOLDER_FRONT),
  flask: () => s(FLASK) + s(line(8, 4, 16, 4)) + s(line(7.5, 15, 16.5, 15)),
  cloud_download: () => s(CLOUD) + s(line(12, 9.5, 12, 15.5)) + s("M9.5 13L12 15.5L14.5 13"),
  power: () => s(line(12, 3, 12, 11)) + s(arc(4, 4.5, 16, 16, 125, 290)),
  minimize: () => s(line(20.5, 3.5, 14, 10)) + s("M14 4.5L14 10L19.5 10") + s(line(3.5, 20.5, 10, 14)) + s("M10 19.5L10 14L4.5 14"),
  gears: () => f(cog(8.5, 9, 7), ' fill-rule="evenodd"') + f(cog(17.5, 17, 5.2), ' fill-rule="evenodd"'),
  // ---- social icons
  users: () =>
    s(el(5.5, 4.5, 7, 7)) + s(arc(2.5, 13.5, 13, 11, 0, 180)) + s(arc(13, 5, 6, 6, -90, 220)) + s(arc(14, 14, 8, 8, 0, 150)),
  users_plus: () =>
    s(el(4.5, 6.5, 7, 7)) + s(arc(1.5, 15.5, 13, 11, 0, 180)) + s(arc(12.5, 7.5, 6, 6, -90, 130)) + s(arc(13.5, 16, 8, 8, 0, 130)) +
    s(line(20, 2.5, 20, 7.5)) + s(line(17.5, 5, 22.5, 5)),
  chats: () =>
    s("M5 3.5L13.5 3.5Q15.5 3.5 15.5 5.5L15.5 10.5Q15.5 12.5 13.5 12.5L6.5 12.5L3 15.5L3 5.5Q3 3.5 5 3.5") +
    s("M18.5 9L19 9Q21 9 21 11L21 20.5L17.5 17.5L11 17.5Q9 17.5 9 15.8"),
  gamepad: () =>
    s("M8 7L16 7Q20 7 20.8 11.5L21.5 15.5Q21.7 18 19.5 18Q18 18 17 16.5L16 15L8 15L7 16.5Q6 18 4.5 18Q2.3 18 2.5 15.5L3.2 11.5Q4 7 8 7") +
    s(line(8.5, 9.5, 8.5, 12.5)) + s(line(7, 11, 10, 11)) + f(el(14, 9.8, 2.4, 2.4)),
  news: () =>
    s(rr(3.5, 4.5, 14, 15, 2.5)) + s(line(17.5, 8, 20.5, 8)) + s(line(20.5, 8, 20.5, 17)) + s(arc(17.5, 15, 3, 4.5, 180, 180)) +
    f(rr(6.5, 7.5, 8, 4, 1)) + s(line(6.5, 14, 14.5, 14)) + s(line(6.5, 16.8, 12, 16.8)),
  user_plus: () => s(el(5, 4.5, 7, 7)) + s(arc(2, 13.5, 13, 11, 0, 180)) + s(line(18, 8, 18, 14)) + s(line(15, 11, 21, 11)),
  chat: () => s("M6 4.5L18 4.5Q20.5 4.5 20.5 7L20.5 14Q20.5 16.5 18 16.5L10 16.5L5.5 20L5.5 16.5Q3.5 16.3 3.5 14L3.5 7Q3.5 4.5 6 4.5"),
  send: () => f(poly(3, 4, 21, 12, 3, 20, 5.5, 12)),
  info: () => s(el(3.5, 3.5, 17, 17)) + s(line(12, 11, 12, 16)) + f(el(11, 7, 2, 2)),
  bell: () => s(BELL) + s(arc(10, 18, 4, 3, 180, 180)),
  bell_off: () => s(BELL) + s(arc(10, 18, 4, 3, 180, 180)) + s(line(4, 4, 20, 20)),
  more: () => f(el(4, 10.5, 3.2, 3.2)) + f(el(10.4, 10.5, 3.2, 3.2)) + f(el(16.8, 10.5, 3.2, 3.2)),
  x: () => s(line(6, 6, 18, 18)) + s(line(18, 6, 6, 18)),
  trash: () =>
    s(line(4.5, 7, 19.5, 7)) + s(rr(6.5, 7, 11, 13, 2.5)) + s(line(10, 4.5, 14, 4.5)) + s(line(10.5, 11, 10.5, 16)) + s(line(13.5, 11, 13.5, 16)),
  edit: () => s(poly(15.5, 4.5, 19.5, 8.5, 9, 19, 4.5, 19.5, 5, 15)),
  logout: () => s("M10 4.5L5.5 4.5L5.5 19.5L10 19.5") + s(line(10, 12, 20, 12)) + s(line(16, 8, 20, 12)) + s(line(16, 16, 20, 12)),
  r_circle: () => s(el(4.5, 4.5, 15, 15)) + f(el(9, 9, 6, 6)),
  r_crown: () => f(poly(3.5, 8, 8, 12, 12, 5, 16, 12, 20.5, 8, 18.5, 17.5, 5.5, 17.5)) + f(rr(5.5, 18.5, 13, 2.5, 1)),
  r_shield: () => f("M12 3L19.5 6L19.5 11.5Q19.5 18 12 21Q4.5 18 4.5 11.5L4.5 6Z"),
  r_sword: () =>
    f(poly(19.5, 3, 21, 4.5, 11, 14.5, 9.5, 13)) + s(line(6.5, 12.5, 11.5, 17.5), ' stroke-width="2.4"') + s(line(8.5, 15.5, 4, 20), ' stroke-width="2.4"'),
  r_star: () => f(poly(12, 2.5, 14.6, 8.9, 21.5, 9.3, 16.2, 13.7, 17.9, 20.5, 12, 16.8, 6.1, 20.5, 7.8, 13.7, 2.5, 9.3, 9.4, 8.9)),
  r_bow: () =>
    s(arc(-1, 3, 18, 18, -60, 120)) + s(line(12.5, 4.2, 12.5, 19.8), ' stroke-width="1.2" stroke-linecap="butt"') + s(line(5, 12, 21, 12)) +
    f(poly(21.5, 12, 18, 9.5, 18, 14.5)),
  r_pickaxe: () => sf("M4 8Q12 1 20 8Q12 4.5 4 8") + s(line(12, 5.5, 12, 21), ' stroke-width="2.6"'),
  r_heart: () => f("M12 20C2 13 3 5 8 5C10.5 5 12 7 12 8C12 7 13.5 5 16 5C21 5 22 13 12 20"),
  r_flame: () =>
    f("M12 2.5C13 7 18.5 9 18.5 14.5C18.5 18.5 15.5 21 12 21C8.5 21 5.5 18.5 5.5 14.5C5.5 11 8 9.5 8.5 7C10 9 10.5 10 10.5 11.5C11.5 9 12.5 6 12 2.5"),
  r_bolt: () => f(poly(13.5, 2.5, 5, 13.5, 11, 13.5, 10, 21.5, 19, 10, 13, 10)),
  r_gem: () => f(poly(7, 4, 17, 4, 21, 9, 12, 20.5, 3, 9)),
  r_flag: () => s(line(5.5, 3.5, 5.5, 21), ' stroke-width="2.2"') + f(poly(6.5, 4, 19.5, 4, 16, 8.5, 19.5, 13, 6.5, 13)),
  // ---- launcher icons
  home: () => s(poly(3.5, 11, 12, 4, 20.5, 11, 20.5, 20, 3.5, 20)) + s(rr(9.5, 13.5, 5, 6.5, 1.5)),
  gear: () => {
    let out = s(el(8.5, 8.5, 7, 7));
    for (let i = 0; i < 8; i++) {
      const a = (Math.PI / 4) * i;
      out += s(line(12 + Math.cos(a) * 6, 12 + Math.sin(a) * 6, 12 + Math.cos(a) * 8.8, 12 + Math.sin(a) * 8.8));
    }
    return out;
  },
  bolt: () => s(poly(13.5, 3, 5.5, 13.5, 11.5, 13.5, 10.5, 21, 18.5, 10.5, 12.5, 10.5)),
  palette: () =>
    s("M12 3.5C6.5 3.5 3.5 7.5 3.5 12C3.5 17 7.5 20.5 12 20.5C14 20.5 14.5 18.5 13.5 17C12.5 15.5 13.5 14 15.5 14L17.5 14C19.5 14 20.5 12.5 20.5 11C20.5 6.5 16.5 3.5 12 3.5") +
    f(el(7, 10, 2.6, 2.6)) + f(el(10, 6.3, 2.6, 2.6)) + f(el(14.4, 7.2, 2.6, 2.6)),
  bug: () =>
    s(rr(7.5, 8, 9, 12, 8)) + s(line(12, 9, 12, 19)) + s(line(9.5, 5, 10.5, 7.5)) + s(line(14.5, 5, 13.5, 7.5)) + s(line(4, 11, 7.5, 12)) +
    s(line(20, 11, 16.5, 12)) + s(line(4, 17, 7.5, 16)) + s(line(20, 17, 16.5, 16)),
  chevron_down: () => s("M6.5 9.5L12 15L17.5 9.5"),
  chart: () => s(rr(4.5, 12, 3.5, 8, 1)) + s(rr(10.25, 7, 3.5, 13, 1)) + s(rr(16, 4, 3.5, 16, 1)),
  discord: () =>
    s("M6 6.5C9.5 4.5 14.5 4.5 18 6.5C20 10 20.8 13.5 20.5 17C19 18.3 17.5 19 16 19.3L15 17.5C13 18 11 18 9 17.5L8 19.3C6.5 19 5 18.3 3.5 17C3.2 13.5 4 10 6 6.5Z") +
    f(el(8.2, 11.2, 2.8, 3)) + f(el(13, 11.2, 2.8, 3)),
  broom: () => s(line(19.5, 4.5, 12.5, 11.5)) + s(poly(11, 10, 14, 13, 11, 20, 4, 20, 4.5, 15.5)) + s(line(7.5, 20, 9.5, 16)),
  harddrive: () => s(rr(3.5, 6, 17, 12, 3)) + s(line(3.5, 13, 20.5, 13)) + f(el(16, 14.6, 2, 2)),
  rocket: () =>
    s("M12 3C16 6 16.5 11 15 16L9 16C7.5 11 8 6 12 3Z") + s(el(10.5, 8, 3, 3)) + s(poly(9, 12.5, 6, 15.5, 6.5, 18.5, 9, 16)) +
    s(poly(15, 12.5, 18, 15.5, 17.5, 18.5, 15, 16)) + s(line(12, 18, 12, 21)),
  compass: () => s(el(3.5, 3.5, 17, 17)) + f(poly(16, 8, 13.5, 13.5, 8, 16, 10.5, 10.5)),
  flame: () =>
    f("M12 2.5C13 6.5 18.5 9 18.5 14.5C18.5 18.5 15.5 21.5 12 21.5C8.5 21.5 5.5 18.5 5.5 14.5C5.5 11.5 7.5 9.5 8.5 8C9 10 10 11 11 11.5C10.5 8 11 5 12 2.5Z") +
    f("M12 12C13 14 15 15 15 17.5C15 19.3 13.6 20.5 12 20.5C10.4 20.5 9 19.3 9 17.5C9 15.8 10.5 14.5 12 12Z", ' style="fill:color-mix(in srgb, currentColor 25%, #ffe08a)"'),
  download: () =>
    s(line(12, 4, 12, 15)) + s(line(7.5, 10.5, 12, 15)) + s(line(12, 15, 16.5, 10.5)) + s(line(4, 15, 4, 20)) + s(line(4, 20, 20, 20)) + s(line(20, 20, 20, 15)),
  calendar: () =>
    s(rr(4, 5.5, 16, 15, 3)) + s(line(4, 10, 20, 10)) + s(line(8.5, 3.5, 8.5, 7)) + s(line(15.5, 3.5, 15.5, 7)) +
    f("M7.5 13h2.5v2.5h-2.5Z") + f("M11 13h2.5v2.5h-2.5Z"),
  timer: () => s(el(4.5, 6, 15, 15)) + s(line(12, 13.5, 12, 9.5)) + s(line(10, 3, 14, 3)) + s(line(12, 3, 12, 6)) + s(line(18, 6.5, 19.5, 5)),
  shirt: () => s(poly(8.5, 4, 4, 6.5, 3, 11, 6.5, 11.5, 6.5, 20, 17.5, 20, 17.5, 11.5, 21, 11, 20, 6.5, 15.5, 4, 12, 6.5)),
  alert: () => s(poly(12, 4, 21, 19.5, 3, 19.5)) + s(line(12, 10, 12, 14)) + f(el(11, 16, 2, 2)),
  copy: () => s(rr(8, 8, 12, 12, 3)) + s("M16 4.5L6 4.5Q4.5 4.5 4.5 6L4.5 16"),
  archive: () => s(rr(3.5, 4.5, 17, 5, 2)) + s(rr(5, 9.5, 14, 10, 2)) + s(line(10, 13, 14, 13)),
  library: () => s(rr(4, 4, 4.5, 16, 1.5)) + s(rr(10, 4, 4.5, 16, 1.5)) + s(line(16.5, 5.5, 20.5, 19)),
  image: () => s(rr(3.5, 5, 17, 14, 3)) + f(el(7, 8, 3.5, 3.5)) + s("M4.5 17L10 12.5L13.5 15.5L16 13L19.5 16.5"),
  server: () => s(rr(4, 4.5, 16, 6, 2)) + s(rr(4, 13.5, 16, 6, 2)) + f(el(6.5, 6.5, 2, 2)) + f(el(6.5, 15.5, 2, 2)),
  clock: () => s(el(3.5, 3.5, 17, 17)) + s(line(12, 7.5, 12, 12)) + s(line(12, 12, 15.5, 14)),
  lock: () => s(rr(5, 10.5, 14, 10, 3)) + s(arc(8, 4, 8, 11, 0, 180)) + s(line(8, 9.5, 8, 10.5)) + s(line(16, 9.5, 16, 10.5)),
  plus: () => s(line(12, 5, 12, 19)) + s(line(5, 12, 19, 12)),
  search: () => s(el(4, 4, 12, 12)) + s(line(14.5, 14.5, 20, 20)),
  cube: () => s("M12 3.5L20 7.5L20 16.5L12 20.5L4 16.5L4 7.5ZM4 7.5L12 11.5L20 7.5M12 11.5L12 20.5"),
  play: () => f("M7 4.5L19 12L7 19.5Z"),
  puzzle: () => s(rr(4, 4, 7, 7, 3)) + s(rr(13, 4, 7, 7, 3)) + s(rr(4, 13, 7, 7, 3)) + f(rr(13, 13, 7, 7, 3)),
  sliders: () => s(line(4, 7, 20, 7)) + s(line(4, 17, 20, 17)) + f(el(12, 4, 6, 6)) + f(el(6, 14, 6, 6)),
  pulse: () => s("M3 12L7 12L10 5L14 19L17 12L21 12"),
  terminal: () => s(rr(3, 4.5, 18, 15, 4)) + s("M7 9.5L10 12L7 14.5") + s(line(12, 15, 16, 15)),
  folder: () => s("M3.5 7L3.5 18Q3.5 19.5 5 19.5L19 19.5Q20.5 19.5 20.5 18L20.5 9.5Q20.5 8 19 8L12 8L10 5.5L5 5.5Q3.5 5.5 3.5 7"),
  refresh: () => s(arc(5, 5, 14, 14, 60, 270)) + s("M15.5 3.5L16.5 7.5L12.5 8.5"),
  user: () => s(el(8, 4, 8, 8)) + s(arc(4, 14, 16, 12, 0, 180)),
  check: () => s("M5 12.5L10 17.5L19 7"),
  chip: () => {
    let out = s(rr(6, 6, 12, 12, 3)) + s(rr(9.5, 9.5, 5, 5, 1.5));
    for (let i = 0; i < 3; i++) {
      const o = 8 + i * 4;
      out += s(line(o, 3, o, 5)) + s(line(o, 19, o, 21)) + s(line(3, o, 5, o)) + s(line(19, o, 21, o));
    }
    return out;
  },
  memory: () => {
    let out = s(rr(3, 7, 18, 10, 3));
    for (let i = 0; i < 4; i++) {
      const o = 6 + i * 4;
      out += s(line(o, 10, o, 14)) + s(line(o, 17, o, 19));
    }
    return out;
  },
  globe: () => s(el(3.5, 3.5, 17, 17)) + s(el(8, 3.5, 8, 17)) + s(line(4, 12, 20, 12)),
  monitor: () => s(rr(3, 4, 18, 12, 3)) + s(line(9, 20, 15, 20)) + s(line(12, 16, 12, 20)),
};

/** Solid variants of the navigation rail (Icons.filled); other kinds fall back to their outline. */
const FILLED: Partial<Record<IconKind, () => string>> = {
  home: () =>
    `<mask id="lm-i-home" maskUnits="userSpaceOnUse" x="0" y="0" width="24" height="24"><rect x="0" y="0" width="24" height="24" fill="#fff"/>` +
    `<path d="${rr(9.8, 14, 4.4, 7.5, 1.5)}" fill="#000" stroke="none"/></mask>` +
    `<g mask="url(#lm-i-home)">${sf(poly(3.5, 11, 12, 4, 20.5, 11, 20.5, 20, 3.5, 20))}</g>`,
  compass: () => OUTLINE.compass(),
  folder_open: () => sf("M3.5 16L3.5 7Q3.5 5.5 5 5.5L9.5 5.5L11.5 8L17 8Q18.5 8 18.5 8.8L5.8 8.8Z") + sf("M4 19L6.8 12L21.5 12L18.5 19Z"),
  globe: () =>
    `<mask id="lm-i-globe" maskUnits="userSpaceOnUse" x="0" y="0" width="24" height="24"><rect x="0" y="0" width="24" height="24" fill="#fff"/>` +
    `<path d="${el(8, 2, 8, 20)}M2 9L22 9M2 15L22 15" fill="none" stroke="#000" stroke-width="1.4"/></mask>` +
    `<g mask="url(#lm-i-globe)">${f(el(2.5, 2.5, 19, 19))}</g>`,
  flask: () => sf("M7.6 14L4.8 18Q4 20.5 6.5 20.5L17.5 20.5Q20 20.5 19.2 18L16.6 14Z") + s(FLASK) + s(line(8, 4, 16, 4)),
  cloud_download: () =>
    `<mask id="lm-i-cloud" maskUnits="userSpaceOnUse" x="0" y="0" width="24" height="24"><rect x="0" y="0" width="24" height="24" fill="#fff"/>` +
    `<path d="M12 9.5L12 15.5M9.3 13L12 15.7L14.7 13" fill="none" stroke="#000"/></mask><g mask="url(#lm-i-cloud)">${sf(CLOUD)}</g>`,
  minimize: () => s(line(20.5, 3.5, 15.5, 8.5)) + sf("M13.5 5L13.5 10.5L19 10.5Z") + s(line(3.5, 20.5, 8.5, 15.5)) + sf("M10.5 19L10.5 13.5L5 13.5Z"),
  chart: () => sf(rr(4.5, 12, 3.5, 8, 1)) + sf(rr(10.25, 7, 3.5, 13, 1)) + sf(rr(16, 4, 3.5, 16, 1)),
  puzzle: () =>
    `<mask id="lm-i-puzzle" maskUnits="userSpaceOnUse" x="0" y="0" width="24" height="24"><rect x="0" y="0" width="24" height="24" fill="#fff"/>` +
    `<path d="${el(0.5, 12.25, 5, 4)}" fill="#000" stroke="none"/></mask>` +
    `<g mask="url(#lm-i-puzzle)">${f(rr(3, 7.5, 13.5, 13.5, 3.5))}${f(el(6.75, 2, 6, 6))}${f(el(15, 11.25, 6, 6))}</g>`,
  user: () => f(el(7.5, 3, 9, 9)) + sf("M3.5 21C3.5 16 7 13.5 12 13.5C17 13.5 20.5 16 20.5 21Z"),
  gear: () => {
    let teeth = "";
    for (let i = 0; i < 8; i++) teeth += rotated(45 * i, f(rr(10.2, 2, 3.6, 5, 1.2)));
    return (
      `<mask id="lm-i-gear" maskUnits="userSpaceOnUse" x="0" y="0" width="24" height="24"><rect x="0" y="0" width="24" height="24" fill="#fff"/>` +
      `<path d="${el(9, 9, 6, 6)}" fill="#000" stroke="none"/></mask>` +
      `<g mask="url(#lm-i-gear)">${f(el(5, 5, 14, 14))}${teeth}</g>`
    );
  },
};

const cache = new Map<string, string>();

/** Inner SVG markup of an icon (24×24 user space). */
export function iconMarkup(kind: IconKind, filled = false): string {
  const key = (filled ? "f:" : "o:") + kind;
  let m = cache.get(key);
  if (m === undefined) {
    m = ((filled && FILLED[kind]) || OUTLINE[kind])();
    cache.set(key, m);
  }
  return m;
}
