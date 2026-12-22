<script lang="ts">
  // Server page (ServersPage.java): well-known public servers and the player's own, ranked by the players online right
  // now. Everything live comes from the servers themselves; the curve and the weekly trend are this launcher's own
  // measurements, the ratings the player's own.
  import { onMount } from "svelte";
  import { language, t, te, tn } from "../lib/i18n";
  import { play } from "../lib/play.svelte";
  import { REFRESH_MS, servers, type Server } from "../lib/servers.svelte";
  import ContextMenu, { type MenuEntry } from "../components/ContextMenu.svelte";
  import Icon from "../components/Icon.svelte";
  import InputDialog from "../components/InputDialog.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";

  let { onjoin }: { onjoin: (address: string) => void } = $props();

  const MODE_COLORS = ["#3b82f6", "#ec4899", "#f5b342", "#3dd68c", "#22c3a6", "#a78bfa", "#f2555a", "#fbbf24"];
  const SPARK_W = 104;
  const SPARK_H = 24;

  let search = $state("");
  let mode = $state("");
  let lang = $state("");
  let adding = $state(false);
  let menu = $state<{ x: number; y: number; address: string } | null>(null);
  let message = $state<{ title: string; text: string } | null>(null);
  let hover = $state<{ address: string; stars: number } | null>(null);

  onMount(() => {
    servers.show().catch((e) => fail(t("nav.servers"), e));
    const timer = setInterval(() => servers.refresh(), REFRESH_MS);
    return () => clearInterval(timer);
  });

  function fail(title: string, e: unknown) {
    message = { title, text: te(e) };
  }

  const sorted = (values: string[]) => [...new Set(values)].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: "base" }));
  const modes = $derived(sorted(servers.list.flatMap((s) => s.modes)));
  const languages = $derived(sorted(servers.list.flatMap((s) => s.languages)));

  /** Most players first, then servers without an answer yet, then the ones that are offline. */
  function order(s: Server): number {
    const l = servers.live(s.address);
    return l === undefined ? 1 : l === "offline" ? 2 : -Math.max(0, l.status.online);
  }

  const rows = $derived.by(() => {
    const q = search.trim().toLowerCase();
    return servers.list
      .filter((s) => !q || s.name.toLowerCase().includes(q) || s.address.toLowerCase().includes(q))
      .filter((s) => !mode || s.modes.includes(mode))
      .filter((s) => !lang || s.languages.includes(lang))
      .sort((a, b) => order(a) - order(b) || a.name.toLowerCase().localeCompare(b.name.toLowerCase()));
  });

  /** Colour of a mode (String.hashCode as in the Swing launcher, so every mode keeps its colour). */
  function modeColor(m: string): string {
    let h = 0;
    for (const c of m.toLowerCase()) h = (Math.imul(31, h) + c.charCodeAt(0)) | 0;
    const n = MODE_COLORS.length;
    return MODE_COLORS[((h % n) + n) % n];
  }

  /** Line through the measured hours (gaps skipped); null with fewer than two. */
  function curve(day: (number | null)[]): string | null {
    const points = day.flatMap((v, i) => (v === null ? [] : [[i, v]]));
    if (points.length < 2) return null;
    const values = points.map((p) => p[1]);
    const min = Math.min(...values);
    const range = Math.max(1, Math.max(...values) - min);
    return points.map(([i, v]) => `${((i / (day.length - 1)) * SPARK_W).toFixed(1)},${(SPARK_H - ((v - min) / range) * SPARK_H).toFixed(1)}`).join(" ");
  }

  function joinTip(s: Server): string {
    const l = servers.live(s.address);
    const lines = [t("servers.join_with", play.selected?.name ?? "")];
    if (l && l !== "offline") {
      if (l.status.version) lines.push(t("servers.reports", l.status.version));
      lines.push(`Ping ${l.status.pingMs} ms`);
    }
    return lines.join("\n");
  }

  /** Menu of an own server (the address as a parameter: the menu is gone when the action runs). */
  function entries(address: string): MenuEntry[] {
    return [{ icon: "trash", text: t("servers.remove"), action: () => servers.remove(address).catch((e) => fail(t("servers.remove"), e)) }];
  }

  async function add(address: string | null) {
    adding = false;
    if (!address?.trim()) return;
    try {
      await servers.add(address);
    } catch (e) {
      fail(t("servers.add.invalid"), e);
    }
  }
