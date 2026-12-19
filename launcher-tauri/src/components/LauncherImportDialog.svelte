<script lang="ts">
  // "Instanzen importieren" as the Swing LauncherImportDialog, in three steps: where from (launchers found on this PC
  // with their number of instances, or a folder) → which instances (several at once, worlds optional) → copy with
  // progress. The other launcher's folders are only read.
  import { onDestroy, onMount } from "svelte";
  import type { UnlistenFn } from "@tauri-apps/api/event";
  import type { InstanceInfo } from "../lib/api";
  import { size } from "../lib/content";
  import { t, te, tn } from "../lib/i18n";
  import { packs, type Found, type SourceView } from "../lib/packs";
  import Icon from "./Icon.svelte";

  let {
    folder = null,
    onclose,
    onpackfile,
    ondone,
  }: {
    /** A folder to scan right away (dropped), or null for the source step. */
    folder?: string | null;
    onclose: () => void;
    /** "Modpack-Datei importieren …": a chosen pack file goes to the import flow. */
    onpackfile: (path: string) => void;
    ondone: (imported: InstanceInfo[], failed: string[]) => void;
  } = $props();

  let step = $state(0);
  let sources = $state<SourceView[] | null>(null);
  let found = $state<Found[] | null>(null);
  let picked = $state<number[]>([]);
  let sizes = $state<Record<number, number>>({});
  let worlds = $state(true);
  let running = $state(false);
  let progress = $state(0);
  let status = $state(" ");
  let unlisten: UnlistenFn | null = null;

  onMount(() => {
    if (folder) scan(folder);
    else loadSources();
  });
  onDestroy(() => unlisten?.());

  async function loadSources() {
    step = 0;
    sources = null;
    sources = await packs.sources().catch(() => []);
  }

  function show(list: Found[]) {
    step = 1;
    found = list;
    picked = list.length === 1 ? [list[0].index] : [];
    sizes = {};
    for (const f of list) packs.size(f.index).then((n) => (sizes = { ...sizes, [f.index]: n })).catch(() => {});
  }

  async function scan(path: string | null) {
    const before = step;
    step = 1;
    found = null;
    const list = await packs.scan(path).catch(() => [] as Found[]);
    if (list === null) {
      step = before;
      found = [];
      if (before === 0) loadSources();
      return;
    }
    show(list);
  }

  async function packFile() {
    const p = await packs.pickFile().catch(() => null);
    if (p) onpackfile(p);
  }

  async function runImport() {
    if (!picked.length) return;
    running = true;
    step = 2;
    unlisten ??= await packs.onImportProgress((p) => {
      progress = p.total === 0 ? 1 : p.done / p.total;
      status = t("import.progress", p.name, p.index, p.count, p.done, p.total);
    });
    try {
      const r = await packs.importFound(picked, worlds);
      ondone(r.imported, r.failed);
    } catch (e) {
      ondone([], [te(e)]);
    }
    running = false;
  }

  function cancel() {
    if (running) {
      status = t("install.cancelling");
      packs.cancel();
    } else {
      onclose();
    }
  }

  const sourceLabel = (s: string) => t(`import.source.${s}`);
  const steps = ["import.step.source", "import.step.choose", "import.step.import"];
</script>

