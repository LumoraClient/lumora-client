<script lang="ts">
  // Bibliothek (LibraryPage.java) of the selected instance: play time, F9 benchmark chart, worlds (open, back up,
  // play directly), the server list with live status (players, ping, version), screenshots and resource packs.
  import { t, te, tn, tf, language } from "../lib/i18n";
  import { play } from "../lib/play.svelte";
  import { library, type LibraryData, type ServerStatus, type World } from "../lib/library";
  import { dateTime } from "../lib/account";
  import { ago, playTime } from "../lib/instanceUi";
  import { size } from "../lib/content";
  import type { QuickPlay } from "../lib/api";
  import Icon from "../components/Icon.svelte";
  import LineChart from "../components/LineChart.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";
  import RemoteIcon from "../components/RemoteIcon.svelte";

  const SHOTS = 12;

  let { onquickplay }: { onquickplay: (q: QuickPlay) => void } = $props();

  let data = $state<LibraryData | null>(null);
  let error = $state<string | null>(null);
  let status = $state<Record<string, ServerStatus | string>>({});
  let thumbs = $state<Record<string, string | null>>({});
  let backups = $state<Record<string, "saving" | "saved">>({});
  let message = $state<{ title: string; text: string; kind: "error" | "info" } | null>(null);
  let generation = 0;

  const instance = $derived(play.instanceId);

  async function refresh() {
    const key = instance;
    if (!key) return;
    const gen = ++generation;
    error = null;
    status = {};
    thumbs = {};
    backups = {};
    try {
      const d = await library.data(key);
      if (gen !== generation) return;
      data = d;
      for (const s of d.servers) {
        library
          .ping(s.address)
          .then((st) => gen === generation && (status = { ...status, [s.address]: st }))
          .catch((e) => gen === generation && (status = { ...status, [s.address]: String(e) }));
      }
      for (const s of d.screenshots.slice(0, SHOTS)) {
        library
          .thumbnail(key, s.file)
          .then((u) => gen === generation && (thumbs = { ...thumbs, [s.file]: u }))
          .catch(() => {});
      }
    } catch (e) {
      if (gen === generation) {
        data = null;
        error = te(e);
      }
    }
  }

  $effect(() => {
    void instance;
    refresh();
  });

  function open(which: string, name: string | null = null) {
    library.open(instance, which, name).catch((e) => (message = { title: t("library.screenshot.open_failed"), text: te(e), kind: "error" }));
  }

  async function backup(w: World) {
    if (play.running.some((g) => g.instanceId === instance)) {
      message = { title: t("library.backup.impossible"), text: t("library.backup.game_running"), kind: "error" };
      return;
    }
    backups = { ...backups, [w.folder]: "saving" };
    try {
      const r = await library.backup(instance, w.folder);
      backups = { ...backups, [w.folder]: "saved" };
      message = { title: t("library.backup.created"), text: t("library.backup.done", w.name, r.file, size(r.size), r.dir), kind: "info" };
    } catch (e) {
      const { [w.folder]: _, ...rest } = backups;
      backups = rest;
      message = { title: t("library.backup.failed"), text: te(e), kind: "error" };
    }
  }

  const shortDate = (ms: number) =>
    new Date(ms).toLocaleString(language.replace("_", "-"), { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" });

  const bench = $derived.by(() => {
    const runs = data?.benchmarks ?? [];
    if (runs.length === 0) return null;
    const last = runs[runs.length - 1];
    let trend = "";
    if (runs.length > 1) {
      const prev = runs[runs.length - 2].avgFps;
      trend = "  ·  " + tf("library.bench.trend_fmt", prev > 0 ? ((last.avgFps - prev) / prev) * 100 : 0);
    }
    return {
      labels: runs.map((r) => shortDate(r.time)),
      series: [
        { name: t("library.bench.avg_fps"), color: "var(--accent)", values: runs.map((r) => r.avgFps) },
        { name: t("library.bench.low"), color: "#f2a541", values: runs.map((r) => r.onePercentLowFps) },
      ],
      text: tf("library.bench.last_fmt", dateTime(last.time, language), last.avgFps, last.onePercentLowFps, last.p99Ms, trend, last.renderer ? `  ·  ${last.renderer}` : ""),
    };
  });

  function serverLine(address: string): { text: string; cls: string; motd: string | null; title: string | null } {
    const s = status[address];
    if (s === undefined) return { text: t("library.server.checking"), cls: "", motd: null, title: null };
    if (typeof s === "string") return { text: t("library.server.unreachable"), cls: "fail", motd: null, title: s };
    const players = s.online >= 0 ? t("library.server.players", s.online, s.max) : t("library.server.online");
    const m = s.motd.replace(/\s+/g, " ");
    return {
      text: `● ${players}  ·  ${s.pingMs} ms`,
      cls: s.pingMs < 150 ? "ok" : "warn",
      motd: `${address}  ·  ${s.version}${m.trim() ? "  ·  " + (m.length > 70 ? m.slice(0, 67) + "…" : m) : ""}`,
      title: null,
    };
  }
</script>

<div class="page">
  <div class="head">
    <div>
      <div class="page-title">{t("nav.library")}</div>
      <div class="page-subtitle">{t("library.subtitle")}</div>
    </div>
    <div class="actions">
      <span class="muted">{t("common.version")}</span>
      <select value={instance} onchange={(e) => play.choose(e.currentTarget.value)}>
        {#each play.instances as i (i.key)}
          <option value={i.key}>{i.name}</option>
        {/each}
      </select>
      <button class="act" onclick={refresh}><Icon kind="refresh" size={16} />{t("common.refresh")}</button>
    </div>
  </div>

  <div class="content">
    {#if error}<p class="error">{error}</p>{/if}
    {#if data}
      {@const d = data}
      <div class="stats">
        {#each [
          { icon: "clock", title: t("library.stat.playtime"), value: playTime(d.playSeconds) },
          { icon: "play", title: t("library.stat.launches"), value: String(d.launches) },
          { icon: "refresh", title: t("library.stat.last_played"), value: ago(d.lastPlayed) },
          { icon: "cube", title: t("library.stat.worlds"), value: String(d.worlds.length) },
        ] as s (s.title)}
          <div class="card stat">
            <Icon kind={s.icon as "clock"} size={22} color="var(--accent-hover)" />
            <div>
              <div class="stat-title">{s.title}</div>
              <div class="stat-value">{s.value}</div>
            </div>
          </div>
        {/each}
      </div>

      <!-- performance (F9 benchmark) -->
      <div class="section-head">
        <span class="section-title">{t("library.performance")}</span>
        {#if d.benchmarks.length}<span class="muted">{tn("library.bench.runs", d.benchmarks.length)}</span>{/if}
      </div>
      {#if bench}
        <div class="card chart">
          <LineChart labels={bench.labels} series={bench.series} unit="FPS" />
          <div class="muted small">{bench.text}</div>
        </div>
      {:else}
        <div class="card empty muted">{t("library.bench.empty")}</div>
      {/if}

      <!-- worlds -->
      <div class="section-head with-button">
        <div><span class="section-title">{t("library.stat.worlds")}</span>{#if d.worlds.length}<span class="muted">{t("library.worlds.saved", d.worlds.length)}</span>{/if}</div>
        <button class="folder" title={t("common.open_folder")} aria-label={t("common.open_folder")} onclick={() => open("saves")}><Icon kind="folder" size={16} /></button>
      </div>
      {#if d.worlds.length === 0}
        <div class="card empty muted">{t("library.worlds.empty", play.selected?.minecraftVersion ?? "")}</div>
      {/if}
      {#each d.worlds as w (w.folder)}
        <div class="card row">
          <RemoteIcon local={w.icon} title={w.name} size={48} color="#3dd68c" />
          <div class="who">
            <div class="line">
              <span class="name">{w.name}</span>
              <span class="chip">{t(`gamemode.${w.mode}`)}</span>
              {#if w.hardcore}<span class="chip hardcore">Hardcore</span>{/if}
            </div>
            <div class="muted sub">
              {t("library.world.last_played", w.lastPlayed ? `${dateTime(w.lastPlayed, language)} (${ago(w.lastPlayed)})` : t("common.unknown"), w.folder)}
            </div>
          </div>
          <div class="buttons">
            <button class="icon" title={t("library.world.open_tip")} aria-label={t("library.world.open_tip")} onclick={() => open("world", w.folder)}><Icon kind="folder" size={16} /></button>
            <button title={t("library.world.backup_tip")} disabled={!!backups[w.folder]} onclick={() => backup(w)}>
              <Icon kind="archive" size={15} />
              {backups[w.folder] === "saving" ? t("library.backup.saving") : backups[w.folder] === "saved" ? t("library.backup.saved") : t("library.world.backup")}
            </button>
            <button class="go" title={t("library.world.play_tip")} onclick={() => onquickplay({ kind: "singleplayer", target: w.folder })}>
              <Icon kind="play" size={15} />{t("play.play")}
            </button>
          </div>
        </div>
      {/each}

      <!-- servers -->
      <div class="section-head gap">
        <span class="section-title">{t("nav.servers")}</span>
        {#if d.servers.length}<span class="muted">{t("library.servers.hint")}</span>{/if}
      </div>
      {#if d.servers.length === 0}
        <div class="card empty muted">{t("library.servers.empty")}</div>
      {/if}
      {#each d.servers as s (s.address)}
        {@const line = serverLine(s.address)}
        {@const st = status[s.address]}
        <div class="card row">
          <RemoteIcon local={(typeof st === "object" ? st.favicon : null) ?? s.icon} title={s.name} size={48} color="var(--accent)" />
          <div class="who">
            <div class="name">{s.name}</div>
            <div class="muted sub">{line.motd ?? s.address}</div>
          </div>
          <div class="buttons">
            <span class="status {line.cls}" title={line.title}>{line.text}</span>
            <button class="go" title={t("library.server.join_tip", s.address)} onclick={() => onquickplay({ kind: "multiplayer", target: s.address })}>
              <Icon kind="play" size={15} />{t("library.server.join")}
            </button>
          </div>
        </div>
      {/each}

      <!-- screenshots -->
      <div class="section-head with-button gap">
        <div>
          <span class="section-title">{t("library.screenshots")}</span>
          {#if d.screenshots.length}
            <span class="muted">{d.screenshots.length > SHOTS ? t("library.shots.total_newest", d.screenshots.length, SHOTS) : t("library.shots.total", d.screenshots.length)}</span>
          {/if}
        </div>
        <button class="folder" title={t("common.open_folder")} aria-label={t("common.open_folder")} onclick={() => open("screenshots")}><Icon kind="folder" size={16} /></button>
      </div>
      {#if d.screenshots.length === 0}
        <div class="card empty muted">{t("library.shots.empty")}</div>
      {:else}
        <div class="shots">
          {#each d.screenshots.slice(0, SHOTS) as s (s.file)}
            <button class="shot" title={`${s.file}  ·  ${dateTime(s.taken, language)}  ·  ${size(s.size)}`} onclick={() => open("screenshot", s.file)}>
              <span class="thumb stepped" style:background-image={thumbs[s.file] ? `url(${thumbs[s.file]})` : undefined}></span>
              <span class="muted date">{dateTime(s.taken, language)}</span>
            </button>
          {/each}
        </div>
      {/if}

      <!-- resource packs -->
      <div class="section-head with-button gap">
        <div><span class="section-title">{t("library.packs")}</span>{#if d.packs.length}<span class="muted">{t("library.packs.installed", d.packs.length)}</span>{/if}</div>
        <button class="folder" title={t("common.open_folder")} aria-label={t("common.open_folder")} onclick={() => open("resourcepacks")}><Icon kind="folder" size={16} /></button>
      </div>
      {#if d.packs.length === 0}
        <div class="card empty muted">{t("library.packs.empty")}</div>
      {:else}
        <div class="chips">
          {#each d.packs as p (p.name + p.folder)}
            <span class="chip">{p.name}{p.folder ? `  (${t("library.packs.folder")})` : ""}</span>
          {/each}
        </div>
      {/if}
    {/if}
  </div>
</div>

{#if message}
  <MessageDialog title={message.title} text={message.text} kind={message.kind} options={[t("common.ok")]} onchoose={() => (message = null)} />
{/if}

<style>
  .page {
    display: flex;
    flex-direction: column;
    height: 100%;
    min-height: 0;
  }

  .head {
    display: flex;
    align-items: flex-end;
    justify-content: space-between;
    gap: 16px;
    margin-bottom: 14px;
  }

  .actions {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .actions select {
    max-width: 260px;
  }

  .act,
  .buttons button,
  .go {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }

  .content {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    padding-right: 4px;
  }

  .stats {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px;
    margin-bottom: 22px;
  }

  .card.stat {
    display: flex;
    align-items: flex-start;
    gap: 12px;
    padding: 14px 16px;
  }

  .stat-title {
    font-size: 11px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
  }

  .stat-value {
    margin-top: 4px;
    font-size: 15px;
    font-weight: 700;
  }

  .section-head {
    display: flex;
    align-items: baseline;
    gap: 12px;
    padding-bottom: 10px;
    font-size: 13px;
  }

  .section-head.with-button {
    align-items: center;
    justify-content: space-between;
  }

  .section-head.with-button > div {
    display: flex;
    align-items: baseline;
    gap: 12px;
  }

  .section-head.gap,
  .card.chart + .section-head,
  .card.empty + .section-head {
    margin-top: 22px;
  }

  .folder,
  button.icon {
    width: 34px;
    padding: 0;
    justify-content: center;
    display: inline-flex;
    align-items: center;
  }

  .card.chart {
    padding: 14px 16px 12px;
  }

  .small {
    margin-top: 8px;
    font-size: 12.5px;
  }

  .card.empty {
    padding: 14px 16px;
    font-size: 13px;
  }

  .row {
    display: flex;
    align-items: center;
    gap: 14px;
    margin-bottom: 8px;
    padding: 10px 16px 10px 12px;
  }

  .who {
    flex: 1;
    min-width: 0;
  }

  .line {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .name {
    font-size: 15px;
    font-weight: 700;
  }

  .sub {
    margin-top: 3px;
    font-size: 12.5px;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .chip.hardcore {
    background: color-mix(in srgb, var(--fail) 22%, transparent);
    color: #ff9ea1;
  }

  .buttons {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .go {
    color: #fff;
    background: var(--accent-pressed);
    border-color: transparent;
  }

  .status {
    margin-right: 6px;
    font-size: 13px;
    font-weight: 700;
    color: var(--muted);
    white-space: nowrap;
  }

  .status.ok {
    color: var(--ok);
  }

  .status.warn {
    color: var(--warn);
  }

  .status.fail {
    color: var(--fail);
  }

  .shots {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 12px;
  }

  .shot {
    display: flex;
    flex-direction: column;
    align-items: stretch;
    gap: 4px;
    min-height: 0;
    padding: 0;
    background: transparent;
    border: none;
    text-align: left;
  }

  .thumb {
    display: block;
    aspect-ratio: 220 / 124;
    background-color: var(--surface-2);
    background-size: cover;
    background-position: center;
    border-radius: var(--arc);
  }

  .date {
    padding-left: 2px;
    font-size: 11.5px;
  }

  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
</style>
