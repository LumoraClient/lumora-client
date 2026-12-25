<script lang="ts">
  // The page of one instance, as the Swing launcher's InstanceView: header with icon, name, loader chip, summary and
  // last start, the play / open folder / more buttons, then its settings. Built-in versions choose their game folder;
  // own instances set name, icon, loader version, Java, memory, window and JVM arguments. Nothing here touches another
  // instance. Tabs "Inhalte" (mods, packs, shaders, updates, worlds), "Einstellungen" and "Live-Log".
  import { onMount } from "svelte";
  import { api, type FolderChoice, type InstanceInfo, type LoaderVersion } from "../lib/api";
  import { t, te } from "../lib/i18n";
  import { brighter, kindColor, lastPlayed, modded, summary } from "../lib/instanceUi";
  import type { ProjectType } from "../lib/content";
  import ContentTab from "./ContentTab.svelte";
  import LiveLog from "./LiveLog.svelte";
  import ContextMenu, { type MenuEntry } from "./ContextMenu.svelte";
  import TabBar from "./TabBar.svelte";
  import BackupsDialog from "./BackupsDialog.svelte";
  import ExportDialog from "./ExportDialog.svelte";
  import { packs } from "../lib/packs";
  import { size } from "../lib/content";
  import Icon from "./Icon.svelte";
  import InstanceIcon from "./InstanceIcon.svelte";
  import MessageDialog from "./MessageDialog.svelte";

  let {
    instance,
    defaults,
    onback,
    onplay,
    onrepair,
    onselect,
    onrename,
    onduplicate,
    ondelete,
    onchanged,
    ondiscover,
  }: {
    instance: InstanceInfo;
    defaults: { maxMemoryMb: number; minMemoryMb: number };
    onback: () => void;
    onplay: () => void;
    onrepair: () => void;
    onselect: () => void;
    onrename: () => void;
    onduplicate: () => void;
    ondelete: () => void;
    onchanged: (i: InstanceInfo) => void;
    ondiscover: (type: ProjectType, project?: { platform: string; id: string } | null) => void;
  } = $props();

  let tab = $state("content");
  let tools = $state<"backups" | "export" | null>(null);
  // bumped after a restore so the content tab reads the instance again
  let generation = $state(0);

  async function backupNow() {
    try {
      const b = await packs.backup(instance.key);
      info = t("backup.done", b.name, size(b.size));
    } catch (e) {
      failure = { title: t("backup.failed"), text: te(e) };
    }
  }

  const rgb = (c: number[], a = 1) => `rgba(${c.join(",")},${a})`;

  let menu = $state<{ x: number; y: number } | null>(null);
  let info = $state<string | null>(null);
  let failure = $state<{ title: string; text: string } | null>(null);

  // ---- built-in: game folder
  let folder = $state<FolderChoice | null>(null);

  // ---- own instance: editable copy
  let name = $state("");
  let loaders = $state<LoaderVersion[] | null>(null);
  let loaderOffline = $state(false);
  let loaderChoice = $state("");
  let pinned = $state(false);
  let lumoraAvailable = $state(false);
  let lumora = $state(false);
  let javaPath = $state("");
  let ownMemory = $state(false);
  let maxMemory = $state(4096);
  let minMemory = $state(1024);
  let width = $state("");
  let height = $state("");
  let jvm = $state("");
  let error = $state("");
  let saving = $state(false);

  /** Fills the form from the stored instance (on open and after saving). */
  function load(i: InstanceInfo) {
    name = i.name;
    loaderChoice = i.loaderVersion ?? "";
    pinned = i.loaderPinned;
    lumora = i.lumoraClient;
    javaPath = i.javaPath ?? "";
    ownMemory = i.maxMemoryMb != null;
    maxMemory = i.maxMemoryMb ?? defaults.maxMemoryMb;
    minMemory = i.minMemoryMb ?? defaults.minMemoryMb;
    width = i.windowWidth?.toString() ?? "";
    height = i.windowHeight?.toString() ?? "";
    jvm = i.jvmArgs.join(" ");
    error = "";
  }

  onMount(async () => {
    if (instance.builtIn) {
      folder = await api.instanceFolderChoice(instance.key).catch(() => null);
      return;
    }
    load(instance);
    if (!modded(instance.kind)) return;
    lumoraAvailable = await api.lumoraOnLoader(instance.kind, instance.minecraftVersion).catch(() => false);
    try {
      loaders = await api.loaderVersions(instance.kind, instance.minecraftVersion);
    } catch {
      loaderOffline = true;
    }
  });

  async function setFolder(own: boolean, shared: boolean) {
    try {
      folder = await api.instanceSetFolderChoice(instance.key, own, shared);
    } catch (e) {
      failure = { title: t("instance.game_dir.title"), text: te(e) };
    }
  }

  async function chooseIcon() {
    try {
      const i = await api.instanceChooseIcon(instance.key);
      if (i) onchanged(i);
    } catch (e) {
      failure = { title: t("instance.settings.icon"), text: te(e) };
    }
  }

  async function browseJava() {
    const p = await api.pickJava().catch(() => null);
    if (p) javaPath = p;
  }

  function number(s: string): number | null | undefined {
    const v = s.trim();
    if (!v) return null;
    return /^\d{1,5}$/.test(v) ? Number(v) : undefined;
  }

  async function save() {
    const w = number(width);
    const h = number(height);
    if (w === undefined || h === undefined) {
      error = t("instance.settings.window.invalid");
      return;
    }
    const loaderVersion = modded(instance.kind) ? (loaders ? loaderChoice || null : instance.loaderVersion) : null;
    saving = true;
    try {
      const i = await api.instanceUpdate(instance.key, {
        name: name.trim(),
        kind: instance.kind,
        minecraftVersion: instance.minecraftVersion,
        loaderVersion,
        loaderPinned: pinned && loaderVersion !== null,
        lumoraClient: lumoraAvailable ? lumora : instance.lumoraClient,
        javaPath: javaPath.trim() || null,
        maxMemoryMb: ownMemory ? maxMemory : null,
        minMemoryMb: ownMemory ? minMemory : null,
        windowWidth: w,
        windowHeight: h,
        jvmArgs: jvm.trim().split(/\s+/).filter((a) => a),
        group: instance.group,
      });
      load(i);
      onchanged(i);
      info = t("instance.settings.saved");
    } catch (e) {
      error = te(e);
    } finally {
      saving = false;
    }
  }

  let entries = $derived<MenuEntry[]>([
    { icon: "check", text: t("instances.action.select"), action: onselect },
    { icon: "copy", text: t("instances.action.duplicate"), action: onduplicate },
    { icon: "refresh", text: t("instance.repair"), action: onrepair },
    "separator",
    { icon: "archive", text: t("backup.create"), action: backupNow },
    { icon: "clock", text: t("backup.manage"), action: () => (tools = "backups") },
    { icon: "download", text: t("export.title"), action: () => (tools = "export") },
    ...(instance.builtIn
      ? []
      : ([
          { icon: "edit", text: t("instances.action.rename"), action: onrename },
          "separator",
          { icon: "trash", text: t("instances.action.delete"), action: ondelete },
        ] as MenuEntry[])),
  ]);
