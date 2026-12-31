<script lang="ts">
  // What a player wrote and lets others see: about, names at other services, favourite servers, times. A part that is
  // not to be seen looks like an empty one. The names are not checked by anybody, so the page behind one is shown first.
  import { t, te } from "../../lib/i18n";
  import { ago, playTime } from "../../lib/instanceUi";
  import { longDay, SERVICES, social, type ProfileCard, type ProfileLink } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";

  let { card }: { card: ProfileCard } = $props();

  /** The name whose page would be opened. */
  let asked = $state.raw<ProfileLink | null>(null);
  let said = $state("");

  const minutes = (n: number) => (n > 0 ? playTime(n * 60) : t("time.minutes", 0));
  const facts = $derived(
    [
      card.playing && [t("social.profile.playing"), ago(card.playing, social.now)],
      card.total !== null && [t("social.profile.total"), minutes(card.total)],
      card.stats && [t("social.profile.multiplayer"), minutes(card.stats.multiplayer)],
      card.stats && [t("social.profile.sessions"), String(card.stats.sessions)],
      card.stats && [t("social.profile.longest"), minutes(card.stats.longest)],
      card.together && [t("social.profile.together"), minutes(card.together)],
      card.joined && [t("social.profile.joined"), longDay(card.joined)],
    ].filter((x) => !!x) as [string, string][],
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
{#if facts.length > 0}
  <div class="section">{t("social.profile.facts")}</div>
  <dl>
    {#each facts as [what, value] (what)}<dt>{what}</dt><dd>{value}</dd>{/each}
  </dl>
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
