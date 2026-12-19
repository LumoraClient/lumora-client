<script lang="ts">
  // "Instanzen", as the Swing launcher's InstancesPage: every instance in one place, the player's own (Vanilla,
  // Fabric, Quilt, Forge, NeoForge, Lumora), one group per origin, then the Lumora versions. Cards start the instance
  // directly or open its page; a right click offers the other actions. Search, sort and grid/list view are remembered.
  // "Importieren" takes modpack files, Lumora archives and other launchers' instances; dragging an instance card onto
  // another copies its mods or settings over, onto the copy zone duplicates it.
  import { onMount } from "svelte";
  import { api, type InstanceInfo } from "../lib/api";
  import type { ProjectType } from "../lib/content";
  import { t, te, tn } from "../lib/i18n";
  import { brighter, creator, importGroup, KIND_ORDER, kindColor, lastPlayed, modded, summary, versionKey } from "../lib/instanceUi";
  import { play } from "../lib/play.svelte";
  import ContextMenu, { type MenuEntry } from "../components/ContextMenu.svelte";
  import Icon from "../components/Icon.svelte";
  import InputDialog from "../components/InputDialog.svelte";
  import InstanceIcon from "../components/InstanceIcon.svelte";
  import InstanceTile from "../components/InstanceTile.svelte";
  import InstanceView from "../components/InstanceView.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";
  import { importFlow } from "../lib/importFlow.svelte";
  import { packs } from "../lib/packs";
  import { tm } from "../lib/content";

  const MAX_NAME = 64;
  const SORTS = ["recent", "name", "version", "loader"];

  let {
    open = $bindable(null),
    onplay,
    onrepair,
    oncreate,
    ondiscover,
  }: {
    /** Key of the instance whose page is shown, null for the list. */
    open?: string | null;
    onplay: (i: InstanceInfo) => void;
    onrepair: (i: InstanceInfo) => void;
    oncreate: () => void;
    ondiscover: (instance: string, type: ProjectType, project?: { platform: string; id: string } | null) => void;
  } = $props();

  let query = $state("");
  let sort = $state("recent");
  let view = $state("grid");
  let defaults = $state({ maxMemoryMb: 4096, minMemoryMb: 1024 });
  let menu = $state<{ x: number; y: number; i: InstanceInfo } | null>(null);
  let input = $state<{ title: string; text: string; value: string; done: (v: string) => void } | null>(null);
  let confirm = $state<{ title: string; text: string; done: () => void } | null>(null);
  let failure = $state<{ title: string; text: string } | null>(null);
  let notice = $state<string | null>(null);
  let importMenu = $state<{ x: number; y: number } | null>(null);
  let merge = $state<{ from: InstanceInfo; to: InstanceInfo } | null>(null);

  // ---- "Importieren"

  function importEntries(): MenuEntry[] {
    return [
      {
        icon: "archive",
        text: t("instances.import.file"),
        action: async () => {
          const p = await packs.pickFile().catch(() => null);
          if (p) importFlow.open([p], null);
        },
      },
      { icon: "download", text: t("instances.import.launcher"), action: () => (importFlow.step = { kind: "launcher", folder: null }) },
    ];
  }

  // ---- instance on instance (pointer dragging: HTML drag and drop belongs to file drops in the window)

  let drag = $state<{ from: InstanceInfo; x: number; y: number; over: string | null; zone: boolean } | null>(null);
  let pressed: { i: InstanceInfo; x: number; y: number } | null = null;

  function down(e: PointerEvent, i: InstanceInfo) {
    if (e.button !== 0) return;
    pressed = { i, x: e.clientX, y: e.clientY };
    window.addEventListener("pointermove", move);
    window.addEventListener("pointerup", up, { once: true });
  }

  function move(e: PointerEvent) {
    if (!pressed) return;
    if (!drag && Math.hypot(e.clientX - pressed.x, e.clientY - pressed.y) < 8) return;
    const at = document.elementFromPoint(e.clientX, e.clientY);
    const over = (at?.closest("[data-instance]") as HTMLElement | null)?.dataset.instance ?? null;
    drag = { from: pressed.i, x: e.clientX, y: e.clientY, over: over === pressed.i.key ? null : over, zone: !!at?.closest(".copy-zone") };
  }

  function up() {
    window.removeEventListener("pointermove", move);
    const d = drag;
    pressed = null;
    drag = null;
    if (!d) return;
    // the click that ends a drag opens nothing
    const swallow = (e: MouseEvent) => e.stopPropagation();
    window.addEventListener("click", swallow, { capture: true, once: true });
    setTimeout(() => window.removeEventListener("click", swallow, { capture: true }), 60);
    const to = d.over ? all.find((i) => i.key === d.over) : null;
    if (to) merge = { from: d.from, to };
    else if (d.zone) duplicate(d.from);
  }

  async function mergeChosen(n: number) {
    const m = merge!;
    merge = null;
    if (n === 0) {
      try {
        const r = await packs.mergeContent(m.from.key, m.to.key);
        const skipped = [...r.existing, ...r.refused.map(tm)];
        notice = tn("merge.content.done", r.added.length, m.to.name) + (skipped.length ? `\n\n${t("merge.skipped")}\n${skipped.join("\n")}` : "");
      } catch (e) {
        failure = { title: t("merge.failed"), text: te(e) };
      }
    } else if (n === 1) {
      const run = async () => {
        try {
          await packs.mergeSettings(m.from.key, m.to.key);
          notice = t("merge.settings.done", m.to.name);
        } catch (e) {
          failure = { title: t("merge.failed"), text: te(e) };
        }
      };
      const over = await packs.mergeOverwrites(m.from.key, m.to.key).catch(() => [] as string[]);
      if (over.length) confirm = { title: t("merge.settings"), text: t("merge.settings.confirm", over.join(", "), m.to.name), done: run };
      else run();
    } else if (n === 2) {
      duplicate(m.from);
    }
  }

  let all = $derived(play.instances);
  let selectedKey = $derived(play.instanceId);
  let detail = $derived(open ? (all.find((i) => i.key === open) ?? null) : null);

  onMount(async () => {
    play.refresh();
    try {
      const v = await api.instancesView();
      sort = v.sort;
      view = v.view;
      defaults = { maxMemoryMb: v.defaultMaxMemoryMb, minMemoryMb: v.defaultMinMemoryMb };
    } catch {
      // defaults stay
    }
  });

  function remember() {
    api.instancesSetView(sort, view).catch(() => {});
  }

  function compare(a: InstanceInfo, b: InstanceInfo): number {
    const byName = a.name.toLowerCase().localeCompare(b.name.toLowerCase());
    switch (sort) {
      case "name":
        return byName;
      case "version":
        return versionKey(b.minecraftVersion).localeCompare(versionKey(a.minecraftVersion));
      case "loader":
        return KIND_ORDER.indexOf(a.kind) - KIND_ORDER.indexOf(b.kind) || byName;
      default:
        return b.lastPlayed - a.lastPlayed;
    }
  }

  let shown = $derived.by(() => {
    const q = query.trim().toLowerCase();
    return all
      .filter((i) => !q || i.name.toLowerCase().includes(q) || i.minecraftVersion.includes(q) || i.kindLabel.toLowerCase().includes(q))
      .sort(compare);
  });

  /** Own instances first, then one group per origin ("Importiert aus CurseForge" …), then the Lumora versions. */
  let sections = $derived.by(() => {
    const own = shown.filter((i) => !i.builtIn);
    const groups = new Map<string, InstanceInfo[]>();
    for (const i of own) {
      const g = importGroup(i) ?? "";
      groups.set(g, [...(groups.get(g) ?? []), i]);
    }
    const out: { title: string; hint: string; list: InstanceInfo[] }[] = [];
    const mine = groups.get("");
    groups.delete("");
    if (mine) out.push({ title: t("instances.section.own"), hint: tn("instances.count", mine.length), list: mine });
    for (const [g, list] of groups) out.push({ title: t("instances.section.imported", g), hint: tn("instances.count", list.length), list });
    const builtIn = shown.filter((i) => i.builtIn);
    if (builtIn.length) out.push({ title: t("instances.section.lumora"), hint: t("instances.section.lumora.hint"), list: builtIn });
    return out;
  });

  let ownCount = $derived(all.filter((i) => !i.builtIn).length);

  async function changed(selectKey?: string) {
    await play.refresh();
    if (selectKey) open = selectKey;
  }

  function select(i: InstanceInfo) {
    play.choose(i.key);
  }

  function duplicate(i: InstanceInfo) {
    let suggestion = t("instances.copy_name", i.name);
    if (suggestion.length > MAX_NAME) suggestion = suggestion.substring(0, MAX_NAME);
    input = {
      title: t("instances.action.duplicate"),
      text: t("instances.duplicate.text"),
      value: suggestion,
      done: async (name) => {
        try {
          const copy = await api.instanceDuplicate(i.key, name.trim());
          await changed(copy.key);
        } catch (e) {
          failure = { title: t("instances.duplicate.failed"), text: te(e) };
        }
      },
    };
  }

  function rename(i: InstanceInfo) {
    input = {
      title: t("instances.action.rename"),
      text: t("instances.rename.text"),
      value: i.name,
      done: async (name) => {
        if (name.trim() === i.name) return;
        try {
          await api.instanceRename(i.key, name);
          await changed();
        } catch (e) {
          failure = { title: t("instances.rename.failed"), text: te(e) };
        }
      },
    };
  }

  /** Asks (worlds are deleted too, cannot be undone), then deletes; the recycle bin is tried first. */
  function remove(i: InstanceInfo) {
    if (play.running.some((g) => g.instanceId === i.key)) {
      failure = { title: t("instances.delete.failed"), text: t("instances.error.running") };
      return;
    }
    confirm = {
      title: t("instances.action.delete"),
      text: t("instances.delete.confirm", i.name),
      done: async () => {
        try {
          await api.instanceDelete(i.key);
          if (open === i.key) open = null;
          await changed();
        } catch (e) {
          failure = { title: t("instances.delete.failed"), text: te(e) };
        }
      },
    };
  }

  /** Takes a Lumora or Vanilla version off the list; nothing is deleted, "Instanz erstellen" adds it again. */
  async function removeBuiltIn(i: InstanceInfo) {
    try {
      await api.instanceRemoveBuiltIn(i.key);
      if (open === i.key) open = null;
      await changed();
    } catch (e) {
      failure = { title: t("instances.action.remove_builtin"), text: te(e) };
    }
  }

  function openFolder(i: InstanceInfo) {
    api.instanceOpenFolder(i.key).catch((e) => (failure = { title: t("common.open_folder"), text: te(e) }));
  }

  function entries(i: InstanceInfo): MenuEntry[] {
    return [
      { icon: "play", text: t("instances.action.play"), action: () => onplay(i) },
      { icon: "info", text: t("instances.action.open"), action: () => (open = i.key) },
      { icon: "check", text: t("instances.action.select"), action: () => select(i) },
      { icon: "folder", text: t("common.open_folder"), action: () => openFolder(i) },
      "separator",
      { icon: "copy", text: t("instances.action.duplicate"), action: () => duplicate(i) },
      ...(i.builtIn
        ? (["separator", { icon: "x", text: t("instances.action.remove_builtin"), action: () => removeBuiltIn(i) }] as MenuEntry[])
        : ([
            { icon: "edit", text: t("instances.action.rename"), action: () => rename(i) },
            "separator",
            { icon: "trash", text: t("instances.action.delete"), action: () => remove(i) },
          ] as MenuEntry[])),
    ];
  }

  function contextMenu(e: MouseEvent, i: InstanceInfo) {
    e.preventDefault();
    menu = { x: e.clientX, y: e.clientY, i };
  }

  const rgb = (c: number[], a = 1) => `rgba(${c.join(",")},${a})`;
