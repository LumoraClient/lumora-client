<script lang="ts">
  // "Logs" as the Swing launcher's logsPage: launcher log and game output live (tokens already masked), the newest
  // line at the bottom, at most 5000 lines; the log file below.
  import { onDestroy, onMount, tick } from "svelte";
  import { t } from "../lib/i18n";
  import { diagnostics } from "../lib/diagnostics";

  const MAX = 5000;
  let lines = $state<string[]>([]);
  let file = $state("");
  let box = $state<HTMLPreElement>();
  let next = 0;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let alive = true;

  async function poll() {
    try {
      const c = await diagnostics.logsSince(next);
      file = c.file;
      if (c.lines.length || c.reset) {
        // stay at the bottom only when the reader is there (scrolling up keeps the place)
        const atBottom = !box || box.scrollHeight - box.scrollTop - box.clientHeight < 24;
        const merged = c.reset ? c.lines : lines.concat(c.lines);
        lines = merged.length > MAX ? merged.slice(merged.length - MAX) : merged;
        await tick();
        if (atBottom && box) box.scrollTop = box.scrollHeight;
      }
      next = c.next;
    } catch {
      // the next round tries again
    }
    if (alive) timer = setTimeout(poll, 700);
  }

  onMount(poll);
  onDestroy(() => {
    alive = false;
    if (timer) clearTimeout(timer);
  });
</script>

<div class="page">
  <div>
    <div class="page-title">{t("settings.debug.logs.title")}</div>
    <div class="page-subtitle">{t("logs.subtitle")}</div>
  </div>
  <div class="card log">
    <pre bind:this={box}>{lines.join("\n")}</pre>
  </div>
  <div class="hint">{file ? t("logs.file", file) : ""}</div>
</div>

<style>
  .page {
    display: flex;
    flex-direction: column;
    gap: 14px;
    height: 100%;
  }
  .log {
    flex: 1;
    min-height: 0;
    padding: 4px;
    display: flex;
  }
  pre {
    flex: 1;
    margin: 0;
    padding: 12px 14px;
    overflow: auto;
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    font-size: 12px;
    line-height: 1.45;
    color: #c7cdd4;
    white-space: pre;
    user-select: text;
  }
  .hint {
    font-size: 12px;
  }
</style>
