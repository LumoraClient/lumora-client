<script lang="ts">
  // The detail page of a project as the Swing launcher's ProjectView: back, banner (featured gallery picture or a calm
  // accent gradient), icon, title, authors, platform chip, downloads and follows, favourite / project page / install,
  // the short description, then the tabs description, gallery, versions, dependencies, changelog and info. Links in
  // texts are opened by Rust only, after it found them in the platform's own answer for this project.
  import { onMount } from "svelte";
  import {
    categoryLabel,
    content,
    count,
    loaderLabel,
    picture,
    platformLabel,
    type ContentInstance,
    type ProjectPage,
    type ProjectSummary,
    type ProjectType,
    type ProjectVersion,
  } from "../lib/content";
  import { t, te } from "../lib/i18n";
  import { escape, markdownToHtml } from "../lib/markdown";
  import Icon from "./Icon.svelte";
  import RemoteIcon from "./RemoteIcon.svelte";
  import TabBar from "./TabBar.svelte";

  let {
    summary,
    type,
    target,
    favorite,
    onback,
    oninstall,
    onfavorite,
  }: {
    summary: ProjectSummary;
    type: ProjectType;
    /** The instance the page checks versions against. */
    target: ContentInstance | null;
    favorite: boolean;
    onback: () => void;
    /** Install, optionally with a version chosen in the versions tab. */
    oninstall: (version: ProjectVersion | null) => void;
    onfavorite: () => void;
  } = $props();

  let project = $state<ProjectPage | null>(null);
  let versions = $state<ProjectVersion[]>([]);
  let error = $state<string | null>(null);
  let tab = $state("description");
  let galleryIndex = $state(0);
  let banner = $state<string | null>(null);
  let big = $state<string | null>(null);
  let s = $derived(project?.summary ?? summary);

  async function load() {
    error = null;
    try {
      const [p, vs] = await Promise.all([content.project(summary.platform, summary.id), content.versions(summary.platform, summary.id, [], [])]);
      project = p;
      versions = vs;
      const featured = p.gallery.find((g) => g.featured) ?? p.gallery[0];
      const url = featured ? (featured.rawUrl ?? featured.url) : summary.featuredImage;
      picture(url).then((d) => (banner = d));
    } catch (e) {
      error = t("project.error", te(e));
    }
  }

  onMount(() => {
    if (summary.featuredImage) picture(summary.featuredImage).then((d) => (banner ??= d));
    load();
  });

  // gallery picture in full size
  $effect(() => {
    const g = project?.gallery[galleryIndex];
    big = null;
    if (g) picture(g.rawUrl ?? g.url).then((d) => (big = d));
  });

  let authors = $derived(project && project.authors.length ? project.authors.slice(0, 4).join(", ") : s.author);
  let accepted = $derived(type === "mod" ? (target?.loaders ?? []) : []);
  const fits = (v: ProjectVersion) =>
    !!target && v.gameVersions.includes(target.minecraftVersion) && (accepted.length === 0 || v.loaders.some((l) => accepted.includes(l)));

  function best(list: ProjectVersion[]): ProjectVersion | null {
    for (const c of ["release", "beta", "alpha"]) {
      const v = list.find((x) => x.channel === c);
      if (v) return v;
    }
    return null;
  }
  let fitting = $derived(best(versions.filter(fits)) ?? best(versions));

  const date = (ms: number | null) => (ms ? new Date(ms).toLocaleDateString(navigator.language, { dateStyle: "medium" }) : "");
  const loaderNames = (ls: string[]) => (ls.length ? ls.map(loaderLabel).join(", ") : "–");
  function summarize(vs: string[]): string {
    const releases = vs.filter((v) => /^\d+(\.\d+)+$/.test(v));
    const list = releases.length ? releases : vs;
    if (!list.length) return "–";
    if (list.length <= 4) return list.join(", ");
    return `${list[0]} – ${list[list.length - 1]} (${list.length})`;
  }

  // dependency names
  let depNames = $state<Record<string, string>>({});
  $effect(() => {
    const v = fitting;
    if (tab !== "dependencies" || !v) return;
    const ids = [...new Set(v.dependencies.map((d) => d.projectId).filter((x): x is string => !!x))];
    const missing = ids.filter((id) => !(id in depNames));
    if (!missing.length) return;
    namesOf(missing);
  });
  async function namesOf(ids: string[]) {
    const out: Record<string, string> = { ...depNames };
    for (const id of ids) out[id] = id;
    depNames = out;
    try {
      const found = await content.projects(summary.platform, ids);
      depNames = { ...depNames, ...Object.fromEntries(found.flatMap((p) => [[p.id, p.title], ...(p.slug ? [[p.slug, p.title]] : [])])) };
    } catch {
      // ids are shown instead
    }
  }

  // CurseForge change logs come per file: the newest eight, once
  let cfLog = $state<string | null>(null);
  $effect(() => {
    if (tab !== "changelog" || summary.platform !== "curseforge" || cfLog !== null || !versions.length) return;
    cfLog = "";
    (async () => {
      let html = "";
      for (const v of versions.slice(0, 8)) {
        const log = await content.changelog(v.platform, v.projectId, v.id).catch(() => null);
        if (log && log.trim()) html += `<h3>${escape(v.number)}</h3>${markdownToHtml(log)}`;
      }
      cfLog = html || " ";
    })();
  });
  let changelog = $derived.by(() => {
    if (summary.platform === "curseforge") return cfLog;
    let html = "";
    let n = 0;
    for (const v of versions) {
      if (!v.changelog || !v.changelog.trim()) continue;
      if (++n > 15) break;
      html += `<h3>${escape(v.number)}</h3>${markdownToHtml(v.changelog)}`;
    }
    return html;
  });

  /** Links in rendered texts: Rust checks and opens them. */
  function clicked(e: MouseEvent) {
    const a = (e.target as HTMLElement).closest("a");
    if (!a) return;
    e.preventDefault();
    const href = a.getAttribute("href");
    if (href && href.startsWith("https://")) content.openLink(summary.platform, summary.id, href).catch(() => {});
  }

  const tabs = ["description", "gallery", "versions", "dependencies", "changelog", "info"].map((id) => ({ id, label: t(`project.tab.${id}`) }));
  const depKey: Record<string, string> = {
    required: "project.deps.required",
    optional: "project.deps.optional",
    incompatible: "project.deps.incompatible",
    embedded: "project.deps.embedded",
  };
