<script lang="ts">
  // The dialogs of the import flow (lib/importFlow): modpack preview, modpack download from Entdecken, Lumora archive
  // name, launcher import, "which instance?" for loose mods and packs, and the files nobody could take.
  import type { InstanceInfo } from "../lib/api";
  import { t, te, tn } from "../lib/i18n";
  import { importFlow } from "../lib/importFlow.svelte";
  import { packs } from "../lib/packs";
  import { play } from "../lib/play.svelte";
  import InputDialog from "./InputDialog.svelte";
  import LauncherImportDialog from "./LauncherImportDialog.svelte";
  import MessageDialog from "./MessageDialog.svelte";
  import ModpackDialog from "./ModpackDialog.svelte";

  let { onopen }: { onopen: (key: string) => void } = $props();

  const MAX_NAME = 64;

  let info = $state<string | null>(null);
  let failure = $state<{ title: string; text: string } | null>(null);
  let busy = $state<string | null>(null);
  let chosen = $state("");

  let step = $derived(importFlow.step);

  async function created(i: InstanceInfo, text: string) {
    importFlow.step = null;
    await play.refresh();
    info = text;
    onopen(i.key);
  }

  // a modpack from Entdecken: download the file (checked against its hash), then the same preview as a local file
  $effect(() => {
    const s = importFlow.step;
    if (s?.kind !== "download") return;
    busy = t("modpack.loading", s.title);
    packs
      .download(s.platform, s.project, s.version)
      .then((d) => {
        if (importFlow.step !== s) return;
        importFlow.step = { kind: "pack", path: d.path, origin: { platform: s.platform, project: d.project, version: d.version, author: d.author, iconUrl: s.iconUrl ?? null } };
      })
      .catch((e) => {
        if (importFlow.step !== s) return;
        importFlow.step = null;
        const err = e as { key?: string };
        if (err?.key !== "install.cancelled") failure = { title: t("modpack.failed"), text: t("modpack.failed.text", s.title, te(e)) };
      })
      .finally(() => (busy = null));
  });

  $effect(() => {
    if (step?.kind === "choose") chosen = play.instanceId ?? play.instances[0]?.key ?? "";
  });

  function archiveName(path: string): string {
    const base = (path.split(/[\\/]/).pop() ?? "").replace(/\.zip$/i, "");
    return [...base].slice(0, MAX_NAME).join("");
  }

  async function importArchive(path: string, name: string | null) {
    if (!name || !name.trim()) {
      importFlow.step = null;
      return;
    }
    importFlow.step = null;
    busy = t("mrpack.importing");
    try {
      const i = await packs.importArchive(path, name.trim());
      await created(i, t("mrpack.done", i.name));
    } catch (e) {
      failure = { title: t("import.archive.failed"), text: te(e) };
    }
    busy = null;
  }
</script>

{#if step?.kind === "pack"}
  {#key step.path}
    <ModpackDialog path={step.path} origin={step.origin} onclose={() => (importFlow.step = null)} ondone={(i) => created(i, t("mrpack.done", i.name))} />
  {/key}
{:else if step?.kind === "archive"}
  {@const path = step.path}
  <InputDialog title={t("import.archive.title")} text={t("import.archive.name")} value={archiveName(path)} maxlength={MAX_NAME} onclose={(v) => importArchive(path, v)} />
{:else if step?.kind === "launcher"}
  <LauncherImportDialog
    folder={step.folder}
    onclose={() => (importFlow.step = null)}
    onpackfile={(p) => {
      importFlow.step = null;
      importFlow.open([p], null);
    }}
    ondone={async (imported, failed) => {
      importFlow.step = null;
      await play.refresh();
      if (failed.length) failure = { title: t("import.failed"), text: failed.join("\n") };
      else if (imported.length) info = tn("import.done", imported.length);
      if (imported.length === 1) onopen(imported[0].key);
    }} />
{:else if step?.kind === "choose"}
  {@const paths = step.paths}
  <div class="backdrop" role="presentation">
    <div class="dialog card" role="dialog" aria-modal="true" aria-label={t("drop.title")}>
      <div class="dtitle">{t("drop.title")}</div>
      <div>{tn("drop.choose_instance", paths.length)}</div>
      <select bind:value={chosen}>
        {#each play.instances as i (i.key)}<option value={i.key}>{`${i.name} (${i.kindLabel} ${i.minecraftVersion})`}</option>{/each}
      </select>
      <div class="buttons">
        <button onclick={() => (importFlow.step = null)}>{t("common.cancel")}</button>
        <button
          class="primary"
          disabled={!chosen}
          onclick={() => {
            importFlow.step = null;
            importFlow.pending = { instance: chosen, paths };
            onopen(chosen);
          }}>{t("common.ok")}</button>
      </div>
    </div>
  </div>
{/if}

{#if busy}
  <div class="backdrop" role="presentation">
    <div class="dialog card" role="dialog" aria-modal="true" aria-label={busy}>
      <div>{busy}</div>
      <progress></progress>
      {#if step?.kind === "download"}
        <div class="buttons">
          <button
            onclick={() => {
              packs.cancel();
              importFlow.step = null;
            }}>{t("common.cancel")}</button>
        </div>
      {/if}
    </div>
  </div>
{/if}
{#if importFlow.refused.length}
  <MessageDialog title={t("drop.unknown.title")} text={importFlow.refused.join("\n")} options={[t("common.ok")]} onchoose={() => (importFlow.refused = [])} />
{/if}
{#if failure}
  <MessageDialog title={failure.title} text={failure.text} options={[t("common.close")]} onchoose={() => (failure = null)} />
{/if}
{#if info}
  <MessageDialog title={t("nav.instances")} text={info} kind="info" options={[t("common.ok")]} onchoose={() => (info = null)} />
{/if}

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
    width: min(440px, calc(100vw - 60px));
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 18px 20px;
    font-size: 13.5px;
  }
  .dtitle {
    font-size: 15px;
    font-weight: 700;
  }
  select {
    height: 34px;
  }
  .buttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
  }
</style>
