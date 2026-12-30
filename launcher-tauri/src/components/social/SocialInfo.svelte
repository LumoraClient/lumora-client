<script lang="ts">
  // The middle column of the Social page: a group (overview with description and roles, members, settings) or a friend
  // (status, since when, server, own notes, notifications, shared friends and groups), under a banner in the colour of
  // the group or player.
  import { untrack } from "svelte";
  import { dateTime, t, te, tn } from "../../lib/i18n";
  import type { IconKind } from "../../lib/icons";
  import {
    afkText,
    canManage,
    COLORS,
    lastSeenText,
    longDay,
    nameColor,
    OWNER,
    presenceColor,
    presenceText,
    rgb,
    roleById,
    roleOf,
    ROLES_MAX,
    sharedServer,
    social,
    sortedMembers,
    symbol,
    type Friend,
    type Group,
    type Member,
    type Presence,
    type Profile,
    type Role,
  } from "../../lib/social.svelte";
  import type { MenuEntry } from "../ContextMenu.svelte";
  import Icon from "../Icon.svelte";
  import ToggleSwitch from "../ToggleSwitch.svelte";
  import EmojiIcon from "./EmojiIcon.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";
  import RankBadge from "./RankBadge.svelte";
  import SocialRow from "./SocialRow.svelte";
  import SocialSafety from "./SocialSafety.svelte";
  import Symbol from "./Symbol.svelte";

  let {
    onselect,
    onjoin,
    onform,
    onmenu,
    onnote,
    onreport,
  }: {
    onselect: (conv: string) => void;
    onjoin: (p: Presence) => void;
    onform: (f: SocialForm) => void;
    onmenu: (e: MouseEvent, entries: MenuEntry[]) => void;
    onnote: (f: Friend) => void;
    onreport: (who: Profile) => void;
  } = $props();

  /** So many shared friends are shown until the player wants all. */
  const MUTUAL_SHOWN = 5;

  const TABS: { id: typeof social.infoTab; label: string; icon: IconKind }[] = [
    { id: "overview", label: t("social.group.tab.overview"), icon: "info" },
    { id: "members", label: t("social.group.tab.members"), icon: "users" },
    { id: "settings", label: t("settings.title"), icon: "sliders" },
  ];

  const conv = $derived(social.selected ?? "");
  const group = $derived(social.group(conv));
  const partner = $derived(social.other(conv));
  const asked = $derived(social.online && social.can("privacy") && social.friend(partner) ? partner : "");

  /** Friends both share, as far as both let others see that. */
  let mutual = $state.raw<Profile[]>([]);
  let mutualError = $state("");
  let mutualAll = $state(false);

  $effect(() => {
    const uuid = asked;
    mutual = [];
    mutualError = "";
    mutualAll = false;
    if (!uuid) return;
    untrack(() => social.mutual(uuid)).then(
      (list) => {
        if (uuid === asked) mutual = list;
      },
      (e) => {
        if (uuid === asked) mutualError = te(e);
      },
    );
  });

  /** Small stars in the banner, always the same for one colour. */
  function stars(color: number): { x: number; y: number }[] {
    const mod = (a: number, b: number) => ((a % b) + b) % b;
    let seed = color;
    return Array.from({ length: 26 }, () => {
      seed = (Math.imul(seed, 1103515245) + 12345) | 0;
      return { x: mod(seed >> 8, 308), y: mod(seed >> 3, 100) };
    });
  }

  function editGroup(g: Group) {
    onform({
      kind: "group",
      title: t("social.group.edit"),
      value: { name: g.name, description: g.description, icon: g.icon, color: g.color },
      action: t("common.save"),
      save: (v) => social.act({ do: "updateGroup", id: g.id, group: v }),
    });
  }

  function newRole(g: Group) {
    onform({
      kind: "role",
      title: t("social.role.new"),
      value: { id: null, name: "", icon: "star", color: COLORS[1], manage: false },
      fixed: false,
      action: t("common.create"),
      save: (role) => social.act({ do: "saveRole", id: g.id, role }),
    });
  }

  function editRole(g: Group, r: Role) {
    onform({
      kind: "role",
      title: t("social.role.edit"),
      value: { id: r.id, name: r.name, icon: r.icon, color: r.color, manage: r.manage },
      fixed: r.id === OWNER || r.id === "member",
      action: t("common.save"),
      save: (role) => social.act({ do: "saveRole", id: g.id, role: { ...role, manage: r.id === OWNER || role.manage } }),
    });
  }

  function leave(g: Group) {
    const text = t("social.group.leave.confirm", g.name) + (g.owner === social.me ? t("social.group.leave.owner") : "");
    onform({
      kind: "confirm",
      title: t("social.group.leave"),
      text: `${text} ${t("social.group.leave.no_return")}`,
      action: t("social.group.leave.button"),
      run: () => social.run({ do: "leaveGroup", id: g.id }),
    });
  }

  function remove(g: Group) {
    onform({
      kind: "confirm",
      title: t("social.group.delete"),
      text: t("social.group.delete.confirm", g.name),
      action: t("social.group.delete.button"),
      run: () => social.run({ do: "deleteGroup", id: g.id }),
    });
  }

  function addMember(g: Group) {
    onform({
      kind: "pick",
      title: t("social.group.add_member"),
      friends: (social.state?.friends ?? []).filter((f) => !g.members.some((m) => m.uuid === f.uuid)),
      pick: (f) => social.act({ do: "addMember", id: g.id, uuid: f.uuid }),
    });
  }

  function groupMenu(g: Group): MenuEntry[] {
    const muted = social.muted(g.conv);
    return [
      ...(canManage(g, social.me) ? [{ icon: "edit" as const, text: t("social.group.edit_dots"), action: () => editGroup(g) }] : []),
      ...(g.owner === social.me && g.roles.length < ROLES_MAX
        ? [{ icon: "plus" as const, text: t("social.role.new_dots"), action: () => newRole(g) }]
        : []),
      {
        icon: muted ? "bell" : "bell_off",
        text: muted ? t("social.notify.enable") : t("social.mute"),
        action: () => social.run({ do: "mute", conv: g.conv, muted: !muted }),
      },
      "separator",
      { icon: "logout", text: t("social.group.leave"), danger: true, action: () => leave(g) },
    ];
  }

  /** What the player may do with a member; empty for nothing. */
  function memberMenu(g: Group, m: Member): MenuEntry[] {
    if (m.uuid === social.me) return [];
    const owner = g.owner === social.me;
    const mine = canManage(g, social.me);
    const targetManages = canManage(g, m.uuid);
    const allowed = m.uuid !== g.owner && (owner || (mine && !targetManages));
    const out: MenuEntry[] = [];
    if (social.friend(m.uuid)) out.push({ icon: "chat", text: t("social.write_message"), action: () => onselect(social.dm(m.uuid)) });
    if (allowed) {
      out.push({
        icon: "r_shield",
        text: t("social.role"),
        children: g.roles
          .filter((r) => r.id !== OWNER && (owner || !r.manage))
          .map((r) => ({ text: r.name, checked: r.id === m.role, action: () => social.run({ do: "memberRole", id: g.id, uuid: m.uuid, role: r.id }) })),
      });
    }
    if (owner) {
      out.push({
        icon: "r_crown",
        text: t("social.group.make_owner"),
        action: () =>
          onform({
            kind: "confirm",
            title: t("social.group.transfer"),
            text: t("social.group.transfer.confirm", m.name, g.name),
            action: t("social.group.transfer.button"),
            run: () => social.run({ do: "memberRole", id: g.id, uuid: m.uuid, role: OWNER }),
          }),
      });
    }
    if (social.can("report")) {
      if (out.length) out.push("separator");
      out.push({ icon: "r_flag", text: t("social.report_dots"), action: () => onreport(m) });
    }
    if (allowed) {
      if (out.at(-2) !== "separator") out.push("separator");
      out.push({
        icon: "trash",
        text: t("social.group.kick"),
        danger: true,
        action: () =>
          onform({
            kind: "confirm",
            title: t("social.group.kick.title"),
            text: t("social.group.kick.confirm", m.name, g.name),
            action: t("common.remove"),
            run: () => social.run({ do: "kickMember", id: g.id, uuid: m.uuid }),
          }),
      });
    }
    return out;
  }

  function removeFriend(uuid: string) {
    onform({
      kind: "confirm",
      title: t("social.remove_friend"),
      text: t("social.remove_friend.confirm", social.nameOf(uuid)),
      action: t("common.remove"),
      run: () => social.run({ do: "removeFriend", uuid }),
    });
  }
