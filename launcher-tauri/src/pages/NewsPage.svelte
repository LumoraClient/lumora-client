<script lang="ts">
  // News (NewsPage.java): News | Changelog, filtered by all | Lumora | Minecraft. Lumora's entries ship with the
  // launcher, Minecraft's come from Mojang's launcher content service. A click opens the article (ArticleView).
  import { onMount } from "svelte";
  import { t } from "../lib/i18n";
  import { settings } from "../lib/settings";
  import { dayText, news, sourceLabel, type Change, type NewsItem } from "../lib/news.svelte";
  import Icon from "../components/Icon.svelte";
  import NewsPicture from "../components/NewsPicture.svelte";
  import TabBar from "../components/TabBar.svelte";

  const FILTERS = ["all", "lumora", "minecraft"] as const;

  let snapshots = $state(false);

  onMount(() => {
    news.load().catch(() => {});
    settings.get().then((s) => (snapshots = s.values.showSnapshots)).catch(() => {});
  });

  function showSnapshots(on: boolean) {
    snapshots = on;
    settings.set("showSnapshots", on).catch(() => {});
  }

  /** Newest first, entries without a date last. */
  const newest = <T extends { date: string | null }>(list: T[]) => list.sort((a, b) => (b.date ?? "").localeCompare(a.date ?? ""));

  const lumora = $derived(news.filter !== "minecraft" ? news.lumora : null);
  const minecraft = $derived(news.filter !== "lumora" ? news.minecraft : null);
  const items = $derived<NewsItem[]>(newest([...(lumora?.items ?? []), ...(minecraft?.items.slice(0, 30) ?? [])]));
  const changes = $derived<Change[]>(
    newest([...(lumora?.changes ?? []), ...(minecraft?.changes.filter((c) => snapshots || !c.snapshot).slice(0, 40) ?? [])]),
  );

  const note = $derived.by(() => {
    const empty = (news.view === "news" ? items : changes).length === 0;
    if (news.loading && news.filter !== "lumora" && !news.minecraft) return t("news.loading");
    if (!empty) return null;
    return news.filter === "minecraft" && news.minecraft?.items.length === 0 ? t("news.unreachable") : t("news.empty");
  });

  const meta = (i: NewsItem) => [i.date && dayText(i.date), i.author].filter(Boolean).join("  ·  ");

  function open(entry: NewsItem | Change) {
    news.open(entry).catch(() => {});
  }
</script>

