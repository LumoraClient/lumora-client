<script lang="ts">
  // Start page: the banner with the start controls, below it all news of Lumora.
  import { onMount } from "svelte";
  import type { QuickPlayServer } from "../lib/api";
  import { builds } from "../lib/builds.svelte";
  import { t, tn } from "../lib/i18n";
  import { launcherUpdate } from "../lib/launcherUpdate.svelte";
  import { newest, news } from "../lib/news.svelte";
  import Hero from "../components/Hero.svelte";
  import Icon from "../components/Icon.svelte";
  import NewsCard from "../components/NewsCard.svelte";

  let {
    uuid,
    servers,
    onplay,
    onpicker,
    onquickplay,
    onnavigate,
  }: {
    /** The active account, null when signed out. */
    uuid: string | null;
    servers: QuickPlayServer[];
    onplay: () => void;
    onpicker: (anchor: HTMLElement) => void;
    onquickplay: (s: QuickPlayServer) => void;
    onnavigate: (page: string) => void;
  } = $props();

  onMount(() => {
    news.load().catch(() => {});
  });

  const items = $derived(newest([...news.lumora.items]));
</script>

<div class="home">
  <Hero {uuid} {servers} {onplay} {onpicker} {onquickplay} />
  {#if builds.update || launcherUpdate.components.length > 0}
    <div class="updates">
      {#if builds.update}
        <button onclick={() => onnavigate("builds")}><Icon kind="download" size={15} />{t("home.lumora_update", builds.update)}</button>
      {/if}
      {#if launcherUpdate.components.length > 0}
        <button onclick={() => launcherUpdate.offerComponents()}><Icon kind="refresh" size={15} />{tn("home.stat.updates", launcherUpdate.components.length)}</button>
      {/if}
    </div>
  {/if}
  <section class="news" aria-label={t("nav.news")}>
    {#each items as item (item.id)}
      <NewsCard {item} />
    {/each}
  </section>
  {#if items.length === 0 && !news.loading}<div class="muted">{t("news.empty")}</div>{/if}
  <button class="more" onclick={() => onnavigate("news")}><Icon kind="news" size={16} />{t("home.more_news")}</button>
</div>

<style>
  .home {
    display: flex;
    flex-direction: column;
    gap: 14px;
    padding-bottom: 16px;
    container-type: inline-size;
  }

  .updates {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
  }

  .updates button,
  .more {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    font-weight: 700;
  }

  .updates button {
    color: var(--accent-text);
    background: color-mix(in srgb, var(--accent) 16%, var(--surface));
    border-color: var(--accent);
  }

  .news {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 14px 12px;
  }

  @container (max-width: 940px) {
    .news {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }
  }

  .more {
    align-self: center;
    margin-top: 6px;
  }
</style>
