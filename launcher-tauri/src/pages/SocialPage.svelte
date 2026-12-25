<script lang="ts">
  // "Freunde" page (SocialPage.java): friends with their live status and requests, groups with roles, direct and group
  // chat. Three columns as in the game: list | information about the group or friend (can be hidden) | chat.
  import { onMount } from "svelte";
  import { t, te, tn } from "../lib/i18n";
  import { settings } from "../lib/settings";
  import {
    canManage,
    COLORS,
    listText,
    MESSAGE_MAX,
    presenceColor,
    presenceText,
    sharedServer,
    social,
    type Friend,
    type Presence,
    type PresenceMode,
    type RequestPolicy,
  } from "../lib/social.svelte";
  import ContextMenu, { type MenuEntry } from "../components/ContextMenu.svelte";
  import Icon from "../components/Icon.svelte";
  import ChatView from "../components/social/ChatView.svelte";
  import PlayerFace from "../components/social/PlayerFace.svelte";
  import SocialDialog, { type SocialForm } from "../components/social/SocialDialog.svelte";
  import SocialInfo from "../components/social/SocialInfo.svelte";
  import SocialRow, { type RowAction } from "../components/social/SocialRow.svelte";
  import Symbol from "../components/social/Symbol.svelte";

  let { onsignin, onjoin }: { onsignin: () => void; onjoin: (address: string, version: string) => void } = $props();

  /** Below this width the information column makes room for the chat. */
  const INFO_FROM = 940;

  let width = $state(0);
  let menu = $state.raw<{ x: number; y: number; flip?: number; entries: MenuEntry[] } | null>(null);
  let form = $state.raw<SocialForm | null>(null);
  let chatView = $state<ChatView>();
  let input = $state<HTMLInputElement>();
  let shareServer = $state(true);

  onMount(() => {
    social.show(true);
    settings.get().then((s) => (shareServer = s.values.socialShareServer)).catch(() => {});
    return () => social.show(false);
  });

  const s = $derived(social.state);
  const group = $derived(social.selected ? social.group(social.selected) : undefined);
  const partner = $derived(social.selected ? social.other(social.selected) : "");
  const infoShown = $derived(social.infoWanted && !!social.selected && width >= INFO_FROM);
  const draft = $derived((social.selected && social.drafts[social.selected]) || "");

  const connection = $derived.by(() => {
    if (!s) return { text: "", color: "" };
    const reason = s.statusText ? te(s.statusText) : "";
    switch (s.status) {
      case "online":
        return { text: t("social.online_at", s.server), color: "var(--ok)" };
      case "connecting":
        return { text: t("social.connecting", s.server), color: "var(--warn)" };
      case "rejected":
        return { text: reason, color: "var(--fail)" };
      case "offline":
        return { text: reason ? t("social.disconnected_reason", reason) : t("social.disconnected"), color: "var(--warn)" };
    }
  });

  function select(conv: string) {
    social.select(conv);
    input?.focus();
  }

  function setDraft(text: string) {
    if (social.selected) social.drafts[social.selected] = text;
  }

  function send(e: SubmitEvent) {
    e.preventDefault();
    if (!social.selected || !draft.trim()) return;
    if (partner && !social.friend(partner)) {
      social.say(t("social.friends_only"));
      return;
    }
    chatView?.follow();
    social.send(draft);
    setDraft("");
  }

  function createGroup() {
    form = {
      kind: "group",
      title: t("social.group.create"),
      value: { name: "", description: "", icon: "flag", color: COLORS[2] },
      action: t("common.create"),
      save: async (group) => {
        const id = await social.act({ do: "createGroup", group });
        if (id) {
          await social.refresh();
          social.select(`g:${id}`);
        }
      },
    };
  }

  function join(p: Presence) {
    onjoin(p.detail, p.version);
  }

  function rowActions(f: Friend): RowAction[] {
    const server = sharedServer(f.presence);
    return server ? [{ icon: "play", tip: t("social.join_server", server), color: "var(--accent-hover)", run: () => join(f.presence) }] : [];
  }

  function confirm(title: string, text: string, action: string, run: () => void) {
    form = { kind: "confirm", title, text, action, run };
  }

  function friendMenu(f: Friend): MenuEntry[] {
    const server = sharedServer(f.presence);
    const groups = (s?.groups ?? []).filter((g) => canManage(g, social.me) && !g.members.some((m) => m.uuid === f.uuid));
    return [
      { icon: "chat", text: t("social.write_message"), action: () => select(social.dm(f.uuid)) },
      ...(server ? [{ icon: "play" as const, text: t("social.join_server_menu", server), action: () => join(f.presence) }] : []),
      {
        icon: "users",
        text: t("social.add_to_group"),
        disabled: groups.length === 0,
        children: groups.map((g) => ({ text: g.name, action: () => social.run({ do: "addMember", id: g.id, uuid: f.uuid }) })),
      },
      "separator",
      {
        icon: "trash",
        text: t("social.remove_friend"),
        danger: true,
        action: () =>
          confirm(t("social.remove_friend"), t("social.remove_friend.confirm_long", f.name), t("common.remove"), () =>
            social.run({ do: "removeFriend", uuid: f.uuid }),
          ),
      },
      {
        icon: "x",
        text: t("social.block"),
        danger: true,
        action: () => confirm(t("social.block"), t("social.block.confirm", f.name), t("social.block"), () => social.run({ do: "block", uuid: f.uuid })),
      },
    ];
  }

  function settingsMenu(): MenuEntry[] {
    if (!s) return [];
    return [
      {
        icon: "user",
        text: t("social.status_mode"),
        children: (["online", "busy", "away", "invisible"] as PresenceMode[]).map((value) => ({
          text: t(`social.status_mode.${value}`),
          checked: s.presenceMode === value,
          action: () => social.run({ do: "presenceMode", value }),
        })),
      },
      {
        icon: "user_plus",
        text: t("social.request_policy"),
        children: (["everyone", "friends_of_friends", "nobody"] as RequestPolicy[]).map((value) => ({
          text: t(`social.request_policy.${value}`),
          checked: s.requestPolicy === value,
          action: () => social.run({ do: "requestPolicy", value }),
        })),
      },
      {
        icon: "x",
        text: t("social.blocked", s.blocked.length),
        disabled: s.blocked.length === 0,
        children: s.blocked.map((p) => ({ text: t("social.unblock_name", p.name), action: () => social.run({ do: "unblock", uuid: p.uuid }) })),
      },
      "separator",
      { text: t("settings.chat.share_server.title"), checked: shareServer, action: () => setShareServer(!shareServer) },
    ];
  }

  async function setShareServer(on: boolean) {
    try {
      shareServer = (await settings.set("socialShareServer", on)).values.socialShareServer;
    } catch (e) {
      social.say(te(e));
    }
  }

  /** Opens a menu below a button (the menu itself stays inside the window). */
  function menuAt(e: MouseEvent, entries: MenuEntry[]) {
    const r = (e.currentTarget as HTMLElement).getBoundingClientRect();
    menu = { x: r.left, y: r.bottom + 4, flip: r.top - 4, entries };
  }
