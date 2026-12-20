<script lang="ts">
  // "Diagnose" as the Swing launcher's diagnosticsPage: the system check (one row per item with a status dot) and
  // the buttons check again, repair, log folder, game folder and game diagnostics.
  import { onMount } from "svelte";
  import { t, te } from "../lib/i18n";
  import { diagnostics, type CheckItem } from "../lib/diagnostics";
  import Icon from "../components/Icon.svelte";

  let { onrepair }: { onrepair: () => void } = $props();

  let items = $state<CheckItem[] | null>(null);
  let error = $state<string | null>(null);

  async function check() {
    items = null;
    error = null;
    try {
      items = (await diagnostics.check()).items;
    } catch (e) {
      error = te(e);
    }
  }

  async function open(which: "logs" | "game" | "diagnostics") {
    try {
      await diagnostics.open(which);
    } catch (e) {
      error = te(e);
    }
  }

  onMount(check);
</script>

<div class="page">
  <div class="page-title">{t("settings.debug.diag.title")}</div>
  <div class="page-subtitle">{t("diag.subtitle")}</div>

  <div class="card list">
    {#if error}
      <div class="error">{error}</div>
    {:else if !items}
      <div class="muted">{t("diag.running")}</div>
    {:else}
      {#each items as it (it.name)}
        <div class="row">
          <span class="dot {it.status}"></span>
          <span class="name">{it.name}</span>
          <span class="detail" title={it.detail}>{it.detail}</span>
        </div>
      {/each}
    {/if}
  </div>

  <div class="buttons">
    <button onclick={check}><Icon kind="refresh" size={16} />{t("diag.check_again")}</button>
    <button onclick={onrepair}><Icon kind="check" size={16} />{t("diag.repair")}</button>
    <button onclick={() => open("logs")}><Icon kind="folder" size={16} />{t("diag.log_folder")}</button>
    <button onclick={() => open("game")}><Icon kind="folder" size={16} />{t("instance.game_dir.title")}</button>
    <button onclick={() => open("diagnostics")}><Icon kind="folder" size={16} />{t("diag.game_diagnostics")}</button>
  </div>
</div>

<style>
  .list {
    margin-top: 18px;
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .row {
    display: flex;
    align-items: center;
    gap: 12px;
    min-height: 22px;
  }
  .dot {
    flex: none;
    width: 14px;
    height: 14px;
    border-radius: 50%;
    display: grid;
    place-items: center;
  }
  .dot::after {
    content: "";
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: currentColor;
  }
  .dot.ok {
    color: var(--ok);
    background: color-mix(in srgb, var(--ok) 24%, transparent);
  }
  .dot.warn {
    color: var(--warn);
    background: color-mix(in srgb, var(--warn) 24%, transparent);
  }
  .dot.fail {
    color: var(--fail);
    background: color-mix(in srgb, var(--fail) 24%, transparent);
  }
  .name {
    flex: none;
    width: 190px;
    font-size: 14px;
    font-weight: 700;
  }
  .detail {
    min-width: 0;
    font-size: 13px;
    color: var(--muted);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    user-select: text;
  }
  .buttons {
    margin-top: 16px;
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .buttons button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    height: 38px;
    padding: 0 16px;
  }
  .buttons button :global(svg) {
    color: var(--accent-hover);
  }
</style>
