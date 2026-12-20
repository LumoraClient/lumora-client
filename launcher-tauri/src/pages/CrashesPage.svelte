<script lang="ts">
  // "Abstürze" as the Swing launcher's CrashPage: crash reports of all instances, newest first, each with its
  // headline, the most likely culprit mod (one-click disable for the player's own mods, repair for Lumora's), known
  // problems with advice and tools for getting help: show / copy the anonymized report, diagnostics zip, open the
  // file, start again. "Analysieren" explains the crash in plain words and offers the fix the launcher can do itself.
  import { onMount } from "svelte";
  import { t, te, tn, language } from "../lib/i18n";
  import { ago } from "../lib/instanceUi";
  import { settings } from "../lib/settings";
  import { backendName, diagnostics, gb, type CrashInstance, type CrashReport, type Diagnosis, type Fix, type Suspect } from "../lib/diagnostics";
  import Icon from "../components/Icon.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";

  let {
    onplay,
    onsignin,
    onlibrary,
    onchanged,
  }: {
    /** Select the instance and start it (repair: check all files first). */
    onplay: (instance: string, repair: boolean) => void;
    onsignin: () => void;
    onlibrary: (instance: string) => void;
    /** A setting was changed by a fix (memory, graphics backend). */
    onchanged: (key: string) => void;
  } = $props();

  let instances = $state<CrashInstance[]>([]);
  let filter = $state("*");
  let reports = $state<CrashReport[] | null>(null);
  let summary = $state(" ");
  let generation = 0;

  /** Report text per file ("Bericht anzeigen"); the first report is open from the start. */
  let open = $state<Record<string, boolean>>({});
  let texts = $state<Record<string, string>>({});

  type Message = { title: string; text: string; kind?: "error" | "info" | "warning"; options: string[]; then?: (i: number) => void };
  let message = $state<Message | null>(null);
  let analysis = $state<{ report: CrashReport; result: Diagnosis } | null>(null);

  const date = (ms: number) =>
    new Date(ms).toLocaleString(language === "en_us" ? "en-GB" : "de-DE", { dateStyle: "medium", timeStyle: "short" });
  const versionOf = (r: CrashReport) => instances.find((i) => i.key === r.instance)?.minecraftVersion ?? r.instance;
  const nameOf = (r: CrashReport) => instances.find((i) => i.key === r.instance)?.name ?? r.instance;

  async function refresh() {
    const gen = ++generation;
    summary = t("crash.searching");
    try {
      const found = await diagnostics.crashes(filter === "*" ? null : filter);
      if (gen !== generation) return;
      reports = found;
      open = found.length ? { [found[0].file]: true } : {};
      if (found.length) loadText(found[0]);
      const week = found.filter((r) => r.time > Date.now() - 7 * 86_400_000).length;
      summary = found.length ? `${tn("crash.summary.count", found.length)}  ·  ${t("crash.summary.recent", week, ago(found[0].time))}` : " ";
    } catch (e) {
      if (gen === generation) summary = te(e);
    }
  }

  async function loadText(r: CrashReport) {
    if (texts[r.file] !== undefined) return;
    texts[r.file] = t("common.loading");
    try {
      texts[r.file] = await diagnostics.crashText(r);
    } catch (e) {
      texts[r.file] = te(e);
    }
  }

  function toggle(r: CrashReport) {
    open[r.file] = !open[r.file];
    if (open[r.file]) loadText(r);
  }

  async function copy(r: CrashReport) {
    try {
      await navigator.clipboard.writeText(await diagnostics.crashText(r));
      message = { title: t("crash.copied"), text: t("crash.copied.text"), kind: "info", options: [t("common.ok")] };
    } catch (e) {
      message = { title: t("crash.copy.failed"), text: te(e), options: [t("common.close")] };
    }
  }

  async function zip(r: CrashReport) {
    try {
      const file = await diagnostics.crashZip(r);
      if (file) message = { title: t("crash.zip"), text: t("crash.zip.saved", file), kind: "info", options: [t("common.ok")] };
    } catch (e) {
      message = { title: t("crash.zip.failed"), text: te(e), options: [t("common.close")] };
    }
  }

  async function openFile(r: CrashReport) {
    try {
      await diagnostics.crashOpenFile(r);
    } catch (e) {
      message = { title: t("common.failed"), text: te(e), options: [t("common.close")] };
    }
  }

  function disableMod(r: CrashReport, s: Suspect) {
    if (!s.file) return;
    const fileName = s.file.split(/[\\/]/).pop() ?? s.file;
    message = {
      title: t("crash.disable_mod"),
      text: t("crash.disable.confirm", s.name, `${fileName}.disabled`),
      kind: "warning",
      options: [t("common.yes"), t("common.no")],
      then: async (i) => {
        if (i !== 0 || !s.file) return;
        try {
          await diagnostics.crashDisableMod(r.instance, s.file);
          message = { title: t("crash.disabled"), text: t("crash.disable.done", s.name), kind: "info", options: [t("common.ok")] };
          refresh();
        } catch (e) {
          message = { title: t("crash.disable.failed"), text: te(e), options: [t("common.close")] };
        }
      },
    };
  }

  async function analyze(r: CrashReport | undefined) {
    if (!r) {
      message = { title: t("crash.analysis.title"), text: t("crash.analysis.none"), kind: "info", options: [t("common.ok")] };
      return;
    }
    const before = summary;
    summary = t("crash.analysis.running");
    try {
      analysis = { report: r, result: await diagnostics.crashAnalyze(r) };
    } catch (e) {
      message = { title: t("crash.analysis.title"), text: te(e), options: [t("common.close")] };
    } finally {
      summary = before;
    }
  }

  /** Text of the fix button, null if the launcher cannot fix it itself. */
  function fixLabel(f: Fix): string | null {
    switch (f.action) {
      case "more_memory":
      case "less_memory":
        return t("crash.analysis.fix.memory", gb(f.memoryMb));
      case "graphics_backend":
        return t("crash.analysis.fix.backend", backendName(f.backend));
      case "repair":
        return t("crash.analysis.fix.repair");
      case "disable_suspect":
        return t("crash.analysis.fix.disable", f.suspect?.name ?? "");
      case "sign_in":
        return t("crash.analysis.fix.sign_in");
      case "open_library":
        return t("crash.analysis.fix.library");
      default:
        return null;
    }
  }

  function offerStart(r: CrashReport, text: string) {
    message = {
      title: t("crash.analysis.done.title"),
      text,
      kind: "info",
      options: [t("common.yes"), t("common.no")],
      then: (i) => i === 0 && onplay(r.instance, false),
    };
  }

  async function applyFix(r: CrashReport, f: Fix) {
    try {
      switch (f.action) {
        case "more_memory":
        case "less_memory":
          await settings.set("maxMemoryMb", f.memoryMb);
          onchanged("maxMemoryMb");
          offerStart(r, t("crash.analysis.done.memory", gb(f.memoryMb)));
          break;
        case "graphics_backend":
          await settings.set("graphicsBackend", f.backend);
          onchanged("graphicsBackend");
          offerStart(r, t("crash.analysis.done.backend", backendName(f.backend)));
          break;
        case "repair":
          onplay(r.instance, true);
          break;
        case "disable_suspect":
          if (f.suspect?.kind === "user") disableMod(r, f.suspect);
          else onplay(r.instance, true);
          break;
        case "sign_in":
          onsignin();
          break;
        case "open_library":
          onlibrary(r.instance);
          break;
      }
    } catch (e) {
      message = { title: t("common.failed"), text: te(e), options: [t("common.close")] };
    }
  }

  function chooseMessage(i: number) {
    const m = message;
    message = null;
    m?.then?.(i);
  }

  onMount(async () => {
    try {
      instances = await diagnostics.crashInstances();
    } catch {
      instances = [];
    }
    refresh();
  });
