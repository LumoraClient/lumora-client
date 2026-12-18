// The start page banner of the Swing launcher (HeroPanel.java), drawn the same way: a voxel night scene in the
// accent colour (moon, two mountain ranges, hills, pines), the dragon picture on the right, and on top a slowly
// drifting aurora with twinkling stars. java.util.Random is reproduced so the scene is the same as in the old launcher.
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

const idiv = (a: number, b: number) => Math.trunc(a / b);
const WHITE: Rgb = [255, 255, 255];
const CLEAR = "rgba(0, 0, 0, 0)";

function radial(g: Ctx, x: number, y: number, r: number, stops: [number, string][]) {
  const grad = g.createRadialGradient(x, y, 0, x, y, r);
  for (const [o, c] of stops) grad.addColorStop(o, c);
  return grad;
}

function css(c: Rgb): string {
  return `rgb(${c[0]}, ${c[1]}, ${c[2]})`;
}

function hills(g: Ctx, rnd: JavaRandom, w: number, h: number, block: number, body: Rgb, rim: Rgb, base: number, amp: number) {
  const p1 = rnd.nextDouble() * 10;
  const p2 = rnd.nextDouble() * 10;
  for (let x = 0; x < w + block; x += block) {
    const t = x / w;
    const n = Math.sin(t * Math.PI * 2.2 + p1) * 0.6 + Math.sin(t * Math.PI * 6.1 + p2) * 0.4;
    const top = idiv(Math.trunc(h * (base - amp * n)), block) * block;
    g.fillStyle = css(body);
    g.fillRect(x, top, block, h - top);
    g.fillStyle = css(rim);
    g.fillRect(x, top, block, Math.max(2, idiv(block, 4)));
  }
}

/** Full moon as a blocky disc with a few darker craters and a soft glow. */
function moon(g: Ctx, cx: number, cy: number, r: number, b: number) {
  g.fillStyle = radial(g, cx, cy, r * 3.2, [
    [0, "rgba(200, 230, 255, 0.353)"],
    [1, CLEAR],
  ]);
  g.fillRect(cx - r * 4, cy - r * 4, r * 8, r * 8);
  const step = Math.max(4, idiv(b, 2));
  for (let y = -r; y <= r; y += step) {
    for (let x = -r; x <= r; x += step) {
      if (x * x + y * y <= r * r) {
        const crater = (idiv(x, step) * 7 + idiv(y, step) * 13) % 11 === 0;
        g.fillStyle = crater ? "#c9d9ee" : "#eaf3ff";
        g.fillRect(cx + x, cy + y, step, step);
      }
    }
  }
}

/** A range of blocky peaks; the highest get snow caps. */
function peaks(g: Ctx, rnd: JavaRandom, w: number, h: number, b: number, body: Rgb, snow: Rgb, base: number, height: number, count: number) {
  const px: number[] = [];
  const ph: number[] = [];
  for (let i = 0; i < count; i++) {
    px.push((i + rnd.nextDouble() * 0.8) / count);
    ph.push(0.5 + rnd.nextDouble() * 0.5);
  }
  for (let x = 0; x < w + b; x += b) {
    const t = x / w;
    let best = 0;
    for (let i = 0; i < count; i++) best = Math.max(best, ph[i] * (1 - Math.abs(t - px[i]) * count * 1.1));
    const top = idiv(Math.trunc(h * (base - height * Math.max(0, best))), b) * b;
    g.fillStyle = css(body);
    g.fillRect(x, top, b, h - top);
    if (best > 0.55) {
      g.fillStyle = css(snow);
      g.fillRect(x, top, b, b * (best > 0.8 ? 2 : 1));
    }
  }
}

/** Moon, two mountain ranges, a hill line and pines (fewer in the middle, where the text is). */
function mountains(g: Ctx, rnd: JavaRandom, w: number, h: number, b: number, accent: Rgb) {
  moon(g, Math.trunc(w * 0.17), Math.trunc(h * 0.24), Math.max(18, idiv(h, 9)), b);
  const far = mix([0x10, 0x21, 0x3f], accent, 0.3);
  peaks(g, rnd, w, h, b, far, mix(far, WHITE, 0.35), 0.66, 0.4, 6);
  const mid = mix([0x0a, 0x16, 0x2e], accent, 0.18);
  peaks(g, rnd, w, h, b, mid, mix(mid, WHITE, 0.45), 0.78, 0.36, 4);
  const near = mix([0x05, 0x0b, 0x1a], accent, 0.1);
  hills(g, rnd, w, h, b, near, mix(near, accent, 0.25), 0.86, 0.04);
  const ground = Math.trunc(h * 0.88);
  for (let x = -b; x < w + b; x += b * (2 + rnd.nextInt(4))) {
    if (x > w * 0.3 && x < w * 0.7 && rnd.nextInt(3) > 0) continue;
    const levels = 3 + rnd.nextInt(3);
    g.fillStyle = css(near);
    for (let l = 0; l < levels; l++) {
      const lw = (levels - l) * b;
      g.fillRect(x - idiv(lw, 2) + idiv(b, 2), ground - (l + 1) * b - b, lw, b);
    }
    g.fillRect(x + idiv(b, 4), ground - b, Math.max(3, idiv(b, 2)), b * 2);
  }
}

