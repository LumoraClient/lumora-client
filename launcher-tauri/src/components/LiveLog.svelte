<script lang="ts">
  // Live log: one log per start of an instance (steps of the start, then the game's output, tokens already masked) and
  // the launcher's own. The lines arrive in small batches and are drawn in blocks of a fixed height, so the browser
  // skips everything out of sight.
  import { onMount, tick, untrack } from "svelte";
  import { api } from "../lib/api";
  import { language, t, te } from "../lib/i18n";
  import { ERROR, LAUNCHER, livelog, WARN, type LogLine, type LogSession, type OldLog } from "../lib/livelog";
  import { play } from "../lib/play.svelte";
  import Icon from "./Icon.svelte";
  import MessageDialog from "./MessageDialog.svelte";

  let { instance = null }: { /** Only the starts of this instance; null: all of them and the launcher's log. */ instance?: string | null } = $props();

  const MAX = 5000;
  const BLOCK = 100;
  const LINE_PX = 18;
  const POLL_MS = 400;
  /** Nothing runs and nothing starts. */
  const IDLE_MS = 1500;
  /** No log has this number: only the list of the starts. */
  const NONE = Number.MAX_SAFE_INTEGER;
  const LEVELS = [
    { id: 0, text: "livelog.level.all" },
    { id: WARN, text: "livelog.level.warn" },
    { id: ERROR, text: "livelog.level.error" },
  ];

  interface Block {
    id: number;
    lines: LogLine[];
  }

  let sessions = $state.raw<LogSession[]>([]);
  /** Log shown; null until the first answer or when the instance was not started yet. */
  let current = $state<number | null>(null);
  let file = $state<string | null>(null);
  let now = $state(Date.now());
  let query = $state("");
  let level = $state(0);
  let blocks = $state.raw<Block[]>([]);
  let counts = $state.raw({ all: 0, warn: 0, error: 0 });
  /** Characters of the longest line: the width of the text without measuring it. */
  let widest = $state(0);
  let follow = $state(true);
  let copied = $state(false);
  let failure = $state<{ title: string; text: string } | null>(null);
  let box = $state<HTMLDivElement>();
  let older = $state.raw<OldLog[]>([]);
  /** File name of the older log shown instead of a live one. */
  let old = $state("");

  let all: LogLine[] = [];
  let next = 0;
  let blockId = 0;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let alive = true;
  /** Raised when another log is chosen: an answer for the former one is dropped. */
  let round = 0;

  const session = $derived(sessions.find((s) => s.id === current) ?? null);
  /** Whose older logs are offered. */
  const owner = $derived(instance ?? session?.instance ?? null);
  const active = (s: LogSession) => s.ended === null;
  const name = (s: LogSession) => play.instances.find((i) => i.key === s.instance)?.name ?? s.instance;
  const needle = $derived(query.trim().toLowerCase());
  const shows = (l: LogLine) => l[0] >= level && (!needle || l[1].toLowerCase().includes(needle));

  // ---- reading

  async function poll() {
    clearTimeout(timer);
    const mine = ++round;
    if (!document.hidden) {
      try {
        const c = await livelog.read(old ? NONE : (current ?? NONE), next);
        if (!alive || mine !== round) return;
        now = Date.now();
        const list = instance === null ? c.sessions : c.sessions.filter((s) => s.instance === instance);
        // who reads an older log is not taken away from it
        const wanted = old ? current : choose(list);
        sessions = list;
        if (wanted !== current) return open(wanted);
        if (current !== null && !old) {
          file = c.file;
          next = c.next;
          if (c.reset || c.lines.length) append(c.lines, c.reset);
        }
      } catch {
        // the next round tries again
      }
    }
    if (alive && mine === round) timer = setTimeout(poll, sessions.some(active) || play.busy ? POLL_MS : IDLE_MS);
  }

  /** A new start takes over unless the log shown belongs to a game that still runs. */
  function choose(list: LogSession[]): number | null {
    const newest = list.at(-1);
    const shown = list.find((s) => s.id === current);
    const known = sessions.at(-1)?.id ?? 0;
    if (current === null) return newest?.id ?? (instance === null ? LAUNCHER : null);
    if (newest && newest.id > known && !(shown && active(shown))) return newest.id;
    if (!shown && current !== LAUNCHER) return newest?.id ?? (instance === null ? LAUNCHER : null);
    return current;
  }

  function open(id: number | null) {
    old = "";
    current = id;
    next = 0;
    file = null;
    follow = true;
    append([], true);
    poll();
  }

  // ---- older logs

  // the list is read again when a run has ended
  $effect(() => {
    const key = owner;
    void session?.ended;
    if (!key) return void (older = []);
    livelog.older(key).then(
      (list) => key === owner && (older = list),
      () => key === owner && (older = []),
    );
  });

  async function openOld(name: string) {
    if (!name) return open(current);
    if (!owner) return;
    const mine = ++round;
    clearTimeout(timer);
    old = name;
    follow = true;
    append([], true);
    try {
      const lines = await livelog.readOlder(owner, name);
      if (!alive || old !== name) return;
      append(lines, true);
    } catch (e) {
      if (!alive || old !== name) return;
      failure = { title: t("livelog.older"), text: te(e) };
      return open(current);
    }
    if (mine === round) poll();
  }

  // ---- the lines as blocks

  function append(lines: LogLine[], reset: boolean) {
    all = reset ? lines : all.concat(lines);
    if (all.length > MAX) all = all.slice(-MAX);
    let warn = 0;
    let error = 0;
    let before = -1;
    for (const l of all) {
      // a message with its stack trace counts once
      if (l[0] >= WARN && (l[0] !== before || l[1].startsWith("["))) l[0] === WARN ? warn++ : error++;
      before = l[0];
    }
    counts = { all: all.length, warn, error };
    show(lines.filter(shows), reset);
  }

  async function show(lines: LogLine[], reset: boolean) {
    const list = reset ? [] : blocks.slice();
    if (reset) widest = 0;
    for (let i = 0; i < lines.length; ) {
      const last = list.at(-1);
      const room = last ? BLOCK - last.lines.length : 0;
      if (last && room > 0) list[list.length - 1] = { id: last.id, lines: last.lines.concat(lines.slice(i, i + room)) };
      else list.push({ id: ++blockId, lines: lines.slice(i, i + BLOCK) });
      i += room > 0 ? room : BLOCK;
    }
    for (const l of lines) if (l[1].length > widest) widest = l[1].length;
    // whole blocks leave at the top; who reads further up keeps the place
    let gone = 0;
    while (list.length > MAX / BLOCK + 1) gone += list.shift()!.lines.length;
    blocks = list;
    await tick();
    if (!box) return;
    if (follow) box.scrollTop = box.scrollHeight;
    else if (gone) box.scrollTop -= gone * LINE_PX;
  }

  // another search or level: the kept lines again
  $effect(() => {
    void needle;
    void level;
    untrack(() => show(all.filter(shows), true));
  });

  function scrolled() {
    if (box) follow = box.scrollHeight - box.scrollTop - box.clientHeight < LINE_PX;
  }

  function toEnd() {
    follow = true;
    if (box) box.scrollTop = box.scrollHeight;
  }

  // ---- actions

  async function copy() {
    try {
      await navigator.clipboard.writeText(all.filter(shows).map((l) => l[1]).join("\n"));
      copied = true;
      setTimeout(() => (copied = false), 1500);
    } catch (e) {
      failure = { title: t("livelog.copy"), text: te(e) };
    }
  }

  function folder() {
    const opened = old && owner ? livelog.openOlder(owner) : livelog.openFolder(current ?? LAUNCHER);
    opened.catch((e) => (failure = { title: t("common.open_folder"), text: te(e) }));
  }

  // ---- texts

  const date = (ms: number) => new Date(ms).toLocaleString(language.replace("_", "-"), { dateStyle: "medium", timeStyle: "short" });
  const time = (ms: number) => new Date(ms).toLocaleTimeString(language.replace("_", "-"), { hour: "2-digit", minute: "2-digit" });

  function duration(s: LogSession): string {
    const sec = Math.max(0, Math.floor(((s.ended ?? now) - s.started) / 1000));
    const two = (n: number) => String(n).padStart(2, "0");
    const h = Math.floor(sec / 3600);
    return `${h ? `${h}:` : ""}${two(Math.floor(sec / 60) % 60)}:${two(sec % 60)}`;
  }

  function tone(s: LogSession): string {
    if (s.state === "running") return "ok";
    if (active(s)) return "busy";
    return s.state === "failed" || s.exitCode ? "fail" : "off";
  }

  /** What happens right now. */
  function doing(s: LogSession): string {
    if (s.state === "running") return s.place ?? t("livelog.state.running");
    if (s.state === "failed") return t("play.failed");
    if (s.state === "cancelled") return s.stage;
    if (s.state === "exited" && !s.exitCode) return t("livelog.state.ended");
    return s.detail && s.detail !== s.stage ? `${s.stage}  ·  ${s.detail}` : s.stage;
  }

  onMount(() => {
    poll();
    // back from the task bar: what happened meanwhile, at once
    const seen = () => !document.hidden && poll();
    document.addEventListener("visibilitychange", seen);
    return () => {
      alive = false;
      clearTimeout(timer);
      document.removeEventListener("visibilitychange", seen);
    };
  });
