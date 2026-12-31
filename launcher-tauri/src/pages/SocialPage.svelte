<script lang="ts">
  // "Freunde" page (SocialPage.java): friends with their live status and requests, groups with roles, direct and group
  // chat. Three columns as in the game: list | information about the group or friend (can be hidden) | chat.
  import { onMount, tick } from "svelte";
  import { matches } from "../lib/friendList";
  import { dateTime, t, te, tn } from "../lib/i18n";
  import { settings } from "../lib/settings";
  import {
    afkText,
    COLORS,
    FOLDERS_MAX,
    LAUNCHER,
    lastSeenText,
    OFFLINE,
    presenceText,
    RIGHTS,
    sharedServer,
    social,
    type Folder,
    type DirectChat as Talk,
    type Friend,
    type GroupChat,
    type Line,
    type Presence,
    type PresenceMode,
    type RequestPolicy,
  } from "../lib/social.svelte";
  import ContextMenu, { type MenuEntry } from "../components/ContextMenu.svelte";
  import Icon from "../components/Icon.svelte";
  import ChatView from "../components/social/ChatView.svelte";
  import DirectChat, { type DirectMode } from "../components/social/DirectChat.svelte";
  import FriendList from "../components/social/FriendList.svelte";
  import PlayerFace from "../components/social/PlayerFace.svelte";
  import SocialAccount from "../components/social/SocialAccount.svelte";
  import SocialDevices from "../components/social/SocialDevices.svelte";
  import SocialDialog, { type SocialForm } from "../components/social/SocialDialog.svelte";
  import SocialInfo from "../components/social/SocialInfo.svelte";
  import SocialModeration from "../components/social/SocialModeration.svelte";
  import SocialPrivacy from "../components/social/SocialPrivacy.svelte";
  import SocialRow from "../components/social/SocialRow.svelte";
  import Symbol from "../components/social/Symbol.svelte";

  let { onsignin, onjoin }: { onsignin: () => void; onjoin: (address: string, version: string) => void } = $props();

  /** Below this width the information column makes room for the chat. */
  const INFO_FROM = 940;

  let width = $state(0);
  let menu = $state.raw<{ x: number; y: number; flip?: number; entries: MenuEntry[] } | null>(null);
  let form = $state.raw<SocialForm | null>(null);
  let directChat = $state<DirectChat>();
  let lists = $state<HTMLDivElement>();
  let shareServer = $state(true);
  let onlineFirst = $state(false);
  let archiveOpen = $state(false);
  /** "Konto behalten" was pressed; its error. */
  let keeping = $state(false);
  let keepError = $state("");

  onMount(() => {
    social.show(true);
    const kept = (s: { values: { socialShareServer: boolean; socialOnlineFirst: boolean } }) => {
      shareServer = s.values.socialShareServer;
      onlineFirst = s.values.socialOnlineFirst;
    };
    settings.get().then(kept).catch(() => {});
    return () => {
      social.show(false);
      social.open(null);
    };
  });

  const s = $derived(social.state);
  const me = $derived(social.me);
  const group = $derived(social.selected ? social.group(social.selected) : undefined);
  const partner = $derived(social.selected ? social.other(social.selected) : "");
  /** The encrypted group that is selected. */
  const circleId = $derived(social.selected && !partner ? social.secret(social.selected) : "");
  const circle = $derived(circleId ? social.groupOf(circleId) : undefined);
  const infoShown = $derived(social.infoWanted && !!social.selected && width >= INFO_FROM);
  const deletion = $derived(s?.account.deletion ?? null);
  /** What the player should look at under "Geräte und Schlüssel"; setting it up is up to him and not asked for here. */
  const keysNotice = $derived.by(() => {
    const d = s?.devices;
    if (!d || !social.can("e2ee.keys")) return "";
    if (d.reset && !d.resetHere) return t(d.resetLost ? "devices.reset.lost" : "devices.reset.other", dateTime(d.reset));
    if (d.standing === "blocked") return t("devices.notice.blocked");
    if (d.standing === "removed" && d.ownKey) return t("devices.notice.removed");
    if (d.standing === "missing") return t("devices.notice.missing");
    if (d.standing === "rollback") return t("devices.notice.rollback");
    if (d.standing === "invalid") return t("devices.notice.invalid");
    if (d.error || d.standing === "unreadable") return t("devices.notice.unreadable");
    if (d.joined) return t("devices.notice.joined");
    if (d.strangers.length) return t("devices.stranger", d.strangers.map((s) => s.name || t("devices.unnamed")).join(", "));
    if (d.standing === "changed") return t("devices.notice.changed");
    if (d.standing === "back") return t("devices.notice.back");
    if (d.pending && d.pending.expires > social.now) return t("devices.notice.pending");
    return d.standing === "active" && d.manages && !d.recovery ? t("devices.notice.recovery") : "";
  });
  const banned = $derived(s?.status === "rejected" && s.statusText?.key === "social.server.account.banned");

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

  // what is open was meant for the account from before
  $effect.pre(() => {
    void me;
    form = null;
    menu = null;
    keepError = "";
  });

  function select(conv: string) {
    social.select(conv); // first: the chat from before is not read just because the account closes
    closePanel();
  }

  async function closePanel() {
    social.open(null);
    await tick();
    directChat?.focus();
  }

  async function keepAccount() {
    const who = me;
    keeping = true;
    keepError = "";
    try {
      await social.keepAccount();
    } catch (e) {
      if (me === who) keepError = te(e);
    }
    keeping = false;
  }

  /** New groups are always encrypted: without keys on this computer, or with an older server, there are none. */
  function groupMenu(): MenuEntry[] | null {
    if (!social.can("e2ee.groups") || s?.devices.standing !== "active") {
      if (s?.devices.available && s.devices.standing !== "active") {
        social.say(t("chat.group.keys_needed"));
        social.open("devices");
      } else social.say(t(s?.devices.available ? "chat.old_server" : "devices.unavailable"));
      return null;
    }
    const go = (who: string, id: string) => me === who && select(`g:${id}`);
    return [
      {
        icon: "plus",
        text: t("social.group.create"),
        action: () =>
          (form = {
            kind: "group",
            title: t("social.group.create"),
            value: { name: "", description: "", icon: "flag", color: COLORS[2] },
            action: t("common.create"),
            save: async (look) => {
              const who = me;
              const id = await social.foundGroup(look);
              await social.refresh();
              go(who, id);
            },
          }),
      },
      {
        icon: "user_plus",
        text: t("chat.link.join"),
        action: () => {
          const who = me;
          form = { kind: "join", title: t("chat.link.join"), action: t("chat.link.join.button"), joined: (id) => go(who, id) };
        },
      },
    ];
  }

  function answer(id: string, accept: boolean) {
    social.run({ do: accept ? "acceptInvite" : "declineInvite", id });
  }

  function join(p: Presence) {
    onjoin(p.detail, p.version);
  }


  function confirm(title: string, text: string, action: string, run: () => void) {
    form = { kind: "confirm", title, text, action, run };
  }

  function sort(f: Friend, meta: Parameters<typeof social.sort>[1]) {
    social.sort(f.uuid, meta).catch((e) => social.say(te(e)));
  }

  /** `f`: put into the new folder at once. When only that fails, the dialog closes all the same: the folder is there. */
  function createFolder(f: Friend | null) {
    form = {
      kind: "folder",
      title: t("social.folder.create"),
      value: { name: "", icon: "star", color: COLORS[1] },
      action: t("common.create"),
      save: async (v) => {
        const who = me;
        const made = await social.saveFolder(null, v.name, v.icon, v.color, who);
        if (!f) return;
        const folders = [...(social.friend(f.uuid) ?? f).meta.folders.filter((x) => x !== made), made];
        await social.sort(f.uuid, { folders }, null, who).catch((e) => social.say(te(e)));
      },
    };
  }

  function folderMenu(f: Folder): MenuEntry[] {
    const all = s?.folders ?? [];
    const at = all.findIndex((x) => x.id === f.id);
    const name = social.folderName(f.id);
    return [
      {
        icon: "edit",
        text: t("social.folder.edit_dots"),
        disabled: !social.notesKnown,
        action: () =>
          (form = {
            kind: "folder",
            title: t("social.folder.edit"),
            value: { name: social.notes?.folders[f.id] ?? "", icon: f.icon, color: f.color || COLORS[8] },
            action: t("common.save"),
            save: (v) => social.saveFolder(f.id, v.name, v.icon, v.color),
          }),
      },
      { text: t("social.folder.up"), disabled: at <= 0, action: () => social.moveFolder(f.id, true) },
      { text: t("social.folder.down"), disabled: at < 0 || at === all.length - 1, action: () => social.moveFolder(f.id, false) },
      "separator",
      {
        icon: "trash",
        text: t("social.folder.delete"),
        danger: true,
        action: () =>
          confirm(t("social.folder.delete"), t("social.folder.delete.confirm", name), t("social.folder.delete"), () =>
            social.deleteFolder(f.id).catch((e) => social.say(te(e))),
          ),
      },
    ];
  }

  /** Favourite, pinned and folders of a friend. */
  function sortMenu(f: Friend): MenuEntry[] {
    const m = f.meta;
    const folders = s?.folders ?? [];
    return [
      { text: t("social.favorite"), checked: m.favorite, action: () => sort(f, { favorite: !m.favorite }) },
      { text: t("social.pinned"), checked: m.pinned, action: () => sort(f, { pinned: !m.pinned }) },
      {
        icon: "folder",
        text: t("social.folders"),
        children: [
          ...folders.map(({ id }) => {
            const inside = m.folders.includes(id);
            return {
              text: social.folderName(id),
              checked: inside,
              action: () => sort(f, { folders: inside ? m.folders.filter((x) => x !== id) : [...m.folders, id] }),
            };
          }),
          ...(folders.length > 0 ? ["separator" as const] : []),
          {
            icon: "plus" as const,
            text: t("social.folder.create_dots"),
            disabled: folders.length >= FOLDERS_MAX,
            action: () => createFolder(f),
          },
        ],
      },
    ];
  }

  function editNote(f: Friend) {
    form = { kind: "note", title: t("social.note.title", f.name), friend: f, action: t("common.save") };
  }

  function report(who: { uuid: string; name: string }, messages: Line[] = []) {
    form = { kind: "report", title: t("social.report.title", who.name), who: { ...who, rank: "" }, messages, action: t("social.report.send") };
  }

  function chatMenu(conv: string): MenuEntry[] {
    const other = social.secret(conv);
    const away = s?.archived.includes(conv) ?? false;
    const go = (mode: DirectMode) => () => directChat?.open(mode);
    const archive: MenuEntry = {
      icon: "archive",
      text: t(away ? "chat.unarchive" : "chat.archive"),
      disabled: !social.online || !social.can("e2ee.chat"),
      action: () => social.run({ do: "archive", conv, on: !away }),
    };
    if (!other) return [archive];
    if (social.plain) return [{ icon: "lock", text: t("chat.plain.back"), action: () => social.showPlain(false) }, archive];
    const empty = !social.direct;
    return [
      { icon: "search", text: t("chat.search"), disabled: empty, action: go("search") },
      { icon: "r_star", text: t("chat.pins"), disabled: empty, action: go("pins") },
      ...(social.can("report") ? [{ icon: "r_flag" as const, text: t("chat.report"), disabled: empty, action: go("report") }] : []),
      ...(s?.conversations[conv] ? [{ icon: "clock" as const, text: t("chat.plain"), action: () => social.showPlain(true) }] : []),
      archive,
      "separator",
      {
        icon: "trash",
        text: t("chat.forget_all"),
        danger: true,
        disabled: empty,
        action: () =>
          confirm(t("chat.forget_all"), t("chat.forget_all.confirm"), t("chat.forget_all"), () => void social.write(other, { do: "forget", id: null })),
      },
    ];
  }

  /** Conversations that have no other place in the lists: put away, or with somebody who is no friend any more. */
  const elsewhere = $derived.by(() => {
    if (!s) return [];
    const over = (c: Talk) => (c.group ? (c as GroupChat).gone : !social.friend(c.uuid));
    return [
      ...s.groups.filter((g) => social.archived(g.conv)).map((g) => ({ conv: g.conv, uuid: "" })),
      ...s.chats.map((c) => ({ conv: social.convOf(c), uuid: c.uuid, over: over(c) })).filter((c) => c.over || social.archived(c.conv)),
    ];
  });

  function friendMenu(f: Friend): MenuEntry[] {
    const server = sharedServer(f.presence);
    const inside = (id: string) => [...(s?.circles[id]?.members ?? []), ...(s?.circles[id]?.invites ?? [])].some((m) => m.uuid === f.uuid);
    const groups = social.myGroups.filter((g) => ((g.rights ?? 0) & RIGHTS.invite) !== 0 && !inside(g.uuid));
    return [
      { icon: "chat", text: t("social.write_message"), action: () => select(social.dm(f.uuid)) },
      ...(server ? [{ icon: "play" as const, text: t("social.join_server_menu", server), action: () => join(f.presence) }] : []),
      {
        icon: "users",
        text: t("social.add_to_group"),
        disabled: groups.length === 0 || !social.online,
        children: groups.map((g) => ({ text: social.groupName(g), action: () => social.runGroup(g.uuid, { do: "invite", who: f.uuid }) })),
      },
      "separator",
      ...(social.can("friend.meta") ? sortMenu(f) : []),
      { icon: "edit", text: t("social.note.edit_dots"), action: () => editNote(f) },
      "separator",
      ...(social.can("report") ? [{ icon: "r_flag" as const, text: t("social.report_dots"), action: () => report(f) }] : []),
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
      { icon: "info", text: t("social.account.title"), action: () => social.open("account") },
      ...(s.privacy && social.can("privacy")
        ? [{ icon: "lock" as const, text: t("social.privacy.title"), action: () => social.open("privacy") }]
        : []),
      { icon: "monitor", text: t("devices.title_dots"), action: () => social.open("devices") },
      ...(social.rights.moderate || social.rights.limits
        ? [{ icon: "r_shield" as const, text: t("social.moderation.title"), action: () => social.open("moderation") }]
        : []),
      "separator",
      ...(social.can("status")
        ? [
            {
              icon: "chat" as const,
              text: t("social.status_text_dots"),
              disabled: !social.online,
              action: () => (form = { kind: "status", title: t("social.status_text"), action: t("common.save") }),
            },
          ]
        : []),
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
      ...(social.can("friend.meta")
        ? [{ text: t("settings.chat.online_first.title"), checked: onlineFirst, action: () => setOnlineFirst(!onlineFirst) }]
        : []),
    ];
  }

  async function setOnlineFirst(on: boolean) {
    try {
      onlineFirst = (await settings.set("socialOnlineFirst", on)).values.socialOnlineFirst;
    } catch (e) {
      social.say(te(e));
    }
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


{#snippet toast()}
  {#if social.toast}<div class="toast" role="status">{social.toast}</div>{/if}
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
  <div class="page">
    {#if banned && s.statusText}
      <div class="notice card">
        <Icon kind="lock" size={20} color="var(--fail)" />
        <div class="grow" role="status">{te(s.statusText)} {t("social.account.banned.hint")}</div>
        {#if social.panel !== "account"}<button onclick={() => social.open("account")}>{t("social.account.title")}</button>{/if}
      </div>
    {/if}
    {#if deletion}
      <div class="notice card">
        <Icon kind="alert" size={20} color="var(--warn)" />
        <div class="grow">
          <div role="status">{t("social.account.deletion.notice", dateTime(deletion.due))}</div>
          {#if keepError}<div class="error" role="alert">{keepError}</div>{/if}
        </div>
        <button class="primary" disabled={keeping} onclick={keepAccount}>{t("social.account.keep")}</button>
      </div>
    {/if}
    {#if keysNotice && social.panel !== "devices"}
      <div class="notice card">
        <Icon kind="lock" size={20} color="var(--warn)" />
        <div class="grow" role="status">{keysNotice}</div>
        <button onclick={() => social.open("devices")}>{t("devices.title")}</button>
      </div>
    {/if}
    {#key me}
      <div class="social" bind:clientWidth={width}>
        <div class="side card">
          <div class="lists" bind:this={lists}>
            <div class="caption">
              <span title={t("social.friends.count", s.friends.length, s.limits.friends)}>{t("social.friends")}</span>
              <span class="tools">
                {#if social.can("friend.meta")}
                  {@const tip = t("social.folder.create")}
                  <button
                    class="tool borderless"
                    title={tip}
                    aria-label={tip}
                    disabled={!social.online || s.folders.length >= FOLDERS_MAX}
                    onclick={() => createFolder(null)}>
                    <Icon kind="folder" size={18} />
                  </button>
                {/if}
                <button
                  class="tool borderless"
                  title={t("social.add_friend")}
                  aria-label={t("social.add_friend")}
                  disabled={!social.online}
                  onclick={() => (form = { kind: "friend" })}><Icon kind="user_plus" size={20} /></button>
              </span>
            </div>
            {#if s.friends.length > 0}
              <div class="find">
                <Icon kind="search" size={14} color="var(--muted)" />
                <input
                  bind:value={social.search}
                  maxlength="40"
                  spellcheck="false"
                  autocomplete="off"
                  aria-label={t("social.search")}
                  placeholder={t("social.search")}
                  onkeydown={(e) => e.key === "Escape" && (social.search = "")} />
                {#if social.search}
                  <button
                    class="clear borderless"
                    title={t("social.search.clear")}
                    aria-label={t("social.search.clear")}
                    onclick={() => (social.search = "")}>
                    <Icon kind="x" size={12} />
                  </button>
                {/if}
              </div>
            {/if}
            {#if social.notes && (social.notes.waiting || social.notes.readOnly || social.notes.unreadable)}
              {@const n = social.notes}
              <div class="empty" role="status">
                {n.readOnly ? t("social.notes.read_only") : n.unreadable ? t("social.notes.unreadable") : t("social.notes.waiting")}
              </div>
            {/if}
            <FriendList
              scroller={lists}
              {onlineFirst}
              onselect={select}
              onjoin={join}
              onmenu={(x, y, f) => (menu = { x, y, entries: friendMenu(f) })}
              onfolder={(x, y, f) => (menu = { x, y, entries: folderMenu(f) })} />
            {#if social.search.trim() && !s.friends.some((f) => matches(f, social.search.trim().toLocaleLowerCase(), social.notes))}
              <div class="empty">{t("social.search.none")}</div>
            {/if}
            {#if s.friends.length === 0 && s.requests.length === 0}
              <div class="empty">{social.online ? t("social.no_friends") : t("social.not_connected")}</div>
            {/if}
            <div class="gap"></div>
            <div class="caption">
              <span>{t("social.groups")}</span>
              <button
                class="tool borderless"
                title={t("chat.group.add")}
                aria-label={t("chat.group.add")}
                disabled={!social.online}
                onclick={(e) => {
                  const entries = groupMenu();
                  if (entries) menuAt(e, entries);
                }}><Icon kind="plus" size={20} /></button>
            </div>
            <div role="list">
              {#each s.groupInvites as i (i.id)}
                {@const told = i.from && s.chats.find((c) => c.uuid === i.from!.uuid)?.last}
                <SocialRow
                  title={told && told.invite === i.id && told.text ? told.text : t("social.invite.title")}
                  subtitle={i.from ? t("social.invite.from", i.from.name) : tn("social.members", i.members)}
                  tip={tn("social.members", i.members)}
                  actions={[
                    { icon: "check", tip: t("social.invite.accept"), color: "var(--ok)", run: () => answer(i.id, true) },
                    { icon: "x", tip: t("social.invite.decline"), color: "var(--fail)", run: () => answer(i.id, false) },
                  ]}>
                  {#snippet picture()}<Symbol icon="flag" color={COLORS[8]} size={40} />{/snippet}
                </SocialRow>
              {/each}
              {#each social.myGroups.filter((g) => !social.archived(social.convOf(g))) as g (g.uuid)}
                {@const conv = social.convOf(g)}
                {@const muted = social.muted(conv)}
                <SocialRow
                  title={social.groupName(g)}
                  subtitle={social.typingText(g.uuid) ||
                    tn("social.members", s.circles[g.uuid]?.members.length ?? 0) + (muted ? ` · ${t("social.muted")}` : "")}
                  selected={!social.panel && social.selected === conv}
                  badge={muted ? g.mentions : g.unread}
                  onclick={() => select(conv)}>
                  {#snippet picture()}<Symbol icon={g.icon ?? "circle"} color={g.color ?? COLORS[8]} size={40} />{/snippet}
                </SocialRow>
              {/each}
              {#each s.groups.filter((g) => !social.archived(g.conv)) as g (g.id)}
                {@const muted = social.muted(g.conv)}
                <SocialRow
                  title={g.name}
                  subtitle={t("chat.group.old")}
                  selected={!social.panel && social.selected === g.conv}
                  badge={muted ? 0 : social.unread(g.conv)}
                  onclick={() => select(g.conv)}>
                  {#snippet picture()}<Symbol icon={g.icon} color={g.color} size={40} />{/snippet}
                </SocialRow>
              {/each}
            </div>
            {#if s.groups.length + social.myGroups.length + s.groupInvites.length === 0}<div class="empty">{t("social.no_groups")}</div>{/if}
            {#if elsewhere.length > 0}
              <button class="caption archive borderless" aria-expanded={archiveOpen} onclick={() => (archiveOpen = !archiveOpen)}>
                {t("chat.archived", elsewhere.length)}
              </button>
              {#if archiveOpen}
                <div role="list">
                  {#each elsewhere as { conv, uuid } (conv)}
                    {@const old = social.group(conv)}
                    {@const mine = social.groupOf(uuid)}
                    {@const g = old ?? (mine && { icon: mine.icon ?? "circle", color: mine.color ?? COLORS[8] })}
                    <SocialRow
                      title={old ? old.name : mine ? social.groupName(mine) : social.nameOf(uuid)}
                      subtitle={old ? t("chat.group.old") : mine?.gone ? t("chat.group.left") : ""}
                      selected={!social.panel && social.selected === conv}
                      badge={social.unread(conv)}
                      onclick={() => select(conv)}>
                      {#snippet picture()}
                        {#if g}<Symbol icon={g.icon} color={g.color} size={40} />{:else}<PlayerFace {uuid} name={social.nameOf(uuid)} size={40} />{/if}
                      {/snippet}
                    </SocialRow>
                  {/each}
                </div>
              {/if}
            {/if}
          </div>
          <div class="self">
            <SocialRow
              title={s.me.name}
              rank={s.me.rank}
              subtitle={connection.text}
              subtitleColor={connection.color}
              tip={connection.text}
              status={social.online ? social.valid(s.ownStatus) : null}
              selected={social.panel === "account"}
              onclick={() => social.open("account")}
              actions={[
                ...(s.status === "rejected" || s.status === "offline"
                  ? [{ icon: "refresh" as const, tip: t("social.reconnect"), color: "var(--text)", run: () => social.reconnect() }]
                  : []),
                { icon: "sliders", tip: t("social.settings"), color: "var(--text)", run: (e) => menuAt(e, settingsMenu()) },
              ]}>
              {#snippet picture()}
                <PlayerFace uuid={s.me.uuid} name={s.me.name} size={40} presence={social.online ? LAUNCHER : OFFLINE} />
              {/snippet}
            </SocialRow>
          </div>
        </div>

        {#if social.panel === "account"}
          <SocialAccount {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else if social.panel === "privacy"}
          <SocialPrivacy {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else if social.panel === "devices"}
          <SocialDevices {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else if social.panel === "moderation"}
          <SocialModeration {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else}
          {#if infoShown}
            <SocialInfo onselect={select} onjoin={join} onform={(f) => (form = f)} onmenu={menuAt} onnote={editNote} onreport={report} />
          {/if}

          <div class="chat card">
            <div class="head">
              {#if social.selected && (group || partner || circleId)}
                {@const presence = social.presenceOf(partner)}
                {@const friend = social.friend(partner)}
                {@const seen = friend && lastSeenText(friend, social.now)}
                <div class="who" role="list">
                  <SocialRow
                    title={group ? group.name : circleId ? social.groupName(circle) : social.nameOf(partner)}
                    rank={friend?.rank ?? ""}
                    subtitle={group
                      ? t("chat.group.old")
                      : social.typingText(circleId || partner)
                        ? social.typingText(circleId || partner)
                        : circleId
                          ? circle?.gone
                            ? t("chat.group.left")
                            : tn("social.members", s.circles[circleId]?.members.length ?? 0)
                          : seen || [presenceText(presence), afkText(presence, social.now)].filter(Boolean).join(" · ")}
                    status={presence.state === "offline" ? null : social.valid(friend?.statusText)}
                    height={48}>
                    {#snippet picture()}
                      {#if group}
                        <Symbol icon={group.icon} color={group.color} size={42} />
                      {:else if circleId}
                        <Symbol icon={circle?.icon ?? "circle"} color={circle?.color ?? COLORS[8]} size={42} />
                      {:else}
                        <PlayerFace uuid={partner} name={social.nameOf(partner)} size={42} {presence} />
                      {/if}
                    {/snippet}
                  </SocialRow>
                </div>
                {@const muted = social.muted(social.selected)}
                {@const infoTip = social.infoWanted ? t("social.info.hide") : t("social.info.show")}
                {@const muteTip = muted ? t("social.notify.on") : t("social.mute")}
                <button
                  class="tool borderless"
                  title={infoTip}
                  aria-label={infoTip}
                  aria-pressed={social.infoWanted}
                  onclick={() => (social.infoWanted = !social.infoWanted)}>
                  <Icon kind="info" size={20} />
                </button>
                <button
                  class="tool borderless"
                  title={muteTip}
                  aria-label={muteTip}
                  onclick={() => social.selected && social.run({ do: "mute", conv: social.selected, muted: !muted })}>
                  <Icon kind={muted ? "bell_off" : "bell"} size={20} />
                </button>
                <button
                  class="tool borderless"
                  title={t("chat.more")}
                  aria-label={t("chat.more")}
                  onclick={(e) => social.selected && menuAt(e, chatMenu(social.selected))}>
                  <Icon kind="more" size={20} />
                </button>
              {:else}
                <div class="pick">{social.online ? t("social.pick_chat") : t("social.not_connected_short")}</div>
              {/if}
            </div>
            {@render toast()}
            {#if social.partner}
              {@const uuid = social.partner}
              {#key uuid}
                <DirectChat
                  bind:this={directChat}
                  {uuid}
                  onmenu={menuAt}
                  onform={(f) => (form = f)}
                  onselect={select}
                  onreport={(who, messages) => report({ uuid: who, name: social.nameOf(who) }, messages)} />
              {/key}
            {:else}
              <ChatView />
              {#if social.plain}
                <div class="chat-write">
                  <div class="chat-field stepped silenced">
                    <Icon kind="alert" size={18} color="var(--warn)" />
                    <span class="grow">{t("chat.plain.hint")}</span>
                    <button class="borderless" onclick={() => social.showPlain(false)}>{t("chat.plain.back")}</button>
                  </div>
                </div>
              {:else if group}
                <div class="chat-write">
                  <div class="chat-field stepped silenced">
                    <Icon kind="alert" size={18} color="var(--warn)" />
                    <span class="grow">{t("chat.group.old.hint")}</span>
                  </div>
                </div>
              {/if}
            {/if}
          </div>
        {/if}
      </div>
    {/key}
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
  .page {
    height: 100%;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }
  .notice {
    flex: none;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 14px;
    font-size: 13.5px;
    line-height: 1.45;
  }
  .notice button {
    flex: none;
  }
  .grow {
    flex: 1;
    min-width: 0;
    overflow-wrap: anywhere;
  }
  .social {
    flex: 1;
    min-height: 0;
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
  .archive {
    width: 100%;
    margin-top: 10px;
  }
  .tools {
    display: flex;
  }
  .find {
    display: flex;
    align-items: center;
    gap: 7px;
    height: 32px;
    margin: 0 4px 6px;
    padding: 0 6px 0 10px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 7px;
  }
  .find:focus-within {
    border-color: color-mix(in srgb, var(--accent) 63%, transparent);
  }
  .find input {
    flex: 1;
    min-width: 0;
    min-height: 0;
    padding: 0;
    background: transparent;
    border: none;
  }
  .clear {
    width: 22px;
    height: 22px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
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
</style>
