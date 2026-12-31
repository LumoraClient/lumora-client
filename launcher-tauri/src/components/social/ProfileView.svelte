<script lang="ts">
  // What a player wrote and lets others see: about, names at other services, favourite servers, times, and
  // of a friend how far the friendship has come. A part that is
  // not to be seen looks like an empty one. The names are not checked by anybody, so the page behind one is shown first.
  import { t, te } from "../../lib/i18n";
  import { ago, playTime } from "../../lib/instanceUi";
  import { interestText, longDay, SERVICES, social, type ProfileCard, type ProfileLink } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";

  /** `name`: of another player, who can be compared with this one. */
  let { card, name = "" }: { card: ProfileCard; name?: string } = $props();

  /** The name whose page would be opened. */
  let asked = $state.raw<ProfileLink | null>(null);
  let said = $state("");

  /** The own profile beside the other one; only this player sees it. */
  let mine = $state.raw<ProfileCard | null>(null);
  let comparing = $state(false);
  const own = $derived(social.state?.profile?.interests ?? []);
  const comparable = $derived(!!name && (card.total !== null || !!card.stats || !!card.joined));

  type Times = Pick<ProfileCard, "total" | "stats" | "joined">;
  const rows: [string, (c: Times) => string | null][] = [
    ["social.profile.total", (c) => (c.total === null ? null : minutes(c.total))],
    ["social.profile.multiplayer", (c) => c.stats && minutes(c.stats.multiplayer)],
    ["social.profile.sessions", (c) => c.stats && String(c.stats.sessions)],
    ["social.profile.longest", (c) => c.stats && minutes(c.stats.longest)],
    ["social.profile.joined", (c) => (c.joined ? longDay(c.joined) : null)],
  ];

  async function compare() {
    if (mine) return void (mine = null);
    comparing = true;
    said = "";
    try {
      mine = (await social.card(social.me)).profile;
    } catch (e) {
      said = te(e);
    }
    comparing = false;
  }

  function badge(id: string): string {
    const [what, n] = id.split("_");
    return t(`social.friendship.${what}`, n);
  }

  const minutes = (n: number) => (n > 0 ? playTime(n * 60) : t("time.minutes", 0));
  const facts = $derived(
    [
      card.playing && [t("social.profile.playing"), ago(card.playing, social.now)],
      ...(mine ? [] : rows.map(([what, value]) => [t(what), value(card)])),
      card.together && [t("social.profile.together"), minutes(card.together)],
    ].filter((x) => x && x[1]) as [string, string][],
  );

  async function copy(text: string, done: string) {
    said = await navigator.clipboard.writeText(text).then(
      () => done,
      () => t("common.failed"),
    );
  }

  function link(l: ProfileLink) {
    said = "";
    if (SERVICES[l.service].page) asked = l;
    else copy(l.name, t("social.profile.name.copied", l.name));
  }

  async function open() {
    const l = asked;
    asked = null;
    if (l) await social.openLink(l).catch((e) => (said = te(e)));
  }
</script>

