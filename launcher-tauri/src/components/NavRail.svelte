<script lang="ts" module>
  import type { IconKind } from "../lib/icons";

  export type NavEntry =
    | { kind: "item"; id: string; label: string; icon: IconKind; badge?: number; online?: boolean; dot?: boolean }
    | { kind: "separator" }
    | { kind: "glue" };
</script>

<script lang="ts">
  // Side navigation of the Swing launcher (NavRail.java): logo on top, narrow entries with an icon and the page
  // name below it; the selected entry gets a flat, slightly lighter pill that glides between entries.
  import Icon from "./Icon.svelte";
  import logo from "../../../launcher-app/src/main/resources/lumora/icon-256.png";

  let { entries, selected, onselect }: { entries: NavEntry[]; selected: string; onselect: (id: string) => void } =
    $props();

  let rail: HTMLElement;
  let pill = $state<{ y: number; h: number } | null>(null);
  let glide = $state(false);
  let hover = $state<string | null>(null);

  function place() {
    const el = rail?.querySelector<HTMLElement>(`[data-id="${CSS.escape(selected)}"]`);
    if (el) {
      pill = { y: el.offsetTop, h: el.offsetHeight };
    }
  }

  $effect(() => {
    void selected;
    void entries.length;
    place();
  });

  $effect(() => {
    // first placement without glide, later changes glide (like Motion.Tween.jump / set)
    const id = requestAnimationFrame(() => (glide = true));
    const ro = new ResizeObserver(() => {
      glide = false;
      place();
      requestAnimationFrame(() => (glide = true));
    });
    ro.observe(rail);
    return () => {
      cancelAnimationFrame(id);
      ro.disconnect();
    };
  });
</script>

<nav class="rail" bind:this={rail}>
  <div class="head"><img src={logo} alt="" /></div>
  {#if pill}
    <div class="pill" class:glide style:top="{pill.y}px" style:height="{pill.h}px"></div>
  {/if}
  {#each entries as e, i (e.kind === "item" ? e.id : `${e.kind}-${i}`)}
    {#if e.kind === "separator"}
      <div class="separator"></div>
    {:else if e.kind === "glue"}
      <div class="glue"></div>
    {:else}
      {@const sel = e.id === selected}
      <button
        class="item"
        class:sel
        data-id={e.id}
        title={e.label}
        onclick={() => onselect(e.id)}
        onmouseenter={() => (hover = e.id)}
        onmouseleave={() => (hover = null)}>
        <span class="icon-box">
          <Icon
            kind={e.icon}
            size={22}
            filled
            color={sel ? "var(--accent-hover)" : hover === e.id ? "var(--text)" : "var(--muted)"} />
          {#if e.dot}<span class="dot"></span>{/if}
          {#if e.badge && e.badge > 0}
            <span class="badge" class:online={e.online}>{e.badge > 99 ? "99+" : e.badge}</span>
          {/if}
        </span>
        <span class="label">{e.label}</span>
      </button>
    {/if}
  {/each}
</nav>

<style>
  .rail {
    position: relative;
    width: 92px;
    flex: none;
    display: flex;
    flex-direction: column;
    gap: 4px;
    padding: 16px 8px 14px;
    background: var(--surface);
    border-right: 1px solid var(--border);
    overflow: hidden;
  }

  .head {
    position: relative;
    height: 60px;
    margin-bottom: 8px;
    display: flex;
    justify-content: center;
    flex: none;
  }

  /* soft accent glow behind the logo */
  .head::before {
    content: "";
    position: absolute;
    left: 50%;
    top: 2px;
    width: 104px;
    height: 104px;
    transform: translate(-50%, -50%) translateY(26px);
    border-radius: 50%;
    background: radial-gradient(closest-side, color-mix(in srgb, var(--accent) 27%, transparent), transparent);
    pointer-events: none;
  }

  .head img {
    position: relative;
    width: 52px;
    height: 52px;
    margin-top: 2px;
  }

  .pill {
    position: absolute;
    left: 8px;
    right: 8px;
    border-radius: 12px;
    background: color-mix(in srgb, var(--text) 8%, transparent);
    pointer-events: none;
  }

  .pill.glide {
    transition: top 0.28s cubic-bezier(0.22, 1, 0.36, 1), height 0.28s cubic-bezier(0.22, 1, 0.36, 1);
  }

  /* pixel design: accent tint and an accent bar on the left, like the selected entry of the game's Lumora hub */
  :global(:root.pixel) .pill {
    border-radius: 0;
    background: color-mix(in srgb, var(--accent) 18%, transparent);
  }

  :global(:root.pixel) .pill::before {
    content: "";
    position: absolute;
    left: 0;
    top: 6px;
    bottom: 6px;
    width: 4px;
    background: var(--accent);
  }

  .item {
    position: relative;
    height: 58px;
    min-height: 48px;
    flex: 0 1 58px;
    padding: 0 3px;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 5px;
    border: none;
    border-radius: 12px;
    background: transparent;
    clip-path: none !important;
  }

  .item:hover:not(.sel) {
    background: color-mix(in srgb, var(--text) 4%, transparent);
  }

  .item:active:not(:disabled) {
    background: transparent;
  }

  :global(:root.pixel) .item {
    border-radius: 0;
  }

  .icon-box {
    position: relative;
    display: block;
    width: 22px;
    height: 22px;
  }

  .label {
    max-width: 100%;
    font-size: 10.5px;
    line-height: 1.1;
    color: var(--nav-label);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .item:hover .label,
  .item.sel .label {
    color: var(--text);
  }

  .item.sel .label {
    font-weight: 700;
  }

  .dot {
    position: absolute;
    right: -3px;
    top: -2px;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--fail);
    box-shadow: 0 0 0 2px var(--surface);
  }

  .badge {
    position: absolute;
    left: 16px;
    top: -7px;
    min-width: 16px;
    height: 16px;
    padding: 0 4px;
    border-radius: 8px;
    font-size: 9.5px;
    font-weight: 700;
    line-height: 16px;
    text-align: center;
    background: var(--accent);
    color: var(--on-accent);
  }

  .badge.online {
    background: var(--ok);
    color: #0d1424;
  }

  :global(:root.pixel) .badge {
    border-radius: 0;
  }

  .separator {
    flex: none;
    height: 13px;
    margin: 2px 8px;
    background: linear-gradient(var(--border), var(--border)) center / 100% 1px no-repeat;
  }

  .glue {
    flex: 1 1 auto;
  }
</style>
