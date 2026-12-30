<script lang="ts">
  // The bar at the bottom of the Swing launcher window (LauncherWindow.playBar): account on the left, status and
  // progress in the middle, the selected version with stop and play on the right (hidden on the start page, whose
  // banner has its own play button).
  import { t } from "../lib/i18n";
  import { builds } from "../lib/builds.svelte";
  import { play } from "../lib/play.svelte";
  import { launcherUpdate } from "../lib/launcherUpdate.svelte";
  import type { AccountList } from "../lib/api";
  import Avatar from "./Avatar.svelte";
  import Icon from "./Icon.svelte";
  import PlayButton from "./PlayButton.svelte";

  let {
    accounts,
    showPlay,
    status,
    onaccount,
    onsignin,
    onpicker,
    onplay,
    onlog,
  }: {
    accounts: AccountList;
    showPlay: boolean;
    status: string | null;
    onaccount: () => void;
    onsignin: () => void;
    onpicker: (anchor: HTMLElement) => void;
    onplay: () => void;
    onlog: () => void;
  } = $props();

  let active = $derived(accounts.accounts.find((a) => a.uuid === accounts.active) ?? null);
  let event = $derived(play.event);
  let statusText = $derived.by(() => {
    if (play.busy && event) return event.detail || event.stage;
    if (launcherUpdate.loading) return launcherUpdate.loading.text;
    if (status) return status;
    // the start page has no button with the chosen version here
    return showPlay || !play.version ? t("status.ready") : `${t("status.ready")}  ·  ${play.version}${builds.label ? `  ·  Lumora ${builds.label}` : ""}`;
  });
  let fraction = $derived(play.busy && event ? event.fraction : (launcherUpdate.loading?.fraction ?? null));
  let running = $derived(play.running.length > 0);
  let instanceName = $derived.by(() => {
    const n = play.selected?.name ?? " ";
    return n.length > 22 ? n.substring(0, 21) + "…" : n;
  });
  let pickerButton = $state<HTMLButtonElement>();
</script>

<footer class="bar">
  <div class="account">
    <Avatar name={active?.username ?? null} uuid={active?.uuid ?? null} size={42} />
    <div class="acc-text">
      <div class="acc-name">{active ? active.username : t("account.signed_out")}</div>
      <button class="link" onclick={() => (active ? onaccount() : onsignin())}>
        {active
          ? accounts.accounts.length > 1
            ? t("account.switch")
            : t("account.manage")
          : t("account.sign_in_microsoft")}
      </button>
    </div>
  </div>
  <div class="status">
    <div class="status-text">{statusText}</div>
    {#if fraction !== null}
      <div class="progress" class:unknown={fraction < 0}>
        <div style:width={fraction < 0 ? "30%" : `${Math.round(fraction * 100)}%`}></div>
      </div>
    {/if}
  </div>
  {#if play.busy || running}
    <button class="log" onclick={onlog}><Icon kind="terminal" size={15} />{t("livelog.title")}</button>
  {/if}
  {#if showPlay}
    <div class="right">
      <button
        class="instance"
        bind:this={pickerButton}
        title={play.selected ? t("picker.tooltip", play.selected.name, play.selected.minecraftVersion, play.selected.kindLabel) : undefined}
        onclick={() => pickerButton && onpicker(pickerButton)}>
        <span class="name">{instanceName}</span>
        <Icon kind="chevron_down" size={13} color="var(--muted)" />
      </button>
      {#if running}
        <button class="stop" onclick={() => play.stop()}>{t("play.stop")}</button>
      {/if}
      <PlayButton
        text={play.button.text}
        showIcon={play.button.enabled}
        progress={play.button.progress}
        disabled={!play.button.enabled}
        onclick={() => onplay()} />
    </div>
  {/if}
</footer>

<style>
  .bar {
    flex: none;
    display: flex;
    align-items: center;
    gap: 18px;
    padding: 14px 22px;
    background: var(--surface);
    border-top: 1px solid var(--border);
  }

  .account {
    width: 230px;
    flex: none;
    display: flex;
    align-items: center;
    gap: 10px;
  }

  .acc-text {
    min-width: 0;
  }

  .acc-name {
    font-size: 14px;
    font-weight: 700;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .link {
    padding: 0;
    min-height: 0;
    border: none;
    background: none !important;
    font-size: 12px;
    color: var(--accent-hover);
    clip-path: none !important;
  }

  .link:hover {
    text-decoration: underline;
  }

  .status {
    flex: 1;
    min-width: 0;
  }

  .status-text {
    font-size: 13px;
    color: var(--muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .progress {
    margin-top: 6px;
    height: 6px;
    border-radius: 999px;
    background: var(--surface-2);
    overflow: hidden;
  }

  .progress > div {
    height: 100%;
    background: var(--accent);
    transition: width 0.2s;
  }

  .progress.unknown > div {
    animation: indeterminate 1.4s ease-in-out infinite;
  }

  :global(:root.pixel) .progress,
  :global(:root.pixel) .progress > div {
    border-radius: 0;
  }

  .right {
    display: flex;
    align-items: center;
    gap: 10px;
  }

  .instance {
    width: 200px;
    height: 40px;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 10px;
    font-size: 13px;
    font-weight: 700;
  }

  .instance .name {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .log {
    display: inline-flex;
    flex: none;
    align-items: center;
    gap: 8px;
    height: 40px;
  }

  .stop {
    width: 100px;
    height: 40px;
  }

  @keyframes indeterminate {
    from {
      transform: translateX(-100%);
    }
    to {
      transform: translateX(340%);
    }
  }
</style>
