// The start page banner: a voxel night sky with stars, a square moon and blocky clouds that drift slowly, and at the
// bottom the sloping edge of the ground in the accent colour. The player's skin stands in front of it (Hero.svelte).
import { mix, rgba, BG, type theme as Theme } from "./theme";

type Rgb = [number, number, number];
type Ctx = CanvasRenderingContext2D;

/** java.util.Random (48-bit LCG), so seeds give the same numbers as in Java. */
export class JavaRandom {
  private seed: bigint;
  private static readonly MULT = 0x5deece66dn;
  private static readonly MASK = (1n << 48n) - 1n;

  constructor(seed: number) {
    this.seed = (BigInt(seed) ^ JavaRandom.MULT) & JavaRandom.MASK;
  }

  private next(bits: number): number {
    this.seed = (this.seed * JavaRandom.MULT + 0xbn) & JavaRandom.MASK;
    const v = Number(this.seed >> BigInt(48 - bits));
    // (int) cast: values with the top bit set are negative
    return bits === 32 ? v | 0 : v;
  }

  nextInt(bound: number): number {
    if ((bound & -bound) === bound) {
      return Number((BigInt(bound) * BigInt(this.next(31))) >> 31n);
    }
    let bits: number;
    let val: number;
    do {
      bits = this.next(31);
      val = bits % bound;
    } while (bits - val + (bound - 1) > 0x7fffffff);
    return val;
  }

  nextBoolean(): boolean {
    return this.next(1) !== 0;
  }

  nextDouble(): number {
    return (this.next(26) * 2 ** 27 + this.next(27)) * 2 ** -53;
  }
}

const WHITE: Rgb = [255, 255, 255];

const css = (c: Rgb) => `rgb(${c[0]}, ${c[1]}, ${c[2]})`;

/** Where the ground begins at the left and at the right edge, as a part of the height. */
const GROUND_LEFT = 0.895;
const GROUND_RIGHT = 0.985;

/** Craters of the moon in ninths of its size: x, y, width, height. */
const CRATERS = [
  [2, 2, 2, 2],
  [5, 4, 2, 2],
  [3, 6, 1, 1],
  [6, 7, 2, 1],
];

/** Square moon with a few darker craters and a soft glow. */
function moon(g: Ctx, x: number, y: number, size: number) {
  const c = size / 2;
  const glow = g.createRadialGradient(x + c, y + c, 0, x + c, y + c, size * 2.4);
  glow.addColorStop(0, "rgba(200, 220, 255, 0.28)");
  glow.addColorStop(1, "rgba(200, 220, 255, 0)");
  g.fillStyle = glow;
  g.fillRect(x - size * 2, y - size * 2, size * 5, size * 5);
  g.fillStyle = "#e4ebfb";
  g.fillRect(x, y, size, size);
  const p = size / 9;
  g.fillStyle = "#c3cde6";
  for (const [cx, cy, cw, ch] of CRATERS) g.fillRect(x + cx * p, y + cy * p, cw * p, ch * p);
}

/** The static part (rendered once per size), in CSS pixels. */
export function renderScene(g: Ctx, w: number, h: number, t: typeof Theme) {
  const sky = g.createLinearGradient(0, 0, 0, h);
  sky.addColorStop(0, css(mix([0x08, 0x0f, 0x26], t.accent, 0.06)));
  sky.addColorStop(1, css(mix([0x20, 0x28, 0x5c], t.accent, 0.14)));
  g.fillStyle = sky;
  g.fillRect(0, 0, w, h);
  const rnd = new JavaRandom(2612);
  for (let i = Math.trunc((w * h) / 9000); i > 0; i--) {
    const x = rnd.nextInt(w);
    const y = rnd.nextInt(Math.max(1, Math.trunc(h * GROUND_LEFT)));
    const size = rnd.nextInt(8) === 0 ? 3 : 2;
    g.fillStyle = `rgba(255, 255, 255, ${(70 + rnd.nextInt(150)) / 255})`;
    g.fillRect(x, y, size, size);
  }
  moon(g, Math.trunc(w * 0.196), Math.trunc(h * 0.105), Math.trunc(Math.max(30, Math.min(58, h * 0.078))));
  // the ground: a thick edge in the accent colour, below it the colour of the page
  const edge = Math.max(9, h * 0.024);
  const ground = (from: number, color: string) => {
    g.fillStyle = color;
    g.beginPath();
    g.moveTo(0, h * GROUND_LEFT + from);
    g.lineTo(w, h * GROUND_RIGHT + from);
    g.lineTo(w, h);
    g.lineTo(0, h);
    g.closePath();
    g.fill();
  };
  ground(-edge, css(mix(t.accent, BG, 0.32)));
  ground(-edge * 0.45, css(mix(t.accent, BG, 0.5)));
  ground(0, css(BG));
}

interface Cloud {
  /** Place in the sky, 0 to 1. */
  x: number;
  y: number;
  /** Width in blocks; the upper step goes from `from` to `to`. */
  blocks: number;
  from: number;
  to: number;
  size: number;
  /** Pixels per second. */
  speed: number;
}

const CLOUD_HEIGHTS = [0.2, 0.55, 0.3, 0.66, 0.42, 0.12, 0.6, 0.26, 0.5, 0.36, 0.7];

/** Spread over the whole width. */
const CLOUDS: Cloud[] = (() => {
  const rnd = new JavaRandom(41);
  return CLOUD_HEIGHTS.map((y, i) => {
    const blocks = 5 + rnd.nextInt(4);
    return {
      x: (i + rnd.nextDouble() * 0.6) / CLOUD_HEIGHTS.length,
      y,
      blocks,
      from: 1 + rnd.nextInt(2),
      to: blocks - 1 - rnd.nextInt(2),
      size: 0.7 + rnd.nextDouble() * 0.6,
      speed: 2.5 + rnd.nextDouble() * 3,
    };
  });
})();

/** Clouds of two steps; one that left at the right comes back in at the left. `time` in seconds. */
export function renderClouds(g: Ctx, w: number, h: number, time: number, t: typeof Theme) {
  const lower = rgba(mix([0x6a, 0x76, 0xa0], t.accent, 0.12), 135);
  const upper = rgba(mix([0x8c, 0x97, 0xbd], WHITE, 0.1), 135);
  const unit = Math.max(9, h * 0.024);
  for (const c of CLOUDS) {
    const high = unit * c.size;
    const step = high * 1.4;
    const width = c.blocks * step;
    const x = Math.round(((c.x * (w + width) + time * c.speed) % (w + width)) - width);
    const y = Math.round(c.y * h * 0.95);
    const half = Math.round(high * 0.8);
    g.fillStyle = upper;
    g.fillRect(x + Math.round(c.from * step), y, Math.round((c.to - c.from) * step), half);
    g.fillStyle = lower;
    g.fillRect(x, y + half, Math.round(width), Math.round(high));
  }
}

/** A few stars that twinkle. */
export function renderTwinkle(g: Ctx, w: number, h: number, time: number) {
  const rnd = new JavaRandom(7);
  for (let i = 0; i < 26; i++) {
    const sx = rnd.nextInt(Math.max(1, w));
    const sy = rnd.nextInt(Math.max(1, Math.trunc(h * 0.5)));
    const speed = 1.2 + rnd.nextDouble() * 2.2;
    const tw = 0.5 + 0.5 * Math.sin(time * speed + rnd.nextDouble() * 6.3);
    g.fillStyle = `rgba(220, 238, 255, ${Math.trunc(40 + 170 * tw * tw) / 255})`;
    g.fillRect(sx, sy, 2, 2);
  }
}
