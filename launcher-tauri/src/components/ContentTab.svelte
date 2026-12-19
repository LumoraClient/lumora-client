<script lang="ts">
  // The "Inhalte" tab of an instance as the Swing launcher's InstanceView content: sections mods, Lumora addons,
  // resource packs, shaders, updates and worlds with counts; filter, "Datei hinzufügen …" and "Inhalte hinzufügen";
  // conflicts card; bulk bar (all on / off, export, copy to another instance, remove selected); one row per file with
  // pick box, icon, name, version · file · size, origin chip, switch and menu. Updates: all / one / pin. Worlds with
  // their data packs.
  import { onMount } from "svelte";
  import type { InstanceInfo } from "../lib/api";
  import {
    content,
    platformLabel,
    size,
    tm,
    type Addon,
    type ContentInstance,
    type ContentList,
    type Counts,
    type FilesResult,
    type Item,
    type ProjectType,
    type Update,
    type World,
  } from "../lib/content";
  import { t, te, tn } from "../lib/i18n";
  import { modded } from "../lib/instanceUi";
  import { play } from "../lib/play.svelte";
  import { packs } from "../lib/packs";
  import { importFlow } from "../lib/importFlow.svelte";
  import ContextMenu, { type MenuEntry } from "./ContextMenu.svelte";
  import Icon from "./Icon.svelte";
  import MessageDialog from "./MessageDialog.svelte";
  import RemoteIcon from "./RemoteIcon.svelte";
  import ToggleSwitch from "./ToggleSwitch.svelte";

  let {
    instance,
    ondiscover,
  }: {
    instance: InstanceInfo;
    /** "Inhalte hinzufügen" / "In Entdecken zeigen": the Discover page for this instance. */
    ondiscover: (type: ProjectType, project?: { platform: string; id: string } | null) => void;
  } = $props();

  const TYPE_OF: Record<string, ProjectType> = { mods: "mod", resourcepacks: "resourcepack", shaderpacks: "shader" };

  let sections = $derived([
    ...(modded(instance.kind) ? ["mods"] : []),
    ...(instance.kind === "lumora" ? ["addons"] : []),
    "resourcepacks",
    ...(modded(instance.kind) ? ["shaderpacks"] : []),
    "updates",
    "worlds",
  ]);
  let section = $state("");
  let counts = $state<Counts | null>(null);
  let filter = $state("");
  let list = $state<ContentList | null>(null);
  let addons = $state<Addon[] | null>(null);
  let worlds = $state<World[] | null>(null);
  let updates = $state<Update[] | null>(null);
  let curseforge = $state(true);
  let updateStatus = $state(" ");
  let updating = $state(false);
  // "Vorher Sicherung erstellen": not for a built-in instance in the shared standard folder
  let backupFirst = $state(true);
  let canBackup = $state(false);
  let selected = $state<string[]>([]);
  let loading = $state(true);
  let generation = 0;

  let menu = $state<{ x: number; y: number; entries: MenuEntry[] } | null>(null);
  let message = $state<{ title: string; text: string; kind?: "error" | "info" | "warning"; options?: string[]; then?: (i: number) => void } | null>(null);
  let transfer = $state<{ items: Item[]; targets: ContentInstance[]; to: string } | null>(null);
  let worldChoice = $state<{ worlds: World[]; folder: string; then: (folder: string | null) => void } | null>(null);

  let type = $derived(TYPE_OF[section] ?? null);
  let q = $derived(filter.trim().toLowerCase());
  let items = $derived((list?.items ?? []).filter((i) => !q || i.name.toLowerCase().includes(q) || i.fileName.toLowerCase().includes(q)));

  const countOf = (id: string): number | null => (counts && id in counts ? (counts as unknown as Record<string, number>)[id] : null);

  async function load() {
    const gen = ++generation;
    loading = true;
    content.counts(instance.key).then((c) => (counts = c)).catch(() => {});
    try {
      if (type) {
        const l = await content.list(instance.key, section);
        if (gen === generation) list = l;
      } else if (section === "addons") {
        const a = await content.addons(instance.key);
        if (gen === generation) addons = a;
      } else if (section === "worlds") {
        const w = await content.worlds(instance.key);
        if (gen === generation) worlds = w;
      } else if (section === "updates") {
        updates = null;
        curseforge = (await content.settings().catch(() => null))?.curseforge ?? true;
        const u = await content.updates(instance.key);
        if (gen === generation) updates = u;
      }
    } catch (e) {
      if (gen === generation) failed(t("common.failed"), te(e));
    } finally {
      if (gen === generation) loading = false;
    }
  }

  function choose(id: string) {
    section = id;
    selected = [];
    list = null;
    addons = null;
    worlds = null;
    load();
  }

  function failed(title: string, text: string) {
    message = { title, text };
  }

  function info(text: string) {
    message = { title: t("nav.instances"), text, kind: "info", options: [t("common.ok")] };
  }

  function confirm(title: string, text: string, then: () => void) {
    message = { title, text, kind: "warning", options: [t("common.ok"), t("common.cancel")], then: (i) => i === 0 && then() };
  }

  async function setEnabled(keys: string[], on: boolean) {
    if (!type) return;
    try {
      const failedFiles = await content.setEnabled(instance.key, type, keys, on);
      if (failedFiles.length) failed(t("instance.switch_failed"), failedFiles.join("\n"));
    } catch (e) {
      failed(t("instance.switch_failed"), te(e));
    }
    load();
  }

  function remove(item: Item) {
    confirm(t("instance.item.remove"), t("instance.item.remove.confirm", item.name), async () => {
      try {
        const f = await content.remove(instance.key, item.type, [item.key]);
        if (f.length) failed(t("instance.item.remove.failed"), f.join("\n"));
      } catch (e) {
        failed(t("instance.item.remove.failed"), te(e));
      }
      selected = selected.filter((k) => k !== item.key);
      load();
    });
  }

  function removeSelected() {
    if (!type) return;
    const keys = [...selected];
    confirm(t("instance.item.remove"), t("instance.remove_selected.confirm", keys.length), async () => {
      const f = await content.remove(instance.key, type!, keys).catch((e) => [te(e)]);
      if (f.length) failed(t("instance.item.remove.failed"), f.join("\n"));
      selected = [];
      load();
    });
  }

  async function exportSelected() {
    if (!type) return;
    try {
      const n = await content.export(instance.key, type, selected);
      if (n !== null) info(t("selection.export.done", n, selected.length - n));
    } catch (e) {
      failed(t("selection.export"), te(e));
    }
  }

  async function startTransfer() {
    const chosen = (list?.items ?? []).filter((i) => selected.includes(i.key));
    const targets = (await content.instances(null).catch(() => [] as ContentInstance[])).filter((i) => i.key !== instance.key);
    if (!targets.length || !chosen.length) return;
    transfer = { items: chosen, targets, to: targets[0].key };
  }

  async function doTransfer() {
    const tr = transfer;
    if (!tr || !type) return;
    transfer = null;
    const to = tr.targets.find((x) => x.key === tr.to);
    try {
      const r = await content.transfer(instance.key, type, tr.items.map((i) => i.key), tr.to);
      const done = t(r.added.length === 1 ? "merge.content.done.one" : "merge.content.done.other", r.added.length, to?.name ?? "");
      info(done + (r.refused.length ? `\n\n${t("merge.skipped")}\n${r.refused.map(tm).join("\n")}` : ""));
      selected = [];
      load();
    } catch (e) {
      failed(t("merge.failed"), te(e));
    }
  }

  function itemMenu(e: MouseEvent, item: Item) {
    const r = (e.currentTarget as HTMLElement).getBoundingClientRect();
    const entries: MenuEntry[] = [];
    if (item.platform && item.projectId) {
      entries.push({ icon: "info", text: t("instance.item.details"), action: () => ondiscover(item.type, { platform: item.platform!, id: item.projectId! }) });
      entries.push({ icon: "globe", text: t("instance.item.page"), action: () => content.openPage(item.platform!, item.type, item.projectId!).catch(() => {}) });
    }
    entries.push({ icon: "folder", text: t("instance.item.show"), action: () => content.reveal(instance.key, item.type, item.key).catch((x) => failed(t("instance.item.show"), te(x))) });
    entries.push({
      icon: "lock",
      text: t(item.pinned ? "updates.unpin" : "updates.pin"),
      action: async () => {
        await content.setPinned(instance.key, item.type, item.key, !item.pinned).catch((x) => failed(t("updates.pin"), te(x)));
        load();
      },
    });
    if (item.depends.length) {
      entries.push({ icon: "puzzle", text: t("instance.item.dependencies"), action: () => (message = { title: t("instance.item.dependencies"), text: item.depends.join("\n"), kind: "info", options: [t("common.ok")] }) });
    }
    entries.push("separator");
    entries.push({ icon: "trash", text: t("instance.item.remove"), action: () => remove(item) });
    menu = { x: r.left, y: r.bottom + 2, entries };
  }

  // ---- local files

  function report(r: FilesResult) {
    if (r.refused.length) failed(t("instance.add_file.problems"), r.refused.map(tm).join("\n"));
    else if (r.added.length) info(`${tn("instance.add_file.done", r.added.length)} → ${instance.name}`);
  }

  function askWorld(list: World[]): Promise<string | null> {
    return new Promise((resolve) => (worldChoice = { worlds: list, folder: list[0].folder, then: resolve }));
  }

  async function addFile() {
    addPaths(await content.pickFiles().catch(() => [] as string[]));
  }

  // mods and packs dropped on the window for this instance
  $effect(() => {
    const p = importFlow.pending;
    if (p && p.instance === instance.key) {
      importFlow.pending = null;
      addPaths(p.paths);
    }
  });

  async function addPaths(paths: string[]) {
    if (!paths.length) return;
    try {
      const kinds = await content.classify(paths);
      let world: string | null = null;
      if (kinds.some((k) => k.kind === "datapack")) {
        const ws = await content.worlds(instance.key).catch(() => [] as World[]);
        if (ws.length) world = await askWorld(ws);
      }
      const r = await content.addFiles(instance.key, paths, world, []);
      if (r.existing.length) {
        const again = paths.filter((p) => r.existing.some((n) => p.endsWith(n)));
        confirm(t("instance.add_file"), t("instance.add_file.replace", r.existing.join(", ")), async () => {
          const r2 = await content.addFiles(instance.key, again, world, r.existing);
          report({ added: [...r.added, ...r2.added], refused: [...r.refused, ...r2.refused], existing: [] });
          load();
        });
      } else {
        report(r);
      }
    } catch (e) {
      failed(t("instance.add_file.problems"), te(e));
    }
    load();
  }

  async function addDatapacks(w: World) {
    const paths = await content.pickFiles().catch(() => [] as string[]);
    if (!paths.length) return;
    try {
      const kinds = await content.classify(paths);
      const packs = kinds.filter((k) => k.kind === "datapack").map((k) => k.path);
      const refused = kinds.filter((k) => k.kind !== "datapack").map((k) => t("instance.add_file.refused", k.name, t("instance.file_kind.unknown")));
      const r = packs.length ? await content.addFiles(instance.key, packs, w.folder, []) : { added: [], refused: [], existing: [] };
      const problems = [...refused, ...r.refused.map(tm)];
      if (problems.length) failed(t("instance.add_file.problems"), problems.join("\n"));
    } catch (e) {
      failed(t("instance.add_file.problems"), te(e));
    }
    load();
  }

  function removeDatapack(w: World, name: string) {
    confirm(t("instance.item.remove"), t("world.datapacks.remove.confirm", name, w.name), async () => {
      await content.removeDatapack(instance.key, w.folder, name).catch((e) => failed(t("instance.item.remove.failed"), te(e)));
      load();
    });
  }

  // ---- updates

  async function applyUpdates(list: Update[]) {
    if (play.running.some((g) => g.instanceId === instance.key)) {
      failed(t("updates.title"), t("instances.error.running"));
      return;
    }
    updating = true;
    if (canBackup && backupFirst) {
      updateStatus = t("backup.running");
      try {
        await packs.backup(instance.key);
      } catch (e) {
        updating = false;
        updateStatus = " ";
        failed(t("backup.failed"), te(e));
        return;
      }
    }
    updateStatus = list.length === 1 ? t("updates.updating", list[0].title) : t("updates.running");
    try {
      const r = await content.applyUpdates(
        instance.key,
        list.map((u) => ({ platform: u.platform, projectId: u.latest.projectId, versionId: u.latest.id, type: u.type })),
      );
      updateStatus = tn("updates.done", list.length - r.failed.length);
      if (r.failed.length) {
        const title = (id: string) => list.find((u) => u.latest.projectId === id)?.title ?? id;
        failed(t("updates.failed"), r.failed.map(([id, e]) => `${title(id)}: ${te(e)}`).join("\n"));
      }
    } catch (e) {
      updateStatus = " ";
      failed(t("updates.failed"), te(e));
    }
    updating = false;
    load();
  }

  async function pinUpdate(u: Update) {
    await content.setPinned(instance.key, u.type, u.key, true).catch((e) => failed(t("updates.pin"), te(e)));
    load();
  }

  function plain(log: string | null): string {
    if (!log || !log.trim()) return "";
    const p = log.replace(/<[^>]{0,500}>/g, " ").replace(/[#*`_>]+/g, "").replace(/\s+/g, " ").trim();
    return p.length > 220 ? p.substring(0, 219) + "…" : p;
  }

  const date = (ms: number | null) => (ms ? new Date(ms).toLocaleDateString(navigator.language, { dateStyle: "medium" }) : "");
  const dateTime = (ms: number | null) => (ms ? new Date(ms).toLocaleString(navigator.language, { dateStyle: "medium", timeStyle: "short" }) : "");

  onMount(() => {
    packs.backupSupported(instance.key).then((b) => (canBackup = b)).catch(() => {});
    section = sections[0];
    load();
  });
</script>

<div class="tab">
  <div class="bar">
    <div class="segmented">
      {#each sections as id (id)}
        {@const n = id === "updates" ? null : countOf(id)}
        <button class:on={section === id} onclick={() => choose(id)}>{t(`instance.section.${id}`) + (n === null ? "" : ` (${n})`)}</button>
      {/each}
    </div>
    <div class="right">
      <label class="filter">
        <Icon kind="search" size={16} color="var(--muted)" />
        <input bind:value={filter} placeholder={t("instance.filter")} spellcheck="false" />
        {#if filter}<button class="clear borderless" aria-label="×" onclick={() => (filter = "")}><Icon kind="x" size={13} /></button>{/if}
      </label>
      {#if type}
        <button class="with-icon" onclick={addFile}><Icon kind="plus" size={14} />{t("instance.add_file")}</button>
        <button class="primary with-icon" onclick={() => ondiscover(type!)}><Icon kind="compass" size={14} />{t("instance.add_content")}</button>
      {/if}
    </div>
  </div>

  <div class="list">
    {#if type}
      {#if !list}
        <div class="muted">{t("common.loading")}</div>
      {:else}
        {#if list.problems.length}
          <div class="card problems">
            <div class="ptitle"><Icon kind="alert" size={16} />{tn("instance.problems", list.problems.length)}</div>
            {#each list.problems as p, i (i)}
              <div class="ptext">• {tm(p.text)}</div>
              {#if p.hint && p.hint.key}<div class="phint">{tm(p.hint)}</div>{/if}
            {/each}
          </div>
        {/if}
        {#if list.items.length}
          <div class="bulk">
            <button class="with-icon" onclick={() => setEnabled(list!.items.map((i) => i.key), true)}><Icon kind="check" size={14} />{t("instance.enable_all")}</button>
            <button class="with-icon" onclick={() => setEnabled(list!.items.map((i) => i.key), false)}><Icon kind="x" size={13} />{t("instance.disable_all")}</button>
            {#if selected.length}
              <button class="with-icon" onclick={exportSelected}><Icon kind="download" size={14} />{t("selection.export")}</button>
              <button class="with-icon" onclick={startTransfer}><Icon kind="copy" size={14} />{t("selection.transfer")}</button>
              <button class="danger with-icon" onclick={removeSelected}><Icon kind="trash" size={14} />{t("instance.remove_selected", selected.length)}</button>
            {/if}
          </div>
        {:else}
          <div class="card calm empty">{t(`instance.empty.${section}`)}</div>
        {/if}
        {#each items as item (item.key)}
          <div class="card row" title={item.description ? (item.description.length > 200 ? item.description.substring(0, 199) + "…" : item.description) : undefined}>
            <input
              type="checkbox"
              checked={selected.includes(item.key)}
              onchange={(e) => (selected = e.currentTarget.checked ? [...selected, item.key] : selected.filter((k) => k !== item.key))} />
            <RemoteIcon local={item.icon} url={item.iconUrl} title={item.name} size={36} />
            <div class="text">
              <div class="name" class:off={!item.enabled}>{item.name}</div>
              <div class="sub">{(item.version ? `${item.version} · ` : "") + `${item.fileName} · ${size(item.size)}`}</div>
            </div>
            {#if item.platform}
              <span class="chip">{item.dependency ? t("instance.dependency") : platformLabel(item.platform)}</span>
            {:else}
              <span class="chip local">{t("instance.local_file")}</span>
            {/if}
            <ToggleSwitch checked={item.enabled} title={t(item.enabled ? "instance.switch_off" : "instance.switch_on")} onchange={(on) => setEnabled([item.key], on)} />
            <button class="icon-only" aria-label={t("instance.more")} title={t("instance.more")} onclick={(e) => itemMenu(e, item)}><Icon kind="more" size={16} /></button>
          </div>
        {/each}
      {/if}
    {:else if section === "addons"}
      <div class="hint">{t("instance.addons.hint")}</div>
      {#if addons && addons.length === 0}<div class="card calm empty">{t("instance.empty.addons")}</div>{/if}
      {#each (addons ?? []).filter((a) => !q || a.fileName.toLowerCase().includes(q)) as a (a.fileName)}
        <div class="card row">
          <RemoteIcon title={a.name} size={36} color="var(--accent)" />
          <div class="text">
            <div class="name" class:off={!a.enabled}>{a.name}</div>
            <div class="sub">{t("instance.addon.native")} · {size(a.size)}</div>
          </div>
          <ToggleSwitch
            checked={a.enabled}
            title={t(a.enabled ? "instance.switch_off" : "instance.switch_on")}
            onchange={async (on) => {
              await content.setAddonEnabled(instance.key, a.fileName, on).catch((e) => failed(t("instance.switch_failed"), te(e)));
              load();
            }} />
        </div>
      {/each}
    {:else if section === "updates"}
      <div class="bulk">
        {#if updates && updates.length}
          <button class="primary with-icon" disabled={updating} onclick={() => applyUpdates(updates!)}><Icon kind="download" size={14} />{t("updates.all", updates.length)}</button>
        {/if}
        <button class="with-icon" disabled={updating} onclick={load}><Icon kind="refresh" size={14} />{t("updates.check")}</button>
        <label class="check" title={canBackup ? "" : t("backup.error.standard")}>
          <input type="checkbox" bind:checked={backupFirst} disabled={updating || !canBackup} />{t("updates.backup_first")}
        </label>
      </div>
      <div class="status">{updateStatus}</div>
      {#if !updates}
        <div class="muted">{loading ? t("common.loading") : ""}</div>
      {:else if updates.length === 0}
        <div class="card calm empty">{t("updates.none") + (curseforge ? "" : " " + t("updates.none.curseforge"))}</div>
      {:else}
        {#each updates as u (u.key)}
          <div class="card row update">
            <div class="text">
              <div class="name">{u.title}</div>
              <div class="sub">{`${u.current ?? "?"}  →  ${u.latest.number}` + (u.latest.published ? ` · ${date(u.latest.published)}` : "") + ` · ${platformLabel(u.platform)}`}</div>
              {#if plain(u.latest.changelog)}<div class="log">{plain(u.latest.changelog)}</div>{/if}
            </div>
            <button class="with-icon" disabled={updating} onclick={() => pinUpdate(u)}><Icon kind="lock" size={14} />{t("updates.pin")}</button>
            <button class="primary with-icon" disabled={updating} onclick={() => applyUpdates([u])}><Icon kind="download" size={14} />{t("updates.one")}</button>
          </div>
        {/each}
      {/if}
    {:else if section === "worlds"}
      {#if worlds && worlds.length === 0}<div class="card calm empty">{t("instance.empty.worlds")}</div>{/if}
      {#each (worlds ?? []).filter((w) => !q || w.name.toLowerCase().includes(q)) as w (w.folder)}
        <div class="card world">
          <div class="row-inner">
            <RemoteIcon local={w.icon} title={w.name} size={40} color="var(--accent-2)" />
            <div class="text">
              <div class="name">{w.name}</div>
              <div class="sub">{t(`gamemode.${w.mode}`) + (w.hardcore ? " · Hardcore" : "") + (w.lastPlayed ? ` · ${dateTime(w.lastPlayed)}` : "")}</div>
            </div>
            <button class="icon-only" title={t("common.open_folder")} aria-label={t("common.open_folder")} onclick={() => content.openFolder(instance.key, "worlds", w.folder).catch((e) => failed(t("common.open_folder"), te(e)))}>
              <Icon kind="folder" size={15} />
            </button>
          </div>
          <div class="packs">
            <div class="packs-head">
              <span class="packs-count">{tn("world.datapacks", w.datapacks.length)}</span>
              <button class="with-icon small-btn" onclick={() => addDatapacks(w)}><Icon kind="plus" size={13} />{t("world.datapacks.add")}</button>
              <button class="with-icon small-btn" onclick={() => ondiscover("datapack")}><Icon kind="compass" size={13} />{t("world.datapacks.find")}</button>
            </div>
            {#each w.datapacks as p (p)}
              <div class="pack">
                <span>• {p}</span>
                <button class="icon-only tiny" title={t("instance.item.remove")} aria-label={t("instance.item.remove")} onclick={() => removeDatapack(w, p)}><Icon kind="trash" size={13} /></button>
              </div>
            {/each}
          </div>
        </div>
      {/each}
    {/if}
  </div>
</div>

{#if menu}
  <ContextMenu x={menu.x} y={menu.y} entries={menu.entries} onclose={() => (menu = null)} />
{/if}
{#if transfer}
  <div class="backdrop" role="presentation">
    <div class="dialog card" role="dialog" aria-modal="true" aria-label={t("selection.transfer")}>
      <div class="dtitle">{t("selection.transfer")}</div>
      <div>{tn("selection.transfer.text", transfer.items.length)}</div>
      <select bind:value={transfer.to}>
        {#each transfer.targets as x (x.key)}<option value={x.key}>{`${x.name} (${x.kindLabel} ${x.minecraftVersion})`}</option>{/each}
      </select>
      <div class="buttons">
        <button class="primary" onclick={doTransfer}>{t("common.ok")}</button>
        <button onclick={() => (transfer = null)}>{t("common.cancel")}</button>
      </div>
    </div>
  </div>
{/if}
{#if worldChoice}
  <div class="backdrop" role="presentation">
    <div class="dialog card" role="dialog" aria-modal="true" aria-label={t("drop.title")}>
      <div class="dtitle">{t("drop.title")}</div>
      <div>{t("drop.datapack.world")}</div>
      <select bind:value={worldChoice.folder}>
        {#each worldChoice.worlds as w (w.folder)}<option value={w.folder}>{w.name}</option>{/each}
      </select>
      <div class="buttons">
        <button
          class="primary"
          onclick={() => {
            const c = worldChoice!;
            worldChoice = null;
            c.then(c.folder);
          }}>{t("common.ok")}</button>
        <button
          onclick={() => {
            const c = worldChoice!;
            worldChoice = null;
            c.then(null);
          }}>{t("common.cancel")}</button>
      </div>
    </div>
  </div>
{/if}
{#if message}
  <MessageDialog
    title={message.title}
    text={message.text}
    kind={message.kind ?? "error"}
    options={message.options ?? [t("common.close")]}
    onchoose={(i) => {
      const m = message!;
      message = null;
      m.then?.(i);
    }} />
{/if}

<style>
  .tab {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .bar {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 10px;
    flex-wrap: wrap;
  }
  .right {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .segmented {
    display: flex;
    gap: 6px;
    flex-wrap: wrap;
  }
  .segmented button {
    height: 34px;
    font-size: 13px;
    font-weight: 700;
  }
  .segmented button.on {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--on-accent);
  }
  .filter {
    display: flex;
    align-items: center;
    gap: 6px;
    width: 200px;
    height: 34px;
    padding: 0 8px 0 10px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: var(--arc);
  }
  .filter:focus-within {
    border-color: color-mix(in srgb, var(--accent) 63%, transparent);
  }
  .filter input {
    flex: 1;
    min-width: 0;
    border: none;
    background: transparent;
    padding: 0;
    height: 30px;
    min-height: 0;
    clip-path: none;
  }
  .clear {
    padding: 2px;
    min-height: 0;
    color: var(--muted);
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
    flex: none;
  }
  .list {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .problems {
    border-color: color-mix(in srgb, var(--warn) 63%, transparent);
    display: flex;
    flex-direction: column;
    gap: 6px;
    margin-bottom: 4px;
  }
  .ptitle {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 14px;
    font-weight: 700;
    color: var(--warn);
  }
  .ptext {
    font-size: 13px;
    line-height: 1.4;
  }
  .phint {
    margin-top: -4px;
    padding-left: 12px;
    font-size: 12.5px;
    color: var(--muted);
  }
  .bulk {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
    margin-bottom: 2px;
  }
  .bulk .check {
    display: flex;
    align-items: center;
    gap: 6px;
    margin-left: 6px;
    font-size: 13px;
    cursor: pointer;
  }
  .empty {
    font-size: 13px;
    color: var(--muted);
    line-height: 1.4;
  }
  .card.calm:hover {
    border-color: var(--border);
  }
  .row {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 8px 12px 8px 10px;
  }
  .text {
    flex: 1;
    min-width: 0;
  }
  .name {
    font-size: 14px;
    font-weight: 700;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .name.off {
    color: var(--muted);
  }
  .sub {
    font-size: 12px;
    color: var(--muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .chip.local {
    background: color-mix(in srgb, var(--muted) 20%, transparent);
    color: var(--muted);
  }
  .hint {
    font-size: 13px;
    color: var(--muted);
    margin-bottom: 4px;
  }
  .status {
    font-size: 12.5px;
    color: var(--muted);
  }
  .update {
    padding: 10px 12px;
  }
  .log {
    margin-top: 2px;
    font-size: 12px;
    color: var(--muted);
    line-height: 1.35;
  }
  .world {
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding: 10px 12px;
  }
  .row-inner {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .packs {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .packs-head {
    display: flex;
    align-items: center;
    gap: 6px;
  }
  .packs-count {
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .small-btn {
    min-height: 28px;
    height: 28px;
    padding: 0 10px;
    font-size: 12px;
  }
  .pack {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 12px;
  }
  .tiny {
    width: 26px;
    min-height: 24px;
    height: 24px;
  }
  .backdrop {
    position: fixed;
    inset: 0;
    z-index: 50;
    display: grid;
    place-items: center;
    background: rgba(0, 0, 0, 0.45);
  }
  .dialog {
    width: min(460px, calc(100vw - 80px));
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 18px 20px;
    box-shadow: 0 18px 50px rgba(0, 0, 0, 0.5);
  }
  .dialog select {
    height: 34px;
  }
  .dtitle {
    font-family: var(--display);
    font-size: 17px;
    font-weight: 700;
  }
  .buttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
  }
</style>
