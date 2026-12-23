<script lang="ts">
  // Lumora builds: released versions (Production) for everyone, development builds (Snapshot) for those the server
  // lets see them. Several stay installed side by side; the default one starts with "Play".
  import { onMount } from "svelte";
  import { language, t, te } from "../lib/i18n";
  import { builds, type Build, type ChannelId } from "../lib/builds.svelte";
  import Icon from "../components/Icon.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";
  import ToggleSwitch from "../components/ToggleSwitch.svelte";

  let { onplay }: { onplay: () => void } = $props();

  let shown = $state<ChannelId | null>(null);
  let open = $state<string | null>(null);
  let offline = $state<string | null>(null);
  let working = $state(false);
  let message = $state<{ title: string; text: string; kind: "error" | "warning"; options: string[]; then?: () => void } | null>(null);

  const channel = $derived(builds.state?.channels.find((c) => c.id === (shown ?? builds.state?.channel)) ?? builds.state?.channels[0]);
  /** The files shipped with the launcher: only shown while no build of the same version is there. */
  const shipped = $derived(channel?.id === "production" && builds.state && !channel.builds.some((b) => b.buildId === builds.state?.shipped && b.installed));
  const isDefault = $derived(channel?.id === builds.state?.channel);

  onMount(async () => {
    await builds.init();
    refresh();
  });

  async function refresh() {
    offline = null;
    try {
      await builds.refresh();
    } catch (e) {
      offline = te(e);
    }
  }

  async function run(action: () => Promise<unknown>) {
    working = true;
    try {
      await action();
      return true;
    } catch (e) {
      message = { title: t("nav.builds"), text: te(e), kind: "error", options: [t("common.close")] };
      return false;
    } finally {
      working = false;
      await builds.load();
    }
  }

  async function start(b: Build) {
    if (!channel) return;
    if ((b.active && isDefault) || (await run(() => builds.use(channel.id, b.buildId)))) onplay();
  }

  function remove(b: Build) {
    const id = channel!.id;
    message = {
      title: t("builds.remove"),
      text: t("builds.remove.confirm", b.buildId),
      kind: "warning",
      options: [t("builds.remove"), t("common.cancel")],
      then: () => run(() => builds.remove(id, b.buildId)),
    };
  }

  const date = (iso: string) => {
    const d = new Date(iso);
    return isNaN(d.getTime()) ? "" : d.toLocaleDateString(language.replace("_", "-"), { dateStyle: "medium" });
  };
  const loading = (b: Build) => builds.state?.loading?.[0] === channel?.id && builds.state?.loading?.[1] === b.buildId;
  const percent = $derived(builds.progress && builds.progress.total > 0 ? Math.floor((builds.progress.done / builds.progress.total) * 100) : 0);
</script>