<div class="backdrop" role="presentation">
  <div class="dialog stepped" role="dialog" aria-modal="true" aria-label={t("import.title")}>
    <div class="top">
      <div class="heading">{t("import.title")}</div>
      <div class="stepper">
        {#each steps as k, i (k)}<span class:now={i === step} class:past={i < step}>{i + 1}&nbsp;&nbsp;{t(k)}</span>{/each}
      </div>
    </div>

    {#if step === 0}
      <div class="intro">
        <div class="where">{t("import.where")}</div>
        <div class="hint">{t("import.where.text")}</div>
      </div>
      <div class="body">
        {#if sources === null}
          <div class="muted">{t("import.searching")}</div>
        {:else if sources.length === 0}
          <div class="hint">{t("import.none_found")}</div>
        {:else}
          <div class="sources">
            {#each sources as s (s.source)}
              <button class="card hover source" onclick={() => show(s.found)}>
                <span class="stext">
                  <span class="sname">{sourceLabel(s.source)}</span>
                  <span class="scount">{tn("instances.count", s.found.length)}</span>
                </span>
                <span class="chev"><Icon kind="chevron_down" size={14} color="var(--muted)" /></span>
              </button>
            {/each}
          </div>
        {/if}
      </div>
      <div class="split">
        <div class="buttons-left">
          <button onclick={onclose}>{t("common.cancel")}</button>
          <button class="with-icon" onclick={() => scan(null)}><Icon kind="folder" size={14} />{t("import.scan_folder")}</button>
        </div>
        <button class="with-icon" onclick={packFile}><Icon kind="archive" size={14} />{t("import.pack_file")}</button>
      </div>
    {:else}
      <div class="body">
        {#if found === null}
          <div class="muted">{t("import.searching")}</div>
        {:else if found.length === 0}
          <div class="hint">{t("import.folder_empty")}</div>
        {:else}
          {#each found as f (f.index)}
            <label class="card row">
              <input
                type="checkbox"
                disabled={running}
                checked={picked.includes(f.index)}
                onchange={(e) => (picked = e.currentTarget.checked ? [...picked, f.index] : picked.filter((x) => x !== f.index))} />
              <span class="ftext">
                <span class="fname">{f.name}</span>
                <span class="fsub">{f.kindLabel + (f.loaderVersion ? ` ${f.loaderVersion}` : "") + ` · Minecraft ${f.minecraftVersion} · ${sourceLabel(f.source)}`}</span>
                <span class="fpath">{f.gameDir}</span>
              </span>
              <span class="fsize">{f.index in sizes ? size(sizes[f.index]) : "…"}</span>
            </label>
          {/each}
        {/if}
      </div>
      <div class="south">
        <label class="check"><input type="checkbox" bind:checked={worlds} disabled={running} />{t("import.worlds")}</label>
        {#if running}<progress max="1" value={progress}></progress>{/if}
        <div class="status">{status}</div>
        <div class="buttons">
          <button disabled={running} onclick={loadSources}>{t("common.back")}</button>
          <button onclick={cancel}>{t("common.cancel")}</button>
          <button class="primary with-icon" disabled={running || picked.length === 0} onclick={runImport}>
            <Icon kind="download" size={14} />{t("import.import_n", picked.length)}
          </button>
        </div>
      </div>
    {/if}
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
    width: min(820px, calc(100vw - 60px));
    height: min(600px, calc(100vh - 60px));
    display: flex;
    flex-direction: column;
    gap: 14px;
    padding: 18px 22px;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: 0 16px 48px rgba(0, 0, 0, 0.5);
  }
  .top {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
  }
  .stepper {
    display: flex;
    gap: 14px;
    font-size: 13px;
    font-weight: 700;
    color: var(--muted);
  }
  .stepper .past {
    color: var(--text);
  }
  .stepper .now {
    color: var(--accent-hover);
  }
  .where {
    font-size: 15px;
    font-weight: 700;
  }
  .hint {
    font-size: 13px;
    color: var(--muted);
    line-height: 1.4;
  }
  .body {
    flex: 1;
    min-height: 0;
    overflow: auto;
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .sources {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 12px;
  }
  .source {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 14px 16px;
    height: auto;
    text-align: left;
    background: var(--surface-2);
  }
  .stext,
  .ftext {
    display: flex;
    flex-direction: column;
    min-width: 0;
    flex: 1;
  }
  .chev {
    display: inline-flex;
    transform: rotate(-90deg);
  }
  .sname {
    font-size: 15px;
    font-weight: 700;
  }
  .scount {
    font-size: 12.5px;
    color: var(--muted);
  }
  .row {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 12px;
    cursor: pointer;
  }
  .fname {
    font-size: 14px;
    font-weight: 700;
  }
  .fsub {
    font-size: 12px;
    color: var(--muted);
  }
  .fpath {
    font-size: 11.5px;
    color: var(--muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .fsize {
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .split {
    display: flex;
    justify-content: space-between;
    gap: 8px;
  }
  .buttons-left,
  .buttons {
    display: flex;
    gap: 8px;
  }
  .buttons {
    justify-content: flex-end;
  }
  .south {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .check {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 13px;
    cursor: pointer;
  }
  .status {
    font-size: 12.5px;
    color: var(--muted);
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
</style>
