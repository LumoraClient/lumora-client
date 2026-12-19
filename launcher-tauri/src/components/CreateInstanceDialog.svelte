<script lang="ts">
  // "Neue Instanz" in three steps, as the Swing launcher's CreateInstanceDialog: what (own instance, modpack, import) →
  // Minecraft version and loader → name and loader version. A loader that does not exist for the chosen version is said
  // so before the last step; the create button explains below itself why it is not ready.
  import { onMount } from "svelte";
  import { api, isUiError, type InstanceInfo, type LumoraVersion } from "../lib/api";
  import { t } from "../lib/i18n";
  import { modded } from "../lib/instanceUi";
  import type { IconKind } from "../lib/icons";
  import Icon from "./Icon.svelte";
  import VersionGrid, { type GridVersion } from "./VersionGrid.svelte";
  import { family } from "../lib/versionArt";
  import { importFlow } from "../lib/importFlow.svelte";
  import { packs } from "../lib/packs";

  const KINDS = [
    ["lumora", "Lumora"],
    ["vanilla", "Vanilla"],
    ["fabric", "Fabric"],
    ["quilt", "Quilt"],
    ["forge", "Forge"],
    ["neoforge", "NeoForge"],
  ] as const;
  type KindId = (typeof KINDS)[number][0];
  const MAX_NAME = 64;

  let {
    startAtVersions = false,
    startKind = "lumora",
    onclose,
    oncreated,
    onmodpack = null,
  }: {
    /** "Modpack": Entdecken with the modpacks (not offered without it). */
    onmodpack?: (() => void) | null;
    startAtVersions?: boolean;
    startKind?: KindId;
    onclose: () => void;
    oncreated: (i: InstanceInfo) => void;
  } = $props();

  let step = $state(0);
  // svelte-ignore state_referenced_locally
  let kind = $state<KindId>(startKind);
  let label = $derived(KINDS.find(([id]) => id === kind)![1]);

  // ---- step 2
  let lumoraVersions = $state<LumoraVersion[]>([]);
  let allVersions = $state<string[]>([]);
  let loading = $state(false);
  let snapshots = $state(false);
  let filter = $state("");
  let chosen = $state<string | null>(null);
  let versionError = $state("");
  let checking = $state(false);

  // ---- step 3
  let name = $state("");
  let autoName = $state("");
  let loaderOptions = $state<{ id: string; text: string }[]>([]);
  let loaderChoice = $state("");
  let shared = $state(false);
  let sharedVisible = $state(false);
  let lumoraClient = $state(false);
  let lumoraVisible = $state(false);
  let createError = $state("");
  let creating = $state(false);

  /** Versions of the chosen kind matching the search, newest first. */
  let source = $derived.by(() => {
    const q = filter.trim();
    const list = kind === "lumora" ? lumoraVersions.map((v) => v.minecraftVersion) : loading ? [] : allVersions;
    return list.filter((v) => !q || v.includes(q));
  });
  let grid = $derived<GridVersion[]>(source.map((v) => ({ id: v, version: v, tooltip: `Minecraft ${v}` })));

  // the chosen version stays when it is still listed, else the newest one
  $effect(() => {
    if (source.length === 0) chosen = null;
    else if (!chosen || !source.includes(chosen)) chosen = source[0];
  });

  let emptyText = $derived(
    loading && kind !== "lumora"
      ? t("common.loading")
      : filter.trim()
        ? t("create.version.no_match", filter.trim())
        : t("create.version.none"),
  );

  let nameReason = $derived.by(() => {
    const n = name.trim();
    if (shared && sharedVisible) return "";
    return !n ? t("instances.error.name_empty") : [...n].length > MAX_NAME ? t("instances.error.name_invalid", MAX_NAME) : "";
  });

  /** Releases group by major version ("1.21"), everything else (snapshots, pre-releases) on one card. */
  function familyOf(v: string): string {
    return /^\d+\.\d+(\.\d+)?$/.test(v) ? family(v) : t("create.snapshots.family");
  }

  function message(e: unknown): string {
    return isUiError(e) ? t(e.key, ...e.args) : t("common.failed");
  }

  let loadSeq = 0;
  async function loadVersions() {
    const seq = ++loadSeq;
    loading = true;
    versionError = "";
    try {
      const loader = modded(kind) ? kind : null;
      const list = await api.gameVersions(snapshots, loader);
      if (seq !== loadSeq) return;
      allVersions = list.map((v) => v.id);
    } catch (e) {
      if (seq !== loadSeq) return;
      allVersions = [];
      versionError = t("create.version.offline", message(e));
    } finally {
      if (seq === loadSeq) loading = false;
    }
  }

  function chooseKind(k: KindId) {
    kind = k;
    versionError = "";
    if (k !== "lumora") loadVersions();
  }

  function toVersions() {
    if (kind !== "lumora") loadVersions();
    step = 1;
  }

  function profileFor(mc: string): string | null {
    return lumoraVersions.find((v) => v.minecraftVersion === mc)?.profile ?? null;
  }

  /** Checks that the loader exists for the version (network), then goes to the last step. */
  async function toFinish() {
    const mc = chosen;
    if (!mc) {
      versionError = t("create.version.choose");
      return;
    }
    const auto = `${label} ${mc}`;
    if (!name.trim() || name === autoName) name = auto;
    autoName = auto;
    sharedVisible = !modded(kind) && profileFor(mc) !== null;
    shared = false;
    createError = "";
    if (!modded(kind)) {
      loaderOptions = [];
      lumoraVisible = false;
      step = 2;
      return;
    }
    checking = true;
    versionError = t("create.loader.checking", label);
    try {
      const [list, lumora] = await Promise.all([api.loaderVersions(kind, mc), api.lumoraOnLoader(kind, mc)]);
      if (list.length === 0) {
        versionError = t("create.loader.unavailable", label, mc);
        return;
      }
      versionError = "";
      const rec = list.find((v) => v.recommended) ?? list[0];
      loaderOptions = [
        { id: "", text: t("create.loader.recommended", rec.label) },
        ...list.map((v) => ({ id: v.version, text: v.label + (v.stable ? "" : ` (${t("version.channel.beta")})`) })),
      ];
      loaderChoice = "";
      lumoraVisible = lumora;
      lumoraClient = lumora;
      step = 2;
    } catch (e) {
      versionError = t("create.loader.failed", label, message(e));
    } finally {
      checking = false;
    }
  }

  async function create() {
    if (creating || nameReason) return;
    creating = true;
    createError = "";
    try {
      let inst: InstanceInfo;
      if (sharedVisible && shared) {
        // the built-in Lumora/Vanilla instance of the version (shared Minecraft folder, nothing copied)
        inst = await api.instanceAddBuiltIn(profileFor(chosen!)!, kind === "lumora");
      } else {
        const loaderVersion = modded(kind) && loaderChoice ? loaderChoice : null;
        inst = await api.instanceCreate({
          name: name.trim(),
          kind,
          minecraftVersion: chosen!,
          loaderVersion,
          loaderPinned: loaderVersion !== null,
          lumoraClient: lumoraVisible && lumoraClient,
        });
      }
      oncreated(inst);
    } catch (e) {
      createError = message(e);
    } finally {
      creating = false;
    }
  }

  function key(e: KeyboardEvent) {
    if (e.key === "Escape") onclose();
  }

  onMount(() => {
    api.lumoraVersions().then((v) => (lumoraVersions = v));
    if (startAtVersions) toVersions();
  });

  // svelte-ignore state_referenced_locally
  const CHOICES: { icon: IconKind; title: string; text: string; ready: boolean; action: () => void }[] = [
    { icon: "sliders", title: "create.kind.own", text: "create.kind.own.text", ready: true, action: toVersions },
    { icon: "archive", title: "create.kind.modpack", text: "create.kind.modpack.text", ready: !!onmodpack, action: () => onmodpack?.() },
    {
      icon: "download",
      title: "create.kind.import",
      text: "create.kind.import.text",
      ready: true,
      action: async () => {
        const p = await packs.pickFile().catch(() => null);
        if (!p) return;
        onclose();
        importFlow.open([p], null);
      },
    },
  ];
  const STEPS = ["create.step.kind", "create.step.version", "create.step.finish"];
