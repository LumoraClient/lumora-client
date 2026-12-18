<script lang="ts">
  // "Installieren" as the Swing launcher's InstallDialog: choose the instance (and for one project the version, for
  // data packs the world), see what will happen — compatibility, the dependency tree with optional dependencies to
  // tick, files that get replaced, the download size — then install with progress and cancel. Blocking problems
  // disable the button and say why; warnings need a confirmation. Rust plans again before it installs.
  import { onDestroy, onMount } from "svelte";
  import type { UnlistenFn } from "@tauri-apps/api/event";
  import {
    content,
    size,
    tm,
    type ContentInstance,
    type Issue,
    type Plan,
    type ProjectSummary,
    type ProjectType,
    type ProjectVersion,
    type TreeNode,
    type World,
  } from "../lib/content";
  import { t, te, tn } from "../lib/i18n";
  import CreateInstanceDialog from "./CreateInstanceDialog.svelte";
  import Icon from "./Icon.svelte";
  import MessageDialog from "./MessageDialog.svelte";

  let {
    projects,
    type,
    target,
    version = null,
    onclose,
    ondone,
  }: {
    projects: ProjectSummary[];
    type: ProjectType;
    /** Key of the instance chosen first. */
    target: string;
    /** Version chosen on the project page (one project only). */
    version?: ProjectVersion | null;
    onclose: () => void;
    /** After an installation: the text for the information dialog. */
    ondone: (text: string) => void;
  } = $props();

  let single = $derived(projects.length === 1);
  let instances = $state<ContentInstance[]>([]);
  let instanceKey = $state("");
  let inst = $derived(instances.find((i) => i.key === instanceKey) ?? null);
  let allVersions = $state(false);
  let choices = $state<ProjectVersion[]>([]);
  let recommended = $state<string | null>(null);
  let versionId = $state<string>("");
  let chosen = new Map<string, ProjectVersion>();
  let worlds = $state<World[]>([]);
  let world = $state("");
  let optional = $state<string[]>([]);

  type Row = { node: TreeNode; depth: number };
  type Shown = { kind: "issue"; block: boolean; text: string; hint: string } | { kind: "tree"; rows: Row[] };
  let shown = $state<Shown[]>([]);
  let checking = $state(true);
  let plans = $state<{ project: ProjectSummary; plan: Plan }[]>([]);
  let blocked = $state(true);
  let files = $state(0);
  let replaced = $state<string[]>([]);
  let status = $state(" ");
  let statusFail = $state(false);
  let running = $state(false);
  let progress = $state<number | null>(null);
  let confirming = $state(false);
  let creating = $state(false);
  let generation = 0;
  let unlisten: UnlistenFn | null = null;

  function loadersFor(i: ContentInstance): string[] {
    switch (type) {
      case "mod":
        return i.loaders;
      case "shader":
        return [];
      case "datapack":
        return ["datapack"];
      default:
        return ["minecraft"];
    }
  }

  /** Newest release, else beta, else alpha (lists come newest first). */
  function best(list: ProjectVersion[]): ProjectVersion | null {
    for (const c of ["release", "beta", "alpha"]) {
      const v = list.find((x) => x.channel === c);
      if (v) return v;
    }
    return null;
  }

  async function loadInstances() {
    instances = await content.instances(type).catch(() => []);
    if (!instances.some((i) => i.key === instanceKey)) instanceKey = instances.find((i) => i.key === target)?.key ?? instances[0]?.key ?? "";
  }

  async function loadVersions() {
    const gen = ++generation;
    const i = inst;
    if (!i) return;
    checking = true;
    shown = [];
    if (type === "datapack") {
      worlds = await content.worlds(i.key).catch(() => []);
      if (!worlds.some((w) => w.folder === world)) world = worlds[0]?.folder ?? "";
    }
    try {
      let forSingle: ProjectVersion[] = [];
      for (const p of projects) {
        const list = await content.versions(p.platform, p.id, allVersions ? [] : loadersFor(i), allVersions ? [] : [i.minecraftVersion]);
        if (gen !== generation) return;
        if (single) forSingle = list;
        const b = best(list);
        if (b && !chosen.has(p.id)) chosen.set(p.id, b);
      }
      if (single) {
        if (version && !forSingle.some((v) => v.id === version!.id)) forSingle = [version, ...forSingle];
        choices = forSingle;
        recommended = best(forSingle)?.id ?? null;
        const pick = (version && forSingle.find((v) => v.id === version!.id)) || chosen.get(projects[0].id) || null;
        if (pick) chosen.set(projects[0].id, pick);
        versionId = pick?.id ?? "";
      }
      await plan();
    } catch (e) {
      if (gen !== generation) return;
      checking = false;
      shown = [{ kind: "issue", block: true, text: t("install.error.versions", te(e)), hint: t("install.error.versions.hint") }];
      blocked = true;
      status = " ";
    }
  }

  function chooseInstance(key: string) {
    if (key === "+new") {
      creating = true;
      return;
    }
    instanceKey = key;
    chosen = new Map();
    optional = [];
    loadVersions();
  }

  function chooseVersion(id: string) {
    const v = choices.find((x) => x.id === id);
    if (!v) return;
    versionId = id;
    chosen.set(projects[0].id, v);
    plan();
  }

  function flatten(n: TreeNode, depth: number, into: Row[]) {
    into.push({ node: n, depth });
    for (const c of n.children) flatten(c, depth + 1, into);
  }

  async function plan() {
    const gen = ++generation;
    const i = inst;
    if (!i) return;
    checking = true;
    status = " ";
    statusFail = false;
    if (type === "datapack" && !world) {
      checking = false;
      shown = [{ kind: "issue", block: true, text: t("install.no_world"), hint: t("install.no_world.hint") }];
      blocked = true;
      return;
    }
    const out: Shown[] = [];
    const result: { project: ProjectSummary; plan: Plan }[] = [];
    let block = false;
    for (const p of projects) {
      const v = chosen.get(p.id);
      if (!v) {
        out.push({ kind: "issue", block: true, text: t("install.no_compatible", p.title, i.kindLabel, i.minecraftVersion), hint: t("install.no_compatible.hint") });
        block = true;
        continue;
      }
      try {
        const pl = await content.plan({ instance: i.key, platform: p.platform, projectId: p.id, versionId: v.id, type, optional, world: world || null });
        if (gen !== generation) return;
        result.push({ project: p, plan: pl });
      } catch (e) {
        if (gen !== generation) return;
        out.push({ kind: "issue", block: true, text: t("install.error.plan", te(e)), hint: t("install.error.versions.hint") });
        block = true;
      }
    }
    for (const r of result) {
      for (const is of r.plan.issues) out.push(issue(is));
      const rows: Row[] = [];
      flatten(r.plan.tree, 0, rows);
      out.push({ kind: "tree", rows });
      block ||= r.plan.blocked;
    }
    const n = result.reduce((a, r) => a + r.plan.steps.length, 0);
    const bytes = result.reduce((a, r) => a + r.plan.downloadBytes, 0);
    plans = result;
    shown = out;
    blocked = block;
    files = n;
    replaced = block ? [] : result.flatMap((r) => r.plan.steps.filter((s) => s.replacesKey).map((s) => s.replacesKey!));
    statusFail = block;
    status = block ? t("install.blocked") : n === 0 ? t("install.nothing") : t("install.summary", tn("install.files", n), size(bytes));
    checking = false;
  }

  function issue(i: Issue): Shown {
    return { kind: "issue", block: i.severity === "block", text: tm(i.text), hint: tm(i.hint) };
  }

  function toggleOptional(id: string, on: boolean) {
    optional = on ? [...optional, id] : optional.filter((x) => x !== id);
    plan();
  }

  function askInstall() {
    const warnings = plans.some((p) => p.plan.issues.some((i) => i.severity === "warn" && i.code !== "up_to_date"));
    if (warnings) confirming = true;
    else install();
  }

  async function install() {
    const i = inst;
    if (!i) return;
    running = true;
    progress = null;
    statusFail = false;
    status = t("install.running");
    let installed = 0;
    try {
      for (const { project: p } of plans) {
        const v = chosen.get(p.id);
        if (!v) continue;
        const out = await content.install({ instance: i.key, platform: p.platform, projectId: p.id, versionId: v.id, type, optional, world: world || null });
        installed += out.installed.length;
      }
      running = false;
      ondone(t("install.done", tn("install.files", installed), i.name));
    } catch (e) {
      running = false;
      progress = null;
      const cancelled = typeof e === "object" && e !== null && (e as { key?: string }).key === "install.cancelled";
      await plan();
      statusFail = true;
      status = cancelled ? t("install.cancelled") : t("install.failed", te(e));
    }
  }

  function cancel() {
    if (running) {
      content.cancel();
      status = t("install.cancelling");
    } else {
      onclose();
    }
  }

  function key(e: KeyboardEvent) {
    if (e.key === "Escape" && !running && !creating && !confirming) onclose();
  }

  const chip: Record<string, [string, string]> = {
    new: ["var(--accent)", "var(--accent-text)"],
    update: ["var(--accent-2)", "var(--accent-text)"],
    installed: ["var(--ok)", "var(--ok)"],
    optional: ["var(--muted)", "var(--text)"],
    missing: ["var(--fail)", "var(--fail)"],
    conflict: ["var(--fail)", "var(--fail)"],
  };

  function dateOf(ms: number | null): string {
    return ms ? new Date(ms).toLocaleDateString(navigator.language, { dateStyle: "medium" }) : "";
  }

  onMount(async () => {
    unlisten = await content.onProgress((p) => {
      if (!running) return;
      progress = p.bytesTotal > 0 ? p.bytesDone / p.bytesTotal : p.filesDone / Math.max(1, p.filesTotal);
      status = t("install.progress", p.filesDone, p.filesTotal, size(p.bytesDone), size(Math.max(p.bytesDone, p.bytesTotal)));
    });
    instanceKey = target;
    await loadInstances();
    await loadVersions();
  });
  onDestroy(() => unlisten?.());
