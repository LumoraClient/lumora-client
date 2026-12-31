<script lang="ts">
  // "Neuer Gruppenchat": a name and the friends who are invited at once. Description, icon and roles are changed later in the
  // information of the group.
  import { onMount } from "svelte";
  import { t, te } from "../../lib/i18n";
  import { COLORS, social } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import VirtualList from "../VirtualList.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import SocialModal from "./SocialModal.svelte";

  let {
    onclose,
    oncreated,
    onjoin,
  }: {
    onclose: () => void;
    oncreated: (id: string) => void;
    /** Into a group with a code instead. */
    onjoin: () => void;
  } = $props();

  /** So many players fit into a group (Rules.GROUP_MEMBERS_MAX), one of them is this one. */
  const FRIENDS_MAX = 99;

  let name = $state("");
  let search = $state("");
  let chosen = $state.raw<ReadonlySet<string>>(new Set());
  let busy = $state(false);
  let error = $state("");
  let scroller = $state<HTMLDivElement>();
  let closed = false;

  onMount(() => () => (closed = true));

  const friends = $derived(
    [...(social.state?.friends ?? [])].sort((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: "base" })),
  );
  const shown = $derived(
    friends.filter((f) => f.name.toLowerCase().includes(search.trim().toLowerCase())).map((friend) => ({ key: friend.uuid, friend })),
  );
  const picked = $derived(friends.filter((f) => chosen.has(f.uuid)));

  function toggle(uuid: string) {
    const next = new Set(chosen);
    if (!next.delete(uuid) && picked.length < FRIENDS_MAX) next.add(uuid);
    chosen = next;
  }

  async function create(e: SubmitEvent) {
    e.preventDefault();
    if (busy || !social.online) return;
    const called = name.trim();
    if (!called) {
      error = t("social.group.name_required");
      return;
    }
    const me = social.me;
    busy = true;
    error = "";
    try {
      const id = await social.foundGroup({ name: called, description: "", icon: "flag", color: COLORS[2] });
      // the group is there: who cannot be invited does not undo it
      const missing: string[] = [];
      let reason = "";
      for (const f of picked) {
        if (social.me !== me) return;
        try {
          await social.changeGroup(id, { do: "invite", who: f.uuid });
        } catch (ex) {
          missing.push(f.name);
          reason = te(ex);
        }
      }
      await social.refresh();
      if (social.me !== me) return;
      if (missing.length) social.say(t("social.group.new.missing", missing.join(", "), reason));
      if (closed) return;
      onclose();
      oncreated(id);
    } catch (ex) {
      error = te(ex);
      if (closed) social.say(error);
    } finally {
      busy = false;
    }
  }
</script>

<SocialModal title={t("social.group.new")} text={t("social.group.new.hint")} {onclose}>
  <form onsubmit={create}>
    <input
      bind:value={name}
      maxlength={Math.min(social.state?.limits.groupName ?? 32, 32)}
      autocomplete="off"
      disabled={busy}
      aria-label={t("social.group.new.name")}
      placeholder={t("social.group.new.name")} />
    <div class="find">
      <span><Icon kind="search" size={15} color="var(--muted)" /></span>
      <input
        bind:value={search}
        maxlength="16"
        spellcheck="false"
        autocomplete="off"
        aria-label={t("social.search_friends")}
        placeholder={t("social.search_friends")}
        onkeydown={(e) => e.key === "Enter" && e.preventDefault()} />
    </div>
    <div class="box">
      <div class="friends" bind:this={scroller}>
        {#if shown.length === 0}
          <div class="none">{t(friends.length ? "social.pick.nobody" : "social.no_friends")}</div>
        {/if}
        <VirtualList items={shown} height={() => 43} {scroller} label={t("nav.social")}>
          {#snippet row({ friend: f })}
            <button type="button" class="friend plain" role="checkbox" aria-checked={chosen.has(f.uuid)} disabled={busy} onclick={() => toggle(f.uuid)}>
              <PlayerFace uuid={f.uuid} name={f.name} size={26} presence={f.presence} ring="var(--opt-field)" />
              <span class="name">{f.name}</span>
              <span class="tick" class:on={chosen.has(f.uuid)}>{#if chosen.has(f.uuid)}<Icon kind="check" size={12} />{/if}</span>
            </button>
          {/snippet}
        </VirtualList>
      </div>
    </div>
    {#if error}<div class="error" role="alert">{error}</div>{/if}
    <button type="button" class="join plain borderless" disabled={busy} onclick={onjoin}>{t("chat.link.join")}</button>
    <div class="buttons">
      <span class="count" role="status">{t("social.group.new.selected", picked.length)}</span>
      <button type="button" onclick={onclose}>{t("common.cancel")}</button>
      <button type="submit" class="primary" disabled={busy || !name.trim() || !social.online}>{t("social.group.create")}</button>
    </div>
  </form>
</SocialModal>

<style>
  form {
    display: flex;
    flex-direction: column;
    gap: 16px;
  }
  input {
    width: 100%;
    height: 38px;
    padding: 0 14px;
    font-size: 14px;
  }
  .find {
    position: relative;
  }
  .find span {
    position: absolute;
    left: 13px;
    top: 0;
    bottom: 0;
    display: grid;
    place-items: center;
    pointer-events: none;
    z-index: 1;
  }
  .find input {
    padding-left: 37px;
  }
  .box {
    padding: 4px;
    background: var(--opt-field);
    border: 1px solid var(--opt-line);
    border-radius: 10px;
  }
  :global(:root.pixel) .box {
    padding: 5px 4px;
    border: 2px solid var(--opt-edge);
    border-radius: 0;
    box-shadow: inset 0 0 0 2px var(--opt-field-line);
    clip-path: var(--px-clip-1);
  }
  .friends {
    height: min(262px, 34vh);
    overflow-y: auto;
  }
  .friend {
    width: 100%;
    height: 43px;
    display: flex;
    align-items: center;
    gap: 13px;
    padding: 0 18px 0 11px;
    text-align: left;
    background: transparent;
    border: none;
  }
  .friend:hover:not(:disabled) {
    background: color-mix(in srgb, var(--text) 6%, transparent);
  }
  .name {
    flex: 1;
    min-width: 0;
    font-size: 14.5px;
    font-weight: 600;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .tick {
    flex: none;
    width: 17px;
    height: 17px;
    display: grid;
    place-items: center;
    border: 2px solid var(--opt-button-light);
    border-radius: 5px;
  }
  .tick.on {
    color: var(--on-accent);
    background: var(--accent);
    border-color: var(--accent);
  }
  :global(:root.pixel) .tick {
    border-radius: 3px;
  }
  .none {
    padding: 26px 18px;
    font-size: 13.5px;
    line-height: 1.45;
    text-align: center;
    color: var(--muted);
  }
  .error {
    font-size: 13px;
    line-height: 1.45;
  }
  .join {
    align-self: flex-start;
    min-height: 0;
    margin: -8px 0 -4px -8px;
    padding: 4px 8px;
    font-size: 13px;
    color: var(--accent-hover);
  }
  .buttons {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  .buttons button {
    height: 36px;
    padding: 0 20px;
    font-size: 14px;
  }
  .count {
    flex: 1;
    font-size: 12.5px;
    color: var(--muted);
  }
</style>
