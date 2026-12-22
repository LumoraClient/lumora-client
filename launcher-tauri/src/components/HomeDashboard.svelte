<script lang="ts">
  // The cards below the banner (HomeDashboard.java): recently played and downloads on the left, news on the right.
  // The Swing launcher's check for newer Modrinth components is not here: no Lumora profile contains any since the
  // client comes without a mod loader, so it could never find something.
  import { onMount } from "svelte";
  import { t, te, language } from "../lib/i18n";
  import { play } from "../lib/play.svelte";
  import { library } from "../lib/library";
  import { api, type InstanceInfo, type QuickPlay } from "../lib/api";
  import { dateTime } from "../lib/account";
  import { playTime } from "../lib/instanceUi";
  import { family, versionArt } from "../lib/versionArt";
  import { longDate, news, sourceLabel } from "../lib/news.svelte";
  import { checkLauncherUpdate } from "../lib/launcherUpdate";
  import { settings } from "../lib/settings";
  import type { IconKind } from "../lib/icons";
  import ContextMenu, { type MenuEntry } from "./ContextMenu.svelte";
  import GrassBlock from "./GrassBlock.svelte";
  import Icon from "./Icon.svelte";
  import MessageDialog from "./MessageDialog.svelte";
  import NewsPicture from "./NewsPicture.svelte";

  let {
    onplay,
    onnavigate,
  }: {
    /** Starts an instance, into a world if one is given; `repair` checks its files first. */
    onplay: (instance: string, quickPlay: QuickPlay | null, repair: boolean) => void;
    onnavigate: (page: string) => void;
  } = $props();

  let message = $state<{ title: string; text: string; kind: "error" | "info"; options: string[]; onchoose: (i: number) => void } | null>(null);
  let menu = $state<{ x: number; y: number } | null>(null);

  onMount(() => {
    news.load().catch(() => {});
  });

  // ---- recently played: the instance with the newest session, else the selected one

  const last = $derived(play.instances.reduce<InstanceInfo | null>((a, i) => (i.lastPlayed > (a?.lastPlayed ?? 0) ? i : a), null));
  const shown = $derived(last ?? play.selected);
  const session = $derived(shown ? `${shown.key} ${shown.lastPlayed}` : "");
  let recent = $state<Awaited<ReturnType<typeof library.recent>> | null>(null);

  $effect(() => {
    const key = session.slice(0, session.lastIndexOf(" "));
    if (!key) return;
    let alive = true;
    library
      .recent(key)
      .then((r) => alive && (recent = r))
      .catch(() => alive && (recent = null));
    return () => {
      alive = false;
    };
  });

  const world = $derived(last ? (recent?.world ?? null) : null);

  /** "Heute, 14:32", "Gestern, 09:10" or the date. */
  function when(ms: number): string {
    const d = new Date(ms);
    const now = new Date();
    const time = d.toLocaleTimeString(language.replace("_", "-"), { hour: "2-digit", minute: "2-digit" });
    if (d.toDateString() === now.toDateString()) return t("home.recent.today", time);
    if (d.toDateString() === new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1).toDateString()) return t("home.recent.yesterday", time);
    return dateTime(ms, language);
  }

  function error(title: string, e: unknown) {
    message = { title, text: te(e), kind: "error", options: [t("common.close")], onchoose: () => (message = null) };
  }

  async function checkUpdate() {
    try {
      const r = await checkLauncherUpdate((await settings.get()).version);
      message = {
        title: r.title,
        text: r.text,
        kind: "info",
        options: r.available ? [t("update.launcher.open_release"), t("common.later")] : [t("common.ok")],
        onchoose: (i) => {
          message = null;
          if (r.available && i === 0) settings.updateOpen().catch((e) => error(t("update.check_failed"), e));
        },
      };
    } catch (e) {
      error(t("update.check_failed"), e);
    }
  }

  /** "…": folders, file check, settings and the launcher's more menu. */
  function entries(i: InstanceInfo): MenuEntry[] {
    const page = (icon: IconKind, key: string, id: string): MenuEntry => ({ icon, text: t(key), action: () => onnavigate(id) });
    return [
      { icon: "folder", text: t("home.open_game_dir"), action: () => api.instanceOpenFolder(i.key).catch((e) => error(t("home.open_game_dir"), e)) },
      { icon: "image", text: t("home.recent.screenshots"), action: () => library.open(i.key, "screenshots").catch((e) => error(t("home.recent.screenshots"), e)) },
      { icon: "refresh", text: t("versions.repair"), action: () => onplay(i.key, null, true) },
      page("gear", "settings.title", "settings"),
      "separator",
      page("terminal", "settings.debug.logs.title", "logs"),
      page("pulse", "settings.debug.diag.title", "diagnostics"),
      page("alert", "nav.crashes", "crashes"),
      page("chart", "nav.performance", "performance"),
      "separator",
      { icon: "refresh", text: t("update.check_menu"), action: checkUpdate },
    ];
  }

  // ---- downloads: the installation in progress, else whether the selected version is there

  const selected = $derived(play.selected);
  const loading = $derived(play.busy && play.event?.state === "preparing" && play.event.stage ? play.event : null);
  let installed = $state<boolean | null>(null);

  $effect(() => {
    const key = play.instanceId;
    if (!key || play.busy) return;
    let alive = true;
    installed = null;
    library
      .installed(key)
      .then((i) => alive && (installed = i))
      .catch(() => {});
    return () => {
      alive = false;
    };
  });

  const versionTitle = (i: InstanceInfo) => (i.builtIn ? `Minecraft ${i.minecraftVersion}` : i.name);