</script>

{#snippet notifications()}
  <div class="section">{t("social.section.notifications")}</div>
  <div class="setting">
    <div>
      <div class="name">{t("social.notify_new")}</div>
      <div class="note">{t("social.notify_new.hint")}</div>
    </div>
    <ToggleSwitch checked={!social.muted(conv)} title={t("social.notify_new")} onchange={(on) => social.run({ do: "mute", conv, muted: !on })} />
  </div>
{/snippet}

<div class="info card">
  <div class="banner" style:--c={group ? rgb(group.color) : nameColor(partner)}>
    <svg width="100%" height="110" aria-hidden="true">
      {#each stars(group ? group.color : parseInt(nameColor(partner).slice(1), 16)) as p, i (i)}
        <circle cx={p.x + 1} cy={p.y + 1} r="1" fill="#fff" fill-opacity="0.24" />
      {/each}
    </svg>
    <div class="round">
      {#if group}
        <Icon kind={symbol(group.icon)} size={40} color="#fff" />
      {:else}
        <PlayerFace uuid={partner} name={social.nameOf(partner)} size={76} />
      {/if}
    </div>
  </div>

  {#if group}
    {@const g = group}
    {@const owner = g.owner === social.me}
    {@const manage = canManage(g, social.me)}
    <div class="titles">
      <div class="grow">
        <div class="big">{g.name}</div>
        <div class="under">{tn("social.members", g.members.length)}</div>
      </div>
      <button class="more borderless" title={t("common.more")} aria-label={t("common.more")} onclick={(e) => onmenu(e, groupMenu(g))}>
        <Icon kind="more" size={20} />
      </button>
    </div>
    <div class="tabs" role="tablist">
      {#each TABS as tab (tab.id)}
        {@const on = social.infoTab === tab.id}
        <button role="tab" aria-selected={on} class:on onclick={() => (social.infoTab = tab.id)}>
          <Icon kind={tab.icon} size={20} color={on ? "var(--accent-hover)" : "var(--muted)"} />
          <span>{tab.label}</span>
        </button>
      {/each}
    </div>
    <div class="body">
      {#if social.infoTab === "members"}
        {#if manage}
          <button class="wide" onclick={() => addMember(g)}><Icon kind="user_plus" size={16} /> {t("social.group.add_member")}</button>
        {/if}
        <div class="section">{t("social.group.members_count", g.members.length)}</div>
        <div role="list">
          {#each sortedMembers(g) as m (m.uuid)}
            {@const role = roleById(g, m.role)}
            {@const me = m.uuid === social.me}
            {@const entries = memberMenu(g, m)}
            <SocialRow
              title={me ? t("social.you", m.name) : m.name}
              rank={m.rank}
              subtitle={role.name}
              subtitleColor={rgb(role.color)}
              height={52}
              actions={entries.length > 0
                ? [{ icon: "more", tip: t("social.group.manage_member"), color: "var(--muted)", run: (e) => onmenu(e, entries) }]
                : []}>
              {#snippet picture()}
                <PlayerFace uuid={m.uuid} name={m.name} size={36} presence={me || social.friend(m.uuid) ? social.presenceOf(m.uuid) : null} />
              {/snippet}
            </SocialRow>
          {/each}
        </div>
      {:else if social.infoTab === "settings"}
        {@render notifications()}
        {#if manage}
          <div class="section">{t("social.section.group")}</div>
          <button class="wide" title={t("social.group.edit.tip")} onclick={() => editGroup(g)}><Icon kind="edit" size={16} /> {t("social.group.edit_dots")}</button>
        {/if}
        {#if owner}
          <div class="section">{t("social.section.roles")}</div>
          <button class="wide" disabled={g.roles.length >= ROLES_MAX} onclick={() => newRole(g)}><Icon kind="plus" size={16} /> {t("social.role.new_dots")}</button>
          <div class="note space">{t("social.role.hint")}</div>
        {/if}
        <div class="section">{t("social.section.danger")}</div>
        <button class="wide fail" onclick={() => leave(g)}><Icon kind="logout" size={16} /> {t("social.group.leave")}</button>
        {#if owner}
          <button class="wide fail space" onclick={() => remove(g)}><Icon kind="trash" size={16} /> {t("social.group.delete")}</button>
        {/if}
        <div class="note created">{t("social.group.created", longDay(g.created))}</div>
      {:else}
        <div class="section">{t("social.section.description")}</div>
        <div class="description" class:muted={!g.description}>
          {g.description || (manage ? t("social.group.no_description_manage") : t("social.group.no_description"))}
        </div>
        <div class="section">{t("social.section.roles")}</div>
        <div role="list">
          {#each g.roles as r (r.id)}
            {@const n = g.members.filter((m) => m.role === r.id).length}
            <SocialRow
              title={r.name}
              subtitle={tn("social.members", n) + (r.manage && r.id !== OWNER ? ` · ${t("social.role.manages")}` : "")}
              height={52}
              onclick={owner ? () => editRole(g, r) : undefined}>
              {#snippet picture()}<Symbol icon={r.icon} color={r.color} size={36} />{/snippet}
            </SocialRow>
          {/each}
        </div>
      {/if}
    </div>
  {:else}
    {@const f = social.friend(partner)}
    {@const p = social.presenceOf(partner)}
    {@const server = sharedServer(p)}
    <div class="titles">
      <div class="grow">
        <div class="big">{social.nameOf(partner)} <RankBadge rank={f?.rank ?? ""} named /></div>
        <div class="under" style:color={presenceColor(p)}>● {[presenceText(p), afkText(p, social.now)].filter(Boolean).join(" · ")}</div>
        {#if f && lastSeenText(f, social.now)}<div class="under" title={dateTime(f.lastSeen)}>{lastSeenText(f, social.now)}</div>{/if}
      </div>
    </div>
    <div class="body">
      {#if !f}
        <div class="muted">{t("social.not_friends")}</div>
      {:else}
        {@const status = social.valid(f.statusText)}
        {#if status}
          <div class="section">{t("social.section.status")}</div>
          <div class="description"><EmojiIcon name={status.emoji} size={18} /> {status.text}</div>
          {#if status.until}<div class="note">{t("social.account.sanction.until", dateTime(status.until))}</div>{/if}
        {/if}
        <div class="section">{t("social.section.friend_since")}</div>
        <div class="description">{longDay(f.since)}</div>
        {#if server}
          <div class="section">{t("social.section.playing_on")}</div>
          <button class="wide primary" onclick={() => onjoin(p)}><Icon kind="play" size={16} /> <span class="cut">{t("social.join_server", server)}</span></button>
        {/if}
        {@const own = social.notes?.friends[partner]}
        <div class="section">{t("social.section.note")}</div>
        {#if own?.note}<div class="description">{own.note}</div>{/if}
        {#if own?.tags.length}
          <div class="tags" class:space={!!own.note}>{#each own.tags as x (x)}<span class="tag">{x}</span>{/each}</div>
        {/if}
        <button class="wide" class:space={!!own} title={t("social.note.local")} onclick={() => onnote(f)}>
          <Icon kind="edit" size={16} /> {t("social.note.edit_dots")}
        </button>
        {@render notifications()}
        {#if social.can("e2ee.keys")}<SocialSafety uuid={partner} name={f.name} {onform} />{/if}
        {#if mutual.length > 0}
          <div class="section">{t("social.section.mutual", mutual.length)}</div>
          <div role="list">
            {#each mutualAll ? mutual : mutual.slice(0, MUTUAL_SHOWN) as m (m.uuid)}
              <SocialRow
                title={m.name}
                rank={m.rank}
                height={44}
                onclick={social.friend(m.uuid) ? () => onselect(social.dm(m.uuid)) : undefined}>
                {#snippet picture()}<PlayerFace uuid={m.uuid} name={m.name} size={30} />{/snippet}
              </SocialRow>
            {/each}
          </div>
          {#if mutual.length > MUTUAL_SHOWN && !mutualAll}
            <button class="wide space" onclick={() => (mutualAll = true)}>{t("social.mutual.all", mutual.length)}</button>
          {/if}
        {:else if mutualError}
          <div class="section">{t("social.section.mutual", 0)}</div>
          <div class="note">{mutualError}</div>
        {/if}
        {@const common = (social.state?.groups ?? []).filter((g) => g.members.some((m) => m.uuid === partner))}
        {#if common.length > 0}
          <div class="section">{t("social.section.shared_groups")}</div>
          <div role="list">
            {#each common as g (g.id)}
              {@const role = roleOf(g, partner)}
              <SocialRow title={g.name} subtitle={role.name} subtitleColor={rgb(role.color)} height={50} onclick={() => onselect(g.conv)}>
                {#snippet picture()}<Symbol icon={g.icon} color={g.color} size={34} />{/snippet}
              </SocialRow>
            {/each}
          </div>
        {/if}
        {#if social.can("report")}
          <button class="wide last" onclick={() => onreport(f)}><Icon kind="r_flag" size={16} /> {t("social.report_dots")}</button>
        {/if}
        <button class="wide fail {social.can('report') ? 'space' : 'last'}" onclick={() => removeFriend(partner)}>
          <Icon kind="trash" size={16} /> {t("social.remove_friend")}
        </button>
      {/if}
    </div>
  {/if}
</div>

<style>
  .info {
    flex: none;
    width: 310px;
    padding: 0;
    overflow-x: hidden;
    overflow-y: auto;
  }
  .banner {
    position: relative;
    height: 152px;
  }
  .banner svg {
    display: block;
    background: linear-gradient(
      160deg,
      color-mix(in srgb, var(--c) 78%, transparent),
      color-mix(in srgb, color-mix(in srgb, var(--c) 49%, #000) 90%, transparent)
    );
  }
  .round {
    position: absolute;
    left: 14px;
    top: 64px;
    width: 84px;
    height: 84px;
    display: grid;
    place-items: center;
    overflow: hidden;
    border: 4px solid var(--surface);
    border-radius: 50%;
    background: var(--c);
  }
  .titles {
    display: flex;
    align-items: flex-start;
    padding: 8px 10px 10px 18px;
  }
  .grow {
    flex: 1;
    min-width: 0;
  }
  .big {
    font-size: 20px;
    font-weight: 700;
    overflow-wrap: anywhere;
  }
  .under {
    margin-top: 3px;
    font-size: 13.5px;
    color: var(--muted);
  }
  .more {
    flex: none;
    width: 32px;
    height: 32px;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .tabs {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    border-bottom: 1px solid var(--border);
  }
  .tabs button {
    position: relative;
    height: 60px;
    padding: 0;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 6px;
    font-size: 12.5px;
    color: var(--muted);
    background: transparent;
    border: none;
    clip-path: none;
  }
  .tabs button.on {
    font-weight: 700;
    color: var(--text);
  }
  .tabs button.on span::after {
    content: "";
    position: absolute;
    left: 18%;
    right: 18%;
    bottom: 0;
    height: 3px;
    background: var(--accent);
  }
  .body {
    padding: 0 18px 16px;
  }
  .section {
    padding: 16px 0 8px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .description {
    font-size: 13.5px;
    line-height: 1.45;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
  .setting {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
  }
  .name {
    font-size: 13.5px;
    font-weight: 700;
  }
  .note {
    margin-top: 2px;
    font-size: 12px;
    line-height: 1.45;
    color: var(--muted);
  }
  .wide {
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
  }
  .body > .wide:first-child {
    margin-top: 14px;
  }
  .cut {
    min-width: 0;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .tags {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
  .tag {
    padding: 3px 8px;
    border-radius: 5px;
    font-size: 12px;
    overflow-wrap: anywhere;
    background: var(--surface-2);
  }
  .wide.fail {
    color: var(--fail);
  }
  .space {
    margin-top: 8px;
  }
  .created {
    margin-top: 14px;
  }
  .last {
    margin-top: 28px;
  }
</style>
