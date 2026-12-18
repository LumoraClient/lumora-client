// Pixel-art landscape per Minecraft family ("1.21", "26.1", …), an exact port of the Swing launcher's VersionArt
// (same seeds, same java.util.Random sequence): 120×54 pixels, drawn scaled up without smoothing.
import { JavaRandom } from "./heroScene";

type Kind = "HILLS" | "FOREST" | "MOUNTAINS" | "CAVE" | "NETHER" | "OCEAN";
type Theme = [Kind, number, number, number, number, number, number, number];

const THEMES: Record<string, Theme> = {
  "26.3": ["FOREST", 0x7a8fb8, 0xe0b07a, 0x6e4a2b, 0x3e2a1a, 0xd9762b, 0xf2c14e, 263],
  "26.2": ["CAVE", 0x2a3320, 0x4a5a2e, 0x5b6b2c, 0x2c3317, 0xc9b455, 0x8fa347, 262],
  "26.1": ["HILLS", 0x5c8fe0, 0xa9cbf5, 0x5da03e, 0x6b4e33, 0xf0f0f0, 0x8e6b4a, 261],
  "1.21": ["MOUNTAINS", 0x2e2a4a, 0xc77a5c, 0x6e6a5e, 0x3a3832, 0xc9733e, 0x3fa7a0, 121],
  "1.20": ["FOREST", 0x9a7bd1, 0xf2b5d4, 0x5e9a45, 0x4a3527, 0xf3a6c8, 0xffd3e6, 120],
  "1.19": ["CAVE", 0x05080c, 0x0b1a22, 0x0e1c24, 0x050a0e, 0x25d6d6, 0x0f6f7a, 119],
  "1.18": ["MOUNTAINS", 0x6e90c8, 0xd8c9b8, 0x9a8e80, 0x5e554c, 0xf4f4f4, 0xbfaf9a, 118],
  "1.17": ["CAVE", 0x101a10, 0x1e3320, 0x3f7a2e, 0x1a2e18, 0xf2a33a, 0x7bc24b, 117],
  "1.16": ["NETHER", 0x2a0606, 0x6e1410, 0x7a1c16, 0x3a0a08, 0xff7a1a, 0xc23a2a, 116],
  "1.12": ["HILLS", 0x4a2a78, 0xb04fc9, 0x7b3fa6, 0x3e2266, 0x3fd1c9, 0xf2d13a, 112],
  "1.8": ["OCEAN", 0x0c1b3a, 0x1f4e7a, 0x2e6e7a, 0x173a4a, 0x7fd6c9, 0x3e8e9e, 18],
};

const W = 120;
const H = 54;
const cache = new Map<string, string>();

/** java.lang.String.hashCode */
function hashCode(s: string): number {
  let h = 0;
  for (let i = 0; i < s.length; i++) h = (Math.imul(31, h) + s.charCodeAt(i)) | 0;
  return h;
}

function mix(a: number, b: number, t: number): number {
  const r = Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
  const g = Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
  const bl = Math.round((a & 255) * (1 - t) + (b & 255) * t);
  return (r << 16) | (g << 8) | bl;
}

function shade(c: number, f: number): number {
  return mix(c, f < 0 ? 0x000000 : 0xffffff, Math.abs(f));
}

/** Smooth 1D value noise from a seeded random table. */
function ridge(r: JavaRandom, n: number, rough: number): number[] {
  const p = new Array<number>(n);
  let v = r.nextDouble();
  for (let i = 0; i < n; i++) {
    v += (r.nextDouble() - 0.5) * rough;
    v = Math.max(0, Math.min(1, v));
    p[i] = v;
  }
  for (let k = 0; k < 2; k++) {
    for (let i = 1; i < n - 1; i++) p[i] = (p[i - 1] + p[i] * 2 + p[i + 1]) / 4;
  }
  return p;
}

const int = Math.trunc;

