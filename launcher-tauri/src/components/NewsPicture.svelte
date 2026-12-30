<script lang="ts">
  // News picture that covers its box (centre crop); Lumora's or Minecraft's gradient until it is loaded.
  import { newsPicture, type Source } from "../lib/news.svelte";

  let { image, source, fit = false }: { image: string | null; source: Source; fit?: boolean } = $props();

  let src = $state<string | null>(null);

  $effect(() => {
    let alive = true;
    src = null;
    newsPicture(image).then((s) => {
      if (alive) src = s;
    });
    return () => {
      alive = false;
    };
  });
</script>

{#if src}
  <img class:fit {src} alt="" draggable="false" loading="lazy" />
{:else}
  <span class="placeholder {source}" class:fit></span>
{/if}

<style>
  img,
  .placeholder {
    display: block;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }

  /* in an article: as wide as the column, its own proportions, very tall pictures with bars */
  img.fit {
    height: auto;
    max-height: 560px;
    object-fit: contain;
    background: var(--bg);
  }

  .placeholder.fit {
    height: auto;
    aspect-ratio: 16 / 9;
  }

  .lumora {
    background: linear-gradient(135deg, color-mix(in srgb, var(--accent) 35%, var(--bg)), var(--surface-2));
  }

  .minecraft {
    background: linear-gradient(135deg, #1e3a23, var(--surface-2));
  }
</style>