</script>

{#snippet star(on: boolean, hot: boolean)}
  <svg width="13" height="13" viewBox="-6.5 -6.5 13 13" class:on class:hot aria-hidden="true">
    <path d="M0 -6.5L1.72 -2.37L6.18 -2.01L2.78 .9L3.82 5.26L0 2.92L-3.82 5.26L-2.78 .9L-6.18 -2.01L-1.72 -2.37Z" />
  </svg>
{/snippet}

<div class="page">
  <div>
    <div class="page-title">{t("nav.servers")}</div>
    <div class="page-subtitle">{t("servers.subtitle")}</div>
  </div>

  <div class="bar">
    <label class="search">
      <Icon kind="search" size={16} color="var(--muted)" />
      <input placeholder={t("servers.search")} aria-label={t("servers.search")} bind:value={search} spellcheck="false" />
    </label>
    <select class="mode" aria-label={t("servers.all_modes")} bind:value={mode}>
      <option value="">{t("servers.all_modes")}</option>
      {#each modes as m (m)}<option>{m}</option>{/each}
    </select>
    <select class="lang-choice" aria-label={t("servers.all_languages")} bind:value={lang}>
      <option value="">{t("servers.all_languages")}</option>
      {#each languages as l (l)}<option>{l}</option>{/each}
    </select>
    <span class="updated muted">{servers.updated}</span>
    <button class="with-icon" onclick={() => (adding = true)}><Icon kind="plus" size={16} />{t("servers.add_own")}</button>
    <button class="with-icon" title={t("servers.refresh_now")} aria-label={t("servers.refresh_now")} disabled={servers.refreshing} onclick={() => servers.refresh()}>
      <Icon kind="refresh" size={16} />
    </button>
  </div>

  <div class="card table" role="table" aria-label={t("nav.servers")}>
    <div class="row head" role="row">
      <span class="rank" role="columnheader">#</span>
      <span class="server" role="columnheader">{t("servers.col.server")}</span>
      <span class="modes" role="columnheader">{t("servers.col.modes")}</span>
      <span role="columnheader">{t("servers.col.rating")}</span>
      <span role="columnheader">{t("servers.col.lang")}</span>
      <span class="day" role="columnheader">{t("servers.col.day")}</span>
      <span class="online" role="columnheader">{t("servers.col.online")}</span>
      <span class="week" role="columnheader">{t("servers.col.week")}</span>
    </div>
    <div class="list" role="rowgroup">
      {#each rows as s, i (s.address)}
        {@const l = servers.live(s.address)}
        {@const status = l && l !== "offline" ? l.status : null}
        {@const hot = hover?.address === s.address ? hover.stars : 0}
        {@const line = curve(s.day)}
        {@const week = l && l !== "offline" && l.week !== null ? Math.round(l.week) : null}
        <div
          class="row"
          role="row"
          tabindex="-1"
          oncontextmenu={(e) => {
            if (!s.custom) return;
            e.preventDefault();
            menu = { x: e.clientX, y: e.clientY, address: s.address };
          }}>
          <span class="rank" class:top={i < 3} role="cell">{i + 1}</span>
          <span class="icon stepped" role="cell">
            {#if status?.favicon}<img src={status.favicon} alt="" draggable="false" />{:else}{s.name.charAt(0).toUpperCase()}{/if}
          </span>
          <span class="who" role="cell">
            <span class="name">{s.name}</span>
            <span class="address">{s.address}{s.custom ? `  · ${t("servers.own")}` : ""}</span>
          </span>
          <span class="modes" role="cell" title={s.modes.join(", ")}>
            {#each s.modes.slice(0, 2) as m (m)}<span class="dot" style:background={modeColor(m)}></span><span class="mode-name">{m}</span>{/each}
            {#if s.modes.length > 2}<span class="muted">+{s.modes.length - 2}</span>{/if}
          </span>
          <span class="rating" role="cell">
            <span class="stars">
              {#each [1, 2, 3, 4, 5] as n (n)}
                <button
                  title={tn("servers.stars", n)}
                  aria-label={tn("servers.stars", n)}
                  aria-pressed={s.rating === n}
                  onmouseenter={() => (hover = { address: s.address, stars: n })}
                  onmouseleave={() => (hover = null)}
                  onclick={() => servers.rate(s, n).catch((e) => fail(t("servers.rating.rate"), e))}>{@render star(n <= (hot || s.rating), hot > 0)}</button>
              {/each}
            </span>
            <span class="hint">{t(s.rating > 0 ? "servers.rating.yours" : "servers.rating.rate")}</span>
          </span>
          <span class="muted" role="cell">{s.languages.join(" · ") || "–"}</span>
          <span class="day" role="cell">
            {#if line}
              <svg width={SPARK_W} height={SPARK_H} aria-hidden="true"><polyline points={line} /></svg>
            {:else}
              <span class="hint">{s.day.some((v) => v !== null) ? t("servers.first_measurement") : "–"}</span>
            {/if}
          </span>
          <span class="online" role="cell" class:offline={l === "offline"} class:muted={!l}>
            {#if status}<b>{status.online >= 0 ? status.online.toLocaleString(language.replace("_", "-")) : "–"}</b>{:else}{l ? t("presence.offline") : "…"}{/if}
          </span>
          <span class="week" role="cell" class:up={week !== null && week > 0} class:down={week !== null && week < 0}>
            {week === null ? "–" : `${week > 0 ? "+" : ""}${week}%`}
          </span>
          <span role="cell">
            <button class="join" class:offline={l === "offline"} title={joinTip(s)} aria-label={joinTip(s)} onclick={() => onjoin(s.address)}>
              <Icon kind="play" size={18} color="#fff" />
            </button>
          </span>
        </div>
      {:else}
        {#if servers.list.length}<div class="none muted">{t("servers.none")}</div>{/if}
      {/each}
    </div>
  </div>
</div>

{#if menu}
  <ContextMenu x={menu.x} y={menu.y} entries={entries(menu.address)} onclose={() => (menu = null)} />
{/if}
{#if adding}
  <InputDialog title={t("servers.add.title")} text={t("servers.add.prompt")} maxlength={259} onclose={add} />
{/if}
{#if message}
  <MessageDialog title={message.title} text={message.text} options={[t("common.close")]} onchoose={() => (message = null)} />
{/if}

<style>
  .page {
    display: flex;
    flex-direction: column;
    gap: 14px;
    height: 100%;
    min-height: 0;
  }

  .bar {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .bar > :global(*) {
    height: 36px;
  }

  .search {
    position: relative;
    flex: 0 1 260px;
    min-width: 140px;
  }

  .search :global(svg) {
    position: absolute;
    top: 10px;
    left: 11px;
    z-index: 1;
  }

  .search input {
    width: 100%;
    height: 100%;
    padding-left: 34px;
  }

  .mode {
    width: 170px;
  }

  .lang-choice {
    width: 140px;
  }

  .updated {
    flex: 1;
    align-content: center;
    overflow: hidden;
    font-size: 12.5px;
    text-align: right;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .with-icon {
    display: inline-flex;
    flex: none;
    align-items: center;
    gap: 8px;
  }

  .table {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-height: 0;
    padding: 6px;
    container-type: inline-size;
  }

  .list {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    scrollbar-gutter: stable;
  }

  .row {
    display: grid;
    grid-template-columns: 34px 48px minmax(0, 1fr) 230px 128px 70px 118px 80px 76px 46px;
    align-items: center;
    height: 56px;
    outline: none;
    border-bottom: 1px solid color-mix(in srgb, var(--border) 47%, transparent);
  }

  /* narrow windows drop the modes and then the curve */
  @container (max-width: 979px) {
    .row {
      grid-template-columns: 34px 48px minmax(0, 1fr) 128px 70px 118px 80px 76px 46px;
    }

    .modes {
      display: none !important;
    }
  }

  @container (max-width: 859px) {
    .row {
      grid-template-columns: 34px 48px minmax(0, 1fr) 128px 70px 80px 76px 46px;
    }

    .day {
      display: none;
    }
  }

  .list .row:hover {
    background: color-mix(in srgb, var(--surface-2) 78%, transparent);
    border-radius: 12px;
  }

  .head {
    flex: none;
    height: 30px;
    /* the scroll bar of the list below */
    padding-right: 10px;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
    border-bottom-color: var(--border);
  }

  .head .server {
    grid-column: 2 / span 2;
    padding-left: 48px;
  }

  .rank {
    font-weight: 700;
    color: var(--muted);
    text-align: center;
  }

  .list .rank {
    font-size: 15px;
  }

  .rank.top {
    color: #f5a623;
  }

  .icon {
    display: grid;
    place-items: center;
    width: 38px;
    height: 38px;
    overflow: hidden;
    font-size: 16px;
    font-weight: 700;
    color: var(--muted);
    background: var(--surface-2);
    border-radius: 10px;
  }

  .icon img {
    width: 100%;
    height: 100%;
  }

  .who {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
    padding-right: 14px;
  }

  .name,
  .address {
    overflow: hidden;
    white-space: pre;
    text-overflow: ellipsis;
  }

  .name {
    font-size: 15.5px;
    font-weight: 700;
  }

  .address {
    font-family: Consolas, "Cascadia Mono", monospace;
    font-size: 12px;
    color: var(--muted);
  }

  .modes {
    display: flex;
    align-items: center;
    min-width: 0;
    padding-right: 20px;
    font-size: 12.5px;
  }

  .head .modes {
    font-size: inherit;
  }

  .dot {
    flex: none;
    width: 7px;
    height: 7px;
    margin-right: 4px;
    border-radius: 50%;
  }

  .mode-name {
    margin-right: 8px;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .rating {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .stars {
    display: flex;
  }

  .stars button {
    width: 16px;
    height: 16px;
    min-height: 0;
    padding: 0;
    line-height: 0;
    text-align: left;
    background: none !important;
    border: none;
    clip-path: none !important;
  }

  .stars path {
    fill: color-mix(in srgb, var(--muted) 35%, transparent);
  }

  .stars .on path {
    fill: #f5b342;
  }

  .stars .on.hot path {
    fill: var(--accent-hover);
  }

  .hint {
    font-size: 11.5px;
  }

  .day polyline {
    fill: none;
    stroke: #7da7d9;
    stroke-width: 1.6;
    stroke-linecap: round;
    stroke-linejoin: round;
  }

  .day svg {
    display: block;
    overflow: visible;
  }

  .online {
    padding-right: 12px;
    text-align: right;
    white-space: nowrap;
  }

  .list .online {
    font-size: 13.5px;
    font-weight: 700;
  }

  .online b {
    font-size: 17px;
  }

  .online.offline,
  .week.down {
    color: var(--fail);
  }

  .week {
    padding-left: 4px;
  }

  .list .week {
    font-size: 13px;
  }

  .list .week:not(.up, .down) {
    padding-left: 14px;
    color: var(--muted);
  }

  .week.up {
    color: var(--ok);
  }

  .join {
    display: grid;
    place-items: center;
    width: 34px;
    height: 34px;
    padding: 0;
    background: var(--accent-pressed);
    border: none;
    border-radius: 8px;
  }

  .join:hover:not(:disabled) {
    background: var(--accent);
  }

  .join.offline {
    background: var(--surface-2);
  }

  .none {
    padding: 20px 16px;
    font-size: 14px;
  }
</style>
