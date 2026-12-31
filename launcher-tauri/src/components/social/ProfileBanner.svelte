<script lang="ts">
  // The head of a profile or group: its colour with small stars, and over it the pattern the player chose. The patterns
  // are the ones of the game (Banners.java).
  let { color, banner = "plain", height = 110 }: { color: string; banner?: string; height?: number } = $props();

  const W = 308;
  const WAVE = [2, 3, 4, 5, 5, 4, 3, 2];
  const mod = (a: number, b: number) => ((a % b) + b) % b;

  /** The same ones each time for one seed. */
  function dots(seed: number, count: number): { x: number; y: number }[] {
    return Array.from({ length: count }, () => {
      seed = (Math.imul(seed, 1103515245) + 12345) | 0;
      return { x: mod(seed >> 8, W), y: mod(seed >> 3, height) };
    });
  }

  function waves(): { light: string; dark: string } {
    const step = 14;
    let [light, dark] = ["", ""];
    for (let i = 0; i * step < W; i++) {
      const up = (WAVE[i % 8] * height) / 8;
      dark += `M${i * step} ${height - up}h${step}v${up}h-${step}z`;
      light += `M${i * step} 0h${step}v${(WAVE[(i + 3) % 8] * height) / 14}h-${step}z`;
    }
    return { light, dark };
  }

  function blocks(): { light: string; dark: string } {
    const size = Math.max(8, height / 4);
    let [light, dark] = ["", ""];
    for (let i = 0; i * size < W; i++) {
      for (let j = 0; j * size < height; j++) {
        const kind = (i * 7 + j * 5 + i * j) % 4;
        const at = `M${i * size} ${j * size}h${size}v${size}h-${size}z`;
        if (kind === 0) light += at;
        else if (kind === 1) dark += at;
      }
    }
    return { light, dark };
  }

  const pattern = $derived(banner === "waves" ? waves() : banner === "blocks" ? blocks() : null);
</script>

<div class="look {banner}" style:--c={color} style:height="{height}px">
  <svg width="100%" {height} viewBox="0 0 {W} {height}" preserveAspectRatio="xMidYMid slice" aria-hidden="true">
    {#if pattern}
      <path d={pattern.light} fill="#fff" fill-opacity="0.16" />
      <path d={pattern.dark} fill="#000" fill-opacity="0.22" />
    {/if}
    {#each dots(parseInt(color.slice(1), 16), 26) as p, i (i)}
      <circle cx={p.x + 1} cy={p.y + 1} r="1" fill="#fff" fill-opacity="0.24" />
    {/each}
    {#if banner === "stars"}
      {#each dots(7, 24) as p, i (i)}
        <circle cx={p.x} cy={p.y} r={i % 3 ? 1.3 : 2.2} fill="#fff" fill-opacity={i % 3 ? 0.6 : 0.9} />
      {/each}
    {/if}
  </svg>
</div>

<style>
  .look {
    --base: linear-gradient(
      160deg,
      color-mix(in srgb, var(--c) 78%, transparent),
      color-mix(in srgb, color-mix(in srgb, var(--c) 49%, #000) 90%, transparent)
    );
    background: var(--base);
  }
  .look.gradient {
    background: linear-gradient(90deg, transparent, rgba(0, 0, 0, 0.55)), var(--base);
  }
  .look.stripes {
    background: repeating-linear-gradient(135deg, rgba(255, 255, 255, 0.16) 0 14px, transparent 14px 28px), var(--base);
  }
  svg {
    display: block;
  }
</style>
