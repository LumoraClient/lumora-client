<script lang="ts">
  // The frame of what takes the place of the chat: title, close button, notices, and a body that scrolls.
  import { onMount, type Snippet } from "svelte";
  import { t } from "../../lib/i18n";
  import Icon from "../Icon.svelte";

  let {
    id,
    title,
    busy = false,
    toast,
    onclose,
    children,
    body = $bindable(),
  }: {
    id: string;
    title: string;
    busy?: boolean;
    toast: Snippet;
    onclose: () => void;
    children: Snippet;
    /** The scrolling element. */
    body?: HTMLDivElement;
  } = $props();

  let heading: HTMLHeadingElement;

  onMount(() => heading.focus());
</script>

<section class="panel card" aria-labelledby={id} aria-busy={busy}>
  <div class="head">
    <h2 {id} class="section-title" tabindex="-1" bind:this={heading}>{title}</h2>
    <button class="close borderless" title={t("common.close")} aria-label={t("common.close")} onclick={onclose}>
      <Icon kind="x" size={20} />
    </button>
  </div>
  {@render toast()}
  <div class="body" bind:this={body}>{@render children()}</div>
</section>

<style>
  .panel {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    padding: 0;
  }
  .head {
    flex: none;
    min-height: 77px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 14px 14px 14px 22px;
    border-bottom: 1px solid var(--border);
  }
  h2 {
    margin: 0;
    outline: none;
  }
  .close {
    width: 32px;
    height: 32px;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .body {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    padding: 20px 22px;
    font-size: 13.5px;
    line-height: 1.45;
  }
</style>