</script>

{#snippet caption(text: string, icon: "user_plus" | "plus", tip: string, run: () => void)}
  <div class="caption">
    <span>{text}</span>
    <button class="tool borderless" title={tip} aria-label={tip} disabled={!social.online} onclick={run}><Icon kind={icon} size={20} /></button>
  </div>
{/snippet}

{#if !s}
  <div class="signin">
    <div class="page-title">{t("social.title")}</div>
    <div class="page-subtitle">{t("social.signin.subtitle")}</div>
    <div class="card">
      <div class="section-title">{t("account.signed_out")}</div>
      <p class="muted">{t("social.signin.text")}</p>
      <button class="primary" onclick={onsignin}>{t("account.sign_in")}</button>
    </div>
  </div>
{:else}
  <div class="social" bind:clientWidth={width}>
    <div class="side card">
      <div class="lists">
        {@render caption(t("social.friends"), "user_plus", t("social.add_friend"), () => (form = { kind: "friend" }))}
        <div role="list">
          {#each s.requests as r (r.uuid)}
            <SocialRow
              title={r.name}
              subtitle={r.incoming ? t("social.request.incoming") : t("social.request.outgoing")}
              tip={r.incoming ? t("social.request.incoming") : t("social.request.outgoing")}
              subtitleColor={r.incoming ? "var(--accent-hover)" : "var(--muted)"}
              actions={[
                ...(r.incoming
                  ? [{ icon: "check" as const, tip: t("social.request.accept"), color: "var(--ok)", run: () => social.run({ do: "acceptFriend", uuid: r.uuid }) }]
                  : []),
                {
                  icon: "x",
                  tip: r.incoming ? t("social.request.decline") : t("social.request.withdraw"),
                  color: "var(--fail)",
                  run: () => social.run({ do: "declineFriend", uuid: r.uuid }),
                },
              ]}>
              {#snippet picture()}<PlayerFace uuid={r.uuid} name={r.name} size={40} />{/snippet}
            </SocialRow>
          {/each}
          {#each s.friends as f (f.uuid)}
            {@const conv = social.dm(f.uuid)}
            {@const online = f.presence.state !== "offline"}
            <SocialRow
              title={f.name}
              rank={f.rank}
              titleColor={online ? presenceColor(f.presence) : "var(--text)"}
              subtitle={listText(f.presence)}
              strong={sharedServer(f.presence) ?? ""}
              subtitleColor={online ? "var(--muted)" : "#6b7280"}
              selected={social.selected === conv}
              badge={social.unread(conv)}
              actions={rowActions(f)}
              onclick={() => select(conv)}
              onmenu={(x, y) => (menu = { x, y, entries: friendMenu(f) })}>
              {#snippet picture()}<PlayerFace uuid={f.uuid} name={f.name} size={40} presence={f.presence} />{/snippet}
            </SocialRow>
          {/each}
        </div>
        {#if s.friends.length === 0 && s.requests.length === 0}
          <div class="empty">{social.online ? t("social.no_friends") : t("social.not_connected")}</div>
        {/if}
        <div class="gap"></div>
        {@render caption(t("social.groups"), "plus", t("social.group.create"), createGroup)}
        <div role="list">
          {#each s.groups as g (g.id)}
            {@const muted = social.muted(g.conv)}
            <SocialRow
              title={g.name}
              subtitle={tn("social.members", g.members.length) + (muted ? ` · ${t("social.muted")}` : "")}
              selected={social.selected === g.conv}
              badge={muted ? 0 : social.unread(g.conv)}
              onclick={() => select(g.conv)}>
              {#snippet picture()}<Symbol icon={g.icon} color={g.color} size={40} />{/snippet}
            </SocialRow>
          {/each}
        </div>
        {#if s.groups.length === 0}<div class="empty">{t("social.no_groups")}</div>{/if}
      </div>
      <div class="self">
        <SocialRow
          title={s.me.name}
          rank={s.me.rank}
          subtitle={connection.text}
          subtitleColor={connection.color}
          tip={connection.text}
          actions={[
            ...(s.status === "rejected" || s.status === "offline"
              ? [{ icon: "refresh" as const, tip: t("social.reconnect"), color: "var(--text)", run: () => social.reconnect() }]
              : []),
            { icon: "sliders", tip: t("social.settings"), color: "var(--text)", run: (e) => menuAt(e, settingsMenu()) },
          ]}>
          {#snippet picture()}
            <PlayerFace uuid={s.me.uuid} name={s.me.name} size={40} presence={{ state: social.online ? "launcher" : "offline", detail: "", version: "", mode: "online" }} />
          {/snippet}
        </SocialRow>
      </div>
    </div>

    {#if infoShown}
      <SocialInfo onselect={select} onjoin={join} onform={(f) => (form = f)} onmenu={menuAt} />
    {/if}

    <div class="chat card">
      <div class="head">
        {#if social.selected && (group || partner)}
          {@const presence = social.presenceOf(partner)}
          <div class="who" role="list">
            <SocialRow
              title={group ? group.name : social.nameOf(partner)}
              rank={group ? "" : (social.friend(partner)?.rank ?? "")}
              subtitle={group ? tn("social.members", group.members.length) : presenceText(presence)}
              height={48}>
              {#snippet picture()}
                {#if group}
                  <Symbol icon={group.icon} color={group.color} size={42} />
                {:else}
                  <PlayerFace uuid={partner} name={social.nameOf(partner)} size={42} {presence} />
                {/if}
              {/snippet}
            </SocialRow>
          </div>
          {@const muted = social.muted(social.selected)}
          {@const infoTip = social.infoWanted ? t("social.info.hide") : t("social.info.show")}
          {@const muteTip = muted ? t("social.notify.on") : t("social.mute")}
          <button class="tool borderless" title={infoTip} aria-label={infoTip} aria-pressed={social.infoWanted} onclick={() => (social.infoWanted = !social.infoWanted)}>
            <Icon kind="info" size={20} />
          </button>
          <button
            class="tool borderless"
            title={muteTip}
            aria-label={muteTip}
            onclick={() => social.selected && social.run({ do: "mute", conv: social.selected, muted: !muted })}>
            <Icon kind={muted ? "bell_off" : "bell"} size={20} />
          </button>
        {:else}
          <div class="pick">{social.online ? t("social.pick_chat") : t("social.not_connected_short")}</div>
        {/if}
      </div>
      {#if social.toast}<div class="toast" role="status">{social.toast}</div>{/if}
      <ChatView bind:this={chatView} />
      <form class="write" onsubmit={send}>
        <div class="field stepped">
          <input
            bind:this={input}
            value={draft}
            oninput={(e) => setDraft(e.currentTarget.value)}
            maxlength={MESSAGE_MAX}
            disabled={!social.selected}
            autocomplete="off"
            aria-label={t("social.write_message")}
            placeholder={t("social.write_message.placeholder")} />
          {#if draft.length > MESSAGE_MAX - 100}<span class="count">{draft.length} / {MESSAGE_MAX}</span>{/if}
        </div>
        <button type="submit" class="primary send" title={t("social.send")} aria-label={t("social.send")} disabled={!social.selected}>
          <Icon kind="send" size={22} color="var(--bg)" />
        </button>
      </form>
    </div>
  </div>
{/if}

{#if menu}
  <ContextMenu x={menu.x} y={menu.y} flip={menu.flip} entries={menu.entries} onclose={() => (menu = null)} />
{/if}
{#if form}
  {#key form}<SocialDialog {form} onclose={() => (form = null)} />{/key}
{/if}

<style>
  .signin .card {
    margin-top: 18px;
  }
  .signin p {
    margin: 8px 0 14px;
    font-size: 13.5px;
    line-height: 1.45;
  }
  .social {
    height: 100%;
    display: flex;
    gap: 14px;
  }
  .side {
    flex: none;
    width: 290px;
    display: flex;
    flex-direction: column;
    padding: 14px 10px 10px;
  }
  .lists {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
  }
  .caption {
    height: 40px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 0 4px 0 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .tool {
    flex: none;
    width: 32px;
    height: 32px;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .tool:hover:not(:disabled) {
    color: var(--text);
  }
  .empty {
    padding: 2px 12px 8px;
    font-size: 12.5px;
    line-height: 1.45;
    color: var(--muted);
  }
  .gap {
    height: 10px;
  }
  .self {
    padding-top: 8px;
    border-top: 1px solid var(--border);
  }
  .chat {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    padding: 0;
  }
  .head {
    flex: none;
    min-height: 77px;
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 14px 14px 14px 6px;
    border-bottom: 1px solid var(--border);
  }
  .who {
    flex: 1;
    min-width: 0;
  }
  .pick {
    padding-left: 12px;
    font-size: 15px;
    font-weight: 700;
    color: var(--muted);
  }
  .toast {
    flex: none;
    padding: 8px 18px;
    overflow-wrap: anywhere;
    background: color-mix(in srgb, var(--accent) 18%, transparent);
  }
  .write {
    flex: none;
    display: flex;
    gap: 10px;
    padding: 12px 16px 14px;
    border-top: 1px solid var(--border);
  }
  .field {
    flex: 1;
    min-width: 0;
    height: 48px;
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 0 10px 0 4px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 7px;
  }
  .field:focus-within {
    border-color: color-mix(in srgb, var(--accent) 63%, transparent);
  }
  .field input {
    flex: 1;
    min-width: 0;
    height: 40px;
    font-size: 14.5px;
    background: transparent;
    border: none;
  }
  .count {
    font-size: 11.5px;
    color: var(--muted);
  }
  .send {
    flex: none;
    width: 48px;
    height: 48px;
    padding: 0;
    display: grid;
    place-items: center;
  }
</style>
