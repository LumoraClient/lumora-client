<script lang="ts">
  // Modal message as the Swing launcher's JOptionPane dialogs (error / information): title, symbol, text and the
  // option buttons; the first option is the default one.
  import Icon from "./Icon.svelte";

  let {
    title,
    text,
    kind = "error",
    options,
    onchoose,
  }: {
    title: string;
    text: string;
    kind?: "error" | "info" | "warning";
    options: string[];
    onchoose: (index: number) => void;
  } = $props();

  function key(e: KeyboardEvent) {
    if (e.key === "Escape") onchoose(-1);
  }
</script>

<svelte:window onkeydown={key} />

<div class="backdrop" role="presentation">
  <div class="dialog card" role="alertdialog" aria-modal="true" aria-label={title}>
    <div class="title">{title}</div>
    <div class="body">
      <span class="symbol" class:error={kind === "error"} class:warning={kind === "warning"}>
        <Icon kind={kind === "info" ? "info" : "alert"} size={28} />
      </span>
      <div class="text">{text}</div>
    </div>
    <div class="buttons">
      {#each options as o, i (i)}
        <button class:primary={i === 0} onclick={() => onchoose(i)}>{o}</button>
      {/each}
    </div>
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
    width: min(560px, calc(100vw - 80px));
    max-height: calc(100vh - 80px);
    display: flex;
    flex-direction: column;
    gap: 14px;
    padding: 18px 20px;
    box-shadow: 0 18px 50px rgba(0, 0, 0, 0.5);
  }

  .title {
    font-family: var(--display);
    font-size: 17px;
    font-weight: 700;
  }

  :global(:root.pixel) .title {
    font-size: 16px;
    font-weight: 400;
  }

  .body {
    display: flex;
    gap: 14px;
    min-height: 0;
    overflow: auto;
  }

  .symbol {
    color: var(--accent-hover);
    flex: none;
  }

  .symbol.error {
    color: var(--fail);
  }

  .symbol.warning {
    color: var(--warn);
  }

  .text {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    line-height: 1.45;
    user-select: text;
  }

  .buttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
    flex-wrap: wrap;
  }
  .buttons button {
    white-space: nowrap;
  }
</style>