</script>

<div class="live">
  {#if instance === null || sessions.length > 1 || older.length}
    <div class="sources">
    {#if instance === null || sessions.length > 1 || (old && sessions.length)}
    <div class="segmented" role="group" aria-label={t("livelog.title")}>
      {#each sessions as s (s.id)}
        <button class="source" class:on={!old && s.id === current} aria-pressed={!old && s.id === current} onclick={() => open(s.id)}>
          <span class="dot {tone(s)}"></span>{instance === null ? name(s) : ""}<span class="when">{time(s.started)}</span>
        </button>
      {/each}
      {#if instance === null}
        <button class="source" class:on={!old && current === LAUNCHER} aria-pressed={!old && current === LAUNCHER} onclick={() => open(LAUNCHER)}>{t("livelog.launcher")}</button>
      {/if}
    </div>
    {/if}
    {#if older.length}
      <select value={old} aria-label={t("livelog.older")} onchange={(e) => openOld(e.currentTarget.value)}>
        <option value="">{t("livelog.older")}</option>
        {#each older as o (o.name)}<option value={o.name}>{date(o.written)}</option>{/each}
      </select>
    {/if}
    </div>
  {/if}

  {#if session && !old}
    <div class="card now">
      <span class="dot {tone(session)}"></span>
      <div class="text">
        <div class="doing">{doing(session)}</div>
        <div class="muted">
          {name(session)}{session.pid && active(session) ? `  ·  PID ${session.pid}` : ""}{`  ·  ${duration(session)}`}{session.exitCode ? `  ·  Code ${session.exitCode}` : ""}
        </div>
        {#if active(session) && session.state !== "running"}
          <div class="progress" class:unknown={session.fraction < 0}>
            <div style:width={session.fraction < 0 ? "30%" : `${Math.round(session.fraction * 100)}%`}></div>
          </div>
        {/if}
      </div>
      {#if session.state === "running" && session.pid}
        <button onclick={() => api.playStop(session.pid!)}>{t("play.stop")}</button>
      {:else if active(session)}
        <button onclick={() => play.cancel()}>{t("common.cancel")}</button>
      {/if}
    </div>
  {/if}

  {#if current === null && !old}
    <div class="card empty">
      <Icon kind="terminal" size={22} color="var(--muted)" />
      <div class="muted">{t("livelog.none")}</div>
    </div>
  {:else}
    <div class="tools">
      <label class="search">
        <Icon kind="search" size={16} color="var(--muted)" />
        <input bind:value={query} placeholder={t("livelog.search")} aria-label={t("livelog.search")} spellcheck="false" />
      </label>
      <div class="segmented" role="group" aria-label={t("livelog.level")}>
        {#each LEVELS as l (l.id)}
          <button class:on={level === l.id} aria-pressed={level === l.id} onclick={() => (level = l.id)}>
            {t(l.text)}{l.id === WARN && counts.warn + counts.error ? ` (${counts.warn + counts.error})` : l.id === ERROR && counts.error ? ` (${counts.error})` : ""}
          </button>
        {/each}
      </div>
      <span class="grow"></span>
      <button class="with-icon" onclick={copy}><Icon kind={copied ? "check" : "copy"} size={14} />{t(copied ? "livelog.copied" : "livelog.copy")}</button>
      <button class="with-icon" title={old || (file ?? "")} onclick={folder}><Icon kind="folder" size={14} />{t("livelog.folder")}</button>
    </div>

    <div class="card log">
      <!-- svelte-ignore a11y_no_noninteractive_tabindex -->
      <div class="lines" bind:this={box} onscroll={scrolled} role="log" aria-live="off" aria-label={t("livelog.title")} tabindex="0">
        <div class="width" style:min-width="{widest + 1}ch">
          {#each blocks as b (b.id)}
            <div class="block" style:height="{b.lines.length * LINE_PX}px">
              {#each b.lines as l, i (i)}<div class="l{l[0]}">{l[1] || " "}</div>{/each}
            </div>
          {:else}
            <div class="nothing">{t(counts.all ? "livelog.no_match" : "livelog.waiting")}</div>
          {/each}
        </div>
      </div>
      {#if !follow}
        <button class="end with-icon" onclick={toEnd}><Icon kind="chevron_down" size={14} />{t("livelog.to_end")}</button>
      {/if}
    </div>
  {/if}
</div>

{#if failure}
  <MessageDialog title={failure.title} text={failure.text} options={[t("common.close")]} onchoose={() => (failure = null)} />
{/if}

<style>
  .live {
    display: flex;
    flex: 1;
    flex-direction: column;
    gap: 12px;
    min-height: 0;
  }

  .sources {
    display: flex;
    flex: none;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }

  .sources select {
    max-width: 220px;
  }

  .source {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }

  .when {
    font-weight: 400;
    opacity: 0.75;
  }

  .dot {
    flex: none;
    width: 9px;
    height: 9px;
    border-radius: 50%;
    background: var(--muted);
  }

  :global(:root.pixel) .dot {
    border-radius: 0;
  }

  .dot.ok {
    background: var(--ok);
  }

  .dot.busy {
    background: var(--warn);
  }

  .dot.fail {
    background: var(--fail);
  }

  .now {
    display: flex;
    flex: none;
    align-items: center;
    gap: 14px;
    padding: 12px 16px;
  }

  .text {
    flex: 1;
    min-width: 0;
  }

  .doing {
    overflow: hidden;
    font-size: 15px;
    font-weight: 700;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .text .muted {
    margin-top: 2px;
    overflow: hidden;
    font-size: 12.5px;
    font-variant-numeric: tabular-nums;
    white-space: pre;
    text-overflow: ellipsis;
  }

  .progress {
    height: 6px;
    margin-top: 8px;
    overflow: hidden;
    background: var(--surface-2);
    border-radius: 999px;
  }

  .progress > div {
    height: 100%;
    background: var(--accent);
  }

  .progress.unknown > div {
    animation: indeterminate 1.4s ease-in-out infinite;
  }

  :global(:root.pixel) .progress {
    border-radius: 0;
  }

  @keyframes indeterminate {
    from {
      transform: translateX(-100%);
    }
    to {
      transform: translateX(340%);
    }
  }

  .empty {
    display: flex;
    align-items: center;
    gap: 12px;
    font-size: 13.5px;
  }

  .tools {
    display: flex;
    flex: none;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }

  .tools button {
    height: 34px;
  }

  .search {
    display: flex;
    align-items: center;
    gap: 6px;
    width: 240px;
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
    min-height: 0;
    padding: 0;
    background: transparent;
    border: none;
  }

  .grow {
    flex: 1;
  }

  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }

  .log {
    position: relative;
    display: flex;
    flex: 1;
    min-height: 160px;
    padding: 4px;
  }

  .lines {
    flex: 1;
    min-width: 0;
    padding: 8px 12px;
    overflow: auto;
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    font-size: 12px;
    line-height: 18px;
    color: #c7cdd4;
    white-space: pre;
    user-select: text;
    outline: none;
    /* removed blocks are balanced by the script */
    overflow-anchor: none;
  }

  .lines::-webkit-scrollbar-corner {
    background: transparent;
  }

  /* only the blocks in sight are laid out and painted */
  .block {
    contain: strict;
    content-visibility: auto;
  }

  .block > div {
    height: 18px;
  }

  .l0 {
    font-weight: 700;
    color: var(--accent-hover);
  }

  .l1 {
    color: var(--muted);
  }

  .l3 {
    color: var(--warn);
  }

  .l4 {
    color: var(--fail);
  }

  .nothing {
    color: var(--muted);
  }

  .end {
    position: absolute;
    right: 22px;
    bottom: 18px;
    height: 32px;
    background: var(--surface-2);
    box-shadow: 0 6px 18px rgba(0, 0, 0, 0.45);
  }
</style>
