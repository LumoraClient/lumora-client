<script lang="ts">
  // "Freunde": add a friend by the Minecraft name, and everything that waits for an answer (requests, invitations into
  // groups). Stays open after a request was sent.
  import { dateTime, t, te, tn } from "../../lib/i18n";
  import { COLORS, social, type FriendRequest } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import SocialModal from "./SocialModal.svelte";
  import SocialRow, { type RowAction } from "./SocialRow.svelte";
  import Symbol from "./Symbol.svelte";

  let { onclose }: { onclose: () => void } = $props();

  let name = $state("");
  let busy = $state(false);
  let said = $state.raw<{ text: string; failed: boolean } | null>(null);

  const s = $derived(social.state);
  const requests = $derived([...(s?.requests ?? [])].sort((a, b) => Number(b.incoming) - Number(a.incoming) || b.at - a.at));

  async function add(e: SubmitEvent) {
    e.preventDefault();
    const who = name.trim();
    if (busy || !who || !social.online) return;
    busy = true;
    said = null;
    await run(() => social.act({ do: "addFriend", name: who }).then(() => {
      name = "";
      said = { text: t("social.request_sent", who), failed: false };
    }));
    busy = false;
  }

  /** The page behind is covered: a failure shows here. */
  async function run(action: () => Promise<unknown>) {
    try {
      await action();
    } catch (ex) {
      said = { text: te(ex), failed: true };
    }
  }

  function actions(r: FriendRequest): RowAction[] {
    const answer = (accept: boolean) => () => {
      said = null;
      run(() => social.act({ do: accept ? "acceptFriend" : "declineFriend", uuid: r.uuid }));
    };
    return [
      ...(r.incoming ? [{ icon: "check" as const, tip: t("social.request.accept"), color: "var(--ok)", run: answer(true) }] : []),
      { icon: "x", tip: t(r.incoming ? "social.request.decline" : "social.request.withdraw"), color: "var(--fail)", run: answer(false) },
    ];
  }

  function invited(id: string, accept: boolean) {
    said = null;
    run(() => social.act({ do: accept ? "acceptInvite" : "declineInvite", id }));
  }
</script>

<SocialModal title={t("nav.social")} text={t("social.friends.dialog.hint")} {onclose}>
  <form onsubmit={add}>
    <input
      bind:value={name}
      maxlength="16"
      spellcheck="false"
      autocomplete="off"
      aria-label={t("social.minecraft_name")}
      placeholder={t("social.minecraft_name")} />
    <button class="primary" type="submit" disabled={busy || !name.trim() || !social.online}>
      <Icon kind="user_plus" size={17} /> {t("common.add")}
    </button>
  </form>
  {#if said}<div class="said" class:failed={said.failed} role="status">{said.text}</div>{/if}
  <div class="waiting">
    {#if !s || !social.online}
      <div class="none">{t("social.requests.offline")}</div>
    {:else if requests.length + s.groupInvites.length === 0}
      <div class="none">{t("social.requests.none")}</div>
    {:else}
      <div role="list" aria-label={t("social.requests")}>
        {#each requests as r (r.uuid)}
          {@const text = t(r.incoming ? "social.request.incoming" : "social.request.outgoing")}
          <SocialRow title={r.name} rank={r.rank} subtitle={text} tip={r.expires ? t("social.request.expires", dateTime(r.expires)) : undefined} actions={actions(r)}>
            {#snippet picture()}<PlayerFace uuid={r.uuid} name={r.name} size={38} />{/snippet}
          </SocialRow>
        {/each}
        {#each s.groupInvites as i (i.id)}
          {@const told = i.from && s.chats.find((c) => c.uuid === i.from!.uuid)?.last}
          <SocialRow
            title={told && told.invite === i.id && told.text ? told.text : t("social.invite.title")}
            subtitle={i.from ? t("social.invite.from", i.from.name) : tn("social.members", i.members)}
            tip={tn("social.members", i.members)}
            actions={[
              { icon: "check", tip: t("social.invite.accept"), color: "var(--ok)", run: () => invited(i.id, true) },
              { icon: "x", tip: t("social.invite.decline"), color: "var(--fail)", run: () => invited(i.id, false) },
            ]}>
            {#snippet picture()}<Symbol icon="flag" color={COLORS[8]} size={38} />{/snippet}
          </SocialRow>
        {/each}
      </div>
    {/if}
  </div>
</SocialModal>

<style>
  form {
    display: flex;
    gap: 10px;
  }
  input {
    flex: 1;
    min-width: 0;
    height: 38px;
    padding: 0 14px;
    font-size: 14px;
  }
  form button {
    display: flex;
    align-items: center;
    gap: 9px;
    height: 38px;
    padding: 0 18px;
    font-size: 14px;
  }
  .said {
    margin-top: 10px;
    font-size: 13px;
    line-height: 1.45;
    overflow-wrap: anywhere;
    color: var(--ok);
  }
  .said.failed {
    color: var(--fail);
  }
  .waiting {
    max-height: min(330px, 45vh);
    margin: 16px -10px 0;
    overflow-y: auto;
  }
  .none {
    padding: 20px 10px 22px;
    font-size: 14px;
    text-align: center;
    color: var(--muted);
  }
</style>
