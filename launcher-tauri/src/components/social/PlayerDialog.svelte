<script lang="ts">
  // The profile of any player, opened from a link, the history or the own settings: what the server lets this player see.
  import { t, te } from "../../lib/i18n";
  import { modeColor, nameColor, presenceText, rgb, social, type Action, type Card, type Profile } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import ProfileBanner from "./ProfileBanner.svelte";
  import ProfileView from "./ProfileView.svelte";
  import RankBadge from "./RankBadge.svelte";
  import SocialModal from "./SocialModal.svelte";

  let {
    uuid,
    onclose,
    onselect,
    onreport,
  }: { uuid: string; onclose: () => void; onselect: (conv: string) => void; onreport: (who: Profile) => void } = $props();

  let card = $state.raw<Card | null>(null);
  let failure = $state("");
  let said = $state("");
  let busy = $state(false);

  const own = $derived(uuid === social.me);
  const status = $derived(card && social.valid(card.statusText));

  async function load() {
    failure = "";
    try {
      card = await social.card(uuid);
    } catch (e) {
      failure = te(e);
    }
  }
  load();

  const add = () => card && run({ do: "addFriend", name: card.name }, t("social.request_sent", card.name));
  const follow = (on: boolean) => run({ do: "follow", uuid, on }, "");

  async function run(action: Action, done: string) {
    if (busy) return;
    busy = true;
    failure = said = "";
    try {
      await social.act(action);
      said = done;
      await load();
    } catch (e) {
      failure = te(e);
    }
    busy = false;
  }

  async function copyLink() {
    if (!card) return;
    said = await social.copyProfile(card);
  }
</script>

<SocialModal title={card?.name || (own ? t("social.profile.title") : t("social.profile.view"))} text={own ? t("social.profile.self") : ""} {onclose}>
  {#if card && card.name}
    {@const p = card.profile}
    <div class="scroll">
      <ProfileBanner color={p?.color ? rgb(p.color) : nameColor(uuid)} banner={p?.banner} height={76} />
      <div class="who">
        <PlayerFace {uuid} name={card.name} size={52} presence={card.presence} ring="var(--opt)" />
        <div class="grow">
          <div class="name">{card.name} <RankBadge rank={card.rank} named /></div>
          {#if card.presence}<div class="under" style:color={modeColor(card.presence)}>● {presenceText(card.presence)}</div>{/if}
          {#if status?.text}<div class="under">{status.text}</div>{/if}
          {#if card.follow.follower}<div class="under">{t("social.follow.follows_you")}</div>{/if}
        </div>
      </div>
      {#if p}<ProfileView card={p} name={own ? "" : card.name} />{/if}
      {#if !p || (!p.about && !p.interests.length && !p.links.length && !p.servers.length && !p.joined && p.total === null)}
        <div class="none">{t(own ? "social.profile.empty.own" : "social.profile.empty")}</div>
      {/if}
    </div>
    <div class="buttons">
      {#if own}
        <button class="primary" onclick={() => { onclose(); social.open("profile"); }}><Icon kind="edit" size={16} /> {t("social.profile.edit")}</button>
      {:else if card.friend}
        <button class="primary" onclick={() => { onclose(); onselect(social.dm(uuid)); }}><Icon kind="chat" size={16} /> {t("social.write_message")}</button>
      {:else if !card.request && !card.blocked}
        <button class="primary" disabled={busy || !social.online} onclick={add}><Icon kind="user_plus" size={16} /> {t("social.add_friend")}</button>
      {/if}
      {#if !own && !card.friend && (card.follow.following || (card.follow.offered && !card.blocked))}
        {@const on = card.follow.following}
        <button disabled={busy || !social.online} onclick={() => follow(!on)}>
          <Icon kind={on ? "x" : "bell"} size={16} /> {t(on ? "social.discover.unfollow" : "social.follow")}
        </button>
      {/if}
      <button onclick={copyLink}><Icon kind="copy" size={16} /> {t("social.profile.link.copy")}</button>
      {#if !own && social.can("report")}
        <button onclick={() => { const who = card!; onclose(); onreport(who); }}><Icon kind="r_flag" size={16} /> {t("social.report_dots")}</button>
      {/if}
    </div>
  {:else if card}
    <div class="none">{t("social.profile.unknown")}</div>
  {:else if !failure}
    <div class="none">{t("common.loading")}</div>
  {/if}
  {#if failure}<div class="error" role="alert">{failure}</div>{/if}
  {#if said}<div class="none" role="status">{said}</div>{/if}
</SocialModal>

<style>
  .scroll {
    max-height: min(430px, 55vh);
    overflow-y: auto;
  }
  .who {
    display: flex;
    align-items: center;
    gap: 14px;
    padding-top: 12px;
  }
  .grow {
    flex: 1;
    min-width: 0;
  }
  .name {
    font-size: 17px;
    font-weight: 700;
    overflow-wrap: anywhere;
  }
  .under,
  .none {
    margin-top: 3px;
    font-size: 13px;
    line-height: 1.45;
    color: var(--muted);
    overflow-wrap: anywhere;
  }
  .none,
  .error {
    margin-top: 12px;
  }
  .buttons {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 18px;
  }
  .buttons button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
</style>
