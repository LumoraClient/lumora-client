<script lang="ts">
  // A picture of an encrypted message. It is loaded when it comes near the visible part and leaves the memory again when it
  // is far away; its place is known before, so nothing moves.
  import { onMount } from "svelte";
  import { chatFiles, LOAD_ALONE } from "../../lib/chatFiles.svelte";
  import { t, te } from "../../lib/i18n";
  import { formatBytes } from "../../lib/settings";
  import { social, type Line } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";

  let { m, index, onopen }: { m: Line; index: number; onopen: (() => void) | null } = $props();

  const WIDTH = 360;
  const HEIGHT = 280;
  /** Pictures this far outside are loaded already, and kept. */
  const NEAR = "600px";

  let box: HTMLElement;
  let url = $state("");
  let error = $state("");
  let near = $state(false);
  let wanted = $state(false);
  let loading = $state(false);

  const file = $derived(m.files[index]);
  const scale = $derived(Math.min(1, WIDTH / file.width, HEIGHT / file.height));
  const alone = $derived(file.size <= LOAD_ALONE);

  onMount(() => {
    const seen = new IntersectionObserver(([e]) => (near = e.isIntersecting), { root: box.closest(".chat-view"), rootMargin: NEAR });
    seen.observe(box);
    return () => seen.disconnect();
  });

  $effect(() => {
    if (!near) {
      url = "";
      return;
    }
    if (!(alone || wanted) || error) return;
    let gone = false;
    loading = true;
    chatFiles
      .show(social.me, m, index)
      .then(
        (u) => {
          if (!gone) url = u;
        },
        (e) => {
          if (!gone) error = te(e);
        },
      )
      .finally(() => (loading = false));
    return () => (gone = true);
  });

  function pressed() {
    if (url) onopen?.();
    else {
      error = "";
      wanted = true;
    }
  }
</script>

<!-- in a message that is chosen or jumped to as a whole there is no button in the button -->
<svelte:element
  this={onopen ? "button" : "span"}
  bind:this={box}
  class="picture"
  type={onopen ? "button" : undefined}
  role={onopen ? undefined : "img"}
  title={file.name}
  aria-label={t("chat.file.picture", file.name)}
  style:width="{Math.max(60, Math.round(file.width * scale))}px"
  style:aspect-ratio="{Math.max(60, file.width * scale)} / {Math.max(40, file.height * scale)}"
  onclick={onopen ? pressed : undefined}>
  {#if url}
    <img src={url} alt={file.name} decoding="async" draggable="false" />
  {:else if error}
    <span class="state"><Icon kind="alert" size={18} color="var(--warn)" />{error}</span>
  {:else if loading}
    <span class="state">{t("chat.file.loading")}</span>
  {:else if !alone}
    <span class="state"><Icon kind="download" size={18} />{t("chat.file.load", formatBytes(file.size))}</span>
  {/if}
</svelte:element>

<style>
  .picture {
    display: block;
    max-width: 100%;
    min-height: 0;
    padding: 0;
    overflow: hidden;
    border: none;
    border-radius: 6px;
    clip-path: none;
    background: color-mix(in srgb, var(--bg) 35%, transparent);
  }
  img {
    display: block;
    width: 100%;
    height: 100%;
    object-fit: contain;
  }
  .state {
    height: 100%;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 6px;
    padding: 6px;
    text-align: center;
    font-size: 12px;
    color: var(--muted);
  }
</style>
