<script lang="ts">
  // "Modpack importieren" as the Swing MrpackDialog: what the pack contains and needs before anything is written
  // (icon, name, version, loader, facts, problems, files to download by hand), the optional files to choose, a name,
  // then the import into a new, independent instance with progress and cancel.
  import { onDestroy, onMount } from "svelte";
  import type { UnlistenFn } from "@tauri-apps/api/event";
  import type { InstanceInfo } from "../lib/api";
  import { size, tm, type Platform } from "../lib/content";
  import { t, te, tn } from "../lib/i18n";
  import { packs, type PackPreview } from "../lib/packs";
  import Icon from "./Icon.svelte";
  import RemoteIcon from "./RemoteIcon.svelte";

  let {
    path,
    origin = null,
    onclose,
    ondone,
  }: {
    path: string;
    /** Pack from Entdecken (platform project and version), null for a local file. */
    origin?: { platform: Platform; project: string; version: string; author: string | null; iconUrl?: string | null } | null;
    onclose: () => void;
    ondone: (i: InstanceInfo) => void;
  } = $props();

  const MAX_NAME = 64;

  let preview = $state<PackPreview | null>(null);
  let readError = $state("");
  let name = $state("");
  let skip = $state<string[]>([]);
  let skipManual = $state(false);
  let running = $state(false);
  let progress = $state<number | null>(null);
  let status = $state(" ");
  let fail = $state(false);
  let unlisten: UnlistenFn | null = null;

  let fileName = $derived(path.split(/[\\/]/).pop() ?? path);
  let optional = $derived((preview?.files ?? []).filter((f) => f.optional));
  let canImport = $derived(!!preview && preview.importable && (preview.manual.length === 0 || skipManual) && !running);

  onMount(async () => {
    try {
      const p = await packs.analyze(path);
      preview = p;
      name = [...p.name].slice(0, MAX_NAME).join("");
      if (!p.importable) {
        status = t("mrpack.not_importable");
        fail = true;
      }
    } catch (e) {
      readError = t("mrpack.error.read", te(e));
    }
  });
  onDestroy(() => unlisten?.());

  async function start() {
    const n = name.trim();
    if (!n || [...n].length > MAX_NAME) {
      status = t("instances.error.name_invalid", MAX_NAME);
      fail = true;
      return;
    }
    running = true;
    fail = false;
    progress = null;
    status = t("mrpack.importing");
    unlisten ??= await packs.onPackProgress((p) => {
      progress = p.bytesTotal > 0 ? p.bytesDone / p.bytesTotal : p.filesDone / Math.max(1, p.filesTotal);
      status = t("mrpack.progress", p.filesDone, p.filesTotal, size(p.bytesDone), size(Math.max(p.bytesTotal, p.bytesDone)));
    });
    try {
      const inst = await packs.import({
        path,
        name: n,
        skip,
        platform: origin?.platform ?? null,
        project: origin?.project ?? null,
        version: origin?.version ?? null,
        author: origin?.author ?? null,
      });
      ondone(inst);
    } catch (e) {
      const err = e as { key?: string };
      status = err?.key === "install.cancelled" ? t("mrpack.cancelled") : t("mrpack.failed", te(e));
      fail = true;
      progress = null;
    }
    running = false;
  }

  function cancel() {
    if (running) {
      status = t("mrpack.cancelling");
      packs.cancel();
    } else {
      onclose();
    }
  }

  const facts = (p: PackPreview): [string, string][] => [
    [t("mrpack.fact.mods"), String(p.folders.mods ?? 0)],
    [t("mrpack.fact.resourcepacks"), String(p.folders.resourcepacks ?? 0)],
    [t("mrpack.fact.shaders"), String(p.folders.shaderpacks ?? 0)],
    [t("mrpack.fact.overrides"), String(p.overrideFiles)],
    [t("mrpack.fact.download"), size(p.downloadBytes)],
    [t("mrpack.fact.space"), size(p.downloadBytes + p.overrideBytes)],
  ];
</script>

