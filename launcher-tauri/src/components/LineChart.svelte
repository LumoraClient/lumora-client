<script lang="ts">
  // Small line chart as the Swing launcher's LineChart: grid with 4 steps and y labels, legend above, every series as a
  // line with points and a soft fill, first and last x label; the hovered point shows all values in a bubble.
  import { language } from "../lib/i18n";

  let {
    labels,
    series,
    unit,
    height = 220,
  }: { labels: string[]; series: { name: string; color: string; values: number[] }[]; unit: string; height?: number } = $props();

  let width = $state(600);
  let hover = $state(-1);
  const left = 46;
  const right = 14;
  const top = 26;
  const bottom = 26;
  const fmt = (v: number) => v.toLocaleString(language.replace("_", "-"), { maximumFractionDigits: 0 });

  function niceCeil(v: number): number {
    const mag = Math.pow(10, Math.floor(Math.log10(v)));
    for (const m of [1, 2, 2.5, 5, 10]) if (m * mag >= v) return m * mag;
    return 10 * mag;
  }

  const w = $derived(Math.max(10, width - left - right));
  const h = $derived(height - top - bottom);
  const n = $derived(labels.length);
  const max = $derived(niceCeil(Math.max(1, ...series.flatMap((s) => s.values)) * 1.1));
  const step = $derived(n > 1 ? w / (n - 1) : 0);
  const x = (i: number) => left + (n > 1 ? step * i : w / 2);
  const y = (v: number) => top + h - h * (v / max);

  function points(values: number[]): [number, number][] {
    return values.slice(0, n).map((v, i) => [x(i), y(v)]);
  }

  function move(e: MouseEvent) {
    if (n === 0) return;
    const r = (e.currentTarget as SVGElement).getBoundingClientRect();
    const i = n > 1 ? Math.round((e.clientX - r.left - left) / step) : 0;
    hover = Math.max(0, Math.min(n - 1, i));
  }

  const bubble = $derived.by(() => {
    if (hover < 0 || hover >= n) return null;
    const text = [labels[hover], ...series.filter((s) => hover < s.values.length).map((s) => `${s.name}: ${fmt(s.values[hover])}`)].join("   ");
    const tw = text.length * 6.2 + 16;
    return { x: x(hover), text, tw, bx: Math.max(left, Math.min(left + w - tw, x(hover) - tw / 2)) };
  });
</script>

<div class="chart" bind:clientWidth={width}>
  <svg {width} {height} role="img" aria-label={unit} onmousemove={move} onmouseleave={() => (hover = -1)}>
    {#each [0, 1, 2, 3, 4] as i (i)}
      {@const gy = top + h - Math.round((h * i) / 4)}
      <line class="grid" x1={left} x2={left + w} y1={gy} y2={gy} />
      <text class="muted-text" x={left - 8} y={gy + 4} text-anchor="end">{fmt((max * i) / 4)}</text>
    {/each}
    <text class="muted-text" x="4" y={top - 10}>{unit}</text>
    {#each series as s, si (s.name)}
      {@const lx = left + series.slice(0, si).reduce((a, p) => a + 25 + p.name.length * 6.2, 0)}
      <rect x={lx} y={top - 19} width="10" height="10" rx="4" fill={s.color} />
      <text class="text" x={lx + 15} y={top - 10}>{s.name}</text>
    {/each}
    {#if n > 0}
      {#each series as s (s.name)}
        {@const pts = points(s.values)}
        {#if pts.length > 1}
          <path d={`M${pts.map((p) => p.join(",")).join("L")}L${pts[pts.length - 1][0]},${top + h}L${pts[0][0]},${top + h}Z`} fill={s.color} fill-opacity="0.11" />
        {/if}
        <polyline points={pts.map((p) => p.join(",")).join(" ")} fill="none" stroke={s.color} stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" />
        {#each pts as p, i (i)}<circle cx={p[0]} cy={p[1]} r="3.5" fill={s.color} />{/each}
      {/each}
      <text class="muted-text" x={left} y={top + h + 18}>{labels[0]}</text>
      {#if n > 1}<text class="muted-text" x={left + w} y={top + h + 18} text-anchor="end">{labels[n - 1]}</text>{/if}
      {#if bubble}
        <line class="hover" x1={bubble.x} x2={bubble.x} y1={top} y2={top + h} />
        <rect class="bubble" x={bubble.bx} y={top + 4} width={bubble.tw} height="22" rx="10" />
        <text class="text" x={bubble.bx + 8} y={top + 19}>{bubble.text}</text>
      {/if}
    {/if}
  </svg>
</div>

<style>
  .chart {
    width: 100%;
  }

  svg {
    display: block;
    font-size: 11px;
  }

  .grid {
    stroke: color-mix(in srgb, var(--border) 63%, transparent);
  }

  .muted-text {
    fill: var(--muted);
  }

  .text {
    fill: var(--text);
  }

  .hover {
    stroke: color-mix(in srgb, var(--text) 27%, transparent);
  }

  .bubble {
    fill: var(--surface-2);
  }
</style>