</script>

{#if detail}
  {#key detail.key}
    <InstanceView
      instance={detail}
      {defaults}
      onback={() => (open = null)}
      onplay={() => onplay(detail!)}
      onrepair={() => onrepair(detail!)}
      onselect={() => select(detail!)}
      onrename={() => rename(detail!)}
      onduplicate={() => duplicate(detail!)}
      ondelete={() => remove(detail!)}
      onchanged={() => changed()}
      ondiscover={(type, project) => ondiscover(detail!.key, type, project)} />
  {/key}
{:else}
  <div class="page">
    <div class="head">
      <div class="page-title">{t("nav.instances")}</div>
      <div class="page-subtitle">{t("instances.subtitle")}</div>
    </div>

    <div class="tools">
      <div class="left">
        <label class="search stepped">
          <Icon kind="search" size={16} color="var(--muted)" />
          <input bind:value={query} placeholder={t("instances.search")} spellcheck="false" />
          {#if query}
            <button class="clear borderless" aria-label="×" onclick={() => (query = "")}><Icon kind="x" size={13} /></button>
          {/if}
        </label>
        <select bind:value={sort} title={t("instances.sort")} onchange={remember}>
          {#each SORTS as s (s)}<option value={s}>{t(`instances.sort.${s}`)}</option>{/each}
        </select>
        <div class="segmented">
          {#each ["grid", "list"] as v (v)}
            <button
              class:on={view === v}
              onclick={() => {
                view = v;
                remember();
              }}>{t(`view.${v}`)}</button>
          {/each}
        </div>
      </div>
      <div class="right">
        <button
          class="with-icon"
          onclick={(e) => {
            const r = e.currentTarget.getBoundingClientRect();
            importMenu = { x: r.left, y: r.bottom + 4 };
          }}><Icon kind="download" size={14} />{t("instances.import")}</button>
        <button class="primary with-icon" onclick={oncreate}><Icon kind="plus" size={14} />{t("instances.create")}</button>
      </div>
    </div>
    <div class="summary">{t("instances.summary", ownCount, all.length - ownCount)}</div>

    <div class="content">
      {#if ownCount === 0 && !query.trim()}
        <div class="card empty">
          <div class="heading">{t("instances.empty.title")}</div>
          <p class="hint">{t("instances.empty.text")}</p>
          <div class="row">
            <button class="primary with-icon" onclick={oncreate}><Icon kind="plus" size={14} />{t("instances.create")}</button>
            <button class="with-icon" onclick={() => ondiscover(selectedKey ?? "", "modpack")}><Icon kind="compass" size={14} />{t("instances.find_modpack")}</button>
          </div>
        </div>
      {/if}

      {#each sections as s (s.title)}
        <section>
          <div class="section-head"><span class="section-title">{s.title}</span><span class="muted">{s.hint}</span></div>
          {#if view === "grid"}
            <div class="grid">
              {#each s.list as i (i.key)}
                <div class="drag-cell" class:target={drag?.over === i.key} data-instance={i.key} onpointerdown={(e) => down(e, i)} role="presentation">
                <InstanceTile
                  instance={i}
                  selected={i.key === selectedKey}
                  onopen={() => (open = i.key)}
                  onplay={() => onplay(i)}
                  onmenu={(e) => contextMenu(e, i)} />
                </div>
              {/each}
            </div>
          {:else}
            <div class="list">
              {#each s.list as i (i.key)}
                <div
                  class="card row-card"
                  class:selected={i.key === selectedKey}
                  class:target={drag?.over === i.key}
                  data-instance={i.key}
                  onpointerdown={(e) => down(e, i)}
                  role="button"
                  tabindex="0"
                  title={summary(i)}
                  onclick={() => (open = i.key)}
                  onkeydown={(e) => e.key === "Enter" && (open = i.key)}
                  oncontextmenu={(e) => contextMenu(e, i)}>
                  <InstanceIcon instance={i} size={40} />
                  <div class="row-text">
                    <b>{i.name}</b>
                    <div class="row-line">
                      <span class="kind" style:background={rgb(kindColor(i.kind), 50 / 255)} style:color={rgb(brighter(kindColor(i.kind)))}>
                        {i.kindLabel}
                      </span>
                      <span class="muted">{i.minecraftVersion + (modded(i.kind) && i.loaderVersion ? ` · ${i.loaderVersion}` : "")}</span>
                    </div>
                    <div class="muted small">{creator(i)} · {lastPlayed(i)}</div>
                  </div>
                  <button
                    class="icon-only"
                    title={t("instances.play_tip", i.name)}
                    aria-label={t("instances.play_tip", i.name)}
                    onclick={(e) => {
                      e.stopPropagation();
                      onplay(i);
                    }}><Icon kind="play" size={15} /></button>
                </div>
              {/each}
            </div>
          {/if}
        </section>
      {/each}

      {#if shown.length === 0 && query.trim()}
        <p class="muted no-match">{t("instances.no_match", query.trim())}</p>
      {/if}
    </div>
  </div>
{/if}

{#if menu}
  <ContextMenu x={menu.x} y={menu.y} entries={entries(menu.i)} onclose={() => (menu = null)} />
{/if}
{#if drag}
  <div class="ghost card" style:left="{drag.x + 12}px" style:top="{drag.y + 12}px">{drag.from.name}</div>
  <div class="copy-zone card" class:on={drag.zone}>
    <div class="ztitle">{t("drop.zone.copy")}</div>
    <div class="zhint">{t("drop.zone.copy.hint")}</div>
  </div>
{/if}
{#if importMenu}
  <ContextMenu x={importMenu.x} y={importMenu.y} entries={importEntries()} onclose={() => (importMenu = null)} />
{/if}
{#if merge}
  <MessageDialog
    title={t("merge.title")}
    text={t("merge.text", merge.from.name, merge.to.name)}
    kind="info"
    options={[t("merge.content"), t("merge.settings"), t("merge.copy"), t("common.cancel")]}
    onchoose={mergeChosen} />
{/if}
{#if notice}
  <MessageDialog title={t("nav.instances")} text={notice} kind="info" options={[t("common.ok")]} onchoose={() => (notice = null)} />
{/if}
{#if input}
  <InputDialog
    title={input.title}
    text={input.text}
    value={input.value}
    maxlength={MAX_NAME}
    onclose={(v) => {
      const done = input!.done;
      input = null;
      if (v && v.trim()) done(v);
    }} />
{/if}
{#if confirm}
  <MessageDialog
    title={confirm.title}
    text={confirm.text}
    kind="warning"
    options={[t("common.ok"), t("common.cancel")]}
    onchoose={(n) => {
      const done = confirm!.done;
      confirm = null;
      if (n === 0) done();
    }} />
{/if}
{#if failure}
  <MessageDialog title={failure.title} text={failure.text} options={[t("common.close")]} onchoose={() => (failure = null)} />
{/if}

<style>
  .drag-cell {
    display: contents;
  }
  .drag-cell.target > :global(*),
  .row-card.target {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }
  .ghost {
    position: fixed;
    z-index: 70;
    padding: 6px 12px;
    font-size: 13px;
    font-weight: 700;
    pointer-events: none;
    opacity: 0.9;
  }
  .copy-zone {
    position: fixed;
    right: 28px;
    bottom: 96px;
    z-index: 65;
    padding: 16px 24px;
    border: 2px dashed var(--border);
    text-align: center;
  }
  .copy-zone.on {
    border-color: var(--accent);
  }
  .ztitle {
    font-size: 14px;
    font-weight: 700;
  }
  .zhint {
    font-size: 12px;
    color: var(--muted);
  }
  .page {
    display: flex;
    flex-direction: column;
    min-height: 0;
  }
  .tools {
    margin-top: 14px;
    display: flex;
    justify-content: space-between;
    gap: 10px;
  }
  .left,
  .right,
  .row {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .search {
    display: flex;
    align-items: center;
    gap: 8px;
    width: 260px;
    height: 34px;
    padding: 0 8px 0 10px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: var(--arc);
  }
  .search:focus-within {
    border-color: color-mix(in srgb, var(--accent) 63%, transparent);
  }
  .search input {
    flex: 1;
    min-width: 0;
    border: none;
    background: none;
    padding: 0;
    min-height: 0;
  }
  .clear {
    padding: 2px;
    min-height: 0;
    color: var(--muted);
  }
  select {
    height: 34px;
  }
  .segmented {
    display: flex;
    gap: 6px;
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
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
  .summary {
    margin-top: 10px;
    font-size: 13px;
    color: var(--muted);
  }
  .content {
    margin-top: 14px;
    display: flex;
    flex-direction: column;
    gap: 18px;
  }
  .empty {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .empty .hint {
    margin: 0 0 10px;
  }
  .section-head {
    display: flex;
    align-items: baseline;
    gap: 12px;
    margin-bottom: 10px;
  }
  .section-head .muted {
    font-size: 13px;
  }
  .grid {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
  }
  .list {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .row-card {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 12px 12px 14px;
    cursor: pointer;
  }
  .row-card:hover {
    border-color: var(--card-hover);
  }
  .row-card.selected {
    border-color: var(--accent);
  }
  .row-text {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .row-text b {
    font-size: 14.5px;
  }
  .row-line {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 12.5px;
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
  .small {
    font-size: 12px;
  }
  .icon-only {
    width: 34px;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .no-match {
    font-size: 14px;
  }
</style>