</script>

<div class="view">
  <button class="borderless back" onclick={onback}>{t("project.back")}</button>
  <div class="banner" style:background-image={banner ? `linear-gradient(to bottom, transparent 40%, color-mix(in srgb, var(--bg) 90%, transparent)), url("${banner}")` : undefined}></div>
  <div class="row">
    <RemoteIcon url={s.iconUrl} title={s.title} size={80} />
    <div class="text">
      <div class="heading">{s.title}</div>
      <div class="meta">
        {#if authors}<span class="muted">{t("discover.by", authors)}</span>{/if}
        <span class="chip">{platformLabel(s.platform)}</span>
        <span class="muted bold">⬇ {count(s.downloads)} &nbsp; ♥ {count(s.follows)}</span>
      </div>
    </div>
    <div class="actions">
      <button class="with-icon" onclick={onfavorite}>
        <Icon kind="r_star" size={15} filled={favorite} color={favorite ? "var(--warn)" : "var(--muted)"} />{t(favorite ? "discover.unfavorite" : "discover.favorite")}
      </button>
      <button class="with-icon" onclick={() => content.openPage(s.platform, type, s.slug ?? s.id).catch(() => {})}>
        <Icon kind="globe" size={14} />{t("project.open_page")}
      </button>
      <button class="primary with-icon" onclick={() => oninstall(null)}><Icon kind="download" size={14} />{t(type === "modpack" ? "discover.install_pack" : "discover.install")}</button>
    </div>
  </div>
  {#if s.description}<p class="desc">{s.description}</p>{/if}
  <TabBar {tabs} selected={tab} onselect={(id) => (tab = id)} />

  <div class="body">
    {#if error}
      <div class="error">{error}</div>
      <div><button class="with-icon" onclick={load}><Icon kind="refresh" size={14} />{t("common.retry")}</button></div>
    {:else if !project}
      <div class="muted loading">{t("common.loading")}</div>
    {:else if tab === "description"}
      <!-- safe HTML: lib/markdown.ts escapes everything and rebuilds only simple tags and https links -->
      <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
      <div class="md" onclick={clicked}>{@html markdownToHtml(project.body) || `<p>${escape(t("project.no_description"))}</p>`}</div>
    {:else if tab === "gallery"}
      {#if project.gallery.length === 0}
        <div class="card placeholder"><Icon kind="image" size={22} />{t("project.gallery.empty")}</div>
      {:else}
        {@const g = project.gallery[galleryIndex]}
        <div class="thumbs">
          {#each project.gallery.slice(0, 12) as p, i (i)}
            <button class="thumb" class:on={i === galleryIndex} onclick={() => (galleryIndex = i)} aria-label={p.title ?? t("project.gallery.image", i + 1, project.gallery.length)}>
              {#await picture(p.url) then d}{#if d}<img src={d} alt="" />{/if}{/await}
            </button>
          {/each}
        </div>
        <div class="big" style:background-image={big ? `url("${big}")` : undefined}></div>
        <div class="controls">
          <button onclick={() => (galleryIndex = (galleryIndex - 1 + project!.gallery.length) % project!.gallery.length)}>‹</button>
          <div class="caption-text">
            <div class="bold">{(g.title && g.title.trim() ? g.title : t("project.gallery.image", galleryIndex + 1, project.gallery.length)) + `  (${galleryIndex + 1}/${project.gallery.length})`}</div>
            {#if g.description && g.description.trim()}<div class="muted small">{g.description}</div>{/if}
          </div>
          <button onclick={() => (galleryIndex = (galleryIndex + 1) % project!.gallery.length)}>›</button>
        </div>
      {/if}
    {:else if tab === "versions"}
      {#if versions.length === 0}<div class="muted">{t("project.versions.empty")}</div>{/if}
      {#each versions.slice(0, 150) as v (v.id)}
        <div class="card version" class:fits={fits(v)}>
          <div class="vtext">
            <div class="vline">
              <span class="bold">{v.number}</span>
              {#if v.channel !== "release"}<span class="chip warn">{t(`version.channel.${v.channel}`)}</span>{/if}
              {#if fits(v) && target}<span class="chip ok">{t("project.versions.fits", target.name)}</span>{/if}
            </div>
            <div class="muted small">{loaderNames(v.loaders)} · {summarize(v.gameVersions)} · {date(v.published)} · ⬇ {count(v.downloads)}</div>
          </div>
          <button class="with-icon" onclick={() => oninstall(v)}><Icon kind="download" size={14} />{t(type === "modpack" ? "discover.install_pack" : "discover.install")}</button>
        </div>
      {/each}
      {#if versions.length > 150}<div class="muted small">{t("project.versions.more", versions.length - 150)}</div>{/if}
    {:else if tab === "dependencies"}
      {#if !fitting}
        <div class="card placeholder"><Icon kind="image" size={22} />{t("project.versions.empty")}</div>
      {:else}
        {@const deps = fitting.dependencies.filter((d) => d.kind !== "embedded")}
        <div class="muted">{t("project.deps.for", fitting.number, target?.name ?? "")}</div>
        {#if deps.length === 0}
          <div>{t("project.deps.none")}</div>
        {:else}
          <div class="bold">{project.summary.title}</div>
          {#each deps as d, i (i)}
            <div class="dep">
              <span class="muted">├</span>
              <span>{d.projectId ? (depNames[d.projectId] ?? d.projectId) : (d.fileName ?? "?")}</span>
              <span class="chip" class:fail={d.kind === "incompatible"} class:plain={d.kind === "optional"}>{t(depKey[d.kind])}</span>
            </div>
          {/each}
          <div class="muted small">{t("project.deps.hint")}</div>
        {/if}
      {/if}
    {:else if tab === "changelog"}
      {#if changelog === null || changelog === ""}
        {#if summary.platform === "curseforge" && changelog === ""}
          <div class="muted">{t("common.loading")}</div>
        {:else}
          <div class="card placeholder"><Icon kind="image" size={22} />{t("project.changelog.empty")}</div>
        {/if}
      {:else if !changelog.trim()}
        <div class="card placeholder"><Icon kind="image" size={22} />{t("project.changelog.empty")}</div>
      {:else}
        <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
        <div class="md" onclick={clicked}>{@html changelog}</div>
      {/if}
    {:else}
      {@const p = project}
      <div class="info">
        <span>{t("project.info.license")}</span><span>{p.licenseName ?? s.license ?? "–"}</span>
        <span>{t("project.info.loaders")}</span><span>{loaderNames(s.loaders)}</span>
        <span>{t("project.info.versions")}</span><span>{summarize(s.gameVersions)}</span>
        <span>{t("project.info.client")}</span><span>{t(`project.side.${s.client}`)}</span>
        <span>{t("project.info.server")}</span><span>{t(`project.side.${s.server}`)}</span>
        <span>{t("project.info.downloads")}</span><span>{count(s.downloads)}</span>
        {#if s.created}<span>{t("project.info.published")}</span><span>{date(s.created)}</span>{/if}
        {#if s.updated}<span>{t("project.info.updated")}</span><span>{date(s.updated)}</span>{/if}
        <span>{t("project.info.categories")}</span><span>{s.categories.map((c) => categoryLabel(c)).join(", ") || "–"}</span>
      </div>
      <div class="caption">{t("project.links")}</div>
      <div class="links">
        <button class="with-icon" onclick={() => content.openPage(s.platform, type, s.slug ?? s.id).catch(() => {})}><Icon kind="globe" size={14} />{platformLabel(s.platform)}</button>
        {#each p.links as [k, url] (k)}
          <button class="with-icon" onclick={() => content.openLink(s.platform, s.id, url).catch(() => {})}><Icon kind="globe" size={14} />{t(`project.link.${k}`)}</button>
        {/each}
        {#each p.donations as d (d)}
          <button class="with-icon" onclick={() => content.openLink(s.platform, s.id, d).catch(() => {})}><Icon kind="r_heart" size={14} />{t("project.link.donate")}</button>
        {/each}
      </div>
    {/if}
  </div>
</div>

<style>
  .view {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .back {
    align-self: flex-start;
    margin-bottom: -4px;
  }
  .banner {
    height: 150px;
    border-radius: 14px;
    background:
      linear-gradient(to bottom, transparent 40%, color-mix(in srgb, var(--bg) 90%, transparent)),
      linear-gradient(135deg, color-mix(in srgb, var(--accent-deep) 55%, transparent), color-mix(in srgb, var(--accent-2) 24%, transparent));
    background-size: cover;
    background-position: center;
  }
  :global(:root.pixel) .banner {
    border-radius: 0;
    clip-path: var(--px-clip);
  }
  .row {
    display: flex;
    gap: 14px;
    align-items: flex-start;
  }
  .text {
    flex: 1;
    min-width: 0;
    padding-top: 6px;
  }
  .meta {
    margin-top: 4px;
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
    font-size: 13px;
  }
  .actions {
    display: flex;
    gap: 8px;
    padding-top: 10px;
  }
  .desc {
    margin: 0;
    font-size: 13.5px;
    line-height: 1.45;
  }
  .body {
    display: flex;
    flex-direction: column;
    gap: 6px;
    margin-top: 2px;
  }
  .loading {
    font-size: 14px;
  }
  .bold {
    font-weight: 700;
  }
  .small {
    font-size: 12px;
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
  .md {
    user-select: text;
    font-size: 14px;
    line-height: 1.5;
    max-width: 900px;
    overflow-wrap: anywhere;
  }
  .md :global(h2) {
    font-size: 20px;
    margin: 14px 0 6px;
  }
  .md :global(h3) {
    font-size: 17px;
    margin: 12px 0 4px;
  }
  .md :global(h4) {
    font-size: 15px;
    margin: 10px 0 4px;
  }
  .md :global(p) {
    margin: 0 0 8px;
  }
  .md :global(a) {
    color: var(--accent-hover);
    cursor: pointer;
  }
  .md :global(code),
  .md :global(pre) {
    font-family: Consolas, monospace;
    background: var(--surface-2);
  }
  .md :global(pre) {
    padding: 6px;
    white-space: pre-wrap;
  }
  .md :global(blockquote) {
    color: var(--muted);
    margin: 4px 0 8px 12px;
  }
  .md :global(li) {
    margin: 2px 0;
  }
  .placeholder {
    display: flex;
    align-items: center;
    gap: 10px;
    min-height: 160px;
    max-width: 600px;
    font-size: 14px;
    color: var(--muted);
  }
  .thumbs {
    display: flex;
    gap: 6px;
    flex-wrap: wrap;
  }
  .thumb {
    width: 100px;
    height: 58px;
    padding: 0;
    min-height: 0;
    border: 2px solid var(--border);
    background: var(--surface-2);
    overflow: hidden;
    border-radius: 6px;
  }
  .thumb.on {
    border-color: var(--accent);
  }
  .thumb img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .big {
    height: 430px;
    border-radius: 14px;
    background: linear-gradient(135deg, color-mix(in srgb, var(--accent-deep) 55%, transparent), color-mix(in srgb, var(--accent-2) 24%, transparent));
    background-size: contain;
    background-repeat: no-repeat;
    background-position: center;
  }
  .controls {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  .caption-text {
    flex: 1;
    font-size: 13.5px;
  }
  .version {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 8px 12px;
  }
  .version.fits {
    border-color: color-mix(in srgb, var(--ok) 55%, transparent);
  }
  .vtext {
    flex: 1;
    min-width: 0;
  }
  .vline {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 14px;
  }
  .chip.warn {
    background: color-mix(in srgb, var(--warn) 20%, transparent);
    color: var(--warn);
  }
  .chip.ok {
    background: color-mix(in srgb, var(--ok) 20%, transparent);
    color: var(--ok);
  }
  .chip.fail {
    background: color-mix(in srgb, var(--fail) 20%, transparent);
    color: var(--text);
  }
  .chip.plain {
    background: color-mix(in srgb, var(--muted) 20%, transparent);
    color: var(--text);
  }
  .dep {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 4px 0 4px 18px;
    font-size: 13.5px;
  }
  .info {
    display: grid;
    grid-template-columns: 200px 1fr;
    gap: 4px 12px;
    font-size: 13px;
  }
  .info > span:nth-child(odd) {
    font-weight: 700;
    color: var(--muted);
  }
  .caption {
    margin: 12px 0 6px;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
    text-transform: uppercase;
  }
  .links {
    display: flex;
    gap: 8px;
    flex-wrap: wrap;
  }
</style>
