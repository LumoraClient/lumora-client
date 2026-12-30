<script lang="ts">
  // Instance choice of the start page (arrow next to the play button and the play bar), as the Swing launcher's
  // InstancePicker: search, the selected instance on top, then the player's instances and the Lumora versions on the
  // list (last played first), then one group per origin ("Importiert aus CurseForge"). A click selects; on hover a row
  // shows "open" (gear) and "play". Below: "Instanz erstellen" and "Dateien prüfen und spielen".
  import { onMount, tick } from "svelte";
  import type { InstanceInfo } from "../lib/api";
  import { t } from "../lib/i18n";
  import { importGroup, lumoraSuffix } from "../lib/instanceUi";
  import { play } from "../lib/play.svelte";
  import Icon from "./Icon.svelte";
  import InstanceIcon from "./InstanceIcon.svelte";

  const WIDTH = 400;

  let {
    anchor,
    above = false,
    onclose,
    onselect,
    onplay,
    onopen,
    oncreate,
    onrepair,
  }: {
    anchor: HTMLElement;
    above?: boolean;
    onclose: () => void;
    onselect: (i: InstanceInfo) => void;
    onplay: (i: InstanceInfo) => void;
    onopen: (i: InstanceInfo) => void;
    oncreate: () => void;
    onrepair: () => void;
  } = $props();

  let query = $state("");
  let search = $state<HTMLInputElement>();
  let popup = $state<HTMLDivElement>();

  let rect = $derived(anchor.getBoundingClientRect());
  let left = $derived(Math.max(8, rect.right - WIDTH));
  let vertical = $derived(above ? `bottom: ${window.innerHeight - rect.top + 6}px` : `top: ${rect.bottom + 6}px`);

  type Row = { kind: "row"; i: InstanceInfo; selected: boolean } | { kind: "sep" } | { kind: "group"; title: string; count: number };

  let rows = $derived.by((): Row[] => {
    const q = query.trim().toLowerCase();
    const selectedKey = play.instanceId;
    const all = play.instances
      .filter((i) => !q || i.name.toLowerCase().includes(q) || i.minecraftVersion.includes(q) || i.kindLabel.toLowerCase().includes(q))
      .sort((a, b) => b.lastPlayed - a.lastPlayed);
    const out: Row[] = [];
    const top = all.find((i) => i.key === selectedKey);
    const rest = all.filter((i) => i !== top);
    const plain: InstanceInfo[] = [];
    const groups = new Map<string, InstanceInfo[]>();
    for (const i of rest) {
      const g = importGroup(i);
      if (g == null) plain.push(i);
      else groups.set(g, [...(groups.get(g) ?? []), i]);
    }
    if (top) out.push({ kind: "row", i: top, selected: true });
    if (top && (plain.length > 0 || groups.size > 0)) out.push({ kind: "sep" });
    for (const i of plain) out.push({ kind: "row", i, selected: false });
    for (const [g, list] of groups) {
      out.push({ kind: "group", title: t("picker.imported", g).toUpperCase(), count: list.length });
      for (const i of list) out.push({ kind: "row", i, selected: false });
    }
    return out;
  });

  let any = $derived(rows.some((r) => r.kind === "row"));

  function outside(e: MouseEvent) {
    if (popup && !popup.contains(e.target as Node) && !anchor.contains(e.target as Node)) onclose();
  }

  function key(e: KeyboardEvent) {
    if (e.key === "Escape") onclose();
  }

  onMount(async () => {
    play.refresh();
    await tick();
    // type to search right away, but only in the active window
    if (document.hasFocus()) search?.focus();
  });
</script>

<svelte:window onmousedown={outside} onkeydown={key} onresize={onclose} />