</script>

<svelte:window onkeydown={key} />

<div class="backdrop" role="presentation">
  <div class="dialog stepped" role="dialog" aria-modal="true" aria-label={t("install.title")}>
    <div class="heading">{single ? t("install.title.one", projects[0].title) : t("install.title.many", projects.length)}</div>
    <div class="choices">
      <span class="label">{t("install.instance")}</span>
      <select value={instanceKey} disabled={running} onchange={(e) => chooseInstance(e.currentTarget.value)}>
        {#each instances as i (i.key)}
          <option value={i.key}>{(i.supported ? "" : "⚠ ") + `${i.name} (${i.kindLabel} ${i.minecraftVersion})`}</option>
        {/each}
        <option value="+new">{t("install.new_instance")}</option>
      </select>
      {#if single}
        <span class="label">{t("install.version")}</span>
        <div class="line">
          <select value={versionId} disabled={running || choices.length === 0} onchange={(e) => chooseVersion(e.currentTarget.value)}>
            {#if choices.length === 0}
              <option value="">{checking ? t("common.loading") : t("install.no_versions")}</option>
            {/if}
            {#each choices as v (v.id)}
              <option value={v.id}>
                {v.number}{v.channel === "release" ? "" : ` · ${t(`version.channel.${v.channel}`)}`} · {dateOf(v.published)}{v.id === recommended
                  ? ` ★ ${t("install.recommended")}`
                  : ""}
              </option>
            {/each}
          </select>
          <label class="check" title={t("install.all_versions.tip")}>
            <input type="checkbox" bind:checked={allVersions} disabled={running} onchange={() => loadVersions()} />{t("install.all_versions")}
          </label>
        </div>
      {/if}
      {#if type === "datapack"}
        <span class="label">{t("install.world")}</span>
        <select bind:value={world} disabled={running} onchange={() => plan()}>
          {#each worlds as w (w.folder)}<option value={w.folder}>{w.name}</option>{/each}
        </select>
      {/if}
    </div>

    <div class="plan">
      {#if checking && shown.length === 0}
        <div class="muted">{t("install.checking")}</div>
      {/if}
      {#each shown as s, n (n)}
        {#if s.kind === "issue"}
          <div class="issue card" class:block={s.block}>
            <span class="sym"><Icon kind="alert" size={16} /></span>
            <div>
              <div class="itext">{s.text}</div>
              {#if s.hint}<div class="ihint">{s.hint}</div>{/if}
            </div>
          </div>
        {:else}
          <div class="caption">{t("install.tree")}</div>
          {#each s.rows as r (r.node.projectId + r.depth)}
            <div class="node" style:padding-left="{r.depth * 22}px">
              <div class="left">
                {#if r.depth > 0}<span class="muted">└</span>{/if}
                {#if r.node.status === "optional" || (r.node.relation === "optional" && optional.includes(r.node.projectId))}
                  <input
                    type="checkbox"
                    title={t("install.optional.tip")}
                    checked={optional.includes(r.node.projectId)}
                    disabled={running}
                    onchange={(e) => toggleOptional(r.node.projectId, e.currentTarget.checked)} />
                {/if}
                <span class:bold={r.depth === 0}>{r.node.title}</span>
                {#if r.node.versionNumber}<span class="muted small">{r.node.versionNumber}</span>{/if}
              </div>
              <div class="right">
                {#if r.node.reason && r.depth > 0}<span class="muted small">{tm(r.node.reason)}</span>{/if}
                <span
                  class="chip"
                  style:background="color-mix(in srgb, {chip[r.node.status][0]} 20%, transparent)"
                  style:color={chip[r.node.status][1]}>{t(`install.status.${r.node.status}`)}</span>
              </div>
            </div>
          {/each}
        {/if}
      {/each}
      {#if !blocked && files > 0 && replaced.length > 0}
        <div class="muted small replaced">{t("install.replaces", replaced.join(", "))}</div>
      {/if}
    </div>

    <div class="south">
      {#if running}
        {#if progress === null}<progress></progress>{:else}<progress max="1" value={progress}></progress>{/if}
      {/if}
      <div class="status" class:fail={statusFail}>{status}</div>
      <div class="buttons">
        <button onclick={cancel}>{t("common.cancel")}</button>
        <button
          class="primary with-icon"
          disabled={running || checking || blocked || files === 0}
          title={blocked ? t("install.blocked") : undefined}
          onclick={askInstall}><Icon kind="download" size={14} />{t("install.install")}</button>
      </div>
    </div>
  </div>
</div>

{#if confirming}
  <MessageDialog
    title={t("install.title")}
    text={t("install.warnings.confirm")}
    kind="warning"
    options={[t("common.ok"), t("common.cancel")]}
    onchoose={(i) => {
      confirming = false;
      if (i === 0) install();
    }} />
{/if}
{#if creating}
  <CreateInstanceDialog
    onclose={() => (creating = false)}
    oncreated={async (i) => {
      creating = false;
      instanceKey = i.key;
      await loadInstances();
      chooseInstance(i.key);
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
    width: min(760px, calc(100vw - 60px));
    height: min(640px, calc(100vh - 60px));
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 18px 22px;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: 0 16px 48px rgba(0, 0, 0, 0.5);
  }
  .choices {
    display: grid;
    grid-template-columns: auto 1fr;
    align-items: center;
    gap: 8px 10px;
  }
  .label {
    font-size: 13px;
    font-weight: 700;
    color: var(--muted);
  }
  .choices select {
    width: 340px;
    height: 34px;
  }
  .line {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  .check {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 13px;
    cursor: pointer;
  }
  .plan {
    flex: 1;
    min-height: 0;
    overflow: auto;
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .issue {
    display: flex;
    gap: 10px;
    padding: 10px 12px;
    border-color: color-mix(in srgb, var(--warn) 59%, transparent);
  }
  .issue.block {
    border-color: color-mix(in srgb, var(--fail) 59%, transparent);
  }
  .sym {
    color: var(--warn);
    flex: none;
  }
  .issue.block .sym {
    color: var(--fail);
  }
  .itext {
    font-size: 13px;
    line-height: 1.4;
  }
  .ihint {
    margin-top: 2px;
    font-size: 12.5px;
    color: var(--muted);
    line-height: 1.4;
  }
  .caption {
    margin: 6px 0 2px;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
  }
  .node {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
    padding-top: 3px;
    padding-bottom: 3px;
    font-size: 13.5px;
  }
  .left,
  .right {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;
  }
  .bold {
    font-weight: 700;
  }
  .small {
    font-size: 12px;
  }
  .replaced {
    margin-top: 4px;
    font-size: 12.5px;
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
