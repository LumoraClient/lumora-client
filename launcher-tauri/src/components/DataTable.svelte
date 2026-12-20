<script lang="ts" module>
  import type { MenuEntry } from "./ContextMenu.svelte";

  /** A cell: main text, optionally muted and with a small muted line above it (DataTable.twoLine). */
  export type Cell = { main: string; small?: string | null; muted?: boolean };
  export type Row = { key: string; cells: Cell[]; menu?: MenuEntry[] };
</script>

<script lang="ts">
  // Minimal table in a rounded frame as the Swing launcher's DataTable: a tinted header row, then rows split by thin
  // lines; the columns share the width by fixed weights so all rows line up. Each row can end with a "⋮" menu.
  import { t } from "../lib/i18n";
  import ContextMenu from "./ContextMenu.svelte";
  import Icon from "./Icon.svelte";

  let { columns, rows, empty }: { columns: { label: string; weight: number }[]; rows: Row[]; empty: string } = $props();

  let menu = $state<{ x: number; y: number; entries: MenuEntry[] } | null>(null);
  const grid = $derived(columns.map((c) => `minmax(0, ${c.weight}fr)`).join(" ") + " 40px");

  /** The menu goes to the document body, so a scrolling or animated page around the table cannot clip it. */
  function portal(node: HTMLElement) {
    document.body.appendChild(node);
    return { destroy: () => node.remove() };
  }

  function open(e: MouseEvent, entries: MenuEntry[]) {
    const r = (e.currentTarget as HTMLElement).getBoundingClientRect();
    menu = { x: r.right - 200, y: r.bottom, entries };
  }
</script>

<div class="table stepped">
  <div class="line head" style:grid-template-columns={grid}>
    {#each columns as c (c.label)}<span class="cell">{c.label}</span>{/each}
    <span></span>
  </div>
  {#if rows.length === 0}
    <div class="empty muted">{empty}</div>
  {/if}
  {#each rows as r (r.key)}
    <div class="line" style:grid-template-columns={grid}>
      {#each r.cells as c, i (i)}
        <span class="cell" title={c.main}>
          {#if c.small}<span class="small muted">{c.small}</span>{/if}
          <span class="main" class:muted={c.muted}>{c.main}</span>
        </span>
      {/each}
      <span class="end">
        {#if r.menu?.length}
          <button class="more" title={t("table.actions")} aria-label={t("table.actions")} onclick={(e) => open(e, r.menu!)}>
            <Icon kind="more" size={16} />
          </button>
        {/if}
      </span>
    </div>
  {/each}
</div>

{#if menu}
  <div use:portal><ContextMenu x={menu.x} y={menu.y} entries={menu.entries} onclose={() => (menu = null)} /></div>
{/if}

<style>
  .table {
    overflow: hidden;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: calc(var(--arc) * 0.83);
  }

  .line {
    display: grid;
    align-items: center;
    column-gap: 12px;
    padding: 10px 10px 10px 20px;
    border-top: 1px solid var(--border);
    font-size: 13.5px;
  }

  .line.head {
    padding-top: 12px;
    padding-bottom: 12px;
    border-top: none;
    font-size: 13px;
    font-weight: 700;
    background: color-mix(in srgb, var(--surface-2) 55%, var(--surface));
  }

  .cell {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
  }

  .cell > span {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .small {
    font-size: 11.5px;
  }

  .empty {
    padding: 14px 20px;
    border-top: 1px solid var(--border);
    font-size: 13px;
  }

  .end {
    display: grid;
    place-items: center;
  }

  .more {
    min-height: 0;
    width: 30px;
    height: 30px;
    padding: 0;
    display: grid;
    place-items: center;
    background: transparent;
    border: none;
  }

  .more:hover:not(:disabled) {
    background: color-mix(in srgb, var(--text) 8%, transparent);
  }
</style>
