<script lang="ts">
  // "Sicherungen …" as the Swing InstanceTools.backups: the instance's backups (date · size) with restore (asks first;
  // the current state is backed up before), delete (asks first) and open folder.
  import { onMount } from "svelte";
  import type { InstanceInfo } from "../lib/api";
  import { size } from "../lib/content";
  import { t, te } from "../lib/i18n";
  import { play } from "../lib/play.svelte";
  import { packs, type Backup } from "../lib/packs";
  import Icon from "./Icon.svelte";
  import MessageDialog from "./MessageDialog.svelte";

  let {
    instance,
    onclose,
    onrestored,
  }: {
    instance: InstanceInfo;
    onclose: () => void;
    onrestored: () => void;
  } = $props();

  let list = $state<Backup[] | null>(null);
  let chosen = $state("");
  let running = $state(false);
  let error = $state("");
  let confirm = $state<{ title: string; text: string; then: () => void } | null>(null);

  const date = (b: Backup) => new Date(b.created).toLocaleString(navigator.language, { dateStyle: "medium", timeStyle: "medium" });
  const label = (b: Backup) => date(b) + "  ·  " + size(b.size);

  async function load() {
    list = await packs.backups(instance.key).catch(() => []);
    chosen = list[0]?.name ?? "";
  }
  onMount(load);

  let current = $derived(list?.find((b) => b.name === chosen) ?? null);

  function restore() {
    const b = current;
    if (!b) return;
    if (play.running.some((g) => g.instanceId === instance.key)) {
      error = t("instances.error.running");
      return;
    }
    confirm = {
      title: t("backup.restore"),
      text: t("backup.restore.confirm", instance.name, date(b)),
      then: async () => {
        running = true;
        error = "";
        try {
          await packs.restore(instance.key, b.name);
          onrestored();
        } catch (e) {
          error = `${t("backup.restore.failed")}: ${te(e)}`;
        }
        running = false;
        load();
      },
    };
  }

  function remove() {
    const b = current;
    if (!b) return;
    confirm = {
      title: t("backup.delete"),
      text: t("backup.delete.confirm", date(b)),
      then: async () => {
        await packs.deleteBackup(instance.key, b.name).catch((e) => (error = te(e)));
        load();
      },
    };
  }
</script>

<div class="backdrop" role="presentation">
  <div class="dialog stepped" role="dialog" aria-modal="true" aria-label={t("backup.title")}>
    <div class="heading">{t("backup.title")}</div>
    {#if list === null}
      <div class="muted">{t("common.loading")}</div>
    {:else if list.length === 0}
      <div class="text">{t("backup.none")}</div>
    {:else}
      <div class="text">{t("backup.choose", instance.name)}</div>
      <select bind:value={chosen} disabled={running}>
        {#each list as b (b.name)}<option value={b.name}>{label(b)}</option>{/each}
      </select>
    {/if}
    {#if running}<progress></progress>{/if}
    {#if error}<div class="error-text">{error}</div>{/if}
    <div class="buttons">
      <button class="with-icon" onclick={() => packs.openBackups(instance.key).catch((e) => (error = te(e)))}><Icon kind="folder" size={14} />{t("common.open_folder")}</button>
      <span class="grow"></span>
      <button onclick={onclose} disabled={running}>{t("common.close")}</button>
      {#if list && list.length}
        <button class="danger with-icon" disabled={running} onclick={remove}><Icon kind="trash" size={14} />{t("backup.delete")}</button>
        <button class="primary with-icon" disabled={running} onclick={restore}><Icon kind="refresh" size={14} />{t("backup.restore")}</button>
      {/if}
    </div>
  </div>
</div>
{#if confirm}
  <MessageDialog
    title={confirm.title}
    text={confirm.text}
    kind="warning"
    options={[t("common.ok"), t("common.cancel")]}
    onchoose={(i) => {
      const c = confirm!;
      confirm = null;
      if (i === 0) c.then();
    }} />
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
    width: min(580px, calc(100vw - 60px));
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 18px 22px;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: 0 16px 48px rgba(0, 0, 0, 0.5);
  }
  .text {
    font-size: 13.5px;
    line-height: 1.4;
  }
  select {
    height: 34px;
  }
  .buttons {
    display: flex;
    gap: 8px;
    align-items: center;
  }
  .buttons button {
    white-space: nowrap;
  }
  .grow {
    flex: 1;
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
