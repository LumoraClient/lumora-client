<script lang="ts">
  // "Speicher" as the Swing launcher's StoragePanel: how much space the launcher uses, as a coloured bar and one row
  // per category with folder and clear buttons. Clearing only exists for data the launcher downloads again; worlds,
  // screenshots and own mods are only shown.
  import { onMount } from "svelte";
  import { t, te } from "../lib/i18n";
  import { formatBytes, settings, type StorageCategory, type StorageKind, type StorageReport } from "../lib/settings";
  import Icon from "./Icon.svelte";
  import MessageDialog from "./MessageDialog.svelte";

  const COLORS = ["#F07A4A", "#A78BFA", "#9CA3AF", "#6B7280", "#60A5FA", "#8B95A5", "#F472B6", "#3B82F6", "#818CF8", "#14B8A6", "#EAB308", "#22C55E", "#4B5563"];
  const ORDER: StorageKind[] = ["runtimes", "cache", "libraries", "assets", "versions", "logs", "crashes", "worlds", "mods", "packs", "screenshots", "configs", "other"];
  const color = (k: StorageKind) => COLORS[ORDER.indexOf(k) % COLORS.length];
  const label = (k: StorageKind) => t(`storage.kind.${k}`);

  let report = $state<StorageReport | null>(null);
  let busy = $state(false);
  let sort = $state<"standard" | "size" | "name">("standard");
  let hover = $state<StorageCategory | null>(null);
  let dialog = $state<{ title: string; text: string; kind: "error" | "info" | "warning"; options: string[]; onchoose: (i: number) => void } | null>(null);

  const rows = $derived.by(() => {
    if (!report) return [];
    const c = [...report.categories];
    if (sort === "size") c.sort((a, b) => b.bytes - a.bytes);
    else if (sort === "name") c.sort((a, b) => label(a.kind).localeCompare(label(b.kind)));
    return c;
  });

  /** Measures in the background (assets are many small files). */
  export async function refresh() {
    busy = true;
    try {
      report = await settings.storageScan();
    } catch (e) {
      error(te(e));
    } finally {
      busy = false;
    }
  }

  onMount(refresh);

  function error(text: string) {
    dialog = { title: t("storage.free"), text, kind: "error", options: [t("common.ok")], onchoose: () => (dialog = null) };
  }

  function confirm(title: string, text: string, run: () => Promise<unknown>) {
    dialog = {
      title,
      text,
      kind: "warning",
      options: [t("common.ok"), t("common.cancel")],
      onchoose: async (i) => {
        dialog = null;
        if (i !== 0) return;
        busy = true;
        try {
          await run();
        } catch (e) {
          error(te(e));
        }
        await refresh();
      },
    };
  }

  function clear(c: StorageCategory) {
    confirm(t("storage.free"), t("storage.clear.confirm", label(c.kind), formatBytes(c.bytes)), () => settings.storageClear(c.kind));
  }

  function clearUnused() {
    if (!report) return;
    confirm(t("storage.unused.button"), t("storage.unused.confirm", formatBytes(report.unusedBytes), report.unusedFiles), () => settings.storageClearUnused());
  }

  function open(k: StorageKind) {
    settings.storageOpen(k).catch((e) => error(te(e)));
  }
</script>

