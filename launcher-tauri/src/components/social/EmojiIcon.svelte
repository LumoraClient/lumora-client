<script lang="ts">
  // One emoji of the Lumora client by its gemoji name; nothing for a name this version does not know.
  import { cell, COLUMNS, emoji } from "../../lib/emoji.svelte";

  let { name, size = 16 }: { name: string; size?: number } = $props();

  const index = $derived(name ? emoji.index(name) : undefined);
  const at = $derived(index === undefined ? null : cell(index));

  $effect(() => {
    if (name) emoji.load();
  });
</script>

{#if at}
  <span
    class="emoji"
    role="img"
    aria-label={name.replaceAll("_", " ")}
    style:width="{size}px"
    style:height="{size}px"
    style:background-image="url({at.sheet})"
    style:background-size="{COLUMNS * size}px"
    style:background-position="{-at.x * size}px {-at.y * size}px"></span>
{/if}

<style>
  .emoji {
    flex: none;
    display: inline-block;
    vertical-align: -0.2em;
  }
</style>