</script>

<div class="page">
  <div class="head">
    <div>
      <div class="page-title">{t("nav.crashes")}</div>
      <div class="page-subtitle">{t("crash.subtitle")}</div>
    </div>
    <div class="actions">
      <span class="muted">{t("common.version")}</span>
      <select bind:value={filter} onchange={refresh}>
        <option value="*">{t("crash.all_versions")}</option>
        {#each instances as i (i.key)}
          <option value={i.key}>{i.name}</option>
        {/each}
      </select>
      <button class="act" onclick={() => analyze(reports?.[0])}><Icon kind="pulse" size={16} />{t("crash.analyze")}</button>
      <button class="act" onclick={refresh}><Icon kind="refresh" size={16} />{t("common.refresh")}</button>
    </div>
  </div>
  <div class="summary muted">{summary}</div>

  <div class="list">
    {#if reports && reports.length === 0}
      <div class="card none">
        <span class="ok"><Icon kind="check" size={26} /></span>
        <div>
          <div class="none-title">{t("crash.none")}</div>
          <div class="muted">{t("crash.none.text")}</div>
        </div>
      </div>
    {/if}
    {#each reports ?? [] as r (r.file)}
      <div class="card crash">
        <span class="fail"><Icon kind="alert" size={26} /></span>
        <div class="body">
          <div class="line">
            <span class="desc">{r.description}</span>
            <span class="chip">{nameOf(r)}</span>
            <span class="chip plain">{r.launcher ? t("crash.chip.launcher_log") : t("crash.chip.report")}</span>
            {#if r.exitCode !== null}<span class="chip code">{t("crash.chip.code", r.exitCode)}</span>{/if}
          </div>
          <div class="meta">{date(r.time)}  ·  {ago(r.time)}  ·  {r.fileName}</div>
          {#if r.exception}<div class="exception">{r.exception}</div>{/if}

          <div class="suspects">
            {#if r.suspects.length === 0}
              <div class="muted">{t("crash.no_culprit")}</div>
            {:else}
              {#each r.suspects as s (s.modId)}
                <div class="suspect">
                  <div>
                    <div class="line">
                      <span class="muted">{t("crash.likely_cause")}</span>
                      <b>{s.name}</b>
                      <span class="chip warn">{s.kind === "core" ? t("crash.kind.core") : t("crash.kind.user")}</span>
                    </div>
                    <div class="meta">{s.reason}</div>
                  </div>
                  {#if s.kind === "user"}
                    <button class="act" onclick={() => disableMod(r, s)}><Icon kind="lock" size={16} />{t("crash.disable_mod")}</button>
                  {:else}
                    <button class="act" onclick={() => onplay(r.instance, true)}><Icon kind="refresh" size={16} />{t("crash.repair_start")}</button>
                  {/if}
                </div>
              {/each}
            {/if}
            {#each r.hints as h (h.title)}
              <div class="tip">{t("crash.tip", h.title, h.advice)}</div>
            {/each}
          </div>

          <div class="buttons">
            <button class="act" onclick={() => analyze(r)}><Icon kind="pulse" size={16} />{t("crash.analyze")}</button>
            <button class="act" onclick={() => toggle(r)}>
              <Icon kind="terminal" size={16} />{open[r.file] ? t("crash.report.hide") : t("crash.report.show")}
            </button>
            <button class="act" onclick={() => copy(r)}><Icon kind="copy" size={16} />{t("crash.copy_support")}</button>
            <button class="act" onclick={() => zip(r)}><Icon kind="archive" size={16} />{t("crash.zip.button")}</button>
            <button class="act" onclick={() => openFile(r)}><Icon kind="folder" size={16} />{t("crash.open_file")}</button>
            <button class="act" onclick={() => onplay(r.instance, false)}><Icon kind="play" size={16} />{t("crash.dialog.restart")}</button>
          </div>
          {#if open[r.file]}
            <pre class="details">{texts[r.file] ?? ""}</pre>
          {/if}
        </div>
      </div>
    {/each}
  </div>
</div>

{#if analysis}
  {@const a = analysis}
  {@const fix = fixLabel(a.result.fix)}
  <div class="backdrop" role="presentation">
    <div class="dialog card" role="dialog" aria-modal="true" aria-label={t("crash.analysis.title")}>
      <div class="dtitle">{t("crash.analysis.title")}</div>
      <div class="scroll">
        <div class="meta">{t("crash.analysis.of", a.report.description, versionOf(a.report), date(a.report.time))}</div>
        <div class="section">{t("crash.analysis.what")}</div>
        <div class="what">{a.result.what}</div>
        <div class="section">{t("crash.analysis.why")}</div>
        <div class="muted">{a.result.why}</div>
        <div class="section">{t("crash.analysis.steps")}</div>
        <ol>
          {#each a.result.steps as s, i (i)}<li>{s}</li>{/each}
        </ol>
        {#if a.result.evidence}
          <div class="section">{t("crash.analysis.evidence")}</div>
          <div class="exception">{a.result.evidence}</div>
        {/if}
      </div>
      <div class="dbuttons">
        {#if fix}
          <button
            class="primary"
            onclick={() => {
              // read before closing: `a` follows `analysis`
              const { report, result } = a;
              analysis = null;
              applyFix(report, result.fix);
            }}>{fix}</button>
        {/if}
        <button onclick={() => (analysis = null)}>{t("crash.analysis.close")}</button>
      </div>
    </div>
  </div>
{/if}

{#if message}
  <MessageDialog title={message.title} text={message.text} kind={message.kind} options={message.options} onchoose={chooseMessage} />
{/if}

<style>
  .head {
    display: flex;
    justify-content: space-between;
    align-items: flex-end;
    gap: 16px;
    flex-wrap: wrap;
  }
  .actions {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .actions select {
    max-width: 220px;
  }
  .act {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .act :global(svg) {
    color: var(--accent-hover);
  }
  .summary {
    margin: 14px 0;
    font-size: 13px;
    min-height: 1em;
    white-space: pre;
  }
  .list {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding-bottom: 8px;
  }
  .card.none,
  .card.crash {
    display: flex;
    gap: 14px;
  }
  .card.none {
    align-items: center;
    padding: 18px;
  }
  .card.crash {
    padding: 14px 16px;
  }
  .none-title {
    font-size: 16px;
    font-weight: 700;
    margin-bottom: 3px;
  }
  .ok {
    color: var(--ok);
  }
  .fail {
    color: var(--fail);
  }
  .body {
    flex: 1;
    min-width: 0;
  }
  .line {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }
  .desc {
    font-size: 15.5px;
    font-weight: 700;
  }
  .chip.plain {
    background: color-mix(in srgb, var(--muted) 18%, transparent);
    color: var(--muted);
  }
  .chip.code {
    background: color-mix(in srgb, var(--fail) 20%, transparent);
    color: #ff9ea1;
  }
  .chip.warn {
    background: color-mix(in srgb, var(--warn) 20%, transparent);
    color: var(--warn);
  }
  .meta {
    margin-top: 3px;
    font-size: 12px;
    color: #7d8794;
  }
  .exception {
    margin-top: 8px;
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    font-size: 12px;
    color: #ffb4b6;
    white-space: pre-wrap;
    word-break: break-word;
    user-select: text;
  }
  .suspects {
    margin-top: 10px;
    display: flex;
    flex-direction: column;
    gap: 6px;
    font-size: 13px;
  }
  .suspect {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 10px;
  }
  .tip {
    color: var(--warn);
    font-size: 13px;
  }
  .buttons {
    margin-top: 12px;
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .details {
    margin: 8px 0 0;
    max-height: 260px;
    overflow: auto;
    padding: 8px 10px;
    background: var(--bg);
    border-radius: var(--arc);
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    font-size: 12px;
    color: var(--muted);
    white-space: pre;
    user-select: text;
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
    width: min(600px, calc(100vw - 80px));
    max-height: calc(100vh - 80px);
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 18px 20px;
    box-shadow: 0 18px 50px rgba(0, 0, 0, 0.5);
  }
  .dtitle {
    font-family: var(--display);
    font-size: 17px;
    font-weight: 700;
  }
  .scroll {
    min-height: 0;
    overflow: auto;
    font-size: 13px;
  }
  .section {
    margin: 12px 0 3px;
    font-weight: 700;
  }
  .what {
    font-size: 13.5px;
  }
  ol {
    margin: 0;
    padding-left: 20px;
  }
  li + li {
    margin-top: 3px;
  }
  .dbuttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
  }
</style>
