<script lang="ts">
  // Start page (LauncherWindow.homePage): the banner with the start controls; below it the dashboard.
  import type { QuickPlayServer } from "../lib/api";
  import Hero from "../components/Hero.svelte";

  let {
    servers,
    onplay,
    onpicker,
    onquickplay,
  }: {
    servers: QuickPlayServer[];
    onplay: () => void;
    onpicker: (anchor: HTMLElement) => void;
    onquickplay: (s: QuickPlayServer) => void;
  } = $props();
</script>

<div class="home">
  <Hero {servers} {onplay} {onpicker} {onquickplay} />
</div>

<style>
  .home {
    display: flex;
    flex-direction: column;
    gap: 16px;
  }
</style>
