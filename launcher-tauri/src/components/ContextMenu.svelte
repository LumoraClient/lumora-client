<script lang="ts" module>
  import type { IconKind } from "../lib/icons";

  export type MenuEntry =
    | {
        icon?: IconKind;
        text: string;
        action?: () => void;
        danger?: boolean;
        disabled?: boolean;
        /** Radio or check entry: a tick when true, room for it when false. */
        checked?: boolean;
        /** Colour of a round mark before the text; the tick goes to the end then. */
        dot?: string;
        /** Small line below the text. */
        hint?: string;
        /** Opens beside the entry instead of an action. */
        children?: MenuEntry[];
      }
    | "separator";
</script>

<script lang="ts">
  // Popup menu as the Swing launcher's JPopupMenu (surface background, icon + text per item, accent-tinted hover):
  // opens at a point (right click) or below an element, kept inside the window; closes on choice, outside click,
  // Escape or resize. An entry with children opens a second menu beside it (JMenu).
  import { onMount } from "svelte";
  import Icon from "./Icon.svelte";

  let {
    x,
    y,
    flip = y,
    entries,
    onclose,
  }: {
    x: number;
    y: number;
    /** Bottom of the menu when there is no room below `y`: the upper edge of the button it belongs to. */
    flip?: number;
    entries: MenuEntry[];
    onclose: () => void;
  } = $props();

  let root: HTMLDivElement;
  let menu = $state<HTMLDivElement>();
  let pos = $state({ left: 0, top: 0 });
  let sub = $state.raw<{ index: number; item: DOMRect; entries: MenuEntry[] } | null>(null);

  onMount(() => {
    const r = menu!.getBoundingClientRect();
    pos = {
      left: Math.max(4, Math.min(x, window.innerWidth - r.width - 4)),
      top: Math.max(4, y + r.height > window.innerHeight - 4 ? flip - r.height : y),
    };
  });

  /** Puts the second menu beside its entry: to the right, or to the left at the window's edge. */
  function beside(el: HTMLElement, item: DOMRect) {
    const place = (i: DOMRect) => {
      const r = el.getBoundingClientRect();
      const left = i.right + 2 + r.width > window.innerWidth - 4 ? i.left - 2 - r.width : i.right + 2;
      el.style.left = `${Math.max(4, left)}px`;
      el.style.top = `${Math.max(4, Math.min(i.top - 5, window.innerHeight - r.height - 4))}px`;
    };
    place(item);
    return { update: place };
  }

  function outside(e: MouseEvent) {
    if (!root.contains(e.target as Node)) onclose();
  }

  function open(e: Exclude<MenuEntry, "separator">, index: number, el: HTMLElement) {
    if (sub?.index === index) return;
    sub = e.children && !e.disabled ? { index, item: el.getBoundingClientRect(), entries: e.children } : null;
  }
</script>

<svelte:window onmousedown={outside} onkeydown={(e) => e.key === "Escape" && onclose()} onresize={onclose} onblur={onclose} />

{#snippet items(list: MenuEntry[], top: boolean)}
  {#each list as e, i (i)}
    {#if e === "separator"}
      <div class="sep"></div>
    {:else}
      <button
        class="item"
        class:danger={e.danger}
        class:open={top && sub?.index === i}
        role={e.checked === undefined ? "menuitem" : "menuitemcheckbox"}
        aria-checked={e.checked}
        aria-haspopup={e.children ? "menu" : undefined}
        disabled={e.disabled}
        onmouseenter={(ev) => top && open(e, i, ev.currentTarget)}
        onclick={(ev) => {
          if (e.children) {
            open(e, i, ev.currentTarget);
            return;
          }
          onclose();
          e.action?.();
        }}>
        {#if e.dot}
          <span class="dot" style:background={e.dot}></span>
        {:else if e.checked !== undefined}
          <span class="tick">{#if e.checked}<Icon kind="check" size={15} />{/if}</span>
        {:else if e.icon}
          <Icon kind={e.icon} size={15} />
        {/if}
        <span class="text">{e.text}{#if e.hint}<span class="small">{e.hint}</span>{/if}</span>
        {#if e.dot && e.checked}<Icon kind="check" size={15} color="var(--muted)" />{/if}
        {#if e.children}<span class="arrow"><Icon kind="chevron_down" size={13} /></span>{/if}
      </button>
    {/if}
  {/each}
{/snippet}

<div class="root" bind:this={root}>
  <div class="menu stepped" role="menu" bind:this={menu} style:left="{pos.left}px" style:top="{pos.top}px">
    {@render items(entries, true)}
  </div>
  {#if sub}
    <div class="menu stepped" role="menu" use:beside={sub.item}>
      {@render items(sub.entries, false)}
    </div>
  {/if}
</div>

<style>
  .root {
    display: contents;
  }
  .menu {
    position: fixed;
    z-index: 60;
    min-width: 200px;
    max-height: calc(100vh - 8px);
    overflow-y: auto;
    padding: 4px;
    display: flex;
    flex-direction: column;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--arc);
    box-shadow: 0 10px 30px rgba(0, 0, 0, 0.45);
  }
  .item {
    flex: none;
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
  .item:hover:not(:disabled),
  .item.open {
    background: color-mix(in srgb, var(--accent) 35%, transparent);
  }
  .item.danger {
    color: var(--fail);
  }
  .text {
    flex: 1;
  }
  .small {
    display: block;
    margin-top: 1px;
    font-size: 11.5px;
    color: var(--muted);
  }
  .dot {
    flex: none;
    width: 10px;
    height: 10px;
    margin-right: 2px;
    border-radius: 50%;
  }
  .tick {
    width: 15px;
    height: 15px;
    display: grid;
    place-items: center;
  }
  .arrow {
    display: grid;
    transform: rotate(-90deg);
    color: var(--muted);
  }
  .sep {
    flex: none;
    height: 1px;
    margin: 4px 6px;
    background: var(--border);
  }
</style>
