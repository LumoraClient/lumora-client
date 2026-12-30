<script lang="ts">
  // Article over the whole launcher window (ArticleView.java): centred title and subtitle, date and author, a large
  // picture, then the text with headings, lists and screenshots and the changelog of the update. Only for reading.
  // Esc, the X or a click beside the article closes it.
  import { t } from "../lib/i18n";
  import { longDate, news, type Article } from "../lib/news.svelte";
  import { inline, list, sanitize } from "../lib/articleHtml";
  import Icon from "./Icon.svelte";
  import NewsPicture from "./NewsPicture.svelte";

  let { article }: { article: Article } = $props();

  let failed = $state(false);

  function openLink() {
    failed = false;
    news.openLink(article).catch(() => (failed = true));
  }

  function focus(node: HTMLElement) {
    node.focus();
  }
</script>

<svelte:window onkeydown={(e) => e.key === "Escape" && news.close()} />

<div class="overlay" role="presentation" onclick={(e) => e.target === e.currentTarget && news.close()}>
  <div class="article stepped" role="dialog" aria-modal="true" aria-label={article.title}>
    <div class="bar">
      {#if failed}<span class="error">{t("error.open_link")}</span>{/if}
      {#if article.link}
        <button title={article.link} onclick={openLink}><Icon kind="globe" size={15} />{t("article.open_browser")}</button>
      {/if}
      <button class="close" title={t("article.close")} aria-label={t("article.close")} use:focus onclick={() => news.close()}><Icon kind="x" size={15} /></button>
    </div>
    <div class="scroll">
      <div class="column">
        <h1>{article.title}</h1>
        {#if article.subtitle}<p class="subtitle">{article.subtitle}</p>{/if}
        <div class="chips">
          {#if article.date}<span class="info stepped"><Icon kind="clock" size={15} />{longDate(article.date)}</span>{/if}
          <span class="info stepped"><Icon kind="user" size={15} />{article.author}</span>
          {#if article.badge}<span class="info stepped"><Icon kind="cube" size={15} />{article.badge}</span>{/if}
        </div>
        {#if article.hero}
          <div class="picture hero stepped"><NewsPicture image={article.hero} source={article.source} fit /></div>
        {/if}
        {#each article.blocks as b, i (i)}
          {#if b.kind === "heading"}
            <h2>{b.text}</h2>
          {:else if b.kind === "section"}
            <div class="section"><span>{b.text}</span></div>
          {:else if b.kind === "image"}
            <figure>
              <div class="picture stepped"><NewsPicture image={b.image} source={article.source} fit /></div>
              {#if b.caption}<figcaption>{b.caption}</figcaption>{/if}
            </figure>
          {:else}
            <!-- safe HTML: lib/articleHtml.ts escapes all texts and keeps only simple text tags without attributes -->
            <div class="text">
              {#if b.kind === "paragraph"}<p>{@html inline(b.text)}</p>
              {:else if b.kind === "list"}{@html list(b.items)}
              {:else}{@html sanitize(b.html)}{/if}
            </div>
          {/if}
        {/each}
        {#if article.link}
          <div class="more"><button onclick={openLink}><Icon kind="globe" size={15} />{t("article.read_more")}</button></div>
        {/if}
      </div>
    </div>
  </div>
</div>

<style>
  .overlay {
    position: fixed;
    inset: 0;
    z-index: 40;
    padding: 18px;
    background: rgba(3, 5, 10, 0.69);
    animation: appear 0.16s ease-out;
  }

  /* reduced motion pauses animations; paused at its start this one would stay invisible */
  :global(:root.calm) .overlay {
    animation: none;
  }

  @keyframes appear {
    from {
      opacity: 0;
    }
  }

  .article {
    display: flex;
    flex-direction: column;
    height: 100%;
    background: color-mix(in srgb, var(--surface) 35%, var(--bg));
    border: 1px solid var(--border);
    border-radius: 18px;
  }

  .bar {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: 8px;
    padding: 12px 12px 4px;
  }

  button {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }

  .close {
    padding: 0 10px;
  }

  .scroll {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    margin: 0 4px 10px 0;
    padding: 8px 32px 30px;
  }

  .column {
    max-width: 800px;
    margin: 0 auto;
    user-select: text;
  }

  h1 {
    font-size: 34px;
    line-height: 1.25;
    color: #fff;
    text-align: center;
    overflow-wrap: anywhere;
  }

  .subtitle {
    margin: 12px 0 0;
    font-size: 16.5px;
    line-height: 1.5;
    color: color-mix(in srgb, var(--muted) 45%, var(--text));
    text-align: center;
  }

  .chips {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 12px;
    margin: 18px 0 26px;
  }

  .info {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    height: 35px;
    padding: 0 14px;
    font-size: 13.5px;
    font-weight: 700;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: var(--arc);
  }

  .picture {
    overflow: hidden;
    border: 1px solid var(--border);
    border-radius: 14px;
  }

  .hero {
    margin-bottom: 26px;
  }

  h2 {
    margin: 0 0 10px;
    font-size: 20px;
    color: #fff;
  }

  .section {
    display: flex;
    align-items: center;
    gap: 12px;
    margin: 18px 0 14px;
    font-size: 13px;
    font-weight: 700;
    letter-spacing: 1px;
    text-transform: uppercase;
    color: var(--accent-hover);
  }

  .section::after {
    content: "";
    flex: 1;
    height: 1px;
    background: var(--border);
  }

  figure {
    margin: 0 0 22px;
  }

  figcaption {
    margin-top: 10px;
    padding: 0 10px;
    font-size: 13.5px;
    color: var(--muted);
    text-align: center;
  }

  .text {
    margin-bottom: 14px;
    font-size: 15px;
    line-height: 1.5;
    overflow-wrap: anywhere;
  }

  .text :global(p) {
    margin: 0 0 10px;
  }

  .text :global(p:last-child) {
    margin-bottom: 0;
  }

  .text :global(ul),
  .text :global(ol) {
    margin: 0 0 10px;
    padding-left: 22px;
  }

  .text :global(li) {
    margin-bottom: 7px;
  }

  .text :global(li > ul) {
    margin: 7px 0 0;
  }

  .text :global(b),
  .text :global(strong) {
    color: #fff;
  }

  .text :global(code) {
    font-family: Consolas, monospace;
    color: var(--accent-2);
  }

  .text :global(:is(h1, h2, h3, h4, h5, h6)) {
    margin: 18px 0 8px;
    font-size: 17px;
    color: #fff;
  }

  .text :global(h1) {
    font-size: 24px;
  }

  .text :global(h2) {
    font-size: 21px;
  }

  .more {
    display: flex;
    justify-content: center;
    margin-top: 4px;
  }
</style>