</script>

<svelte:window onkeydown={key} />

<div class="backdrop" role="presentation">
  <div class="dialog stepped" role="dialog" aria-modal="true" aria-label={t("create.title")}>
    <div class="head">
      <div class="heading">{t("create.title")}</div>
      <div class="stepper">
        {#each STEPS as s, i (s)}
          <span class:now={i === step} class:done={i < step}>{i + 1}&nbsp;&nbsp;{t(s)}</span>
        {/each}
      </div>
    </div>

    {#if step === 0}
      <div class="body">
        <div class="question">{t("create.kind.question")}</div>
        <div class="choices">
          {#each CHOICES as c (c.title)}
            <button class="choice card" disabled={!c.ready} title={c.ready ? undefined : t("create.kind.later")} onclick={c.action}>
              <Icon kind={c.icon} size={22} color="var(--accent-hover)" />
              <span class="choice-text">
                <b>{t(c.title)}</b>
                <span>{t(c.text)}</span>
              </span>
            </button>
          {/each}
        </div>
      </div>
      <div class="south">
        <span></span>
        <div class="buttons"><button onclick={onclose}>{t("common.cancel")}</button></div>
      </div>
    {:else if step === 1}
      <div class="top">
        <div class="caption">{t("create.loader")}</div>
        <div class="segmented">
          {#each KINDS as [id, text] (id)}
            <button class:on={kind === id} onclick={() => chooseKind(id)}>{text}</button>
          {/each}
        </div>
        <div class="filter-row">
          <label class="search stepped">
            <Icon kind="search" size={16} color="var(--muted)" />
            <input bind:value={filter} placeholder={t("create.version.search")} spellcheck="false" />
          </label>
          <label class="check">
            <input
              type="checkbox"
              bind:checked={snapshots}
              onchange={() => kind !== "lumora" && loadVersions()} />
            {t("create.snapshots")}
          </label>
        </div>
      </div>
      <div class="versions">
        {#if grid.length === 0}
          <div class="empty">{emptyText}</div>
        {:else}
          <VersionGrid versions={grid} selected={chosen} onselect={(v) => (chosen = v)} cardHeight={104} gap={8} {familyOf} />
        {/if}
      </div>
      <div class="south">
        <div class="status">
          <b>{chosen ? t("create.version.chosen", label, chosen) : " "}</b>
          <span class="error">{versionError || " "}</span>
        </div>
        <div class="buttons">
          <button onclick={() => (step = 0)}>{t("common.back")}</button>
          <button class="primary" disabled={checking} onclick={toFinish}>{t("common.next")}</button>
        </div>
      </div>
    {:else}
      <div class="body form">
        <div class="caption">{t("create.name")}</div>
        <input class="name" bind:value={name} placeholder={autoName} disabled={sharedVisible && shared} maxlength={200} />
        <div class="caption">{t("create.loader_version")}</div>
        <select class="loader" bind:value={loaderChoice} disabled={!modded(kind)}>
          {#if modded(kind)}
            {#each loaderOptions as o (o.id)}
              <option value={o.id}>{o.text}</option>
            {/each}
          {:else}
            <option value="">–</option>
          {/if}
        </select>
        <div class="gap"></div>
        {#if sharedVisible}
          <label class="check" title={t("create.shared_folder.tip")}>
            <input type="checkbox" bind:checked={shared} />
            {t("create.shared_folder")}
          </label>
        {/if}
        {#if lumoraVisible}
          <label class="check" title={t("create.lumora_client.tip")}>
            <input type="checkbox" bind:checked={lumoraClient} />
            {t("create.lumora_client")}
          </label>
        {/if}
        <p class="hint">{t("create.finish.hint")}</p>
      </div>
      <div class="south">
        <span class="error">{createError || nameReason || " "}</span>
        <div class="buttons">
          <button onclick={() => (step = 1)}>{t("common.back")}</button>
          <button class="primary with-icon" disabled={!!nameReason || creating} onclick={create}>
            <Icon kind="plus" size={14} />{t("create.create")}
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
    width: min(860px, calc(100vw - 60px));
    height: min(640px, calc(100vh - 60px));
    display: flex;
    flex-direction: column;
    gap: 14px;
    padding: 18px 22px;
    background: var(--surface);
    border: 1px solid var(--border);
    box-shadow: 0 16px 48px rgba(0, 0, 0, 0.5);
  }
  .head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
  }
  .stepper {
    display: flex;
    gap: 14px;
    font-size: 13px;
    font-weight: 700;
    color: var(--muted);
  }
  .stepper .done {
    color: var(--text);
  }
  .stepper .now {
    color: var(--accent-hover);
  }
  .body {
    flex: 1;
    min-height: 0;
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  .question {
    font-size: 14px;
    color: var(--muted);
  }
  .choices {
    display: grid;
    grid-template-columns: 1fr 1fr;
    grid-auto-rows: 1fr;
    gap: 12px;
  }
  .choice {
    display: flex;
    align-items: flex-start;
    gap: 12px;
    padding: 16px;
    text-align: left;
    background: var(--surface);
  }
  .choice:hover:not(:disabled) {
    background: var(--surface);
    border-color: var(--card-hover);
  }
  .choice-text {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .choice-text b {
    font-size: 15px;
  }
  .choice-text span {
    font-size: 13px;
    color: var(--muted);
    line-height: 1.35;
  }
  .south {
    display: flex;
    align-items: flex-end;
    justify-content: space-between;
    gap: 12px;
  }
  .buttons {
    display: flex;
    gap: 8px;
    flex-shrink: 0;
  }
  .status {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
    font-size: 13px;
  }
  .status .error,
  .south > .error {
    font-size: 12.5px;
  }
  .top {
    display: flex;
    flex-direction: column;
  }
  .caption {
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
    margin-bottom: 6px;
  }
  .form .caption {
    margin: 12px 0 6px;
  }
  .form .caption:first-child {
    margin-top: 0;
  }
  .segmented {
    display: flex;
    gap: 6px;
    margin-bottom: 10px;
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
  .filter-row {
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
    padding: 0 10px;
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
  .check {
    display: flex;
    align-items: center;
    gap: 7px;
    font-size: 13px;
    cursor: pointer;
    width: fit-content;
  }
  .form .check {
    margin-top: 4px;
  }
  .versions {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    padding-right: 4px;
  }
  .empty {
    font-size: 13.5px;
    color: var(--muted);
  }
  .name {
    font-size: 14px;
    height: 36px;
  }
  .loader {
    max-width: 420px;
    height: 34px;
  }
  .gap {
    height: 6px;
  }
  .hint {
    margin: 10px 0 0;
    font-size: 12.5px;
    color: var(--muted);
    line-height: 1.4;
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
</style>