{#if card.about}
  <div class="section">{t("social.profile.about")}</div>
  <div class="about">{card.about}</div>
{/if}
{#if card.interests.length > 0}
  <div class="section">{t("social.profile.interests")}</div>
  <div class="chips">
    {#each card.interests as id (id)}<span class="tag" class:both={!!name && own.includes(id)}>{interestText(id)}</span>{/each}
  </div>
{/if}
{#if card.friendship}
  {@const f = card.friendship}
  <div class="section">{t("social.friendship")}</div>
  <div class="level">
    <b>{t("social.friendship.level", f.level)}</b>
    <progress max="100" value={f.percent} aria-label={t("social.friendship.next")} title="{f.percent} %"></progress>
  </div>
  {#if f.badges.length > 0}
    <div class="chips space">{#each f.badges as id (id)}<span class="tag">{badge(id)}</span>{/each}</div>
  {/if}
{/if}
{#if card.shared.length > 0}
  <div class="section">{t("social.friendship.servers")}</div>
  <dl>
    {#each card.shared as s (s.address)}<dt class="wrap" title={longDay(s.first)}>{s.address}</dt><dd>{minutes(s.minutes)}</dd>{/each}
  </dl>
{/if}
{#if card.links.length > 0}
  <div class="section">{t("social.profile.links")}</div>
  <div class="chips">
    {#each card.links as l (l.service)}
      {@const page = SERVICES[l.service].page}
      <button class="chip" title={page ? page + l.name : t("social.profile.name.copy")} onclick={() => link(l)}>
        <b>{SERVICES[l.service].name}</b> <span>{l.name}</span>
        <Icon kind={page ? "globe" : "copy"} size={12} color="var(--muted)" />
      </button>
    {/each}
  </div>
  {#if asked}
    <div class="ask" role="alert">
      <div>{t("social.profile.link.ask", (SERVICES[asked.service].page ?? "") + asked.name)}</div>
      <div class="buttons">
        <button class="primary" onclick={open}>{t("common.open")}</button>
        <button onclick={() => (asked = null)}>{t("common.cancel")}</button>
      </div>
    </div>
  {:else}
    <div class="note">{t("social.profile.links.unchecked")}</div>
  {/if}
{/if}
{#if card.servers.length > 0}
  <div class="section">{t("social.profile.servers")}</div>
  <div class="chips">
    {#each card.servers as address (address)}
      <button class="chip" title={t("social.profile.server.copy")} onclick={() => copy(address, t("social.profile.server.copied", address))}>
        <span>{address}</span> <Icon kind="copy" size={12} color="var(--muted)" />
      </button>
    {/each}
  </div>
{/if}
{#if said}<div class="note" role="status">{said}</div>{/if}
{#if facts.length > 0 || comparable}
  <div class="section">{t("social.profile.facts")}</div>
  <dl>
    {#each facts as [what, value] (what)}<dt>{what}</dt><dd>{value}</dd>{/each}
  </dl>
{/if}
{#if mine}
  {@const me = mine}
  <table>
    <thead><tr><td></td><th scope="col">{name}</th><th scope="col">{t("social.profile.compare.you")}</th></tr></thead>
    <tbody>
      {#each rows as [what, value] (what)}
        {@const theirs = value(card)}
        {#if theirs !== null}<tr><th scope="row">{t(what)}</th><td>{theirs}</td><td>{value(me) ?? "–"}</td></tr>{/if}
      {/each}
    </tbody>
  </table>
{/if}
{#if comparable}
  <button class="compare" disabled={comparing || !social.online} aria-pressed={!!mine} onclick={compare}>
    <Icon kind="chart" size={14} /> {t(mine ? "social.profile.compare.end" : "social.profile.compare")}
  </button>
{/if}

<style>
  .section {
    padding: 16px 0 8px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .about {
    font-size: 13.5px;
    line-height: 1.45;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
  .chip {
    max-width: 100%;
    min-height: 0;
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 5px 9px;
    font-size: 12.5px;
  }
  .chip span {
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .note {
    margin-top: 6px;
    font-size: 12px;
    line-height: 1.45;
    color: var(--muted);
    overflow-wrap: anywhere;
  }
  .ask {
    margin-top: 8px;
    padding: 10px 12px;
    font-size: 12.5px;
    line-height: 1.45;
    overflow-wrap: anywhere;
    background: var(--surface-2);
    border-radius: 6px;
  }
  .buttons {
    display: flex;
    gap: 8px;
    margin-top: 8px;
  }
  .space {
    margin-top: 8px;
  }
  .tag {
    padding: 4px 9px;
    font-size: 12.5px;
    background: var(--surface-2);
    border-radius: 5px;
  }
  .both {
    outline: 1px solid var(--accent);
    outline-offset: -1px;
  }
  .level {
    display: flex;
    align-items: center;
    gap: 12px;
    font-size: 13px;
  }
  progress {
    flex: 1;
    min-width: 0;
    height: 8px;
    accent-color: var(--accent);
  }
  .wrap {
    overflow-wrap: anywhere;
  }
  table {
    width: 100%;
    margin-top: 8px;
    font-size: 13px;
    border-collapse: collapse;
  }
  th,
  td {
    padding: 3px 0 3px 10px;
    text-align: right;
    overflow-wrap: anywhere;
  }
  tbody th {
    padding-left: 0;
    text-align: left;
    font-weight: 400;
    color: var(--muted);
  }
  tbody td {
    font-weight: 700;
  }
  .compare {
    min-height: 0;
    display: inline-flex;
    align-items: center;
    gap: 7px;
    margin-top: 10px;
    padding: 6px 11px;
    font-size: 12.5px;
  }
  dl {
    margin: 0;
    display: grid;
    grid-template-columns: 1fr auto;
    gap: 5px 12px;
    font-size: 13px;
  }
  dt {
    color: var(--muted);
  }
  dd {
    margin: 0;
    text-align: right;
    font-weight: 700;
  }
</style>