function render(family: string): Uint32Array {
  const t = THEMES[family] ?? (["HILLS", 0x2b4a6e, 0x6e8fb8, 0x3f6e4a, 0x2a3a2e, 0x18b4cc, 0x8fd6e0, hashCode(family)] as Theme);
  const [kind, skyTop, skyBottom, ground, groundDark, accent, accent2, seed] = t;
  const img = new Uint32Array(W * H);
  const put = (x: number, y: number, c: number) => {
    if (x >= 0 && y >= 0 && x < W && y < H) img[y * W + x] = c & 0xffffff;
  };
  const r = new JavaRandom(seed);
  for (let y = 0; y < H; y++) {
    const c = mix(skyTop, skyBottom, y / H);
    for (let x = 0; x < W; x++) put(x, y, c);
  }
  const tree = (x: number, top: number) => {
    const h = 5 + r.nextInt(5);
    for (let y = top - h; y < top; y++) put(x, y, groundDark);
    const cy = top - h;
    const rad = 3 + r.nextInt(2);
    for (let dx = -rad; dx <= rad; dx++) {
      for (let dy = -rad; dy <= 1; dy++) {
        if (dx * dx + dy * dy <= rad * rad + 1) put(x + dx, cy + dy, (dx + dy) % 3 === 0 ? accent2 : accent);
      }
    }
  };
  switch (kind) {
    case "HILLS":
    case "FOREST": {
      for (let i = 0; i < 4; i++) {
        const cx = r.nextInt(W);
        const cy = 3 + r.nextInt(10);
        const cw = 8 + r.nextInt(10);
        for (let x = cx; x < cx + cw; x++) {
          for (let y = cy; y < cy + 2 + (x % 3 === 0 ? 1 : 0); y++) put(x, y, shade(skyBottom, 0.6));
        }
      }
      const far = ridge(r, W, 0.25);
      const near = ridge(r, W, 0.35);
      for (let x = 0; x < W; x++) {
        const top = int(H * 0.45 + far[x] * H * 0.18);
        for (let y = top; y < H; y++) put(x, y, mix(shade(ground, -0.15), skyBottom, 0.45));
      }
      for (let x = 0; x < W; x++) {
        const top = int(H * 0.6 + near[x] * H * 0.2);
        for (let y = top; y < H; y++) put(x, y, y === top ? ground : y < top + 3 ? shade(ground, -0.15) : groundDark);
        if (kind === "FOREST" && r.nextInt(9) === 0 && x > 2 && x < W - 3) tree(x, top);
      }
      break;
    }
    case "MOUNTAINS": {
      const peaks = ridge(r, W, 0.55);
      for (let x = 0; x < W; x++) {
        const top = int(H * 0.12 + (1 - peaks[x]) * H * 0.5);
        for (let y = top; y < H; y++) put(x, y, y < top + 3 + (x % 4) ? accent : mix(ground, groundDark, (y - top) / (H - top)));
      }
      const front = ridge(r, W, 0.3);
      for (let x = 0; x < W; x++) {
        const top = int(H * 0.72 + front[x] * H * 0.15);
        for (let y = top; y < H; y++) put(x, y, y < top + 2 ? accent2 : groundDark);
      }
      break;
    }
    case "CAVE": {
      const ceil = ridge(r, W, 0.4);
      const floor = ridge(r, W, 0.4);
      for (let x = 0; x < W; x++) {
        const c1 = int(ceil[x] * H * 0.3);
        const f1 = int(H * 0.7 + floor[x] * H * 0.2);
        for (let y = 0; y < c1; y++) put(x, y, groundDark);
        for (let y = f1; y < H; y++) put(x, y, y < f1 + 2 ? ground : groundDark);
        if (r.nextInt(5) === 0) {
          const len = 2 + r.nextInt(8);
          for (let y = c1; y < c1 + len && y < H; y++) put(x, y, accent2);
        }
      }
      for (let i = 0; i < 40; i++) {
        const x = r.nextInt(W);
        const y = r.nextInt(H);
        put(x, y, accent);
        if (r.nextBoolean()) put(x + 1, y, shade(accent, -0.3));
      }
      break;
    }
    case "NETHER": {
      for (let y = int(H * 0.78); y < H; y++) {
        for (let x = 0; x < W; x++) put(x, y, (x + y) % 5 === 0 ? 0xffc23a : accent);
      }
      const rocks = ridge(r, W, 0.6);
      for (let x = 0; x < W; x++) {
        const top = int(H * 0.35 + rocks[x] * H * 0.4);
        for (let y = top; y < H * 0.85 && y < H; y++) put(x, y, y < top + 2 ? ground : groundDark);
        const hang = int((1 - rocks[(x * 7) % W]) * H * 0.25);
        for (let y = 0; y < hang; y++) put(x, y, groundDark);
      }
      for (let i = 0; i < 25; i++) put(r.nextInt(W), r.nextInt(int(H * 0.7)), accent2);
      break;
    }
    case "OCEAN": {
      for (let i = 0; i < 18; i++) {
        const x = r.nextInt(W);
        for (let y = 0; y < H; y += 3 + r.nextInt(4)) put(x, y, shade(skyBottom, 0.15));
      }
      const mx = W / 2 - 22;
      const base = int(H * 0.62);
      for (let level = 0; level < 4; level++) {
        for (let x = mx + level * 5; x < mx + 44 - level * 5; x++) {
          for (let y = base - level * 4; y < base - level * 4 + 4; y++) put(x, y, (x + y) % 4 === 0 ? accent : ground);
        }
      }
      for (let x = 0; x < W; x++) {
        const top = int(H * 0.8 + Math.sin(x * 0.2) * 2);
        for (let y = top; y < H; y++) put(x, y, groundDark);
      }
      for (let i = 0; i < 12; i++) put(r.nextInt(W), int(H * 0.4) + r.nextInt(int(H * 0.5)), accent);
      break;
    }
  }
  return img;
}

/** The landscape of a family as a PNG data URL (cached); show it with `image-rendering: pixelated`. */
export function versionArt(family: string): string {
  let url = cache.get(family);
  if (url) return url;
  const px = render(family);
  const canvas = document.createElement("canvas");
  canvas.width = W;
  canvas.height = H;
  const g = canvas.getContext("2d")!;
  const data = g.createImageData(W, H);
  for (let i = 0; i < px.length; i++) {
    data.data[i * 4] = (px[i] >> 16) & 255;
    data.data[i * 4 + 1] = (px[i] >> 8) & 255;
    data.data[i * 4 + 2] = px[i] & 255;
    data.data[i * 4 + 3] = 255;
  }
  g.putImageData(data, 0, 0);
  url = canvas.toDataURL("image/png");
  cache.set(family, url);
  return url;
}

/** "1.21.11" -> "1.21", "26.1.2" -> "26.1", "1.8.9" -> "1.8". */
export function family(version: string): string {
  const p = version.split(".");
  return p.length >= 2 ? `${p[0]}.${p[1]}` : version;
}