<div class="page">
  <div class="bar">
    <TabBar
      tabs={[
        { id: "news", label: t("nav.news") },
        { id: "changelog", label: t("news.changelog") },
      ]}
      selected={news.view}
      onselect={(id) => (news.view = id as typeof news.view)} />
    <span class="separator"></span>
    <div class="segmented">
      {#each FILTERS as f (f)}
        <button class:on={news.filter === f} aria-pressed={news.filter === f} onclick={() => (news.filter = f)}>{f === "all" ? t("common.all") : sourceLabel(f)}</button>
      {/each}
    </div>
    {#if news.view === "changelog"}
      <label class="check"><input type="checkbox" checked={snapshots} onchange={(e) => showSnapshots(e.currentTarget.checked)} />{t("news.show_snapshots")}</label>
    {/if}
  </div>

  <div class="content">
    {#if news.view === "news"}
      {#if items.length}
        {@const first = items[0]}
        <button class="hero" onclick={() => open(first)}>
          <NewsPicture image={first.image} source={first.source} />
          <span class="shade"></span>
          <span class="chip source {first.source}">{sourceLabel(first.source)}</span>
          <span class="hero-text">
            <span class="meta">{meta(first)}</span>
            <span class="hero-title clamp">{first.title}</span>
            <span class="hero-teaser clamp">{first.text}</span>
          </span>
        </button>
        <div class="grid">
          {#each items.slice(1) as i (i.source + i.id)}
            <button class="news stepped" onclick={() => open(i)}>
              <span class="cover"><NewsPicture image={i.image} source={i.source} /></span>
              <span class="chip source {i.source}">{sourceLabel(i.source)}</span>
              <span class="news-text">
                <span class="meta">{meta(i)}</span>
                <span class="title clamp">{i.title}</span>
                <span class="teaser clamp">{i.text}</span>
              </span>
            </button>
          {/each}
        </div>
      {/if}
    {:else}
      {#each changes as c (c.source + c.id)}
        <button class="card change" class:hover={c.article} disabled={!c.article} onclick={() => open(c)}>
          <span class="thumb stepped">
            {#if c.source === "lumora" && !c.image}
              <span class="cube"><Icon kind="cube" size={34} color="var(--accent-hover)" /></span>
            {:else}
              <NewsPicture image={c.image} source={c.source} />
            {/if}
          </span>
          <span class="change-text">
            <span class="line">
              <span class="chip" class:release={c.source === "minecraft" && !c.snapshot} class:snapshot={c.snapshot}>
                {c.source === "lumora" ? `Lumora ${c.version}` : c.snapshot ? "Snapshot" : "Release"}
              </span>
              {#if c.date}<span class="muted">{dayText(c.date)}</span>{/if}
            </span>
            <span class="title">{c.title}</span>
            {#if c.items.length}
              <span class="items">{#each c.items as item, n (n)}<span>•&nbsp; {item}</span>{/each}</span>
            {/if}
            {#if c.article}<span class="link">{t(c.source === "lumora" ? "news.full_changelog" : "news.patch_notes")}</span>{/if}
          </span>
        </button>
      {/each}
    {/if}
    {#if note}<div class="note muted">{note}</div>{/if}
  </div>
</div>

<style>
  .page {
    display: flex;
    flex-direction: column;
    gap: 14px;
    height: 100%;
    min-height: 0;
  }

  .bar {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 12px;
  }

  .separator {
    width: 1px;
    height: 24px;
    margin: 0 4px;
    background: var(--border);
  }

  .check {
    display: inline-flex;
    align-items: center;
    gap: 7px;
    cursor: pointer;
  }

  .content {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    padding-right: 4px;
  }

  .hero,
  .news,
  .change {
    display: block;
    width: 100%;
    padding: 0;
    text-align: left;
  }

  .hero {
    position: relative;
    height: 360px;
    margin-bottom: 14px;
    overflow: hidden;
    border-radius: 18px;
  }

  .hero:hover {
    border-color: var(--accent);
  }

  .shade {
    position: absolute;
    inset: 0;
    background: linear-gradient(to bottom, rgba(10, 12, 16, 0) 25%, rgba(10, 12, 16, 0.92)), linear-gradient(to right, rgba(10, 12, 16, 0.59), rgba(10, 12, 16, 0) 60%);
  }

  .chip.source {
    position: absolute;
    top: 12px;
    left: 14px;
    font-size: 12px;
    color: #fff;
  }

  .hero .chip.source {
    top: 20px;
    left: 22px;
  }

  .source.lumora {
    background: var(--accent-pressed);
  }

  .source.minecraft {
    background: #3f7a3a;
  }

  .hero-text {
    position: absolute;
    right: 24px;
    bottom: 20px;
    left: 24px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }

  .meta {
    font-size: 12px;
    font-weight: 700;
    text-transform: uppercase;
    white-space: pre-wrap;
    color: var(--muted);
  }

  .hero .meta {
    font-size: 12.5px;
    color: #d7dce3;
  }

  .clamp {
    display: -webkit-box;
    overflow: hidden;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
  }

  .hero-title {
    font-size: 27px;
    font-weight: 700;
    line-height: 32px;
    color: #fff;
  }

  .hero-teaser {
    font-size: 14.5px;
    line-height: 20px;
    color: #e3e7ec;
  }

  .grid {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 14px;
  }

  .news {
    position: relative;
    display: flex;
    flex-direction: column;
    overflow: hidden;
    background: var(--surface);
    border-radius: 16px;
  }

  .news:hover:not(:disabled) {
    background: var(--surface-2);
    border-color: var(--accent);
  }

  .cover {
    flex: none;
    width: 100%;
    overflow: hidden;
    aspect-ratio: 2;
  }

  .news-text {
    display: flex;
    flex-direction: column;
    gap: 6px;
    padding: 13px 16px 14px;
  }

  .title {
    font-size: 16px;
    font-weight: 700;
    line-height: 21px;
  }

  .teaser {
    font-size: 13px;
    line-height: 18px;
    color: var(--muted);
    -webkit-line-clamp: 3;
    line-clamp: 3;
  }

  .change {
    display: flex;
    gap: 16px;
    margin-bottom: 10px;
    padding: 14px 18px 14px 14px;
    color: var(--text);
    background: var(--surface);
    opacity: 1;
  }

  .thumb {
    flex: none;
    width: 76px;
    height: 76px;
    overflow: hidden;
    border-radius: 12px;
  }

  .cube {
    display: grid;
    place-items: center;
    height: 100%;
    background: linear-gradient(135deg, color-mix(in srgb, var(--accent) 35%, var(--bg)), var(--surface-2));
  }

  .change-text {
    display: flex;
    flex: 1;
    flex-direction: column;
    gap: 6px;
    min-width: 0;
  }

  .line {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 12.5px;
  }

  .chip.release {
    color: #c4f3da;
    background: color-mix(in srgb, var(--ok) 20%, transparent);
  }

  .chip.snapshot {
    color: #fbe3b3;
    background: color-mix(in srgb, var(--warn) 20%, transparent);
  }

  .items {
    display: flex;
    flex-direction: column;
    gap: 2px;
    font-size: 13px;
    color: var(--muted);
  }

  .link {
    font-size: 13px;
    color: var(--accent-hover);
  }

  .note {
    padding: 14px 2px 4px;
    font-size: 13.5px;
  }
</style>
