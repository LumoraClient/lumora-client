<script lang="ts">
  // 3D preview of a Minecraft skin (SkinViewer.java): head, body, arms (classic or slim) and legs including the second
  // layer (hat, jacket, sleeves, trousers). Software renderer on a canvas: every skin pixel is a small quad, faces are
  // sorted back to front. Drag to rotate; turns slowly on its own while idle (not with reduced motion).
  // `front` (start page): seen from the front, only swaying a little, and back to that some time after a drag.
  let { png = null, slim = false, front = false }: { png?: string | null; slim?: boolean; front?: boolean } = $props();

  let canvas: HTMLCanvasElement;
  let skin: { w: number; h: number; px: Uint8ClampedArray } | null = null;
  // svelte-ignore state_referenced_locally
  let yaw = ((front ? -12 : -28) * Math.PI) / 180;
  // svelte-ignore state_referenced_locally
  const level = ((front ? -3 : -8) * Math.PI) / 180;
  let pitch = level;
  let walk = 0;
  let lastDrag = 0;
  let drag: { x: number; y: number } | null = null;
  let dirty = true;

  /** Minecraft's skin loader rules: base layers opaque; an old 64x32 skin without a transparent hat pixel shows no hat. */
  function normalize(img: ImageData): ImageData {
    const { width: w, height: h, data } = img;
    const at = (x: number, y: number) => (y * w + x) * 4;
    const legacy = h === 32;
    if (legacy) {
      let transparent = false;
      for (let x = 32; x < 64 && !transparent; x++) for (let y = 0; y < 16; y++) if (data[at(x, y) + 3] < 128) transparent = true;
      if (!transparent) for (let x = 32; x < 64; x++) for (let y = 0; y < 16; y++) data.fill(0, at(x, y), at(x, y) + 4);
    }
    const opaque = legacy ? [[0, 0, 32, 16], [0, 16, 64, 32]] : [[0, 0, 32, 16], [0, 16, 64, 32], [16, 48, 48, 64]];
    for (const [x0, y0, x1, y1] of opaque) for (let x = x0; x < x1; x++) for (let y = y0; y < y1; y++) data[at(x, y) + 3] = 255;
    return img;
  }

  $effect(() => {
    const src = png;
    skin = null;
    dirty = true;
    if (!src) return;
    let live = true;
    const img = new Image();
    img.onload = () => {
      if (!live || img.width !== 64 || (img.height !== 64 && img.height !== 32)) return;
      const c = document.createElement("canvas");
      c.width = img.width;
      c.height = img.height;
      const g = c.getContext("2d", { willReadFrequently: true });
      if (!g) return;
      g.drawImage(img, 0, 0);
      const data = normalize(g.getImageData(0, 0, img.width, img.height));
      skin = { w: data.width, h: data.height, px: data.data };
      dirty = true;
    };
    img.src = src;
    return () => {
      live = false;
    };
  });

  $effect(() => {
    void slim;
    dirty = true;
  });

  type V = [number, number, number];
  interface Box { x0: number; y0: number; z0: number; x1: number; y1: number; z1: number; u: number; v: number; w: number; h: number; d: number; part: string }
  interface Face { a: V; b: V; c: V; tu: number; tv: number; tw: number; th: number; part: string }

  function boxes(legacy: boolean): Box[] {
    const arm = slim ? 3 : 4;
    const box = (x0: number, y0: number, z0: number, x1: number, y1: number, z1: number, u: number, v: number, w: number, h: number, d: number, part: string): Box =>
      ({ x0, y0, z0, x1, y1, z1, u, v, w, h, d, part });
    const out = [
      box(-4, 24, -4, 4, 32, 4, 0, 0, 8, 8, 8, "head"),
      box(-4, 12, -2, 4, 24, 2, 16, 16, 8, 12, 4, "body"),
      box(-4 - arm, 12, -2, -4, 24, 2, 40, 16, arm, 12, 4, "rarm"),
      box(4, 12, -2, 4 + arm, 24, 2, legacy ? 40 : 32, legacy ? 16 : 48, arm, 12, 4, "larm"),
      box(-4, 0, -2, 0, 12, 2, 0, 16, 4, 12, 4, "rleg"),
      box(0, 0, -2, 4, 12, 2, legacy ? 0 : 16, legacy ? 16 : 48, 4, 12, 4, "lleg"),
    ];
    const o = 0.5;
    const p = 0.25;
    out.push(box(-4 - o, 24 - o, -4 - o, 4 + o, 32 + o, 4 + o, 32, 0, 8, 8, 8, "head"));
    if (!legacy) {
      out.push(box(-4 - p, 12 - p, -2 - p, 4 + p, 24 + p, 2 + p, 16, 32, 8, 12, 4, "body"));
      out.push(box(-4 - arm - p, 12 - p, -2 - p, -4 + p, 24 + p, 2 + p, 40, 32, arm, 12, 4, "rarm"));
      out.push(box(4 - p, 12 - p, -2 - p, 4 + arm + p, 24 + p, 2 + p, 48, 48, arm, 12, 4, "larm"));
      out.push(box(-4 - p, -p, -2 - p, p, 12 + p, 2 + p, 0, 32, 4, 12, 4, "rleg"));
      out.push(box(-p, -p, -2 - p, 4 + p, 12 + p, 2 + p, 0, 48, 4, 12, 4, "lleg"));
    }
    return out;
  }

  function faces(b: Box): Face[] {
    const { x0, y0, z0, x1, y1, z1, u, v, w, h, d, part } = b;
    return [
      { a: [x0, y1, z1], b: [x1, y1, z1], c: [x0, y0, z1], tu: u + d, tv: v + d, tw: w, th: h, part }, // front
      { a: [x1, y1, z0], b: [x0, y1, z0], c: [x1, y0, z0], tu: u + 2 * d + w, tv: v + d, tw: w, th: h, part }, // back
      { a: [x0, y1, z0], b: [x0, y1, z1], c: [x0, y0, z0], tu: u, tv: v + d, tw: d, th: h, part }, // right side
      { a: [x1, y1, z1], b: [x1, y1, z0], c: [x1, y0, z1], tu: u + d + w, tv: v + d, tw: d, th: h, part }, // left side
      { a: [x0, y1, z0], b: [x1, y1, z0], c: [x0, y1, z1], tu: u + d, tv: v, tw: w, th: d, part }, // top
      { a: [x0, y0, z1], b: [x1, y0, z1], c: [x0, y0, z0], tu: u + d + w, tv: v, tw: w, th: d, part }, // bottom
    ];
  }

  function transform(p: V, part: string): V {
    let [x, y, z] = p;
    // gentle idle swing of arms and legs around their shoulder / hip
    const swing = front ? Math.sin(walk * 0.5) * 0.1 : Math.sin(walk) * 0.35;
    const angle = part === "rarm" || part === "lleg" ? swing : part === "larm" || part === "rleg" ? -swing : 0;
    if (angle !== 0) {
      const pivot = part.endsWith("arm") ? 22 : 12;
      const dy = y - pivot;
      const ny = dy * Math.cos(angle) - z * Math.sin(angle);
      const nz = dy * Math.sin(angle) + z * Math.cos(angle);
      y = ny + pivot;
      z = nz;
    }
    y -= 16; // center of the model
    const cx = x * Math.cos(yaw) + z * Math.sin(yaw);
    const cz = -x * Math.sin(yaw) + z * Math.cos(yaw);
    const cy = y * Math.cos(pitch) - cz * Math.sin(pitch);
    const cz2 = y * Math.sin(pitch) + cz * Math.cos(pitch);
    return [cx, cy, cz2];
  }

  function paint() {
    const g = canvas?.getContext("2d");
    if (!g) return;
    const dpr = window.devicePixelRatio || 1;
    const cw = canvas.clientWidth;
    const ch = canvas.clientHeight;
    if (canvas.width !== Math.round(cw * dpr) || canvas.height !== Math.round(ch * dpr)) {
      canvas.width = Math.round(cw * dpr);
      canvas.height = Math.round(ch * dpr);
    }
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, cw, ch);
    if (!skin) return;
    const s = skin;
    const scale = Math.min(cw / 22, ch / (front ? 35 : 38));
    const ox = cw / 2;
    const oy = ch / 2;
    const drawn: { f: Face; a: V; b: V; c: V; depth: number; light: number }[] = [];
    for (const box of boxes(s.h === 32)) {
      for (const f of faces(box)) {
        const a = transform(f.a, f.part);
        const b = transform(f.b, f.part);
        const c = transform(f.c, f.part);
        const ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2];
        const vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
        const nz = ux * vy - uy * vx;
        const nx = uy * vz - uz * vy;
        const ny = uz * vx - ux * vz;
        const len = Math.hypot(nx, ny, nz);
        if (len === 0 || -nz / len <= 0.0001) continue; // facing away
        const light = Math.min(1, 0.62 + 0.38 * Math.max(0, (-nz * 0.75 + ny * -0.4) / len));
        const depth = (a[2] + b[2] + c[2] + (b[2] + c[2] - a[2])) / 4;
        drawn.push({ f, a, b, c, depth, light });
      }
    }
    drawn.sort((p, q) => p.depth - q.depth);
    for (const { f, a, b, c, light } of drawn) {
      const ax = ox + a[0] * scale, ay = oy - a[1] * scale;
      const bx = ox + b[0] * scale, by = oy - b[1] * scale;
      const cx = ox + c[0] * scale, cy = oy - c[1] * scale;
      const ex = (bx - ax) / f.tw, ey = (by - ay) / f.tw;
      const fx = (cx - ax) / f.th, fy = (cy - ay) / f.th;
      for (let j = 0; j < f.th; j++) {
        for (let i = 0; i < f.tw; i++) {
          const px = f.tu + i;
          const py = f.tv + j;
          if (px >= s.w || py >= s.h) continue;
          const k = (py * s.w + px) * 4;
          const alpha = s.px[k + 3];
          if (alpha < 16) continue;
          const x = ax + ex * i + fx * j;
          const y = ay + ey * i + fy * j;
          g.fillStyle = `rgba(${(s.px[k] * light) | 0},${(s.px[k + 1] * light) | 0},${(s.px[k + 2] * light) | 0},${alpha / 255})`;
          g.beginPath();
          g.moveTo(x, y);
          g.lineTo(x + ex + 0.6, y + ey);
          g.lineTo(x + ex + fx + 0.6, y + ey + fy + 0.6);
          g.lineTo(x + fx, y + fy + 0.6);
          g.closePath();
          g.fill();
        }
      }
    }
  }

  $effect(() => {
    let frame = 0;
    let last = 0;
    const tick = (now: number) => {
      frame = requestAnimationFrame(tick);
      if (now - last < 33) return;
      last = now;
      const calm = document.documentElement.classList.contains("calm");
      if (skin && !calm && canvas?.offsetParent) {
        walk += 0.06;
        if (Date.now() - lastDrag > 2500) {
          if (front) {
            // the short way round
            const away = Math.sin(walk * 0.22) * 0.3 - yaw;
            yaw += Math.atan2(Math.sin(away), Math.cos(away)) * 0.06;
            pitch += (level - pitch) * 0.06;
          } else yaw += 0.006;
        }
        dirty = true;
      }
      if (dirty) {
        dirty = false;
        paint();
      }
    };
    frame = requestAnimationFrame(tick);
    const resize = new ResizeObserver(() => (dirty = true));
    resize.observe(canvas);
    return () => {
      cancelAnimationFrame(frame);
      resize.disconnect();
    };
  });

  function down(e: PointerEvent) {
    drag = { x: e.clientX, y: e.clientY };
    canvas.setPointerCapture(e.pointerId);
  }

  function move(e: PointerEvent) {
    if (!drag) return;
    yaw += (e.clientX - drag.x) * 0.012;
    pitch = Math.max(-0.9, Math.min(0.9, pitch + (e.clientY - drag.y) * 0.008));
    drag = { x: e.clientX, y: e.clientY };
    lastDrag = Date.now();
    dirty = true;
  }

  function up() {
    drag = null;
  }
</script>

<canvas bind:this={canvas} class="viewer" class:front onpointerdown={down} onpointermove={move} onpointerup={up} onpointercancel={up}></canvas>

<style>
  .viewer {
    display: block;
    width: 100%;
    height: 100%;
    min-height: 300px;
    cursor: grab;
    touch-action: none;
  }

  .viewer.front {
    min-height: 0;
  }

  .viewer:active {
    cursor: grabbing;
  }
</style>