<div class="backdrop" role="presentation">
  <div class="dialog stepped" role="dialog" aria-modal="true" aria-label={t("mrpack.title")}>
    <div class="heading">{t("mrpack.title")}</div>
    <div class="body">
      {#if readError}
        <div class="error-text">{readError}</div>
      {:else if !preview}
        <div class="muted">{t("mrpack.analyzing", fileName)}</div>
      {:else}
        {@const p = preview}
        <div class="head">
          <RemoteIcon local={p.icon} url={origin?.iconUrl ?? null} title={p.name} size={64} color="var(--accent)" />
          <div class="htext">
            <div class="pname">{p.name}</div>
            <div class="sub">
              {(p.version ? `${p.version} · ` : "") + p.kindLabel + (p.loaderVersion ? ` ${p.loaderVersion}` : "") + ` · Minecraft ${p.minecraftVersion ?? "?"}`}
            </div>
            {#if p.summary}<div class="summary">{p.summary}</div>{/if}
          </div>
        </div>
        <div class="facts">
          {#each facts(p) as [label, value] (label)}
            <div class="card calm fact">
              <div class="flabel">{label}</div>
              <div class="fvalue">{value}</div>
            </div>
          {/each}
        </div>
        {#if p.skippedServerOnly > 0}<div class="hint">{tn("mrpack.server_only", p.skippedServerOnly)}</div>{/if}
        {#if p.problems.length}
          <div class="card calm problems">
            <div class="ptitle">{t("mrpack.problems")}</div>
            {#each p.problems.slice(0, 12) as m, i (i)}<div class="ptext">• {tm(m)}</div>{/each}
            {#if p.problems.length > 12}<div class="hint">{t("mrpack.problems.more", p.problems.length - 12)}</div>{/if}
          </div>
        {/if}
        <div class="caption">{t("mrpack.name")}</div>
        <input bind:value={name} maxlength={MAX_NAME} disabled={running} spellcheck="false" />
        {#if optional.length}
          <div class="caption">{t("mrpack.optional")}</div>
          {#each optional as f (f.path)}
            <label class="check">
              <input
                type="checkbox"
                checked={!skip.includes(f.path)}
                disabled={running}
                onchange={(e) => (skip = e.currentTarget.checked ? skip.filter((x) => x !== f.path) : [...skip, f.path])} />
              {f.path}
            </label>
          {/each}
        {/if}
        <div class="hint">{t("mrpack.independent")}</div>
        {#if p.manual.length}
          <div class="card calm manual">
            <div class="mtitle">{tn("cfpack.manual", p.manual.length)}</div>
            <div class="hint">{t("cfpack.manual.text")}</div>
            {#each p.manual as m (m)}<div class="ptext">• {m}</div>{/each}
            <label class="check"><input type="checkbox" bind:checked={skipManual} disabled={running} />{t("cfpack.manual.skip")}</label>
          </div>
        {/if}
      {/if}
    </div>
    <div class="south">
      {#if running}
        {#if progress === null}<progress></progress>{:else}<progress max="1" value={progress}></progress>{/if}
      {/if}
      <div class="status" class:fail>{status}</div>
      <div class="buttons">
        <button onclick={cancel}>{t("common.cancel")}</button>
        <button class="primary with-icon" disabled={!canImport} onclick={start}><Icon kind="download" size={14} />{t("mrpack.import")}</button>
      </div>
    </div>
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
    width: min(720px, calc(100vw - 60px));
    height: min(620px, calc(100vh - 60px));
    display: flex;
    flex-direction: column;
    gap: 14px;
    padding: 18px 22px;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: 0 16px 48px rgba(0, 0, 0, 0.5);
  }
  .body {
    flex: 1;
    min-height: 0;
    overflow: auto;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .head {
    display: flex;
    gap: 14px;
    align-items: flex-start;
    margin-bottom: 6px;
  }
  .htext {
    flex: 1;
    min-width: 0;
  }
  .pname {
    font-size: 17px;
    font-weight: 700;
  }
  .sub {
    font-size: 13px;
    color: var(--muted);
  }
  .summary {
    margin-top: 4px;
    font-size: 13px;
    line-height: 1.4;
  }
  .facts {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 10px;
    margin-bottom: 4px;
  }
  .fact {
    padding: 10px 12px;
  }
  .flabel {
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
  }
  .fvalue {
    font-size: 16px;
    font-weight: 700;
  }
  .hint {
    font-size: 12.5px;
    color: var(--muted);
    line-height: 1.4;
  }
  .problems {
    border-color: color-mix(in srgb, var(--fail) 63%, transparent);
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .ptitle {
    font-size: 14px;
    font-weight: 700;
    color: var(--fail);
  }
  .manual {
    border-color: color-mix(in srgb, var(--warn) 63%, transparent);
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .mtitle {
    font-size: 14px;
    font-weight: 700;
    color: var(--warn);
  }
  .ptext {
    font-size: 12.5px;
    line-height: 1.4;
    overflow-wrap: anywhere;
  }
  .caption {
    margin: 6px 0 0;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
  }
  .body input:not([type="checkbox"]) {
    height: 34px;
  }
  .check {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 13px;
    cursor: pointer;
  }
  .error-text {
    color: var(--fail);
    font-size: 13px;
    line-height: 1.4;
  }
  .south {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .status {
    font-size: 12.5px;
    color: var(--muted);
  }
  .status.fail {
    color: var(--fail);
  }
  .buttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
</style>