<div class="panel">
  <div class="top">
    <div class="head">
      <div class="title">{report && !busy ? t("storage.used", formatBytes(report.total)) : t("storage.calculating")}</div>
      <div class="sub">
        {report && report.diskTotal > 0 ? t("storage.disk_free", formatBytes(report.diskFree), formatBytes(report.diskTotal)) : " "}
      </div>
    </div>
    <div class="actions">
      <div class="segmented">
        <button class:on={sort === "standard"} onclick={() => (sort = "standard")}>{t("common.default")}</button>
        <button class:on={sort === "size"} onclick={() => (sort = "size")}>{t("storage.sort.size")}</button>
        <button class:on={sort === "name"} onclick={() => (sort = "name")}>{t("social.field.name")}</button>
      </div>
      <button
        class="with-icon"
        disabled={busy || !report || report.unusedBytes <= 0}
        title={report && report.unusedBytes > 0 ? t("storage.unused.tip", formatBytes(report.unusedBytes), report.unusedFiles) : t("storage.unused.nothing")}
        onclick={clearUnused}><Icon kind="broom" size={15} />{t("storage.unused.button")}</button>
      <button class="square" title={t("storage.recalculate")} aria-label={t("storage.recalculate")} disabled={busy} onclick={refresh}>
        <Icon kind="refresh" size={15} />
      </button>
    </div>
  </div>

  <div class="bar stepped-1" role="img" aria-label={t("settings.storage.usage.title")} title={hover ? `${label(hover.kind)}: ${formatBytes(hover.bytes)}` : ""}>
    {#if report && report.total > 0}
      {#each report.categories as c (c.kind)}
        {#if c.bytes > 0}
          <span
            class="seg"
            role="presentation"
            style:width="{(100 * c.bytes) / report.total}%"
            style:background={color(c.kind)}
            onmouseenter={() => (hover = c)}
            onmouseleave={() => (hover = null)}></span>
        {/if}
      {/each}
    {/if}
  </div>
  <div class="hint">{t("storage.bar_hint")}</div>

  <div class="rows">
    {#each rows as c (c.kind)}
      <div class="row">
        <span class="dot" style:background={color(c.kind)}></span>
        <div class="text">
          <div class="name">{label(c.kind)}</div>
          <div class="desc">{t(`storage.kind.${c.kind}.desc`)}</div>
        </div>
        <div class="size" class:zero={c.bytes === 0}>{formatBytes(c.bytes)}</div>
        <button class="icon" title={t("common.open_folder")} aria-label={t("common.open_folder")} onclick={() => open(c.kind)}>
          <Icon kind="folder" size={15} />
        </button>
        {#if c.clearable}
          <button class="icon" title={t("history.clear")} aria-label={t("history.clear")} disabled={busy || c.bytes === 0} onclick={() => clear(c)}>
            <Icon kind="broom" size={15} />
          </button>
        {:else}
          <span class="icon-gap" title={t("storage.player_data")}></span>
        {/if}
      </div>
    {/each}
  </div>
</div>

{#if dialog}
  <MessageDialog title={dialog.title} text={dialog.text} kind={dialog.kind} options={dialog.options} onchoose={dialog.onchoose} />
{/if}

<style>
  .panel {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  .top {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 10px 16px;
  }
  .title {
    font-size: 17px;
    font-weight: 700;
  }
  .sub {
    margin-top: 3px;
    font-size: 12.5px;
    color: var(--muted);
    min-height: 1em;
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    height: 34px;
  }
  .square {
    width: 34px;
    height: 34px;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .bar {
    display: flex;
    height: 12px;
    overflow: hidden;
    border-radius: 6px;
    background: var(--opt-field);
  }
  :global(:root.pixel) .bar {
    border-radius: 0;
  }
  .seg {
    height: 100%;
    border-right: 1px solid var(--opt-field);
  }
  .seg:last-child {
    border-right: none;
  }
  .hint {
    margin-top: -6px;
    font-size: 12px;
    color: var(--muted);
  }
  .rows {
    display: flex;
    flex-direction: column;
  }
  .row {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 9px 0 9px 2px;
  }
  .row + .row {
    border-top: 1px solid var(--opt-line);
  }
  .dot {
    flex: none;
    width: 8px;
    height: 8px;
    border-radius: 3px;
  }
  :global(:root.pixel) .dot {
    border-radius: 0;
  }
  .text {
    flex: 1;
    min-width: 0;
  }
  .name {
    font-size: 14px;
    font-weight: 700;
  }
  .desc {
    margin-top: 2px;
    font-size: 12.5px;
    color: var(--muted);
  }
  .size {
    align-self: center;
    width: 90px;
    text-align: right;
    font-size: 13.5px;
    font-weight: 700;
  }
  .size.zero {
    color: var(--muted);
  }
  .icon {
    align-self: center;
    width: 34px;
    height: 30px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .icon-gap {
    width: 34px;
    flex: none;
  }
</style>
