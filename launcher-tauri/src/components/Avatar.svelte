<script lang="ts">
  // Player head (Avatar.java): the face of the skin with its hat layer once loaded, otherwise the initial on an
  // accent tint (signed in) or a user symbol (signed out).
  import { face } from "../lib/faces";
  import Icon from "./Icon.svelte";

  let {
    name = null,
    uuid = null,
    size = 42,
    tint = null,
  }: {
    name?: string | null;
    uuid?: string | null;
    size?: number;
    /** Colour of the initial's background (chat: every player has an own one), the accent otherwise. */
    tint?: string | null;
  } = $props();

  let skin = $state<string | null>(null);

  $effect(() => {
    const id = uuid;
    skin = null;
    if (!id) return;
    let live = true;
    face(id).then((s) => {
      if (live) skin = s;
    });
    return () => {
      live = false;
    };
  });
</script>

<div
  class="avatar"
  class:named={!!name}
  style:background={tint && name && !skin ? `color-mix(in srgb, ${tint} 35%, transparent)` : null}
  style:width="{size}px"
  style:height="{size}px">
  {#if skin}
    <!-- face (8,8) and hat layer (40,8) of the 64×64 skin, scaled without smoothing -->
    <span class="layer" style:background-image="url({skin})" style:background-position="-{size}px -{size}px"></span>
    <span class="layer" style:background-image="url({skin})" style:background-position="-{size * 5}px -{size}px"></span>
  {:else if name}
    <span class="initial" style:color={tint ? "var(--text)" : null} style:font-size="{size * 0.45}px">{name.slice(0, 1).toUpperCase()}</span>
  {:else}
    <Icon kind="user" size={Math.round((size * 2) / 3)} color="var(--muted)" />
  {/if}
</div>

<style>
  .avatar {
    position: relative;
    flex: none;
    display: grid;
    place-items: center;
    overflow: hidden;
    border-radius: 6px;
    background: var(--surface-2);
  }

  .avatar.named {
    background: color-mix(in srgb, var(--accent) 24%, transparent);
  }

  :global(:root.pixel) .avatar {
    clip-path: var(--px-clip);
    border-radius: 0;
  }

  .layer {
    position: absolute;
    inset: 0;
    background-size: 800% auto;
    background-repeat: no-repeat;
    image-rendering: pixelated;
  }

  .initial {
    font-weight: 700;
    color: var(--accent-hover);
  }
</style>