</script>

<div class="view" class:fill={tab === "log"}>
  <button class="borderless back" onclick={onback}>{t("instance.back")}</button>

  <div class="head">
    <InstanceIcon {instance} size={64} />
    <div class="text">
      <div class="heading">{instance.name}</div>
      <div class="line">
        <span class="kind" style:background={rgb(kindColor(instance.kind), 50 / 255)} style:color={rgb(brighter(kindColor(instance.kind)))}>
          {instance.kindLabel}
        </span>
        <span class="muted">{summary(instance)}</span>
        <span class="muted">· {lastPlayed(instance)}</span>
      </div>
    </div>
    <div class="actions">
      <button class="primary with-icon" onclick={onplay}><Icon kind="play" size={14} />{t("instances.action.play")}</button>
      <button class="with-icon" onclick={() => api.instanceOpenFolder(instance.key).catch((e) => (failure = { title: t("common.open_folder"), text: te(e) }))}>
        <Icon kind="folder" size={14} />{t("common.open_folder")}
      </button>
      <button
        class="icon-only"
        title={t("instance.more")}
        aria-label={t("instance.more")}
        onclick={(e) => {
          const r = (e.currentTarget as HTMLElement).getBoundingClientRect();
          menu = { x: r.left, y: r.bottom + 2 };
        }}><Icon kind="more" size={16} /></button>
    </div>
  </div>

  <TabBar
    tabs={[
      { id: "content", label: t("instance.tab.content") },
      { id: "settings", label: t("instance.tab.settings") },
      { id: "log", label: t("livelog.title") },
    ]}
    selected={tab}
    onselect={(id) => (tab = id)} />

  {#if tab === "content"}
    {#key instance.key + ":" + generation}<ContentTab {instance} {ondiscover} />{/key}
  {:else if tab === "log"}
    {#key instance.key}<LiveLog instance={instance.key} />{/key}
  {:else}
  <div class="body">
    {#if instance.builtIn}
      <div class="card calm">
        <div class="card-title">{t("instance.settings.builtin.title")}</div>
        <p class="hint text-block">{t("instance.settings.builtin.text")}</p>
      </div>
      {#if folder}
        <div class="card calm">
          <div class="card-title">{t("instance.settings.folder")}</div>
          <div class="modes">
            <button class="with-icon" class:on={!folder.own} title={t("instance.default.tip")} onclick={() => setFolder(false, folder!.sharedSettings)}>
              <Icon kind="folder" size={14} />{t("instance.default")}
            </button>
            <button class="with-icon" class:on={folder.own} title={t("instance.own.tip")} onclick={() => setFolder(true, folder!.sharedSettings)}>
              <Icon kind="archive" size={14} />{t("instance.own")}
            </button>
          </div>
          {#if instance.kind === "lumora"}
            <label class="check">
              <input type="checkbox" checked={folder.sharedSettings} onchange={(e) => setFolder(folder!.own, e.currentTarget.checked)} />
              {t("instance.share_settings")}
            </label>
          {/if}
          <div class="where" title={t("instance.config_dir", folder.configDir)}>{t("instance.game_dir", folder.gameDir)}</div>
        </div>
      {/if}
    {:else}
      <div class="card calm">
        <div class="card-title">{t("instance.settings.general")}</div>
        <div class="caption">{t("instance.settings.name")}</div>
        <input class="w420" bind:value={name} maxlength={200} />
        <div class="caption">{t("instance.settings.icon")}</div>
        <div class="row">
          <InstanceIcon {instance} size={40} />
          <button class="with-icon" onclick={chooseIcon}><Icon kind="image" size={14} />{t("instance.settings.icon.choose")}</button>
        </div>
        {#if modded(instance.kind)}
          <div class="caption">{t("instance.settings.loader_version", instance.kindLabel)}</div>
          <select class="w420" bind:value={loaderChoice} disabled={!loaders}>
            {#if loaders}
              <option value="">{t("instance.settings.loader.recommended")}</option>
              {#each loaders as v (v.version)}
                <option value={v.version}>{v.label + (v.recommended ? " ★" : v.stable ? "" : ` (${t("version.channel.beta")})`)}</option>
              {/each}
            {:else}
              <option value={loaderChoice}>{loaderOffline ? (instance.loaderVersion ?? t("instance.settings.loader.offline")) : t("common.loading")}</option>
            {/if}
          </select>
          <label class="check"><input type="checkbox" bind:checked={pinned} />{t("instance.settings.pin")}</label>
          {#if lumoraAvailable}
            <label class="check" title={t("create.lumora_client.tip")}><input type="checkbox" bind:checked={lumora} />{t("create.lumora_client")}</label>
          {:else}
            <p class="hint small">{t("instance.settings.lumora_unavailable", instance.kindLabel, instance.minecraftVersion)}</p>
          {/if}
        {/if}
      </div>

      <div class="card calm">
        <div class="card-title">{t("instance.settings.java_memory")}</div>
        <p class="hint text-block">{t("instance.settings.java_memory.hint")}</p>
        <div class="caption">{t("instance.settings.java")}</div>
        <div class="row">
          <input class="java" bind:value={javaPath} placeholder={t("instance.settings.java.auto")} spellcheck="false" />
          <button class="with-icon" onclick={browseJava}><Icon kind="folder" size={14} />{t("common.browse")}</button>
        </div>
        <div class="caption">{t("instance.settings.memory")}</div>
        <label class="check"><input type="checkbox" bind:checked={ownMemory} />{t("instance.settings.memory.own")}</label>
        <div class="row">
          <span>{t("instance.settings.memory.max")}</span>
          <input class="num" type="number" min="1024" max="65536" step="512" bind:value={maxMemory} disabled={!ownMemory} />
          <span>{t("instance.settings.memory.min")}</span>
          <input class="num" type="number" min="256" max="65536" step="256" bind:value={minMemory} disabled={!ownMemory} />
          <span class="muted">MB</span>
        </div>
        <div class="caption">{t("instance.settings.window")}</div>
        <div class="row">
          <input class="size" bind:value={width} placeholder="auto" />
          <span class="muted">×</span>
          <input class="size" bind:value={height} placeholder="auto" />
        </div>
        <div class="caption">{t("instance.settings.jvm_args")}</div>
        <input class="jvm" bind:value={jvm} placeholder="-XX:+UseG1GC" spellcheck="false" />
      </div>

      <div class="error">{error || " "}</div>
      <div>
        <button class="primary with-icon" disabled={saving} onclick={save}><Icon kind="check" size={14} />{t("common.save")}</button>
      </div>
    {/if}
  </div>
  {/if}
</div>

{#if menu}
  <ContextMenu x={menu.x} y={menu.y} {entries} onclose={() => (menu = null)} />
{/if}
{#if tools === "backups"}
  <BackupsDialog {instance} onclose={() => (tools = null)} onrestored={() => { tools = null; generation++; info = t("backup.restored"); }} />
{:else if tools === "export"}
  <ExportDialog {instance} onclose={() => (tools = null)} ondone={(text) => { tools = null; info = text; }} />
{/if}
{#if info}
  <MessageDialog title={t("nav.instances")} text={info} kind="info" options={[t("common.ok")]} onchoose={() => (info = null)} />
{/if}
{#if failure}
  <MessageDialog title={failure.title} text={failure.text} options={[t("common.close")]} onchoose={() => (failure = null)} />
{/if}

<style>
  .view {
    display: flex;
    flex-direction: column;
    gap: 14px;
    min-height: 0;
  }
  .view.fill {
    height: 100%;
  }
  .back {
    align-self: flex-start;
    margin-bottom: -6px;
  }
  .head {
    display: flex;
    align-items: center;
    gap: 16px;
  }
  .text {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .text .heading {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .line {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 13px;
    flex-wrap: wrap;
  }
  .kind {
    padding: 4px 10px;
    font-size: 11.5px;
    font-weight: 700;
    border-radius: 999px;
  }
  :global(:root.pixel) .kind {
    border-radius: 0;
  }
  .actions {
    display: flex;
    gap: 8px;
    flex: none;
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
  .icon-only {
    width: 34px;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .body {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  .card.calm:hover {
    border-color: var(--border);
  }
  .card-title {
    font-size: 15px;
    font-weight: 700;
  }
  .text-block {
    margin: 6px 0 0;
    line-height: 1.4;
  }
  .hint.small {
    margin: 6px 0 0;
    font-size: 12px;
  }
  .caption {
    margin: 12px 0 6px;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
  }
  .row {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 13px;
  }
  input,
  select {
    height: 34px;
  }
  .w420 {
    width: 100%;
    max-width: 420px;
    display: block;
  }
  .java {
    width: 360px;
  }
  .num {
    width: 96px;
  }
  .size {
    width: 72px;
  }
  .jvm {
    width: 100%;
    max-width: 460px;
  }
  .check {
    display: flex;
    align-items: center;
    gap: 7px;
    margin-top: 8px;
    font-size: 13px;
    width: fit-content;
    cursor: pointer;
  }
  .modes {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 6px;
    max-width: 520px;
    margin-top: 8px;
  }
  .modes button {
    justify-content: center;
    height: 34px;
    font-size: 12.5px;
    font-weight: 700;
  }
  .modes button.on {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--on-accent);
  }
  .where {
    margin-top: 6px;
    font-size: 11.5px;
    color: var(--muted);
    overflow-wrap: anywhere;
  }
  .error {
    font-size: 12.5px;
    color: var(--fail);
  }
</style>