<div class="popup" bind:this={popup} style="left: {left}px; {vertical}; width: {WIDTH}px" role="dialog">
  <label class="search stepped">
    <Icon kind="search" size={16} color="var(--muted)" />
    <input bind:this={search} bind:value={query} placeholder={t("picker.search")} spellcheck="false" />
    {#if query}
      <button class="clear borderless" aria-label="×" onclick={() => (query = "")}><Icon kind="x" size={13} /></button>
    {/if}
  </label>

  <div class="rows">
    {#each rows as r, n (r.kind === "row" ? r.i.key : `${r.kind}-${n}`)}
      {#if r.kind === "sep"}
        <div class="sep"></div>
      {:else if r.kind === "group"}
        <div class="group"><b>{r.title}</b><span>{r.count}</span></div>
      {:else}
        <div
          class="row stepped"
          class:selected={r.selected}
          role="button"
          tabindex="0"
          onclick={() => onselect(r.i)}
          onkeydown={(e) => e.key === "Enter" && onselect(r.i)}>
          <span class="icon"><InstanceIcon instance={r.i} size={32} /></span>
          <span class="text">
            <span class="name">{r.i.name}</span>
            <span class="line">{r.i.minecraftVersion} - {r.i.kindLabel}{lumoraSuffix(r.i)}</span>
          </span>
          <span class="actions">
            <button
              class="gear stepped"
              title={t("picker.open")}
              onclick={(e) => {
                e.stopPropagation();
                onopen(r.i);
              }}><Icon kind="gear" size={15} /></button>
            <button
              class="go stepped"
              title={t("instances.play_tip", r.i.name)}
              onclick={(e) => {
                e.stopPropagation();
                onplay(r.i);
              }}><Icon kind="play" size={14} /></button>
          </span>
        </div>
      {/if}
    {/each}
    {#if !any}
      <div class="none">{query.trim() ? t("instances.no_match", query.trim()) : t("picker.empty")}</div>
    {/if}
  </div>

  <div class="south">
    <button class="primary create" onclick={oncreate}><Icon kind="plus" size={15} />{t("instances.create")}</button>
    <button class="repair" title={t("versions.repair")} aria-label={t("versions.repair")} onclick={onrepair}>
      <Icon kind="check" size={15} />
    </button>
  </div>
</div>

<style>
  .popup {
    position: fixed;
    z-index: 50;
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 10px;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.45);
    animation: pop 0.12s ease-out;
  }

  /* reduced motion pauses animations; paused at its start this one would stay invisible */
  :global(:root.calm) .popup {
    animation: none;
  }
  @keyframes pop {
    from {
      opacity: 0;
      transform: translateY(4px);
    }
  }
  .search {
    display: flex;
    align-items: center;
    gap: 8px;
    height: 34px;
    padding: 0 8px 0 10px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: var(--arc);
  }
  .search:focus-within {
    border-color: color-mix(in srgb, var(--accent) 63%, transparent);
  }
  .search input {
    flex: 1;
    min-width: 0;
    border: none;
    background: none;
    padding: 0;
    min-height: 0;
  }
  .clear {
    padding: 2px;
    min-height: 0;
    color: var(--muted);
  }
  .rows {
    height: 380px;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
  }
  .sep {
    flex: none;
    height: 13px;
    position: relative;
  }
  .sep::after {
    content: "";
    position: absolute;
    left: 24px;
    right: 24px;
    top: 6px;
    height: 1px;
    background: var(--border);
  }
  .group {
    display: flex;
    gap: 8px;
    padding: 10px 8px 4px;
    font-size: 11.5px;
    color: var(--muted);
  }
  .row {
    flex: none;
    height: 48px;
    margin: 2px 0;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 0 10px;
    border-radius: calc(var(--arc) * 0.8);
    cursor: pointer;
    outline: none;
  }
  .row.selected {
    background: color-mix(in srgb, var(--surface-2) 59%, transparent);
  }
  .row:hover,
  .row:focus-visible {
    background: var(--surface-2);
  }
  .icon {
    display: flex;
  }
  .text {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .name,
  .line {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .name {
    font-size: 14px;
    font-weight: 700;
    color: var(--text);
  }
  .row.selected .name {
    color: var(--accent-text);
  }
  .line {
    font-size: 12.5px;
    color: var(--muted);
  }
  .actions {
    display: none;
    gap: 8px;
  }
  .row:hover .actions {
    display: flex;
  }
  .actions button {
    width: 30px;
    height: 30px;
    min-height: 0;
    padding: 0;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    border-radius: calc(var(--arc) * 0.6);
  }
  .gear {
    color: var(--text);
    background: color-mix(in srgb, var(--text) 8%, transparent);
    border: 1px solid var(--border);
  }
  .gear:hover {
    background: color-mix(in srgb, var(--text) 16%, transparent);
  }
  .go {
    color: #fff;
    background: var(--accent);
    border: none;
  }
  .go:hover {
    background: var(--accent-hover);
  }
  .none {
    padding: 10px 8px;
    font-size: 13px;
    color: var(--muted);
  }
  .south {
    display: flex;
    gap: 8px;
  }
  .create {
    flex: 1;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
  }
  .repair {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    padding: 0 12px;
  }
</style>