function dragon(g: Ctx, w: number, h: number, img: HTMLImageElement | null) {
  if (!img || !img.naturalWidth) return;
  const dh = h;
  const dw = idiv(img.naturalWidth * dh, img.naturalHeight);
  g.imageSmoothingQuality = "high";
  g.drawImage(img, w - dw, 0, dw, dh);
}

/** The static scene (rendered once per size), in CSS pixels. */
export function renderScene(g: Ctx, w: number, h: number, t: typeof Theme, dragonImg: HTMLImageElement | null) {
  const rnd = new JavaRandom(2612 + 2 * 7919);
  const accent = t.accent;
  const deep = mix([0x04, 0x0a, 0x18], accent, 0.2);
  const dusk = mix([0x0e, 0x25, 0x52], accent, 0.45);
  const sky = g.createLinearGradient(0, 0, 0, h * 0.75);
  sky.addColorStop(0, css(deep));
  sky.addColorStop(1, css(dusk));
  g.fillStyle = sky;
  g.fillRect(0, 0, w, h);
  // ice-blue glow on the right horizon, accent glow on the left
  g.fillStyle = radial(g, w * 0.82, h * 0.62, Math.max(w, h) * 0.45, [
    [0, "rgba(150, 225, 255, 0.51)"],
    [0.4, rgba(mix(accent, [0x22, 0xd3, 0xee], 0.5), 80)],
    [1, CLEAR],
  ]);
  g.fillRect(0, 0, w, h);
  g.fillStyle = radial(g, w * 0.18, h * 0.35, Math.max(w, h) * 0.4, [
    [0, rgba(accent, 90)],
    [1, CLEAR],
  ]);
  g.fillRect(0, 0, w, h);
  // stars (small squares, voxel style)
  const stars = idiv(w * h, 2200);
  for (let i = 0; i < stars; i++) {
    const sx = rnd.nextInt(w);
    const sy = rnd.nextInt(Math.trunc(h * 0.55));
    const a = 60 + rnd.nextInt(170);
    const s = rnd.nextInt(10) === 0 ? 3 : 2;
    g.fillStyle = `rgba(255, 255, 255, ${a / 255})`;
    g.fillRect(sx, sy, s, s);
  }
  mountains(g, rnd, w, h, Math.max(8, idiv(h, 34)), accent);
  // centre vignette for the text, the dragon, then the fade into the page at the bottom
  g.fillStyle = radial(g, w / 2, h * 0.45, Math.max(w, h) * 0.42, [
    [0, "rgba(4, 8, 20, 0.588)"],
    [1, "rgba(4, 8, 20, 0)"],
  ]);
  g.fillRect(0, 0, w, h);
  dragon(g, w, h, dragonImg);
  const fade = g.createLinearGradient(0, h * 0.62, 0, h);
  fade.addColorStop(0, rgba(BG, 0));
  fade.addColorStop(1, rgba(BG, 235));
  g.fillStyle = fade;
  g.fillRect(0, 0, w, h);
}

/** Two aurora veils drifting across the sky (drawn into a small buffer and scaled up smoothly). */
export function renderVeil(g: Ctx, w: number, h: number, time: number, t: typeof Theme) {
  g.clearRect(0, 0, w, h);
  const r = Math.max(w, h) * 0.38;
  const ax = w * (0.3 + 0.18 * Math.sin(time * 0.21));
  const ay = h * (0.28 + 0.08 * Math.cos(time * 0.33));
  g.fillStyle = radial(g, ax, ay, r, [
    [0, rgba(t.accent, 58)],
    [1, CLEAR],
  ]);
  g.fillRect(0, 0, w, h);
  const bx = w * (0.68 + 0.16 * Math.cos(time * 0.17));
  const by = h * (0.22 + 0.1 * Math.sin(time * 0.27));
  g.fillStyle = radial(g, bx, by, r * 0.85, [
    [0, rgba(t.accent2, 46)],
    [1, CLEAR],
  ]);
  g.fillRect(0, 0, w, h);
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
