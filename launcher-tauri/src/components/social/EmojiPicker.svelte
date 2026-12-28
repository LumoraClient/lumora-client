<script lang="ts">
  // All emoji of the Lumora client with a search over their names; draws only the rows in sight.
  import { onMount } from "svelte";
  import { emoji } from "../../lib/emoji.svelte";
  import { t } from "../../lib/i18n";
  import VirtualList from "../VirtualList.svelte";
  import EmojiIcon from "./EmojiIcon.svelte";

  let { chosen, onpick }: { chosen: string; onpick: (name: string) => void } = $props();

  const PER_ROW = 11;
  const ROW = 38;

  let search = $state("");
  let scroller = $state<HTMLDivElement>();

  onMount(() => {
    emoji.load();
  });

  const rows = $derived.by(() => {
    const words = search.toLowerCase().replaceAll("_", " ").split(/\s+/).filter(Boolean);
    const found = words.length ? emoji.list.filter((e) => words.every((w) => e.words.includes(w))) : emoji.list;
    const out: { key: string; names: string[] }[] = [];
    for (let i = 0; i < found.length; i += PER_ROW) {
      const names = found.slice(i, i + PER_ROW).map((e) => e.key);
      out.push({ key: names[0], names });
    }
    return out;
  });
</script>

<input
  bind:value={search}
  maxlength="40"
  spellcheck="false"
  autocomplete="off"
  aria-label={t("social.emoji.search")}
  placeholder={t("social.emoji.search")} />
<div class="grid" bind:this={scroller}>
  <VirtualList items={rows} height={() => ROW} {scroller} label={t("social.emoji")}>
    {#snippet row(r)}
      <div class="row" role="listitem">
        {#each r.names as name (name)}
          <button
            type="button"
            class:on={name === chosen}
            title={name.replaceAll("_", " ")}
            aria-pressed={name === chosen}
            onclick={() => onpick(name)}>
            <EmojiIcon {name} size={24} />
          </button>
        {/each}
      </div>
    {/snippet}
  </VirtualList>
  {#if emoji.list.length > 0 && rows.length === 0}<div class="none">{t("social.emoji.none")}</div>{/if}
</div>

<style>
  input {
    height: 34px;
    font-size: 13.5px;
  }
  .grid {
    height: 190px;
    overflow-y: auto;
  }
  .row {
    display: grid;
    grid-template-columns: repeat(11, 1fr);
  }
  button {
    height: 38px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    background: transparent;
    border: 1px solid transparent;
  }
  button.on {
    border-color: var(--accent);
  }
  .none {
    padding: 12px 4px;
    font-size: 12.5px;
    color: var(--muted);
  }
</style>
