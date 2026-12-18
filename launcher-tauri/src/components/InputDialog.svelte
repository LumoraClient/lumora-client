<script lang="ts">
  // Text question as the Swing launcher's JOptionPane.showInputDialog (rename, copy): title, question, one field with
  // the suggestion selected, OK and Cancel. Enter confirms, Escape cancels.
  import { onMount } from "svelte";
  import { t } from "../lib/i18n";

  let {
    title,
    text,
    value = "",
    maxlength = 200,
    onclose,
  }: {
    title: string;
    text: string;
    value?: string;
    maxlength?: number;
    /** The entered text, or null when cancelled. */
    onclose: (value: string | null) => void;
  } = $props();

  // svelte-ignore state_referenced_locally
  let input = $state(value);
  let field = $state<HTMLInputElement>();

  onMount(() => field?.select());

  function key(e: KeyboardEvent) {
    if (e.key === "Escape") onclose(null);
  }
</script>

<svelte:window onkeydown={key} />

<div class="backdrop" role="presentation">
  <div class="dialog card" role="dialog" aria-modal="true" aria-label={title}>
    <form
      onsubmit={(e) => {
        e.preventDefault();
        onclose(input);
      }}>
      <div class="title">{title}</div>
      <label class="text" for="input-dialog-field">{text}</label>
      <input id="input-dialog-field" bind:this={field} bind:value={input} {maxlength} spellcheck="false" />
      <div class="buttons">
        <button type="submit" class="primary">{t("common.ok")}</button>
        <button type="button" onclick={() => onclose(null)}>{t("common.cancel")}</button>
      </div>
    </form>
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
    width: min(460px, calc(100vw - 80px));
    padding: 18px 20px;
    box-shadow: 0 18px 50px rgba(0, 0, 0, 0.5);
  }
  form {
    display: flex;
    flex-direction: column;
    gap: 12px;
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
  .text {
    line-height: 1.45;
  }
  input {
    height: 34px;
  }
  .buttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
  }
</style>
