<script lang="ts">
  // Icon of an instance (InstancePicker / InstanceTile): its own picture, else a tile in the loader colour with the
  // loader's mark (star for Lumora, cube for Vanilla, F / Q / FG / NF for the mod loaders).
  import type { InstanceInfo } from "../lib/api";
  import { brighter, kindColor } from "../lib/instanceUi";
  import { hex, rgba } from "../lib/theme";
  import Icon from "./Icon.svelte";

  let { instance, size = 32 }: { instance: InstanceInfo; size?: number } = $props();

  let color = $derived(kindColor(instance.kind));
  let mark = $derived(
    ({ fabric: "F", quilt: "Q", forge: "FG", neoforge: "NF" } as Record<string, string>)[instance.kind] ?? null,
  );
</script>

{#if instance.icon}
  <img class="pic stepped" src={instance.icon} alt="" style:width="{size}px" style:height="{size}px" />
{:else}
  <span class="tile stepped" style:width="{size}px" style:height="{size}px" style:background={rgba(color, 50)}>
    {#if mark}
      <span class="mark" style:color={hex(color)} style:font-size="{(mark.length > 1 ? 10.5 : 13) * (size / 32)}px">{mark}</span>
    {:else}
      <Icon kind={instance.kind === "lumora" ? "r_star" : "cube"} size={size - 18} color={hex(brighter(color))} />
    {/if}
  </span>
{/if}

<style>
  .pic,
  .tile {
    flex: none;
    border-radius: calc(var(--arc) * 0.8);
  }
  .pic {
    object-fit: cover;
  }
  .tile {
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }
  .mark {
    font-weight: 700;
    line-height: 1;
  }
</style>
