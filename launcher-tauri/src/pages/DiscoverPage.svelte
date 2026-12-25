<script lang="ts">
  // "Entdecken" as the Swing launcher's DiscoverPage: content type, target instance with "Nur passende", search with
  // recent searches, modes (best hits, popular, trend, new, updated, favourites, for you), list / grid / compact view
  // with card size, filters on the left (platform, loader, version, environment, open source, categories), result
  // cards with pick boxes for installing several at once, favourites star and install button, pages of 24. A card
  // opens the project page. Modpacks have their own installation. The last tab is the server list.
  import { onDestroy, onMount } from "svelte";
  import {
    categoryLabel,
    content,
    count,
    key,
    loaderLabel,
    platformLabel,
    type Category,
    type ContentInstance,
    type ContentSettings,
    type Environment,
    type Platform,
    type ProjectSummary,
    type ProjectType,
    type ProjectVersion,
    type SearchQuery,
    type Sort,
  } from "../lib/content";
  import { t, te, tn } from "../lib/i18n";
  import { ago, brighter, kindColor } from "../lib/instanceUi";
  import { play } from "../lib/play.svelte";
  import Icon from "../components/Icon.svelte";
  import InstallDialog from "../components/InstallDialog.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";
  import ProjectView from "../components/ProjectView.svelte";
  import { importFlow } from "../lib/importFlow.svelte";
  import RemoteIcon from "../components/RemoteIcon.svelte";
  import ServersPage from "./ServersPage.svelte";

  let {
    request = null,
    servers = false,
    onjoin,
  }: {
    request?: { type: ProjectType; instance: string | null; project: { platform: string; id: string } | null; stamp: number } | null;
    /** Opens on the server list. */
    servers?: boolean;
    /** Joins a server of the list. */
    onjoin: (address: string) => void;
  } = $props();

  const PAGE = 24;
  const TYPES: ProjectType[] = ["mod", "modpack", "resourcepack", "shader", "datapack"];

  let settings = $state<ContentSettings | null>(null);
  let instances = $state<ContentInstance[]>([]);
  let type = $state<ProjectType>("mod");
  // svelte-ignore state_referenced_locally
  let serverList = $state(servers);
  /** The content was searched at least once (not when the page opened on the server list). */
  let searched = false;
  let targetKey = $state<string | null>(null);
  let target = $derived(instances.find((i) => i.key === (targetKey ?? play.instanceId)) ?? instances[0] ?? null);
  let onlyCompatible = $state(true);
  let text = $state("");
  let mode = $state("popular");
  let platform = $state<Platform | null>(null);
  let loaders = $state<string[]>([]);
  let gameVersion = $state<string | null>(null);
  let versionInput = $state("");
  let environment = $state<Environment>("any");
  let openSource = $state(false);
  let categories = $state<string[]>([]);
  let modrinthCategories = $state<Category[] | null>(null);
  let offset = $state(0);

  let hits = $state<ProjectSummary[]>([]);
  let total = $state(0);
  let installedKeys = $state<Set<string>>(new Set());
  let note = $state<string | null>(null);
  let loading = $state(true);
  let failure = $state<string | null>(null);
  let notice = $state<{ title: string; text: string } | null>(null);
  let picked = $state<ProjectSummary[]>([]);
  let detail = $state<ProjectSummary | null>(null);
  let installing = $state<{ projects: ProjectSummary[]; version: ProjectVersion | null } | null>(null);
  let info = $state<string | null>(null);
  let recentOpen = $state(false);
  let generation = 0;
  let debounce: ReturnType<typeof setTimeout> | undefined;

  let pack = $derived(type === "modpack");
  let fixed = $derived(onlyCompatible && !pack);
  let modes = $derived([...(text.trim() ? ["relevance"] : []), "popular", "trend", "new", "updated", "favorites", ...(type === "mod" ? ["foryou"] : [])]);
  let view = $derived(settings?.view ?? "list");
  let cardSize = $derived(settings?.cardSize ?? 2);
  let favorites = $derived(new Set(settings?.favorites ?? []));
  let filtered = $derived(categories.length > 0 || loaders.length > 0 || gameVersion !== null || openSource || environment !== "any");

  function query(): SearchQuery {
    const sort: Sort = ({ trend: "follows", new: "newest", updated: "updated", relevance: "relevance" } as Record<string, Sort>)[mode] ?? "downloads";
    return {
      text,
      type,
      gameVersion: fixed ? (target?.minecraftVersion ?? null) : gameVersion,
      loaders: fixed ? (type === "mod" ? (target?.loaders ?? []) : []) : [...loaders],
      categories: categories.filter((c) => c.startsWith("m:")).map((c) => c.substring(2)),
      environment,
      openSourceOnly: openSource,
      sort,
      offset,
      limit: PAGE,
    };
  }

  async function reload() {
    searched = true;
    const gen = ++generation;
    loading = true;
    failure = null;
    notice = null;
    note = null;
    const tg = target;
    if (fixed && tg && !tg.supported) {
      loading = false;
      hits = [];
      notice =
        type === "mod"
          ? { title: t("compat.mods_unsupported", tg.kindLabel), text: t("compat.mods_unsupported.hint") }
          : { title: t("compat.shaders_unsupported", tg.kindLabel), text: t("compat.shaders_unsupported.hint") };
      return;
    }
    try {
      const r = await content.search({
        mode,
        platform,
        query: query(),
        lumoraCategories: categories.filter((c) => !c.startsWith("m:")),
        instance: tg?.key ?? null,
      });
      if (gen !== generation) return;
      hits = r.page.hits;
      total = r.page.total;
      installedKeys = new Set(r.installed);
      if (r.because) note = r.because.length ? t("discover.foryou.because", r.because.map((c) => categoryLabel(c)).join(", ")) : t("discover.foryou.empty");
    } catch (e) {
      if (gen !== generation) return;
      hits = [];
      failure = te(e);
    } finally {
      if (gen === generation) loading = false;
    }
  }

  function restart() {
    offset = 0;
    reload();
  }

  function typed() {
    clearTimeout(debounce);
    recentOpen = false;
    debounce = setTimeout(async () => {
      offset = 0;
      mode = text.trim() ? "relevance" : mode === "relevance" ? "popular" : mode;
      if (text.trim().length >= 2) settings = await content.rememberSearch(text).catch(() => settings);
      reload();
    }, 400);
  }

  function chooseType(tp: ProjectType) {
    const back = serverList;
    serverList = false;
    // back from the servers: results and choice are still there
    if (back && tp === type && searched) return;
    type = tp;
    picked = [];
    categories = [];
    offset = 0;
    if (mode === "foryou" && tp !== "mod") mode = "popular";
    loadCategories();
    reloadInstances().then(reload);
  }

  async function reloadInstances() {
    instances = await content.instances(type).catch(() => []);
  }

  async function loadCategories() {
    modrinthCategories = null;
    if (type === "mod" || type === "modpack") return;
    const forType = type;
    const all = await content.categories("modrinth").catch(() => [] as Category[]);
    if (forType === type) modrinthCategories = all.filter((c) => c.type === forType);
  }

  function toggle(list: string[], v: string, on: boolean): string[] {
    return on ? [...list.filter((x) => x !== v), v] : list.filter((x) => x !== v);
  }

  async function setView(v: string, size = cardSize) {
    settings = await content.setView(v, size).catch(() => settings);
  }

  async function favorite(h: ProjectSummary) {
    settings = await content.toggleFavorite(key(h)).catch(() => settings);
    if (mode === "favorites") reload();
  }

  function pick(h: ProjectSummary, on: boolean) {
    picked = on ? [...picked.filter((p) => key(p) !== key(h)), h] : picked.filter((p) => key(p) !== key(h));
  }

  function resetFilters() {
    categories = [];
    loaders = [];
    gameVersion = null;
    versionInput = "";
    openSource = false;
    environment = "any";
    restart();
  }

  // a modpack becomes a new instance: download, preview, import (lib/importFlow)
  function installPack(h: ProjectSummary, version: ProjectVersion | null) {
    importFlow.step = { kind: "download", platform: h.platform, project: h.id, version: version?.id ?? null, title: h.title, iconUrl: h.iconUrl };
  }

  function installed() {
    picked = [];
    installing = null;
    reload();
  }

  onMount(async () => {
    settings = await content.settings().catch(() => null);
    if (request) {
      type = request.type;
      targetKey = request.instance;
    }
    if (serverList) return;
    await reloadInstances();
    loadCategories();
    reload();
    if (request?.project) {
      const p = request.project;
      const found = await content.projects(p.platform as Platform, [p.id]).catch(() => [] as ProjectSummary[]);
      if (found[0]) detail = found[0];
    }
  });
  onDestroy(() => clearTimeout(debounce));

  const pages = $derived(Math.ceil(Math.min(total, 10_000) / PAGE));
  const current = $derived(Math.floor(offset / PAGE) + 1);
  const iconSize = $derived(view === "compact" ? 32 : view === "grid" ? 40 + cardSize * 8 : 56);
