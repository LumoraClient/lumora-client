<script lang="ts">
  // A project's picture as the Swing launcher's Ui.letterTile / imageTile: a tinted tile with the first letter until
  // the picture (loaded by Rust from the platform's trusted hosts) is there. A local data URL is shown at once.
  import { picture } from "../lib/content";

  let {
    url = null,
    local = null,
    title,
    size = 40,
    color = "var(--accent-2)",
  }: { url?: string | null; local?: string | null; title: string; size?: number; color?: string } = $props();

  let src = $state<string | null>(null);

  $effect(() => {
    src = local;
    if (local || !url) return;
    let alive = true;
    picture(url).then((d) => {
      if (alive) src = d;
    });
    return () => {
      alive = false;
    };
  });

  let letter = $derived((title.trim().match(/[\p{L}\p{N}]/u)?.[0] ?? "?").toUpperCase());
</script>

{#if src}
  <img class="pic stepped" {src} alt="" style:width="{size}px" style:height="{size}px" />
{:else}
  <span
    class="tile stepped"
    style:width="{size}px"
    style:height="{size}px"
    style:font-size="{Math.round(size * 0.42)}px"
    style:color
    style:background="color-mix(in srgb, {color} 20%, transparent)">{letter}</span>
{/if}

<style>
  .pic,
  .tile {
    flex: none;
    border-radius: calc(var(--arc) * 0.8);
  }
  .pic {
    object-fit: cover;
    image-rendering: auto;
  }
  .tile {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-family: var(--display);
    font-weight: 700;
  }
</style>
