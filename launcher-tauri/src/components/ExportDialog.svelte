<script lang="ts">
  // "Exportieren" as the Swing InstanceTools.export: choose Modpack (.mrpack) or Lumora archive (.zip); for a modpack
  // name, version and what goes along (configs, options, server list). The save dialog comes from Rust.
  import type { InstanceInfo } from "../lib/api";
  import { t, te } from "../lib/i18n";
  import { packs } from "../lib/packs";
  import Icon from "./Icon.svelte";

  let {
    instance,
    onclose,
    ondone,
  }: {
    instance: InstanceInfo;
    onclose: () => void;
    ondone: (text: string) => void;
  } = $props();

  let canMrpack = $derived(instance.kind !== "lumora");
  let format = $state<"mrpack" | "archive" | null>(null);
  // svelte-ignore state_referenced_locally
  let name = $state(instance.name);
  let version = $state("1.0.0");
  let config = $state(true);
  let options = $state(false);
  let servers = $state(false);
  let running = $state(false);
  let error = $state("");

  async function run(f: "mrpack" | "archive") {
    running = true;
    error = "";
    try {
      const r = await packs.export({ instance: instance.key, format: f, name, version, options: { config, options, servers } });
      if (r) ondone(f === "mrpack" ? t("export.done.mrpack", r.file, r.downloads, r.overrides) : t("export.done.archive", r.file, r.overrides));
    } catch (e) {
      error = `${t("export.failed")}: ${te(e)}`;
    }
    running = false;
  }
</script>

<div class="backdrop" role="presentation">
  <div class="dialog stepped" role="dialog" aria-modal="true" aria-label={t("export.title")}>
    <div class="heading">{format === "mrpack" ? t("export.mrpack") : t("export.title")}</div>
    {#if format !== "mrpack"}
      <div class="text">{t(canMrpack ? "export.text" : "export.text.lumora")}</div>
      <div class="buttons">
        <button onclick={onclose} disabled={running}>{t("common.cancel")}</button>
        <button class="with-icon" disabled={running} onclick={() => run("archive")}><Icon kind="archive" size={14} />{t("export.archive")}</button>
        {#if canMrpack}
          <button class="primary with-icon" disabled={running} onclick={() => (format = "mrpack")}><Icon kind="download" size={14} />{t("export.mrpack")}</button>
        {/if}
      </div>
    {:else}
      <div class="form">
        <span class="caption">{t("export.name")}</span>
        <input bind:value={name} maxlength="64" disabled={running} spellcheck="false" />
        <span class="caption">{t("export.version")}</span>
        <input bind:value={version} maxlength="32" disabled={running} spellcheck="false" />
        <label class="check"><input type="checkbox" bind:checked={config} disabled={running} />{t("export.config")}</label>
        <label class="check"><input type="checkbox" bind:checked={options} disabled={running} />{t("export.options")}</label>
        <label class="check"><input type="checkbox" bind:checked={servers} disabled={running} />{t("export.servers")}</label>
        <div class="hint">{t("export.mrpack.hint")}</div>
      </div>
      <div class="buttons">
        <button onclick={onclose} disabled={running}>{t("common.cancel")}</button>
        <button class="primary with-icon" disabled={running} onclick={() => run("mrpack")}><Icon kind="download" size={14} />{t("export.title")}</button>
      </div>
    {/if}
    {#if running}<progress></progress>{/if}
    {#if error}<div class="error-text">{error}</div>{/if}
  </div>
</div>

<style>
  .backdrop {
    position: fixed;
    inset: 0;
    z-index: 50;
    display: grid;
    place-items: center;
    background: rgba(0, 0, 0, 0.45);
  }
  .dialog {
    width: min(520px, calc(100vw - 60px));
    display: flex;
    flex-direction: column;
    gap: 14px;
    padding: 18px 22px;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: 0 16px 48px rgba(0, 0, 0, 0.5);
  }
  .text {
    font-size: 13.5px;
    line-height: 1.45;
    white-space: pre-line;
  }
  .form {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .form input:not([type="checkbox"]) {
    height: 34px;
  }
  .caption {
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
  }
  .check {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 13px;
    cursor: pointer;
  }
  .hint {
    margin-top: 4px;
    font-size: 12.5px;
    color: var(--muted);
    line-height: 1.4;
  }
  .buttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
    flex-wrap: wrap;
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
  .error-text {
    color: var(--fail);
    font-size: 13px;
  }
</style>
