<script lang="ts">
  // Performance, a tab of the settings (PerformancePage.java): system at a glance, graphics profiles for the selected instance's
  // options.txt and the Java/memory settings that matter for FPS.
  import { t, te, tf } from "../lib/i18n";
  import { play } from "../lib/play.svelte";
  import { settings } from "../lib/settings";
  import { invoke } from "@tauri-apps/api/core";
  import Icon from "../components/Icon.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";
  import ToggleSwitch from "../components/ToggleSwitch.svelte";

  interface PerfInfo {
    preset: string | null;
    hasOptions: boolean;
    hasBackup: boolean;
    cpuThreads: number;
    java: string | null;
    performanceFlags: boolean;
    maxMemoryMb: number;
    lastBenchmark: { avgFps: number; onePercentLowFps: number; renderer: string | null } | null;
  }

  const PRESETS = [
    { id: "max_fps", icon: "bolt" },
    { id: "balanced", icon: "sliders" },
    { id: "quality", icon: "image" },
  ] as const;

  let info = $state<PerfInfo | null>(null);
  let gpus = $state<string[] | null>(null);
  let totalRamMb = $state(0);
  let message = $state<{ title: string; text: string; kind: "error" | "info" } | null>(null);
  let generation = 0;

  const instance = $derived(play.instanceId);
  const selected = $derived(play.selected);
  const gb = (mb: number) => (mb / 1024).toLocaleString(undefined, { minimumFractionDigits: 1, maximumFractionDigits: 1 });

  async function refresh() {
    const key = instance;
    if (!key) return;
    const gen = ++generation;
    try {
      const i = await invoke<PerfInfo>("perf_info", { instance: key });
      if (gen === generation) info = i;
    } catch (e) {
      if (gen === generation) message = { title: t("nav.performance"), text: te(e), kind: "error" };
    }
  }

  $effect(() => {
    void instance;
    refresh();
  });

  // the GPU query runs once per page visit (PowerShell takes a moment)
  $effect(() => {
    invoke<{ gpus: string[]; totalRamMb: number }>("perf_system")
      .then((s) => {
        gpus = s.gpus;
        totalRamMb = s.totalRamMb;
      })
      .catch(() => (gpus = []));
  });

  async function apply(preset: string) {
    if (play.running.some((g) => g.instanceId === instance)) {
      message = { title: t("perf.profile"), text: t("perf.profile.quit_game"), kind: "info" };
      return;
    }
    try {
      await invoke("perf_apply", { instance, preset });
    } catch (e) {
      message = { title: t("perf.profile"), text: te(e), kind: "error" };
    }
    refresh();
  }

  async function restore() {
    try {
      await invoke("perf_restore", { instance });
    } catch (e) {
      message = { title: t("settings.debug.restore.button"), text: te(e), kind: "error" };
    }
    refresh();
  }

  async function flags(on: boolean) {
    await settings.set("performanceFlags", on);
    refresh();
  }

  async function recommend() {
    const total = totalRamMb > 0 ? totalRamMb : 8192;
    const mb = total >= 16384 ? 6144 : total >= 12288 ? 5120 : total >= 8192 ? 4096 : 3072;
    try {
      await settings.set("maxMemoryMb", mb);
      message = { title: t("nav.performance"), text: t("perf.memory.applied", gb(mb)), kind: "info" };
    } catch (e) {
      message = { title: t("nav.performance"), text: te(e), kind: "error" };
    }
    refresh();
  }

  const tiles = $derived([
    { icon: "chip" as const, title: t("perf.cpu"), value: info ? `${info.cpuThreads} Threads` : "…", tip: null },
    {
      icon: "memory" as const,
      title: t("home.stat.ram"),
      value: info && totalRamMb ? t("home.stat.ram_of", gb(info.maxMemoryMb), Math.round(totalRamMb / 1024)) : "…",
      tip: null,
    },
    {
      icon: "monitor" as const,
      title: t("home.stat.gpu"),
      value: gpus === null ? "…" : gpus.length ? gpus[0].replace(/ \(driver.*/, "") : t("common.unknown"),
      tip: gpus?.join(", ") ?? null,
    },
    { icon: "cube" as const, title: "Java", value: info ? (info.java ?? t("perf.java.mojang")) : "…", tip: null },
  ]);
</script>

<div class="page">
  <div class="page-subtitle top">{t("perf.subtitle", selected?.minecraftVersion ?? "", selected?.name ?? "")}</div>

  <div class="content">
    <div class="tiles">
      {#each tiles as s (s.icon)}
        <div class="card stat" title={s.tip}>
          <Icon kind={s.icon} size={22} color="var(--accent-hover)" />
          <div class="stat-text">
            <div class="stat-title">{s.title}</div>
            <div class="stat-value">{s.value}</div>
          </div>
        </div>
      {/each}
    </div>

    <div class="section-head">
      <span class="section-title">{t("perf.profile")}</span>
      <span class="muted">{t("perf.profile.hint")}</span>
    </div>
    <div class="presets">
      {#each PRESETS as p (p.id)}
        {@const active = info?.preset === p.id}
        <div class="card preset" class:selected={active}>
          <div class="preset-title">
            <Icon kind={p.icon} size={18} color="var(--accent-hover)" />
            <span>{t(`perf.preset.${p.id}`)}</span>
            {#if active}<span class="chip">{t("perf.profile.active")}</span>{/if}
          </div>
          <div class="muted desc">{t(`perf.preset.${p.id}.desc`)}</div>
          <div>
            <button disabled={!info?.hasOptions || active} onclick={() => apply(p.id)}>
              {active ? t("perf.profile.applied") : t("common.apply")}
            </button>
          </div>
        </div>
      {/each}
    </div>
    {#if info && !info.hasOptions}
      <div class="under warn">{t("perf.profile.start_once", selected?.minecraftVersion ?? "", selected?.name ?? "")}</div>
    {:else if info?.hasBackup}
      <div class="under"><button class="with-icon" onclick={restore}><Icon kind="refresh" size={14} />{t("perf.profile.restore")}</button></div>
    {/if}

    <div class="section-head gap">
      <span class="section-title">{t("perf.java_memory")}</span>
    </div>
    <div class="card rows">
      <div class="row">
        <Icon kind="bolt" size={20} />
        <div class="who">
          <div class="name">{t("settings.game.perf.title")}</div>
          <div class="muted sub">{t("perf.flags.desc")}</div>
        </div>
        <ToggleSwitch checked={info?.performanceFlags ?? true} title={t("settings.game.perf.title")} onchange={flags} />
      </div>
      <div class="row">
        <Icon kind="memory" size={20} />
        <div class="who">
          <div class="name">{t("home.stat.ram")}</div>
          <div class="muted sub">{t("perf.memory.allocated", info ? gb(info.maxMemoryMb) : "…")}</div>
        </div>
        <button onclick={recommend}>{t("perf.memory.recommend")}</button>
      </div>
      {#if info?.lastBenchmark}
        {@const b = info.lastBenchmark}
        <div class="row">
          <Icon kind="chart" size={20} />
          <div class="who">
            <div class="name">{t("perf.bench.last")}</div>
            <div class="muted sub">{tf("perf.bench.last_fmt", b.avgFps, b.onePercentLowFps, b.renderer ?? "")}</div>
          </div>
        </div>
      {/if}
    </div>
  </div>
</div>

{#if message}
  <MessageDialog title={message.title} text={message.text} kind={message.kind} options={[t("common.ok")]} onchoose={() => (message = null)} />
{/if}

<style>
  .page {
    display: flex;
    flex-direction: column;
    height: 100%;
    min-height: 0;
  }

  .top {
    margin-top: 0;
  }

  .content {
    flex: 1;
    min-height: 0;
    margin-top: 18px;
    overflow-y: auto;
    padding-right: 4px;
  }

  .tiles {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px;
  }

  .card.stat {
    display: flex;
    align-items: flex-start;
    gap: 12px;
    min-width: 0;
    padding: 14px 16px;
  }

  .stat-text {
    min-width: 0;
  }

  .stat-title {
    font-size: 11px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
  }

  .stat-value {
    margin-top: 4px;
    overflow: hidden;
    font-size: 15px;
    font-weight: 700;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .section-head {
    display: flex;
    align-items: baseline;
    gap: 12px;
    margin-top: 24px;
    padding-bottom: 10px;
    font-size: 13px;
  }

  .presets {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 14px;
  }

  .preset {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  .preset-title {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 15px;
    font-weight: 700;
  }

  .desc {
    flex: 1;
    font-size: 12.5px;
    line-height: 1.45;
  }

  .under {
    padding-top: 10px;
    font-size: 12.5px;
  }

  .under.warn {
    color: var(--warn);
  }

  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }

  .rows {
    display: flex;
    flex-direction: column;
    gap: 14px;
  }

  .row {
    display: flex;
    align-items: center;
    gap: 14px;
  }

  .who {
    flex: 1;
    min-width: 0;
  }

  .name {
    font-size: 14.5px;
    font-weight: 700;
  }

  .sub {
    margin-top: 2px;
    font-size: 12.5px;
  }
</style>