</script>

{#snippet header(icon: IconKind, title: string, page: string | null, color?: string)}
  <div class="header">
    <Icon kind={icon} size={22} {color} />
    <span class="heading">{title}</span>
    {#if page}<button class="all" onclick={() => onnavigate(page)}>{t("home.view_all")}&nbsp; →</button>{/if}
  </div>
{/snippet}

{#snippet info(icon: IconKind, text: string)}
  <div class="info"><Icon kind={icon} size={16} color="var(--muted)" /><span>{text}</span></div>
{/snippet}

<div class="dashboard">
  <div class="card recent">
    {@render header("flame", t("home.recent.title"), "library", "#ff6a2a")}
    {#if shown}
      {@const i = shown}
      <div class="body">
        <img class="cover stepped" src={recent?.image ?? versionArt(family(i.minecraftVersion))} alt="" draggable="false" />
        <div class="text">
          <div class="title"><GrassBlock size={30} /><span title={i.name}>{versionTitle(i)}</span></div>
          {#if last}
            {@render info("clock", when(i.lastPlayed))}
            {@render info("timer", t("home.recent.played", playTime(i.playSeconds)))}
            {#if world}{@render info("cube", world.name)}{/if}
          {:else}
            {@render info("clock", t("home.recent.never"))}
          {/if}
          <div class="actions">
            <button
              class="continue"
              title={last ? (world ? t("home.recent.continue.world", world.name) : t("home.recent.continue.version", i.minecraftVersion)) : undefined}
              onclick={() => onplay(i.key, world ? { kind: "singleplayer", target: world.folder } : null, false)}>
              <Icon kind="play" size={16} color="var(--accent-hover)" />{t(last ? "home.recent.continue" : "play.start_game")}
            </button>
            <button
              class="more"
              title={t("common.more")}
              aria-label={t("common.more")}
              aria-haspopup="menu"
              onclick={(e) => {
                const r = e.currentTarget.getBoundingClientRect();
                menu = { x: r.left, y: r.bottom + 4 };
              }}><Icon kind="more" size={20} /></button>
          </div>
        </div>
      </div>
    {/if}
  </div>

  <div class="card downloads">
    {@render header("download", t("home.downloads.title"), null)}
    {#if selected}
      <div class="download">
        <GrassBlock size={40} />
        <div class="text">
          <div class="dl-title">{selected.builtIn ? `Minecraft ${selected.minecraftVersion}` : `${selected.name} · ${selected.kindLabel} ${selected.minecraftVersion}`}</div>
          {#if loading}
            <div class="muted dl-detail">{loading.detail || loading.stage}{loading.fraction >= 0 ? `  –  ${Math.round(loading.fraction * 100)} %` : ""}</div>
            <div class="progress" class:unknown={loading.fraction < 0}>
              <div style:width={loading.fraction < 0 ? "25%" : `${Math.min(100, loading.fraction * 100)}%`}></div>
            </div>
          {:else if installed !== null}
            <div class="muted dl-detail">
              <Icon kind={installed ? "check" : "download"} size={14} color={installed ? "var(--ok)" : "var(--muted)"} />
              {t(installed ? "home.downloads.installed" : "home.downloads.not_installed")}
            </div>
          {/if}
        </div>
      </div>
    {/if}
  </div>

  <div class="card latest">
    {@render header("news", t("nav.news"), "news")}
    {#each news.latest(2) as n (n.source + n.id)}
      <button class="entry" title={n.title} onclick={() => news.open(n).catch(() => {})}>
        <span class="picture stepped"><NewsPicture image={n.image} source={n.source} /></span>
        <span class="entry-text">
          <span class="chip {n.source}">{sourceLabel(n.source)}</span>
          <span class="entry-title">{n.title}</span>
          <span class="teaser">{n.text}</span>
          {#if n.date}<span class="date"><Icon kind="calendar" size={14} />{longDate(n.date)}</span>{/if}
        </span>
      </button>
    {:else}
      {#if !news.loading}<div class="muted">{t("news.empty")}</div>{/if}
    {/each}
  </div>
</div>

{#if menu && shown}
  <ContextMenu x={menu.x} y={menu.y} entries={entries(shown)} onclose={() => (menu = null)} />
{/if}
{#if message}
  <MessageDialog title={message.title} text={message.text} kind={message.kind} options={message.options} onchoose={message.onchoose} />
{/if}

<style>
  .dashboard {
    display: grid;
    grid-template-columns: minmax(0, 0.58fr) minmax(0, 0.42fr);
    grid-template-rows: auto 1fr;
    gap: 16px;
  }

  .card {
    display: flex;
    flex-direction: column;
    gap: 12px;
    min-width: 0;
    padding: 14px 20px;
  }

  .latest {
    grid-row: 1 / span 2;
    grid-column: 2;
    gap: 14px;
  }

  .header {
    display: flex;
    align-items: center;
    gap: 12px;
    padding-bottom: 8px;
    border-bottom: 1px solid color-mix(in srgb, var(--border) 63%, transparent);
  }

  .heading {
    flex: 1;
  }

  .all {
    min-height: 0;
    padding: 0;
    font-size: 13.5px;
    font-weight: 700;
    color: var(--accent-hover);
    background: none !important;
    border: none;
    clip-path: none !important;
  }

  .all:hover {
    color: var(--text);
  }

  .body {
    display: flex;
    gap: 22px;
  }

  .cover {
    flex: 0 1 260px;
    min-width: 150px;
    height: 146px;
    object-fit: cover;
    border: 1px solid var(--border);
    border-radius: 14px;
  }

  .text {
    display: flex;
    flex: 1 1 278px;
    flex-direction: column;
    gap: 6px;
    min-width: 0;
  }

  .title {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-bottom: 6px;
    font-size: 20px;
    font-weight: 700;
  }

  .title span,
  .info span,
  .dl-title,
  .dl-detail,
  .entry-title {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .info {
    display: flex;
    align-items: center;
    gap: 9px;
    font-size: 14px;
    color: color-mix(in srgb, var(--text) 35%, var(--muted));
  }

  .actions {
    display: flex;
    gap: 12px;
    margin-top: auto;
    padding-top: 6px;
  }

  .continue {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 12px;
    min-width: 200px;
    height: 44px;
    font-size: 15px;
    font-weight: 700;
    background: color-mix(in srgb, var(--accent) 13%, transparent);
    border: 2px solid var(--accent);
  }

  .continue:hover:not(:disabled) {
    background: color-mix(in srgb, var(--accent) 27%, transparent);
    border-color: var(--accent-hover);
  }

  .more {
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    padding: 0;
  }

  .download {
    display: flex;
    align-items: center;
    gap: 16px;
  }

  .download .text {
    gap: 4px;
  }

  .dl-title {
    font-size: 15.5px;
    font-weight: 700;
  }

  .dl-detail {
    font-size: 13px;
    white-space: pre;
  }

  .dl-detail :global(svg) {
    vertical-align: -2px;
  }

  .progress {
    height: 8px;
    margin-top: 6px;
    overflow: hidden;
    background: color-mix(in srgb, var(--text) 9%, transparent);
    border-radius: 999px;
  }

  .progress > div {
    height: 100%;
    background: linear-gradient(to right, var(--accent), var(--accent-hover));
    border-radius: 999px;
    transition: width 0.2s;
  }

  .progress.unknown > div {
    animation: slide 1.6s linear infinite;
  }

  @keyframes slide {
    from {
      transform: translateX(-100%);
    }
    to {
      transform: translateX(400%);
    }
  }

  :global(:root.pixel) .progress,
  :global(:root.pixel) .progress > div {
    border-radius: 0;
  }

  .entry {
    display: flex;
    gap: 16px;
    height: 128px;
    padding: 8px 12px 8px 8px;
    text-align: left;
    background: color-mix(in srgb, var(--text) 3%, transparent);
    border: none;
    border-radius: 14px;
  }

  .picture {
    flex: 0 0 min(170px, 40%);
    height: 100%;
    overflow: hidden;
    border-radius: 12px;
  }

  .entry-text {
    display: flex;
    flex: 1;
    flex-direction: column;
    align-items: flex-start;
    gap: 4px;
    min-width: 0;
  }

  .entry-text .chip {
    padding: 3px 9px;
    color: #fff;
  }

  .chip.lumora {
    background: var(--accent-pressed);
  }

  .chip.minecraft {
    background: #3f7a3a;
  }

  .entry-title {
    max-width: 100%;
    font-size: 15.5px;
    font-weight: 700;
  }

  .teaser {
    display: -webkit-box;
    overflow: hidden;
    font-size: 13px;
    line-height: 18px;
    color: color-mix(in srgb, var(--text) 30%, var(--muted));
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
  }

  .date {
    display: inline-flex;
    align-items: center;
    gap: 7px;
    margin-top: auto;
    font-size: 12.5px;
    color: var(--muted);
  }
</style>
