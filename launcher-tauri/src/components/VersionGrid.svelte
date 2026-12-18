<script lang="ts">
  // Version selection as a grid of major versions (26.3, 26.2, 26.1, 1.21 …), three per row, as the Swing launcher's
  // VersionGrid: the card shows the family's pixel-art landscape, the major version large and, when there are several,
  // the sub-versions as chips ("›" opens the ones that do not fit). Clicking the card picks the version last chosen in
  // that family (else the newest), clicking a chip picks that version.
  import { family as defaultFamily, versionArt } from "../lib/versionArt";

  export interface GridVersion {
    id: string;
    version: string;
    tooltip: string;
  }

  const CARD_H = 150;

  let {
    versions,
    selected = null,
    onselect,
    cardHeight = CARD_H,
    gap = 12,
    familyOf = defaultFamily,
  }: {
    versions: GridVersion[];
    selected?: string | null;
    onselect: (id: string) => void;
    cardHeight?: number;
    gap?: number;
    familyOf?: (version: string) => string;
  } = $props();

  let width = $state(0);
  let last = $state<Record<string, string>>({});
  let hover = $state<string | null>(null);
  let moreOpen = $state<string | null>(null);

  let families = $derived.by(() => {
    const m = new Map<string, GridVersion[]>();
    for (const v of versions) {
      const f = familyOf(v.version);
      m.set(f, [...(m.get(f) ?? []), v]);
    }
    return [...m.entries()];
  });

  // the selected version is the one its family's card picks again
  $effect(() => {
    if (!selected) return;
    for (const [f, vs] of families) {
      if (vs.some((v) => v.id === selected) && last[f] !== selected) last = { ...last, [f]: selected };
    }
  });

  let cardW = $derived(Math.max(0, (width - 2 * gap) / 3));
  let bigSize = $derived(44 * Math.min(1, cardHeight / CARD_H + 0.1));

  const measure = document.createElement("canvas").getContext("2d")!;
  function textWidth(s: string): number {
    measure.font = "700 12px Inter, sans-serif";
    return measure.measureText(s).width;
  }

  /** How many chips fit in one row (the rest goes behind "›"). */
  function fitting(vs: GridVersion[]): number {
    let x = 10;
    const moreW = 24;
    for (let i = 0; i < vs.length; i++) {
      const cw = Math.round(textWidth(vs[i].version)) + 16;
      const lastOne = i === vs.length - 1;
      if (x + cw + (lastOne ? 0 : moreW + 6) > cardW - 10) return i;
      x += cw + 6;
    }
    return vs.length;
  }

  function current(f: string, vs: GridVersion[]): GridVersion {
    const id = last[f] ?? vs[0].id;
    return vs.find((v) => v.id === id) ?? vs[0];
  }

  function pick(id: string) {
    moreOpen = null;
    onselect(id);
  }
</script>

<svelte:window onmousedown={(e) => moreOpen && !(e.target as HTMLElement).closest(".more-menu, .more") && (moreOpen = null)} />

<div class="grid" bind:clientWidth={width} style:gap="{gap}px">
  {#each families as [f, vs] (f)}
    {@const sel = vs.some((v) => v.id === selected)}
    {@const fit = vs.length > 1 ? fitting(vs) : 0}
    <div
      class="card"
      class:sel
      style:height="{cardHeight}px"
      style:z-index={moreOpen === f ? 10 : undefined}
      title={current(f, vs).tooltip}
      role="button"
      tabindex="0"
      onmouseenter={() => (hover = f)}
      onmouseleave={() => hover === f && (hover = null)}
      onclick={() => pick(current(f, vs).id)}
      onkeydown={(e) => e.key === "Enter" && pick(current(f, vs).id)}>
      <img class="art" src={versionArt(f)} alt="" />
      <div class="shade" class:lit={hover === f || sel}></div>
      <div class="big" style:font-size="{bigSize}px" class:up={vs.length > 1}>{f}</div>
      {#if vs.length > 1}
        <div class="chips">
          {#each vs.slice(0, fit) as v (v.id)}
            <button
              class="chip"
              class:on={v.id === selected}
              title={v.tooltip}
              onclick={(e) => {
                e.stopPropagation();
                pick(v.id);
              }}>{v.version}</button>
          {/each}
          {#if fit < vs.length}
            <button
              class="chip more"
              class:on={vs.slice(fit).some((v) => v.id === selected)}
              onclick={(e) => {
                e.stopPropagation();
                moreOpen = moreOpen === f ? null : f;
              }}>›</button>
            {#if moreOpen === f}
              <div class="more-menu" role="menu">
                {#each vs.slice(fit) as v (v.id)}
                  <button
                    class="borderless"
                    class:bold={v.id === selected}
                    title={v.tooltip}
                    onclick={(e) => {
                      e.stopPropagation();
                      pick(v.id);
                    }}>{v.version}</button>
                {/each}
              </div>
            {/if}
          {/if}
        </div>
      {/if}
    </div>
  {/each}
</div>

<style>
  .grid {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .card {
    position: relative;
    border-radius: 7px;
    overflow: visible;
    cursor: pointer;
    outline: none;
  }
  .card::after {
    content: "";
    position: absolute;
    inset: 0;
    border-radius: 7px;
    border: 1px solid var(--border);
    pointer-events: none;
  }
  .card:hover::after,
  .card:focus-visible::after {
    border-color: #5a6472;
  }
  .card.sel::after {
    border: 2.5px solid var(--accent);
  }
  .art,
  .shade {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    border-radius: 7px;
  }
  .art {
    object-fit: cover;
    image-rendering: pixelated;
  }
  .shade {
    background: linear-gradient(rgba(8, 10, 14, 0.157), rgba(8, 10, 14, 0.588));
  }
  .shade.lit {
    background: linear-gradient(rgba(8, 10, 14, 0.04), rgba(8, 10, 14, 0.43));
  }
  .big {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    font-weight: 700;
    color: #fff;
    text-shadow: 2px 3px 0 rgba(0, 0, 0, 0.47);
    padding-top: 6px;
  }
  .big.up {
    padding-top: 0;
    padding-bottom: 18px;
  }
  .chips {
    position: absolute;
    left: 10px;
    right: 10px;
    bottom: 8px;
    display: flex;
    gap: 6px;
  }
  .chip {
    height: 22px;
    min-height: 0;
    padding: 0 8px;
    font-size: 12px;
    font-weight: 700;
    color: #fff;
    background: rgba(14, 17, 22, 0.86);
    border: 1px solid rgba(255, 255, 255, 0.157);
    border-radius: 4px;
    white-space: nowrap;
  }
  .chip:hover {
    background: rgba(30, 36, 46, 0.94);
  }
  .chip.on {
    background: var(--accent-pressed);
    border-color: var(--accent-hover);
  }
  .more {
    width: 24px;
    padding: 0;
  }
  .more-menu {
    position: absolute;
    left: 0;
    top: 26px;
    z-index: 5;
    display: flex;
    flex-direction: column;
    min-width: 120px;
    max-height: 240px;
    overflow-y: auto;
    padding: 4px;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: 0 8px 24px rgba(0, 0, 0, 0.45);
  }
  .more-menu button {
    text-align: left;
    font-size: 13px;
    padding: 5px 10px;
    min-height: 0;
  }
  .more-menu .bold {
    font-weight: 700;
  }
</style>
