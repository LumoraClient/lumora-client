<script lang="ts">
  // Start page (LauncherWindow.homePage): the banner with the start controls; below it the dashboard.
  import type { QuickPlay, QuickPlayServer } from "../lib/api";
  import Hero from "../components/Hero.svelte";
  import HomeDashboard from "../components/HomeDashboard.svelte";

  let {
    servers,
    onplay,
    onpicker,
    onquickplay,
    onrecent,
    onnavigate,
  }: {
    servers: QuickPlayServer[];
    onplay: () => void;
    onpicker: (anchor: HTMLElement) => void;
    onquickplay: (s: QuickPlayServer) => void;
    onrecent: (instance: string, quickPlay: QuickPlay | null, repair: boolean) => void;
    onnavigate: (page: string) => void;
  } = $props();
</script>

<div class="home">
  <Hero {servers} {onplay} {onpicker} {onquickplay} />
  <HomeDashboard onplay={onrecent} {onnavigate} />
</div>

<style>
  .home {
    display: flex;
    flex-direction: column;
    gap: 16px;
  }
</style>
