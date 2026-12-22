<script lang="ts">
  // Small voxel grass block (own drawing of the Swing launcher's HomeDashboard): green top, earth sides.
  let { size }: { size: number } = $props();
</script>

<svg width={size} height={size} viewBox="0 0 100 100" aria-hidden="true">
  <path fill="#5fa83a" d="M50 4L95 27L50 50L5 27Z" />
  <path fill="#7a5230" d="M5 27L50 50L50 96L5 73Z" />
  <path fill="#5e3e24" d="M95 27L50 50L50 96L95 73Z" />
  <path fill="#4c8c2c" d="M5 27L50 50L50 60L5 37Z" />
  <path fill="#3e7524" d="M95 27L50 50L50 60L95 37Z" />
</svg>

<style>
  svg {
    flex: none;
  }
</style>
