<script lang="ts">
  // "Spieler entdecken", in place of the chat: finding players, what friends and followed players let others know, who
  // follows whom, and what the player shares. The server is only asked when a part is opened or the player wants it.
  import { onDestroy, untrack, type Snippet } from "svelte";
  import { dateTime, t, te, tn } from "../../lib/i18n";
  import type { IconKind } from "../../lib/icons";
  import { ago } from "../../lib/instanceUi";
  import { DEEDS, interestText, SHARED_SERVERS_MAX, social, type Action, type Deed, type Profile, type Suggestion } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import ToggleSwitch from "../ToggleSwitch.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import PrivacyLevels from "./PrivacyLevels.svelte";
  import RankBadge from "./RankBadge.svelte";
  import SocialPanel from "./SocialPanel.svelte";

  let { toast, onclose }: { toast: Snippet; onclose: () => void } = $props();

  type Tab = "find" | "feed" | "follows" | "share";
  const TABS: { id: Tab; icon: IconKind }[] = [
    { id: "find", icon: "search" },
    { id: "feed", icon: "news" },
    { id: "follows", icon: "users" },
    { id: "share", icon: "sliders" },
  ];

  let tab = $state<Tab>("find");
  let failure = $state("");
  /** The setting that is being changed, or "list" while the server is asked. */
  let busy = $state("");

  let asked = $state("");
  let searching = $state(false);
  /** null: found nobody. undefined: not searched yet. */
  let found = $state.raw<Profile | null | undefined>(undefined);
  let players = $state.raw<Suggestion[] | null>(null);
  let deeds = $state.raw<Deed[] | null>(null);
  let more = $state(false);

  const d = $derived(social.state?.discover ?? null);
  const blocked = $derived(new Set(social.state?.blocked.map((p) => p.uuid)));
  const friends = $derived(new Set(social.state?.friends.map((f) => f.uuid)));
  const suggested = $derived((players ?? []).filter((p) => !blocked.has(p.uuid) && !friends.has(p.uuid)));
  const shown = $derived((deeds ?? []).filter((x) => !blocked.has(x.player.uuid)));
  const levels = $derived((social.state?.privacy?.settings ?? []).filter((x) => ["discover", "follow", "feed"].includes(x.key)));

  let gone = false;
  onDestroy(() => (gone = true));

  /** An answer that comes after the panel was closed is for nobody. */
  async function run(what: string, work: () => Promise<unknown>) {
    if (busy) return;
    busy = what;
    failure = "";
    try {
      await work();
    } catch (e) {
      failure = te(e);
    }
    busy = "";
  }
  const act = (what: string, action: Action) => run(what, () => social.act(action));

  const suggest = () => run("list", async () => (players = await social.suggestions()));
  const newest = () =>
    run("list", async () => {
      const page = await social.activities(0);
      deeds = page.list;
      more = page.more;
    });
  const older = () =>
    run("list", async () => {
      const before = deeds ?? [];
      const page = await social.activities(before.at(-1)?.at ?? 0);
      deeds = [...before, ...page.list];
      more = page.more && page.list.length > 0;
    });

  // once for each part, as soon as there is a connection; a failure is not tried again by itself
  const tried = new Set<Tab>();
  $effect(() => {
    if (!social.online || !d || busy || tried.has(tab)) return;
    const part = tab;
    tried.add(part);
    if (part === "find") untrack(suggest);
    else if (part === "feed") untrack(newest);
  });

  async function find(e: SubmitEvent) {
    e.preventDefault();
    const text = asked.trim();
    if (!text || searching) return;
    searching = true;
    failure = "";
    found = undefined;
    try {
      const p = await social.find(text);
      found = p;
      if (p && !gone) social.viewed = p.uuid;
    } catch (ex) {
      failure = te(ex);
    }
    searching = false;
  }

  const hide = (p: Suggestion) =>
    run(p.uuid, async () => {
      await social.act({ do: "hideSuggestion", uuid: p.uuid });
      players = (players ?? []).filter((x) => x.uuid !== p.uuid);
    });
  const unhide = () =>
    run("list", async () => {
      await social.act({ do: "showSuggestions" });
      players = await social.suggestions();
    });
  const forget = (x: Deed) =>
    run("list", async () => {
      await social.act({ do: "deleteActivity", at: x.at });
      deeds = (deeds ?? []).filter((y) => y !== x);
    });

  /** What both have in common, as far as it is to be seen. */
  const common = (p: Suggestion) =>
    [p.mutual > 0 ? tn("social.discover.mutual", p.mutual) : "", ...p.interests.map(interestText), ...p.servers].filter(Boolean).join(" · ");

  function text(x: Deed): string {
    if (x.kind === "rank") return t("social.activity.rank", x.player.name, t(`rank.${x.detail}`));
    return t(`social.activity.${x.kind}`, x.player.name, x.detail);
  }

  function share(kind: string, on: boolean) {
    if (d) act(kind, { do: "share", feed: DEEDS.filter((k) => (k === kind ? on : d.feed.includes(k))) });
  }
