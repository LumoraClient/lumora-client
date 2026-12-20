<script lang="ts" module>
  import type { IconKind } from "../lib/icons";

  export type MenuEntry = { icon: IconKind; text: string; action: () => void; danger?: boolean } | "separator";
</script>

<script lang="ts">
  // Popup menu as the Swing launcher's JPopupMenu (surface background, icon + text per item, accent-tinted hover):
  // opens at a point (right click) or below an element, kept inside the window; closes on choice, outside click,
  // Escape or resize.
  import { onMount } from "svelte";
  import Icon from "./Icon.svelte";

  let { x, y, entries, onclose }: { x: number; y: number; entries: MenuEntry[]; onclose: () => void } = $props();

  let menu = $state<HTMLDivElement>();
  let pos = $state({ left: 0, top: 0 });

  onMount(() => {
    const r = menu!.getBoundingClientRect();
    pos = {
      left: Math.max(4, Math.min(x, window.innerWidth - r.width - 4)),
      top: Math.max(4, y + r.height > window.innerHeight - 4 ? y - r.height : y),
    };
  });

  function outside(e: MouseEvent) {
    if (menu && !menu.contains(e.target as Node)) onclose();
  }
</script>

<svelte:window onmousedown={outside} onkeydown={(e) => e.key === "Escape" && onclose()} onresize={onclose} onblur={onclose} />

<div class="menu stepped" role="menu" bind:this={menu} style:left="{pos.left}px" style:top="{pos.top}px">
  {#each entries as e, i (i)}
    {#if e === "separator"}
      <div class="sep"></div>
    {:else}
      <button
        class="item"
        class:danger={e.danger}
        role="menuitem"
        onclick={() => {
          onclose();
          e.action();
        }}>
        <Icon kind={e.icon} size={15} />
        <span>{e.text}</span>
      </button>
    {/if}
  {/each}
</div>

<style>
  .menu {
    position: fixed;
    z-index: 60;
    min-width: 200px;
    padding: 4px;
    display: flex;
    flex-direction: column;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--arc);
    box-shadow: 0 10px 30px rgba(0, 0, 0, 0.45);
  }
  .item {
    display: flex;
    align-items: center;
    gap: 9px;
    min-height: 0;
    padding: 7px 12px;
    text-align: left;
    font-size: 13px;
    background: transparent;
    border: none;
    border-radius: calc(var(--arc) * 0.6);
  }
  .item:hover:not(:disabled) {
    background: color-mix(in srgb, var(--accent) 35%, transparent);
  }
  .item.danger {
    color: var(--fail);
  }
  .sep {
    height: 1px;
    margin: 4px 6px;
    background: var(--border);
  }
</style>