<div class="page">
  <div class="top">
    <div class="titles">
      <div class="page-title">{t("nav.builds")}</div>
      <div class="page-subtitle">{t("builds.subtitle")}</div>
    </div>
    <button class="with-icon" disabled={builds.refreshing} onclick={refresh}><Icon kind="refresh" size={16} />{t("common.refresh")}</button>
  </div>

  {#if builds.state && channel}
    {#if builds.state.channels.length > 1}
      <div class="segmented" role="group" aria-label={t("builds.channel")}>
        {#each builds.state.channels as c (c.id)}
          <button class:on={c.id === channel.id} aria-pressed={c.id === channel.id} onclick={() => (shown = c.id)}>{t(`builds.channel.${c.id}`)}</button>
        {/each}
      </div>
    {/if}

    <div class="card settings">
      <div class="line">
        <div class="what">
          <b>{t("builds.automatic")}</b>
          <span class="hint">{t(channel.automatic ? "builds.automatic.on" : "builds.automatic.off")}</span>
        </div>
        <ToggleSwitch checked={channel.automatic} title={t("builds.automatic")} disabled={working || !!builds.state.loading} onchange={(on) => run(() => builds.automatic(channel.id, on))} />
      </div>
      <div class="line">
        <div class="what">
          <b>{t("builds.keep")}</b>
          <span class="hint">{t("builds.keep.hint")}</span>
        </div>
        <select aria-label={t("builds.keep")} value={builds.state.keep} disabled={working} onchange={(e) => { const n = +e.currentTarget.value; run(() => builds.setKeep(n)); }}>
          {#each [2, 3, 5] as n (n)}<option value={n}>{t("builds.keep.count", n)}</option>{/each}
          <option value={0}>{t("builds.keep.all")}</option>
        </select>
      </div>
      {#if !isDefault}
        <div class="line">
          <div class="what">
            <b>{t("builds.not_default", t(`builds.channel.${channel.id}`))}</b>
            <span class="hint">{t(`builds.not_default.${channel.id}`)}</span>
          </div>
          <button disabled={working} onclick={() => run(() => builds.setChannel(channel.id))}>{t("builds.make_default")}</button>
        </div>
      {/if}
    </div>

    {#if offline}<div class="offline"><Icon kind="info" size={16} />{offline}</div>{/if}

    <div class="list">
      {#if shipped}
        <div class="card build" class:active={!channel.active}>
          <div class="row">
            <div class="name">
              <span class="id">Lumora {builds.state.shipped}</span>
              {#if !channel.active}<span class="chip">{t("builds.default")}</span>{/if}
              <span class="hint">{t("builds.shipped")}</span>
            </div>
            {#if channel.active}<button disabled={working} onclick={() => run(builds.useShipped)}>{t("builds.make_default")}</button>{/if}
          </div>
        </div>
      {/if}
      {#each channel.builds as b (b.buildId)}
        <div class="card build" class:active={b.active}>
          <div class="row">
            <button class="plain name" aria-expanded={open === b.buildId} onclick={() => (open = open === b.buildId ? null : b.buildId)}>
              <span class="id">{channel.id === "production" ? `Lumora ${b.version}` : b.buildId}</span>
              {#if b.active}<span class="chip">{t("builds.default")}</span>{/if}
              {#if b.newest}<span class="chip new">{t("builds.newest")}</span>{/if}
              {#if b.status !== "active"}<span class="chip bad">{t(`builds.status.${b.status}`)}</span>{/if}
              {#if b.protected}<span class="keep" title={t("builds.protected")}><Icon kind="lock" size={14} /></span>{/if}
              <span class="hint">
                {[channel.id === "snapshot" ? `#${b.buildNumber}` : "", channel.id === "snapshot" ? b.version : "", date(b.created), b.commit.slice(0, 8), b.installed ? t("builds.installed") : ""].filter(Boolean).join("  ·  ")}
              </span>
            </button>
            {#if loading(b)}
              <span class="hint">{percent} %</span>
              <button onclick={builds.cancel}>{t("common.cancel")}</button>
            {:else if b.installed}
              <button class="icon" title={t(b.protected ? "builds.unprotect" : "builds.protect")} aria-label={t(b.protected ? "builds.unprotect" : "builds.protect")} aria-pressed={b.protected} disabled={working} onclick={() => run(() => builds.protect(channel.id, b.buildId, !b.protected))}><Icon kind="lock" size={16} /></button>
              {#if !b.active && !b.protected && !b.running}
                <button class="icon" title={t("builds.remove")} aria-label={t("builds.remove")} disabled={working} onclick={() => remove(b)}><Icon kind="trash" size={16} /></button>
              {/if}
              {#if b.status !== "blocked"}
                {#if !(b.active && isDefault)}<button disabled={working} onclick={() => run(() => builds.use(channel.id, b.buildId))}>{t("builds.make_default")}</button>{/if}
                <button class="primary" disabled={working} onclick={() => start(b)}>{t("builds.start")}</button>
              {/if}
            {:else}
              <button class="with-icon" disabled={working || !!builds.state.loading} onclick={() => run(() => builds.install(channel.id, b.buildId))}><Icon kind="download" size={16} />{t("builds.install")}</button>
            {/if}
          </div>
          {#if loading(b)}<div class="bar" role="progressbar" aria-valuenow={percent} aria-valuemin="0" aria-valuemax="100"><div style:width="{percent}%"></div></div>{/if}
          {#if b.knownBugs.length}
            <div class="bugs"><b>{t("builds.known_bugs")}</b><ul>{#each b.knownBugs as bug, i (i)}<li>{bug}</li>{/each}</ul></div>
          {/if}
          {#if open === b.buildId}
            <div class="details">
              {#if b.description}<p>{b.description}</p>{/if}
              <p class="notes">{b.notes || t("builds.no_notes")}</p>
              {#if b.minecraftVersions.length}<p class="hint">Minecraft {b.minecraftVersions.join(", ")}</p>{/if}
            </div>
          {/if}
        </div>
      {:else}
        {#if channel.id === "snapshot"}<div class="hint">{t("builds.none")}</div>{/if}
      {/each}
    </div>
  {/if}
</div>

{#if message}
  <MessageDialog
    title={message.title}
    text={message.text}
    kind={message.kind}
    options={message.options}
    onchoose={(i) => {
      const then = message?.then;
      message = null;
      if (i === 0) then?.();
    }} />
{/if}

<style>
  .page {
    display: flex;
    flex-direction: column;
    gap: 14px;
    height: 100%;
    min-height: 0;
    overflow-y: auto;
  }

  .top,
  .row,
  .line {
    display: flex;
    align-items: center;
    gap: 10px;
  }

  .titles,
  .what,
  .name {
    flex: 1;
    min-width: 0;
  }

  .with-icon {
    display: inline-flex;
    flex: none;
    align-items: center;
    gap: 8px;
  }

  .settings,
  .build {
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 14px 16px;
  }

  .what {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .offline {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 13px;
    color: var(--warn);
  }

  .list {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  .build.active {
    border-color: var(--accent);
  }

  .name {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 4px 10px;
    text-align: left;
  }

  button.plain {
    height: auto;
    padding: 4px 0;
    background: none;
    border: none;
    clip-path: none;
  }

  .id {
    font-weight: 700;
    font-size: 15px;
  }

  .chip.new {
    background: color-mix(in srgb, var(--ok) 20%, transparent);
    color: var(--ok);
  }

  .chip.bad {
    background: color-mix(in srgb, var(--fail) 20%, transparent);
    color: var(--fail);
  }

  .keep {
    color: var(--muted);
  }

  .bar {
    height: 6px;
    overflow: hidden;
    background: var(--surface-2);
    border-radius: 999px;
  }

  :global(:root.pixel) .bar {
    border-radius: 0;
  }

  .bar div {
    height: 100%;
    background: var(--accent);
  }

  .bugs,
  .details {
    font-size: 13px;
  }

  .bugs {
    color: var(--warn);
  }

  .bugs ul {
    margin: 4px 0 0;
    padding-left: 18px;
  }

  .details p {
    margin: 0 0 8px;
  }

  .notes {
    white-space: pre-wrap;
    user-select: text;
  }
</style>