</script>

{#snippet person(p: Profile, line: string)}
  <button class="entry borderless" onclick={() => (social.viewed = p.uuid)}>
    <PlayerFace uuid={p.uuid} name={p.name} size={32} />
    <span class="what">
      <b>{p.name} <RankBadge rank={p.rank} /></b>
      {#if line}<span class="hint cut" title={line}>{line}</span>{/if}
    </span>
  </button>
{/snippet}

{#snippet people(list: Profile[], button: string, action: (p: Profile) => Action)}
  <ul>
    {#each list as p (p.uuid)}
      <li>
        {@render person(p, "")}
        <button disabled={!!busy || !social.online} onclick={() => act(p.uuid, action(p))}>{button}</button>
      </li>
    {/each}
  </ul>
{/snippet}

{#snippet setting(what: string, name: string, hint: string, on: boolean, change: (on: boolean) => void)}
  <div class="setting">
    <div>
      <div class="name">{name}</div>
      {#if hint}<div class="hint">{hint}</div>{/if}
    </div>
    <ToggleSwitch checked={on} disabled={!!busy || !social.online} title={name} onchange={change} />
  </div>
{/snippet}

<SocialPanel id="social-discover-title" title={t("social.discover.title")} busy={!!busy || searching} {toast} {onclose}>
  <div class="bar" role="tablist">
    {#each TABS as x (x.id)}
      <button role="tab" aria-selected={tab === x.id} class:on={tab === x.id} onclick={() => ((tab = x.id), (failure = ""))}>
        <Icon kind={x.icon} size={16} /> {t(`social.discover.${x.id}`)}
      </button>
    {/each}
  </div>
  {#if failure}<div class="error" role="alert">{failure}</div>{/if}

  {#if !d}
    <div class="none">{t("common.loading")}</div>
  {:else if tab === "find"}
    <form class="bar" onsubmit={find}>
      <input
        class="grow"
        bind:value={asked}
        maxlength="100"
        spellcheck="false"
        autocomplete="off"
        aria-label={t("social.discover.search")}
        placeholder={t("social.discover.search")} />
      <button class="primary" type="submit" disabled={searching || !asked.trim() || !social.online}><Icon kind="search" size={16} /> {t("social.discover.search.go")}</button>
    </form>
    {#if found}
      <ul><li>{@render person(found, "")}</li></ul>
    {:else}
      <div class="hint" class:warn={found === null} role="status">{t(found === null ? "social.discover.search.none" : "social.discover.search.hint")}</div>
    {/if}
    <h3>{t("social.discover.suggestions")}</h3>
    {#if players && suggested.length === 0}<div class="hint">{t("social.discover.suggestions.none")}</div>{/if}
    <ul>
      {#each suggested as p (p.uuid)}
        <li>
          {@render person(p, common(p))}
          <button class="remove borderless" disabled={!!busy} title={t("social.discover.hide")} aria-label={t("social.discover.hide")} onclick={() => hide(p)}>
            <Icon kind="x" size={14} />
          </button>
        </li>
      {/each}
    </ul>
    <div class="bar below">
      <button disabled={!!busy || !social.online} onclick={suggest}><Icon kind="refresh" size={16} /> {t("common.refresh")}</button>
      {#if d.hidden > 0}<button disabled={!!busy || !social.online} onclick={unhide}>{t("social.discover.unhide", d.hidden)}</button>{/if}
    </div>
  {:else if tab === "feed"}
    {#if d.feed.length === 0}<div class="hint">{t("social.discover.feed.off")}</div>{/if}
    {#if deeds && shown.length === 0}<div class="none">{t("social.discover.feed.none")}</div>{/if}
    <ul>
      {#each shown as x (`${x.at}/${x.player.uuid}`)}
        <li>
          <button class="entry borderless" onclick={() => (social.viewed = x.player.uuid)}>
            <PlayerFace uuid={x.player.uuid} name={x.player.name} size={32} />
            <span class="what">{text(x)}</span>
            <span class="hint" title={dateTime(x.at)}>{ago(x.at, social.now)}</span>
          </button>
          {#if x.player.uuid === social.me}
            <button class="remove borderless" disabled={!!busy} title={t("common.remove")} aria-label={t("common.remove")} onclick={() => forget(x)}>
              <Icon kind="x" size={14} />
            </button>
          {/if}
        </li>
      {/each}
    </ul>
    <div class="bar below">
      <button disabled={!!busy || !social.online} onclick={newest}><Icon kind="refresh" size={16} /> {t("common.refresh")}</button>
      {#if more}<button disabled={!!busy || !social.online} onclick={older}>{t("social.discover.feed.more")}</button>{/if}
    </div>
  {:else if tab === "follows"}
    <h3>{t("social.discover.following", d.following.length)}</h3>
    {#if d.following.length === 0}<div class="hint">{t("social.discover.following.none")}</div>{/if}
    {@render people(d.following, t("social.discover.unfollow"), (p) => ({ do: "follow", uuid: p.uuid, on: false }))}
    <h3>{t("social.discover.followers", d.followers.length)}</h3>
    {#if d.followers.length === 0}<div class="hint">{t("social.discover.followers.none")}</div>{/if}
    {@render people(d.followers, t("common.remove"), (p) => ({ do: "dropFollower", uuid: p.uuid }))}
  {:else}
    <p>{t("social.discover.share.hint")}</p>
    <PrivacyLevels settings={levels} busy={!!busy} run={act} />
    <h3>{t("social.discover.kinds")}</h3>
    {#each DEEDS as k (k)}
      {@render setting(k, t(`social.discover.kind.${k}`), "", d.feed.includes(k), (on) => share(k, on))}
    {/each}
    <div class="hint wide">{t("social.discover.kinds.hint")}</div>
    <h3>{t("social.discover.friends")}</h3>
    {@render setting("levels", t("social.discover.levels"), t("social.discover.levels.hint"), d.levels, (levels) => act("levels", { do: "share", levels }))}
    {@render setting("history", t("social.discover.history"), t("social.discover.history.hint", SHARED_SERVERS_MAX), d.history, (history) =>
      act("history", { do: "share", history }),
    )}
  {/if}
</SocialPanel>

<style>
  p,
  .wide {
    max-width: 620px;
  }
  p {
    margin: 0 0 14px;
  }
  .bar {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
    margin-bottom: 14px;
  }
  .bar.below {
    margin: 14px 0 0;
  }
  .bar button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .bar button.on {
    outline: 2px solid var(--accent);
    outline-offset: -2px;
  }
  form {
    max-width: 620px;
  }
  .grow {
    flex: 1;
    min-width: 160px;
  }
  .error {
    margin-bottom: 12px;
  }
  h3 {
    padding: 22px 0 8px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .hint {
    font-size: 12px;
    line-height: 1.45;
    color: var(--muted);
  }
  .warn {
    color: var(--warn);
  }
  .none {
    padding: 28px 0;
    text-align: center;
    color: var(--muted);
  }
  ul {
    margin: 0;
    padding: 0;
    list-style: none;
  }
  li {
    display: flex;
    align-items: center;
    gap: 8px;
    content-visibility: auto;
    contain-intrinsic-size: auto 48px;
  }
  .entry {
    flex: 1;
    min-width: 0;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 7px 8px;
    text-align: left;
  }
  .what {
    flex: 1;
    min-width: 0;
    overflow-wrap: anywhere;
  }
  .cut {
    display: block;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .remove {
    flex: none;
    width: 28px;
    height: 28px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .setting {
    max-width: 720px;
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 20px;
    margin-bottom: 14px;
  }
  .name {
    font-weight: 700;
  }
</style>