</script>

{#if detail}
  <ProjectView
    summary={detail}
    {type}
    target={target}
    favorite={favorites.has(key(detail))}
    onback={() => {
      detail = null;
      reload();
    }}
    onfavorite={() => favorite(detail!)}
    oninstall={(v) => (pack ? installPack(detail!, v) : (installing = { projects: [detail!], version: v }))} />
{:else}
  <div class="page">
    <div class="page-title">{t("nav.browser")}</div>
    <div class="page-subtitle">{t(serverList ? "servers.subtitle" : "discover.subtitle")}</div>

    <div class="bar first">
      <div class="segmented">
        {#each TYPES as tp (tp)}
          <button class:on={!serverList && type === tp} onclick={() => chooseType(tp)}>{t(`discover.type.${tp}`)}</button>
        {/each}
        <button class:on={serverList} onclick={() => (serverList = true)}>{t("nav.servers")}</button>
      </div>
      <div class="right" class:hidden={pack || serverList}>
        <span class="for">{t("discover.for")}</span>
        <select
          class="target"
          value={target?.key ?? ""}
          onchange={(e) => {
            targetKey = e.currentTarget.value;
            restart();
          }}>
          {#each instances as i (i.key)}<option value={i.key}>{`${i.name} (${i.kindLabel} ${i.minecraftVersion})`}</option>{/each}
        </select>
        <label class="check" title={t("discover.only_compatible.tip")}>
          <input type="checkbox" bind:checked={onlyCompatible} onchange={restart} />{t("discover.only_compatible")}
        </label>
      </div>
    </div>

    {#if serverList}
      <ServersPage {onjoin} />
    {:else}
    <div class="bar">
      <div class="left">
        <div class="search">
          <Icon kind="search" size={16} color="var(--muted)" />
          <input
            bind:value={text}
            placeholder={t("discover.search")}
            spellcheck="false"
            oninput={typed}
            onfocus={() => (recentOpen = !text.trim() && (settings?.recentSearches.length ?? 0) > 0)}
            onblur={() => setTimeout(() => (recentOpen = false), 150)} />
          {#if text}
            <button
              class="clear borderless"
              aria-label="×"
              onclick={() => {
                text = "";
                typed();
              }}><Icon kind="x" size={13} /></button>
          {/if}
          {#if recentOpen && settings}
            <div class="recent card">
              <div class="recent-title">{t("discover.recent")}</div>
              {#each settings.recentSearches as r (r)}
                <button
                  class="borderless item"
                  onmousedown={() => {
                    text = r;
                    typed();
                  }}><Icon kind="clock" size={14} color="var(--muted)" />{r}</button>
              {/each}
              <div class="sep"></div>
              <button
                class="borderless item"
                onmousedown={async () => {
                  settings = await content.rememberSearch(null).catch(() => settings);
                  recentOpen = false;
                }}>{t("discover.recent.clear")}</button>
            </div>
          {/if}
        </div>
        <div class="segmented">
          {#each modes as m (m)}
            <button
              class:on={mode === m}
              onclick={() => {
                mode = m;
                restart();
              }}>{t(`discover.mode.${m}`)}</button>
          {/each}
        </div>
      </div>
      <div class="right">
        <div class="segmented">
          {#each ["list", "grid", "compact"] as v (v)}
            <button class:on={view === v} onclick={() => setView(v)}>{t(`view.${v}`)}</button>
          {/each}
        </div>
        {#if view === "grid"}
          <select title={t("view.size")} value={String(cardSize)} onchange={(e) => setView("grid", Number(e.currentTarget.value))}>
            <option value="1">{t("view.size.small")}</option>
            <option value="2">{t("view.size.medium")}</option>
            <option value="3">{t("view.size.large")}</option>
          </select>
        {/if}
      </div>
    </div>
    <div class="summary">
      {#if !loading && !failure && !notice}
        {mode === "favorites" ? tn("discover.favorites.count", hits.length) : t("discover.summary", count(total), t(`discover.type.${type}`))}
      {:else}&nbsp;{/if}
    </div>

    <div class="split">
      <div class="filters">
        <div class="caption">{t("discover.filter.platform")}</div>
        <label class="check"><input type="radio" name="platform" checked={platform === null} onchange={() => ((platform = null), restart())} />{t("discover.filter.all")}</label>
        {#each ["modrinth", "curseforge"] as p (p)}
          {@const available = p === "modrinth" || !!settings?.curseforge}
          <label class="check" class:off={!available} title={available ? undefined : t("discover.curseforge.key")}>
            <input type="radio" name="platform" disabled={!available} checked={platform === p} onchange={() => ((platform = p as Platform), restart())} />{platformLabel(p as Platform)}
          </label>
        {/each}
        {#if settings && !settings.curseforge}<div class="hint small">{t("discover.curseforge.key")}</div>{/if}

        {#if type === "mod" || pack}
          <div class="caption">{t("discover.filter.loader")}</div>
          {#if fixed && target}
            <div class="hint">
              {target.loaders.length ? t("discover.filter.loader.fixed", target.loaders.map(loaderLabel).join(", ")) : t("discover.filter.loader.none", target.kindLabel)}
            </div>
          {:else}
            {#each ["fabric", "quilt", "forge", "neoforge"] as l (l)}
              <label class="check"><input type="checkbox" checked={loaders.includes(l)} onchange={(e) => ((loaders = toggle(loaders, l, e.currentTarget.checked)), restart())} />{loaderLabel(l)}</label>
            {/each}
          {/if}
        {/if}

        <div class="caption">{t("discover.filter.version")}</div>
        {#if fixed && target}
          <div class="hint">{t("discover.filter.version.fixed", target.minecraftVersion)}</div>
        {:else}
          <input
            class="version"
            bind:value={versionInput}
            placeholder={t("discover.filter.version.any")}
            spellcheck="false"
            onkeydown={(e) => {
              if (e.key !== "Enter") return;
              const v = versionInput.trim();
              gameVersion = /^[0-9A-Za-z._-]{1,32}$/.test(v) ? v : null;
              restart();
            }} />
        {/if}

        {#if type === "mod"}
          <div class="caption">{t("discover.filter.environment")}</div>
          <select bind:value={environment} onchange={restart}>
            {#each ["any", "client", "server", "both"] as e (e)}<option value={e}>{t(`discover.env.${e}`)}</option>{/each}
          </select>
        {/if}
        <label class="check spaced"><input type="checkbox" bind:checked={openSource} onchange={restart} />{t("discover.filter.open_source")}</label>

        <div class="caption">{t("discover.filter.categories")}</div>
        {#if type === "mod" || pack}
          {#each settings?.lumoraCategories ?? [] as c (c)}
            <label class="check"><input type="checkbox" checked={categories.includes(c)} onchange={(e) => ((categories = toggle(categories, c, e.currentTarget.checked)), restart())} />{t(`discover.cat.${c}`)}</label>
          {/each}
        {:else if modrinthCategories === null}
          <div class="hint small">{t("common.loading")}</div>
        {:else}
          {#each modrinthCategories as c (c.id)}
            <label class="check">
              <input type="checkbox" checked={categories.includes(`m:${c.id}`)} onchange={(e) => ((categories = toggle(categories, `m:${c.id}`, e.currentTarget.checked)), restart())} />{categoryLabel(c.id, c.name)}
            </label>
          {/each}
        {/if}
        {#if filtered}
          <button class="with-icon reset" onclick={resetFilters}><Icon kind="x" size={13} />{t("discover.filter.reset")}</button>
        {/if}
      </div>

      <div class="results">
        {#if note}<div class="note">{note}</div>{/if}
        {#if picked.length > 0}
          <div class="picked">
            <button class="primary with-icon" onclick={() => (installing = { projects: [...picked], version: null })}>
              <Icon kind="download" size={14} />{t("discover.install_picked", picked.length)}
            </button>
            <button class="with-icon" onclick={() => (picked = [])}><Icon kind="x" size={13} />{t("discover.clear_picked")}</button>
          </div>
        {/if}
        {#if loading && hits.length === 0}
          <div class="muted loading">{t("common.loading")}</div>
        {:else if notice}
          <div class="card notice">
            <div class="ntitle">{notice.title}</div>
            <div class="hint">{notice.text}</div>
          </div>
        {:else if failure}
          <div class="card notice">
            <div class="ntitle">{t("discover.error.title")}</div>
            <div class="hint">{t("discover.error.text", failure)}</div>
          </div>
          <div><button class="with-icon" onclick={reload}><Icon kind="refresh" size={14} />{t("common.retry")}</button></div>
        {:else}
          {#if hits.length === 0}
            <div class="card notice">
              <div class="ntitle">{t(mode === "favorites" ? "discover.favorites.empty" : "discover.empty.title")}</div>
              <div class="hint">{t(mode === "favorites" ? "discover.favorites.empty.text" : "discover.empty.text")}</div>
            </div>
          {/if}
          <div class="cards {view}" class:dim={loading} style:--card-w="{300 + cardSize * 60}px">
            {#each hits as h (key(h))}
              {@const fav = favorites.has(key(h))}
              {@const have = !pack && installedKeys.has(key(h))}
              <div
                class="card hover hit"
                role="button"
                tabindex="0"
                aria-label={h.title}
                onclick={() => (detail = h)}
                onkeydown={(e) => {
                  if (e.key === "Enter" && e.target === e.currentTarget) detail = h;
                }}>
                <div class="west">
                  {#if !pack}
                  <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
                  <span onclick={(e) => e.stopPropagation()}>
                    <input type="checkbox" title={t("discover.pick")} checked={picked.some((p) => key(p) === key(h))} onchange={(e) => pick(h, e.currentTarget.checked)} />
                  </span>
                  {/if}
                  <RemoteIcon url={h.iconUrl} title={h.title} size={iconSize} />
                </div>
                <div class="center">
                  <div class="title-row">
                    <span class="title" class:small-title={view === "compact"}>{h.title}</span>
                    {#if h.author && view !== "compact"}<span class="muted by">{t("discover.by", h.author)}</span>{/if}
                  </div>
                  {#if view !== "compact" && h.description}
                    <div class="desc" class:wrap={view === "grid"}>{h.description.length > 160 ? h.description.substring(0, 159) + "…" : h.description}</div>
                  {/if}
                  {#if view !== "compact"}
                    <div class="meta">
                      <span class="stat"><Icon kind="download" size={13} />{count(h.downloads)}</span>
                      {#if h.updated}<span class="stat"><Icon kind="clock" size={13} />{ago(h.updated)}</span>{/if}
                      <span class="chip">{platformLabel(h.platform)}</span>
                      {#if settings?.showCategories}
                        {#each h.loaders.filter((l) => ["fabric", "quilt", "forge", "neoforge", "vanilla"].includes(l)).slice(0, 3) as l (l)}
                          {@const c = kindColor(l)}
                          <span class="chip" style:background="rgba({c.join(',')},0.2)" style:color="rgb({brighter(c).join(',')})">{loaderLabel(l)}</span>
                        {/each}
                        {#each h.categories.slice(0, view === "grid" ? 1 : 3) as c (c)}
                          <span class="chip plain">{categoryLabel(c)}</span>
                        {/each}
                      {/if}
                    </div>
                  {/if}
                </div>
                <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
                <div class="east" onclick={(e) => e.stopPropagation()}>
                  <button class="star" title={t(fav ? "discover.unfavorite" : "discover.favorite")} aria-label={t(fav ? "discover.unfavorite" : "discover.favorite")} onclick={() => favorite(h)}>
                    <Icon kind="r_star" size={15} filled={fav} color={fav ? "var(--warn)" : "var(--muted)"} />
                  </button>
                  {#if have}
                    <button class="with-icon" onclick={() => (detail = h)}><Icon kind="check" size={14} />{t("discover.installed")}</button>
                  {:else}
                    <button class="primary with-icon" onclick={() => (pack ? installPack(h, null) : (installing = { projects: [h], version: null }))}><Icon kind="download" size={14} />{t(pack ? "discover.install_pack" : "discover.install")}</button>
                  {/if}
                </div>
              </div>
            {/each}
          </div>
          {#if mode !== "favorites" && total > PAGE}
            <div class="pager">
              <button disabled={offset === 0} onclick={() => ((offset = Math.max(0, offset - PAGE)), reload())}>{t("common.previous")}</button>
              <span class="muted">{t("discover.page", current, pages)}</span>
              <button disabled={current >= pages} onclick={() => ((offset += PAGE), reload())}>{t("common.next")}</button>
            </div>
          {/if}
        {/if}
      </div>
    </div>
    {/if}
  </div>
{/if}

{#if installing && target}
  <InstallDialog
    projects={installing.projects}
    {type}
    target={target.key}
    version={installing.version}
    onclose={() => (installing = null)}
    ondone={(text) => {
      info = text;
      installed();
    }} />
{/if}
{#if info}
  <MessageDialog title={t("install.title")} text={info} kind="info" options={[t("common.ok")]} onchoose={() => (info = null)} />
{/if}

<style>
  .page {
    display: flex;
    flex-direction: column;
    height: 100%;
    min-height: 0;
  }
  .bar {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 10px;
    margin-top: 10px;
    flex-wrap: wrap;
  }
  .bar.first {
    margin-top: 12px;
  }
  .left,
  .right {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }
  .right.hidden {
    visibility: hidden;
  }
  .for {
    font-size: 13px;
    font-weight: 700;
    color: var(--muted);
  }
  .target {
    width: 260px;
  }
  select {
    height: 34px;
  }
  .segmented {
    display: flex;
    gap: 6px;
    flex-wrap: wrap;
  }
  .segmented button {
    height: 34px;
    font-size: 13px;
    font-weight: 700;
  }
  .segmented button.on {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--on-accent);
  }
  .search {
    position: relative;
    display: flex;
    align-items: center;
    gap: 6px;
    width: 320px;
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
    background: transparent;
    padding: 0;
    height: 30px;
    min-height: 0;
    clip-path: none;
  }
  .clear {
    padding: 2px;
    min-height: 0;
    color: var(--muted);
  }
  .recent {
    position: absolute;
    top: 38px;
    left: 0;
    z-index: 20;
    width: 320px;
    padding: 6px;
    display: flex;
    flex-direction: column;
    box-shadow: 0 10px 30px rgba(0, 0, 0, 0.45);
  }
  .recent-title {
    padding: 4px 8px;
    font-size: 12px;
    color: var(--muted);
  }
  .recent .item {
    display: flex;
    align-items: center;
    gap: 8px;
    justify-content: flex-start;
    text-align: left;
    min-height: 30px;
    padding: 4px 8px;
  }
  .sep {
    height: 1px;
    margin: 4px 0;
    background: var(--border);
  }
  .summary {
    margin-top: 8px;
    font-size: 13px;
    color: var(--muted);
  }
  .split {
    flex: 1;
    min-height: 0;
    display: flex;
    margin-top: 10px;
  }
  .filters {
    width: 250px;
    flex: none;
    overflow: auto;
    padding-right: 14px;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .results {
    flex: 1;
    min-width: 0;
    overflow: auto;
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding-right: 4px;
  }
  .caption {
    margin: 12px 0 6px;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
  }
  .caption:first-child {
    margin-top: 0;
  }
  .check {
    display: flex;
    align-items: center;
    gap: 7px;
    padding: 3px 0;
    font-size: 13px;
    cursor: pointer;
    width: fit-content;
  }
  .check.off {
    color: var(--muted);
    cursor: default;
  }
  .check.spaced {
    margin-top: 8px;
  }
  .hint.small {
    font-size: 11.5px;
  }
  .hint {
    font-size: 12.5px;
    line-height: 1.4;
  }
  .version {
    width: 220px;
  }
  .reset {
    margin-top: 10px;
    align-self: flex-start;
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
  .note {
    font-size: 13px;
    color: var(--accent-text);
  }
  .picked {
    display: flex;
    gap: 8px;
  }
  .loading {
    font-size: 14px;
  }
  .notice {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .ntitle {
    font-size: 15px;
    font-weight: 700;
  }
  .cards {
    display: flex;
    flex-direction: column;
    gap: 8px;
    transition: opacity 0.15s;
  }
  .cards.compact {
    gap: 4px;
  }
  .cards.grid {
    flex-direction: row;
    flex-wrap: wrap;
    gap: 12px;
  }
  .cards.dim {
    opacity: 0.6;
  }
  .hit {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px;
    cursor: pointer;
  }
  .compact .hit {
    padding: 6px 12px;
  }
  .grid .hit {
    width: var(--card-w);
    min-height: 120px;
    align-items: flex-start;
  }
  .west {
    display: flex;
    align-items: center;
    gap: 8px;
    flex: none;
  }
  .center {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
  }
  .title-row {
    display: flex;
    align-items: baseline;
    gap: 6px;
    min-width: 0;
  }
  .title {
    font-size: 15px;
    font-weight: 700;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .title.small-title {
    font-size: 13.5px;
  }
  .by {
    font-size: 12.5px;
    white-space: nowrap;
  }
  .desc {
    margin-top: 2px;
    font-size: 12.5px;
    color: var(--muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .desc.wrap {
    white-space: normal;
    line-height: 1.35;
  }
  .meta {
    margin-top: 6px;
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }
  .stat {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .chip.plain {
    background: color-mix(in srgb, var(--muted) 20%, transparent);
    color: var(--text);
  }
  .east {
    display: flex;
    align-items: center;
    gap: 6px;
    flex: none;
  }
  .grid .east {
    align-self: flex-start;
    flex-direction: column;
    align-items: flex-end;
  }
  .star {
    width: 34px;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .pager {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-top: 2px;
  }
</style>
