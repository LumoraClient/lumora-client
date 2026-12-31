<script lang="ts">
  // The frame of the dialogs "Freunde" and "Neuer Gruppenchat": title, a line below, close button. Escape closes, Tab stays
  // inside, and the focus goes back to where it was.
  import { onMount, type Snippet } from "svelte";
  import { t } from "../../lib/i18n";
  import Icon from "../Icon.svelte";

  let { title, text, onclose, children }: { title: string; text: string; onclose: () => void; children: Snippet } = $props();

  let dialog: HTMLDivElement;
  const opener = document.activeElement;

  onMount(() => {
    dialog.querySelector("input")?.focus();
    return () => {
      const now = document.activeElement;
      if (opener instanceof HTMLElement && opener.isConnected && (now === document.body || dialog?.contains(now))) opener.focus();
    };
  });

  function pressed(e: KeyboardEvent) {
    if (e.key === "Escape") onclose();
    if (e.key !== "Tab") return;
    const all = [...dialog.querySelectorAll<HTMLElement>("button, input")].filter((el) => !el.matches(":disabled"));
    const now = document.activeElement;
    if (now === (e.shiftKey ? all[0] : all[all.length - 1]) || !dialog.contains(now)) {
      e.preventDefault();
      (e.shiftKey ? all[all.length - 1] : all[0])?.focus();
    }
  }
</script>

<svelte:window onkeydown={pressed} />

<div class="backdrop opts" role="presentation">
  <div class="dialog card" bind:this={dialog} role="dialog" aria-modal="true" aria-label={title}>
    <div class="head">
      <h2>{title}</h2>
      <button type="button" class="close plain borderless" title={t("common.close")} aria-label={t("common.close")} onclick={onclose}>
        <Icon kind="x" size={18} />
      </button>
    </div>
    <p>{text}</p>
    {@render children()}
  </div>
</div>

<style>
  .backdrop {
    position: fixed;
    inset: 0;
    z-index: 50;
    display: grid;
    place-items: center;
    background: rgba(0, 0, 0, 0.6);
  }
  .dialog {
    width: min(470px, calc(100vw - 80px));
    padding: 22px 24px 24px;
  }
  .head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
  }
  h2 {
    font-size: 19px;
    font-weight: 700;
  }
  .close {
    width: 32px;
    height: 32px;
    min-height: 0;
    margin: -8px -10px 0 0;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .dialog :global(button.primary:disabled) {
    color: var(--on-accent);
    opacity: 0.5;
  }
  .dialog :global(.face .avatar) {
    clip-path: none;
    border-radius: 24%;
  }
  p {
    margin: 6px 0 18px;
    font-size: 14px;
    line-height: 1.5;
    color: color-mix(in srgb, var(--text) 45%, var(--muted));
  }
</style>
