<script lang="ts">
  // One entry of the news as a card: picture with the source, date, title and the first lines. A click opens it.
  import { meta, news, sourceLabel, type NewsItem } from "../lib/news.svelte";
  import NewsPicture from "./NewsPicture.svelte";

  let { item }: { item: NewsItem } = $props();
</script>

<button class="news stepped" onclick={() => news.open(item).catch(() => {})}>
  <span class="cover"><NewsPicture image={item.image} source={item.source} /></span>
  <span class="chip {item.source}">{sourceLabel(item.source)}</span>
  <span class="text">
    <span class="meta">{meta(item)}</span>
    <span class="title clamp">{item.title}</span>
    <span class="teaser clamp">{item.text}</span>
  </span>
</button>

<style>
  .news {
    position: relative;
    display: flex;
    flex-direction: column;
    width: 100%;
    padding: 0;
    overflow: hidden;
    text-align: left;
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
    aspect-ratio: 2.2;
  }

  .chip {
    position: absolute;
    top: 12px;
    left: 14px;
    font-size: 12px;
    color: #fff;
  }

  .chip.lumora {
    background: var(--accent-pressed);
  }

  .chip.minecraft {
    background: #3f7a3a;
  }

  .text {
    display: flex;
    flex-direction: column;
    gap: 6px;
    padding: 12px 14px 14px;
  }

  .meta {
    font-size: 12px;
    font-weight: 700;
    text-transform: uppercase;
    white-space: pre-wrap;
    color: var(--muted);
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
  }

  .clamp {
    display: -webkit-box;
    overflow: hidden;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
  }
</style>
