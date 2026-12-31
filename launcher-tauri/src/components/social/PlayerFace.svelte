<script lang="ts">
  // A player's head in the chat lists (SocialPaint.face), with the status dot at its corner where the status is known.
  import { nameColor, modeColor, type Presence } from "../../lib/social.svelte";
  import Avatar from "../Avatar.svelte";

  let {
    uuid,
    name,
    size,
    presence = null,
    ring = "var(--surface)",
  }: { uuid: string; name: string; size: number; presence?: Presence | null; ring?: string } = $props();
</script>

<span class="face">
  <Avatar {uuid} {name} {size} tint={nameColor(uuid)} />
  {#if presence}
    <span class="dot" class:small={size < 32} style:background={modeColor(presence)} style:border-color={ring}></span>
  {/if}
</span>

<style>
  .face {
    position: relative;
    flex: none;
    display: block;
  }
  .dot {
    position: absolute;
    right: -4px;
    bottom: -4px;
    width: 14px;
    height: 14px;
    border: 2px solid;
    border-radius: 50%;
  }
  .dot.small {
    right: -3px;
    bottom: -3px;
    width: 11px;
    height: 11px;
  }
</style>
