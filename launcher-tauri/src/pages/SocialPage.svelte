<script lang="ts">
  // "Freunde" page: one frame with the chats (friends and groups, the newest first) on the left and the chosen chat on the
  // right, with information about the friend or group beside it (can be hidden).
  import { onMount, tick } from "svelte";
  import { dateTime, t, te, tn } from "../lib/i18n";
  import { settings } from "../lib/settings";
  import {
    afkText,
    chatDate,
    COLORS,
    FOLDERS_MAX,
    lastSeenText,
    linkedPlayer,
    MODE_COLORS,
    presenceText,
    RIGHTS,
    sharedServer,
    social,
    worldFull,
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
  import FriendsDialog from "../components/social/FriendsDialog.svelte";
  import GroupDialog from "../components/social/GroupDialog.svelte";
  import PlayerDialog from "../components/social/PlayerDialog.svelte";
  import PlayerFace from "../components/social/PlayerFace.svelte";
  import SocialAccount from "../components/social/SocialAccount.svelte";
  import SocialAlerts from "../components/social/SocialAlerts.svelte";
  import SocialDevices from "../components/social/SocialDevices.svelte";
  import SocialDiscover from "../components/social/SocialDiscover.svelte";
  import SocialDialog, { type SocialForm } from "../components/social/SocialDialog.svelte";
  import SocialInfo from "../components/social/SocialInfo.svelte";
  import SocialModeration from "../components/social/SocialModeration.svelte";
  import SocialPrivacy from "../components/social/SocialPrivacy.svelte";
  import SocialProfile from "../components/social/SocialProfile.svelte";
  import SocialRow from "../components/social/SocialRow.svelte";
  import Symbol from "../components/social/Symbol.svelte";

  let {
    onsignin,
    onjoin,
    onworld,
  }: {
    onsignin: () => void;
    onjoin: (address: string, version: string) => void;
    /** Joins the world of the friend. */
    onworld: (f: Friend) => void;
  } = $props();

  /** Below this width the information column makes room for the chat. */
  const INFO_FROM = 940;

  let width = $state(0);
  let menu = $state.raw<{ x: number; y: number; flip?: number; entries: MenuEntry[] } | null>(null);
  let form = $state.raw<SocialForm | null>(null);
  let dialog = $state<"friends" | "group" | null>(null);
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
      social.viewed = null;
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

  /** The pill above the chat while there is no connection. */
  const connection = $derived.by(() => {
    if (!s || s.status === "online") return null;
    const reason = s.statusText ? te(s.statusText) : "";
    if (s.status === "connecting") return { text: t("social.connecting_short"), tip: t("social.connecting", s.server), color: "var(--warn)" };
    const tip = [reason, t("social.reconnect")].filter(Boolean).join("\n");
    return s.status === "rejected"
      ? { text: reason || t("social.connection_lost"), tip, color: "var(--fail)" }
      : { text: t("social.connection_lost"), tip, color: "var(--warn)" };
  });

  // what is open was meant for the account from before
  $effect.pre(() => {
    void me;
    form = null;
    dialog = null;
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
  function newGroup() {
    if (!social.online || (social.can("e2ee.groups") && s?.devices.standing === "active")) dialog = "group";
    else if (s?.devices.available && s.devices.standing !== "active") {
      social.say(t("chat.group.keys_needed"));
      social.open("devices");
    } else social.say(t(s?.devices.available ? "chat.old_server" : "devices.unavailable"));
  }

  function joinGroup() {
    const who = me;
    dialog = null;
    form = { kind: "join", title: t("chat.link.join"), action: t("chat.link.join.button"), joined: (id) => me === who && select(`g:${id}`) };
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
      ...(f.world ? [{ icon: "play" as const, text: t("social.world.join"), disabled: worldFull(f.world), action: () => onworld(f) }] : []),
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

  /** Below the coloured dot: the own status, then everything else about the own account. */
  function statusMenu(button: HTMLElement): MenuEntry[] {
    if (!s) return [];
    const modes: PresenceMode[] = ["online", "away", "busy", "invisible"];
    const hints: Partial<Record<PresenceMode, string>> = { online: t("social.status_mode.online.hint"), invisible: t("social.status_mode.invisible.hint") };
    return [
      ...modes.map((value) => ({
        text: t(`social.status_mode.${value}`),
        dot: MODE_COLORS[value],
        hint: hints[value],
        checked: s.presenceMode === value,
        disabled: !social.online,
        action: () => social.run({ do: "presenceMode", value }),
      })),
      "separator",
      ...(social.can("status")
        ? [
            {
              icon: "chat" as const,
              text: t("social.status_text_dots"),
              hint: social.valid(s.ownStatus)?.text || undefined,
              disabled: !social.online,
              action: () => (form = { kind: "status", title: t("social.status_text"), action: t("common.save") }),
            },
          ]
        : []),
      { icon: "sliders", text: t("social.settings_dots"), action: () => openMenu(button, settingsMenu()) },
    ];
  }

  function settingsMenu(): MenuEntry[] {
    if (!s) return [];
    return [
      { icon: "info", text: t("social.account.title"), action: () => social.open("account") },
      ...(s.profile ? [{ icon: "user" as const, text: t("social.profile.title"), action: () => social.open("profile") }] : []),
      { icon: "bell", text: t("social.alerts.title"), action: () => social.open("alerts") },
      ...(s.privacy && social.can("privacy")
        ? [{ icon: "lock" as const, text: t("social.privacy.title"), action: () => social.open("privacy") }]
        : []),
      { icon: "monitor", text: t("devices.title_dots"), action: () => social.open("devices") },
      ...(social.rights.moderate || social.rights.limits
        ? [{ icon: "r_shield" as const, text: t("social.moderation.title"), action: () => social.open("moderation") }]
        : []),
      "separator",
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
        ? [
            { text: t("settings.chat.online_first.title"), checked: onlineFirst, action: () => setOnlineFirst(!onlineFirst) },
            "separator" as const,
            {
              icon: "folder" as const,
              text: t("social.folder.create_dots"),
              disabled: !social.online || s.folders.length >= FOLDERS_MAX,
              action: () => createFolder(null),
            },
          ]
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

  /** A link to a profile in the search opens it. */
  function searched() {
    const uuid = social.can("profile") ? linkedPlayer(social.search) : null;
    if (!uuid) return;
    social.search = "";
    social.viewed = uuid;
  }

  /** Opens a menu below a button (the menu itself stays inside the window). */
  const menuAt = (e: MouseEvent, entries: MenuEntry[]) => openMenu(e.currentTarget as HTMLElement, entries);

  function openMenu(button: HTMLElement, entries: MenuEntry[]) {
    const r = button.getBoundingClientRect();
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
      <div class="social frame" bind:clientWidth={width}>
        <div class="side">
          <div class="top opts">
            <button
              class="square"
              title={t(`social.status_mode.${s.presenceMode}`)}
              aria-label="{t('social.status_mode')}: {t(`social.status_mode.${s.presenceMode}`)}"
              aria-haspopup="menu"
              onclick={(e) => menuAt(e, statusMenu(e.currentTarget))}>
              <span class="dot" style:background={MODE_COLORS[s.presenceMode]}></span>
            </button>
            <div class="find">
              <span class="glass"><Icon kind="search" size={14} color="var(--muted)" /></span>
              <input
                class:filled={social.search}
                bind:value={social.search}
                maxlength="90"
                oninput={searched}
                spellcheck="false"
                autocomplete="off"
                aria-label={t("social.search")}
                placeholder={t("social.search")}
                onkeydown={(e) => e.key === "Escape" && (social.search = "")} />
              {#if social.search}
                <button
                  class="clear plain borderless"
                  title={t("social.search.clear")}
                  aria-label={t("social.search.clear")}
                  onclick={() => (social.search = "")}>
                  <Icon kind="x" size={12} />
                </button>
              {/if}
            </div>
            <span class="waits">
              <button
                class="square"
                title="{t('social.add_friend')} ({t('social.friends.count', s.friends.length, s.limits.friends)})"
                aria-label={social.waiting ? `${t("social.add_friend")}, ${tn("social.requests.waiting", social.waiting)}` : t("social.add_friend")}
                onclick={() => (dialog = "friends")}><Icon kind="user_plus" size={18} /></button>
              {#if social.waiting > 0}<span class="count" aria-hidden="true">{social.waiting > 9 ? "9+" : social.waiting}</span>{/if}
            </span>
            <button class="square" title={t("social.group.new")} aria-label={t("social.group.new")} onclick={newGroup}>
              <Icon kind="users_plus" size={19} />
            </button>
            <span class="waits">
              <button
                class="square"
                title={t("social.alerts.title")}
                aria-label={social.news ? `${t("social.alerts.title")}, ${t("social.alerts.unread", social.news)}` : t("social.alerts.title")}
                onclick={() => (social.panel === "alerts" ? closePanel() : social.open("alerts"))}><Icon kind="bell" size={18} /></button>
              {#if social.news > 0}<span class="count" aria-hidden="true">{social.news > 9 ? "9+" : social.news}</span>{/if}
            </span>
          </div>
          <div class="lists" bind:this={lists}>
            {#if social.can("discover")}
              {@const on = social.panel === "discover"}
              <button class="discover borderless" class:on aria-pressed={on} onclick={() => (on ? closePanel() : social.open("discover"))}>
                <Icon kind="compass" size={18} /> {t("social.discover.title")}
              </button>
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
              {onworld}
              onmenu={(x, y, f) => (menu = { x, y, entries: friendMenu(f) })}
              onfolder={(x, y, f) => (menu = { x, y, entries: folderMenu(f) })} />
            {#if elsewhere.length > 0}
              <button class="archive borderless" aria-expanded={archiveOpen} onclick={() => (archiveOpen = !archiveOpen)}>
                <span class="arrow" class:shut={!archiveOpen}><Icon kind="chevron_down" size={13} /></span>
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
                      height={64}
                      time={chatDate((mine ? mine.last?.at : social.lastAt(uuid)) ?? 0, social.now)}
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
        </div>

        {#if social.panel === "account"}
          <SocialAccount {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else if social.panel === "profile"}
          <SocialProfile {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else if social.panel === "discover"}
          <SocialDiscover {toast} onclose={closePanel} />
        {:else if social.panel === "alerts"}
          <SocialAlerts {toast} onform={(f) => (form = f)} onclose={closePanel} onselect={select} onrequests={() => (dialog = "friends")} />
        {:else if social.panel === "privacy"}
          <SocialPrivacy {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else if social.panel === "devices"}
          <SocialDevices {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else if social.panel === "moderation"}
          <SocialModeration {toast} onform={(f) => (form = f)} onclose={closePanel} />
        {:else}
          <div class="chat">
            {#if social.selected && (group || partner || circleId)}
              {@const presence = social.presenceOf(partner)}
              {@const friend = social.friend(partner)}
              {@const seen = friend && lastSeenText(friend, social.now)}
              {@const muted = social.muted(social.selected)}
              {@const infoTip = social.infoWanted ? t("social.info.hide") : t("social.info.show")}
              {@const muteTip = muted ? t("social.notify.on") : t("social.mute")}
              <div class="head">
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
              </div>
            {/if}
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
            {:else if !social.selected}
              <div class="pick"><Icon kind="chats" size={34} /> {t("social.pick_chat")}</div>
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
          {#if infoShown}
            <SocialInfo onselect={select} onjoin={join} {onworld} onform={(f) => (form = f)} onmenu={menuAt} onnote={editNote} onreport={report} />
          {/if}
        {/if}
        {#if connection}
          <div class="over" class:below={!!social.selected && !social.panel} class:beside={infoShown && !social.panel}>
            <button class="pill" style:--c={connection.color} title={connection.tip} disabled={s.status === "connecting"} onclick={() => social.reconnect()}>
              <span class="dot"></span><span class="what" role="status">{connection.text}</span>
            </button>
          </div>
        {/if}
      </div>
    {/key}
  </div>
{/if}

{#if menu}
  {@const m = menu}
  <div class="menus">
    {#key m}<ContextMenu x={m.x} y={m.y} flip={m.flip} entries={m.entries} onclose={() => menu === m && (menu = null)} />{/key}
  </div>
{/if}
{#if social.viewed && s}
  {#key social.viewed}<PlayerDialog uuid={social.viewed} onclose={() => (social.viewed = null)} onselect={select} onreport={report} />{/key}
{/if}
{#if dialog === "friends"}
  <FriendsDialog onclose={() => (dialog = null)} />
{:else if dialog === "group"}
  <GroupDialog onclose={() => (dialog = null)} oncreated={(id) => select(`g:${id}`)} onjoin={joinGroup} />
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
  /* one frame around everything, in the design of the settings; what is inside takes its colours, and so do the menus */
  .frame,
  .menus {
    --surface: var(--opt);
    --surface-2: var(--opt-button);
    --border: var(--opt-line);
  }
  .menus {
    display: contents;
  }
  .frame {
    flex: 1;
    min-height: 0;
    display: flex;
    position: relative;
    isolation: isolate;
    overflow: hidden;
    background: var(--opt);
    border: 1px solid var(--opt-line);
    border-radius: 14px;
  }
  :global(:root.pixel) .frame {
    padding: 2px;
    background: var(--opt-edge);
    border: 2px solid var(--opt-edge);
    border-radius: 0;
    clip-path: var(--px-clip-1);
  }
  :global(:root.pixel) .frame::before,
  :global(:root.pixel) .frame::after {
    content: "";
    position: absolute;
    z-index: -1;
    inset: 0;
    background: var(--opt-line);
    clip-path: var(--px-clip-1);
  }
  :global(:root.pixel) .frame::after {
    inset: 2px;
    background: var(--opt);
  }
  /* round heads in both designs */
  .social.frame :global(.face .avatar) {
    clip-path: none;
    border-radius: 24%;
  }
  .social.frame > :global(.card) {
    background: transparent;
    border: none;
    border-radius: 0;
    clip-path: none;
  }
  .social.frame > :global(.chat + .card) {
    border-left: 2px solid var(--opt-line);
  }
  .social.frame > :global(.panel > .head) {
    min-height: 75px;
    border-bottom-width: 2px;
  }
  .side {
    flex: none;
    width: 318px;
    display: flex;
    flex-direction: column;
    border-right: 2px solid var(--opt-line);
  }
  .top {
    flex: none;
    height: 75px;
    display: flex;
    align-items: center;
    gap: 7px;
    padding: 0 14px;
    border-bottom: 2px solid var(--opt-line);
  }
  .square {
    flex: none;
    width: 34px;
    height: 34px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .dot {
    flex: none;
    width: 11px;
    height: 11px;
    border-radius: 50%;
  }
  .find {
    flex: 1;
    min-width: 0;
    position: relative;
  }
  .find input {
    width: 100%;
    height: 34px;
    padding: 0 8px 0 33px;
    font-size: 14px;
  }
  .find input.filled {
    padding-right: 30px;
  }
  .glass {
    position: absolute;
    z-index: 1;
    left: 12px;
    top: 0;
    bottom: 0;
    display: grid;
    place-items: center;
    pointer-events: none;
  }
  .clear {
    position: absolute;
    right: 6px;
    top: 6px;
    width: 22px;
    height: 22px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .waits {
    position: relative;
    flex: none;
  }
  .count {
    position: absolute;
    right: -6px;
    top: -6px;
    min-width: 17px;
    padding: 0 4px;
    border-radius: 5px;
    font-size: 11px;
    font-weight: 700;
    line-height: 17px;
    text-align: center;
    background: var(--accent);
    color: var(--on-accent);
    pointer-events: none;
  }
  .lists {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    padding: 8px 6px 8px 8px;
  }
  .discover {
    width: 100%;
    height: 40px;
    display: flex;
    align-items: center;
    gap: 11px;
    margin-bottom: 6px;
    padding: 0 10px;
    font-size: 13px;
    font-weight: 700;
    color: var(--muted);
  }
  .discover.on,
  .discover:hover {
    color: var(--text);
  }
  .archive {
    width: 100%;
    height: 34px;
    display: flex;
    align-items: center;
    gap: 7px;
    margin-top: 6px;
    padding: 0 10px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .arrow {
    display: grid;
  }
  .arrow.shut {
    transform: rotate(-90deg);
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
    padding: 6px 12px 8px;
    font-size: 12.5px;
    line-height: 1.45;
    color: var(--muted);
  }
  .chat {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
  }
  .head {
    flex: none;
    height: 75px;
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 0 14px 0 6px;
    border-bottom: 2px solid var(--opt-line);
  }
  .who {
    flex: 1;
    min-width: 0;
  }
  .pick {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 12px;
    padding: 20px;
    font-size: 15px;
    text-align: center;
    color: color-mix(in srgb, var(--muted) 72%, var(--opt));
  }
  .over {
    position: absolute;
    z-index: 5;
    left: 320px;
    right: 0;
    top: 12px;
    display: flex;
    justify-content: center;
    pointer-events: none;
  }
  .over.below {
    top: 87px;
  }
  .over.beside {
    right: 312px;
  }
  .pill {
    max-width: 80%;
    min-height: 0;
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 6px 14px;
    font-size: 13px;
    font-weight: 700;
    color: var(--c);
    background: color-mix(in srgb, var(--c) 18%, var(--opt));
    border: 2px solid color-mix(in srgb, var(--c) 45%, var(--opt));
    border-radius: 999px;
    pointer-events: auto;
  }
  .pill:hover:not(:disabled) {
    background: color-mix(in srgb, var(--c) 26%, var(--opt));
  }
  .pill:disabled {
    opacity: 1;
    color: var(--c);
  }
  :global(:root.pixel) .pill.pill {
    clip-path: none;
  }
  .pill .dot {
    width: 7px;
    height: 7px;
    background: var(--c);
  }
  .what {
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .toast {
    flex: none;
    padding: 8px 18px;
    overflow-wrap: anywhere;
    background: color-mix(in srgb, var(--accent) 18%, transparent);
  }
</style>
