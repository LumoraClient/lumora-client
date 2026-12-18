<script lang="ts">
  import { onMount } from "svelte";
  import { t, te } from "../lib/i18n";
  import { api, isUiError, type AccountList, type Selection } from "../lib/api";
  import { play } from "../lib/play.svelte";

  let { accounts, sessionError }: { accounts: AccountList; sessionError: string | null } = $props();
  let active = $derived(accounts.accounts.find((a) => a.uuid === accounts.active));

  let selection = $state<Selection | null>(null);
  let profile = $state("");
  let flavor = $state<"lumora" | "vanilla">("lumora");
  let instanceId = $derived(flavor === "lumora" ? profile : `${profile}-vanilla`);
  let runningHere = $derived(play.running.find((g) => g.instanceId === instanceId));
  let event = $derived(play.last && play.last.instanceId === instanceId ? play.last : null);
  let selectError = $state<string | null>(null);

  onMount(async () => {
    selection = await api.playSelection();
    profile = selection.selected;
    flavor = selection.flavor;
  });

  async function choose() {
    selectError = null;
    try {
      await api.playSelect(profile, flavor);
    } catch (e) {
      selectError = te(e);
    }
  }

  async function start(repair: boolean) {
    try {
      await api.playStart(profile, flavor, repair);
    } catch (e) {
      // the failure normally arrives as a "failed" event; errors before the start (e.g. a start already running) not
      if (play.last?.state !== "failed" && isUiError(e)) {
        play.last = {
          instanceId,
          state: "failed",
          stage: "",
          fraction: -1,
          detail: "",
          pid: null,
          exitCode: null,
          crashReport: null,
          outputLog: null,
          error: [e.key, e.args],
        };
      }
    }
  }
</script>

<section class="hero card">
  <h1>LUMORA</h1>
  {#if active}
    <p>{t("account.signed_in_as", active.username)}</p>
    {#if sessionError}<p class="error">{sessionError}</p>{/if}
  {:else}
    <p class="muted">{t("account.signed_out")}</p>
  {/if}
</section>

<section class="play card">
  <div class="row">
    <label class="field">
      <span class="muted">{t("play.choose_version")}</span>
      <select bind:value={profile} onchange={choose} disabled={play.busy || !selection}>
        {#each selection?.profiles ?? [] as p (p.id)}
          <option value={p.id}>{p.displayName}</option>
        {/each}
      </select>
    </label>
    <div class="flavors" role="radiogroup">
      {#each ["lumora", "vanilla"] as const as f (f)}
        <button
          class="flavor"
          class:on={flavor === f}
          role="radio"
          aria-checked={flavor === f}
          title={t(`flavor.${f}.desc`)}
          disabled={play.busy}
          onclick={() => {
            flavor = f;
            choose();
          }}>{f === "lumora" ? "Lumora" : "Vanilla"}</button
        >
      {/each}
    </div>
    <div class="grow"></div>
    {#if runningHere}
      <button class="danger" onclick={() => api.playStop(runningHere.pid)}>{t("play.stop")}</button>
    {:else if play.busy}
      <button onclick={() => api.playCancel()}>{t("common.cancel")}</button>
    {:else}
      <button class="primary big" disabled={!active || !profile} onclick={() => start(false)}>{t("play.play")}</button>
    {/if}
  </div>
  {#if selectError}<p class="error">{selectError}</p>{/if}

  {#if event}
    <div class="status">
      {#if play.busy}
        <div class="stage">{event.stage}</div>
        <div class="bar" class:unknown={event.fraction < 0}>
          <div style:width={event.fraction < 0 ? "30%" : `${Math.round(event.fraction * 100)}%`}></div>
        </div>
        {#if event.detail}<div class="muted small">{event.detail}</div>{/if}
      {:else if event.state === "running"}
        <div class="stage ok">{event.stage}</div>
      {:else if event.state === "exited"}
        <div class="stage" class:error={event.exitCode !== 0}>{event.stage}</div>
        {#if event.crashReport}<div class="muted small path">{t("play.status.crash_report", event.crashReport)}</div>{/if}
        {#if event.exitCode !== 0}
          <button onclick={() => start(true)}>{t("crash.analysis.fix.repair")}</button>
        {/if}
      {:else if event.state === "failed"}
        <div class="error pre">{play.errorText}</div>
        <button onclick={() => start(true)}>{t("crash.analysis.fix.repair")}</button>
      {/if}
    </div>
  {/if}
</section>

<style>
  .hero {
    padding: 34px;
    background: linear-gradient(135deg, color-mix(in srgb, var(--accent-deep) 45%, var(--surface)), var(--surface) 70%);
  }

  h1 {
    font-size: 34px;
    background: linear-gradient(90deg, var(--accent), var(--accent-2));
    -webkit-background-clip: text;
    background-clip: text;
    color: transparent;
  }

  .hero p {
    margin: 12px 0 0;
    font-size: 15px;
  }

  .play {
    margin-top: 16px;
  }

  .row {
    display: flex;
    align-items: flex-end;
    gap: 14px;
  }

  .grow {
    flex: 1;
  }

  .field {
    display: flex;
    flex-direction: column;
    gap: 6px;
    font-size: 13px;
  }

  select {
    font: inherit;
    color: inherit;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 8px;
    padding: 7px 10px;
    min-width: 220px;
  }

  .flavors {
    display: flex;
    border: 1px solid var(--border);
    border-radius: 8px;
    overflow: hidden;
  }

  .flavor {
    border: none;
    border-radius: 0;
    background: transparent;
  }

  .flavor.on {
    background: color-mix(in srgb, var(--accent) 30%, var(--surface-2));
  }

  .big {
    font-family: var(--display);
    font-size: 18px;
    padding: 10px 34px;
  }

  .status {
    margin-top: 16px;
    display: flex;
    flex-direction: column;
    gap: 8px;
    align-items: flex-start;
  }

  .stage {
    font-size: 14px;
  }

  .ok {
    color: var(--ok);
  }

  .bar {
    width: 100%;
    height: 6px;
    background: var(--surface-2);
    border-radius: 3px;
    overflow: hidden;
  }

  .bar > div {
    height: 100%;
    background: var(--accent);
    transition: width 0.2s;
  }

  .bar.unknown > div {
    animation: slide 1.2s ease-in-out infinite;
  }

  @keyframes slide {
    from {
      transform: translateX(-100%);
    }
    to {
      transform: translateX(340%);
    }
  }

  .small {
    font-size: 12px;
  }

  .path {
    word-break: break-all;
  }

  .pre {
    white-space: pre-line;
  }
</style>
