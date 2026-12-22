<script lang="ts">
  // Group or role tile (SocialPaint.groupTile): rounded square in its colour with its symbol.
  import { rgb, symbol } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";

  let { icon, color, size }: { icon: string; color: number; size: number } = $props();
</script>

<span
  class="tile stepped"
  style:width="{size}px"
  style:height="{size}px"
  style:border-radius="{size / 6}px"
  style:background="color-mix(in srgb, {rgb(color)} 27%, transparent)">
  <Icon kind={symbol(icon)} size={Math.round(size * 0.56)} color="color-mix(in srgb, {rgb(color)} 75%, #fff)" />
</span>

<style>
  .tile {
    flex: none;
    display: grid;
    place-items: center;
  }
</style>
