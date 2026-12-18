<script lang="ts">
  import { iconMarkup, type IconKind } from "../lib/icons";

  let {
    kind,
    size = 16,
    filled = false,
    color = "currentColor",
  }: { kind: IconKind; size?: number; filled?: boolean; color?: string } = $props();
</script>

<!-- markup comes only from the fixed icon table in lib/icons.ts, never from user or network data -->
<svg
  class="icon"
  width={size}
  height={size}
  viewBox="0 0 24 24"
  fill="none"
  stroke="currentColor"
  stroke-width="2"
  stroke-linecap="round"
  stroke-linejoin="round"
  style:color={color}
  aria-hidden="true">{@html iconMarkup(kind, filled)}</svg>

<style>
  .icon {
    flex: none;
    display: inline-block;
    vertical-align: middle;
    overflow: visible;
  }
</style>
