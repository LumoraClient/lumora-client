<script lang="ts">
  // The middle column of the Social page: a group (overview with description and roles, members, settings; the encrypted
  // ones in GroupInfo.svelte, those from before only to look at, leave and delete) or a friend (status,
  // since when, server, own notes, notifications, shared friends and groups), under a banner in the colour of
  // the group or player.
  import { untrack } from "svelte";
  import { dateTime, t, te, tn } from "../../lib/i18n";
  import type { IconKind } from "../../lib/icons";
  import {
    afkText,
    canManage,
    lastSeenText,
    longDay,
    nameColor,
    OWNER,
    modeColor,
    presenceText,
    rgb,
    roleById,
    roleOf,
    sharedServer,
    social,
    sortedMembers,
    symbol,
    worldFull,
    worldText,
    type Card,
    type Friend,
    type Group,
    type Member,
    type Presence,
    type Profile,
  } from "../../lib/social.svelte";
  import type { MenuEntry } from "../ContextMenu.svelte";
  import Icon from "../Icon.svelte";
  import ToggleSwitch from "../ToggleSwitch.svelte";
  import EmojiIcon from "./EmojiIcon.svelte";
  import GroupInfo from "./GroupInfo.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import ProfileBanner from "./ProfileBanner.svelte";
  import ProfileView from "./ProfileView.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";
  import RankBadge from "./RankBadge.svelte";
  import SocialRow from "./SocialRow.svelte";
  import SocialSafety from "./SocialSafety.svelte";
  import Symbol from "./Symbol.svelte";

  let {
    onselect,
    onjoin,
    onworld,
    onform,
    onmenu,
    onnote,
    onreport,
  }: {
    onselect: (conv: string) => void;
    onjoin: (p: Presence) => void;
    /** Joins the world of the friend. */
    onworld: (f: Friend) => void;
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
  const secret = $derived(partner ? "" : social.secret(conv));
  const circle = $derived(secret ? social.groupOf(secret) : undefined);
  /** What the banner shows of a group. */
  const look = $derived(
    group
      ? { ...group, count: group.members.length }
      : secret
        ? {
            name: social.groupName(circle),
            icon: circle?.icon ?? "circle",
            color: circle?.color ?? 0x98a1ad,
            count: social.state?.circles[secret]?.members.length ?? 0,
          }
        : null,
  );
  const asked = $derived(social.online && social.can("privacy") && social.friend(partner) ? partner : "");

  /** What the friend lets this player see. */
  let card = $state.raw<Card | null>(null);
  /** Friends both share, as far as both let others see that. */
  const mutual = $derived(card?.mutual ?? []);
  const profile = $derived(card?.profile ?? null);
  /** The colour of the banner. */
  const color = $derived(look ? rgb(look.color) : profile?.color ? rgb(profile.color) : nameColor(partner));
  let mutualError = $state("");
  let mutualAll = $state(false);

  $effect(() => {
    const uuid = asked;
    card = null;
    mutualError = "";
    mutualAll = false;
    if (!uuid) return;
    untrack(() => social.card(uuid)).then(
      (c) => {
        if (uuid === asked) card = c;
      },
      (e) => {
        if (uuid === asked) mutualError = te(e);
      },
    );
  });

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

  function groupMenu(g: Group): MenuEntry[] {
    const muted = social.muted(g.conv);
    return [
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
  <div class="banner" style:--c={color}>
    <ProfileBanner {color} banner={look ? "plain" : profile?.banner} />
    <div class="round">
      {#if look}
        <Icon kind={symbol(look.icon)} size={40} color="#fff" />
      {:else}
        <PlayerFace uuid={partner} name={social.nameOf(partner)} size={76} />
      {/if}
    </div>
  </div>

  {#if look}
    <div class="titles">
      <div class="grow">
        <div class="big">{look.name}</div>
        <div class="under">{tn("social.members", look.count)}{group ? ` · ${t("chat.group.old")}` : ""}</div>
      </div>
      {#if group}
        {@const g = group}
        <button class="more borderless" title={t("common.more")} aria-label={t("common.more")} onclick={(e) => onmenu(e, groupMenu(g))}>
          <Icon kind="more" size={20} />
        </button>
      {/if}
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
      {#if secret}
        <GroupInfo id={secret} {notifications} {onselect} {onform} {onmenu} {onreport} />
      {/if}
    </div>
  {/if}
  {#if group}
    {@const g = group}
    {@const owner = g.owner === social.me}
    <div class="body">
      {#if social.infoTab === "members"}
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
        <div class="section">{t("social.section.danger")}</div>
        <button class="wide fail" onclick={() => leave(g)}><Icon kind="logout" size={16} /> {t("social.group.leave")}</button>
        {#if owner}
          <button class="wide fail space" onclick={() => remove(g)}><Icon kind="trash" size={16} /> {t("social.group.delete")}</button>
        {/if}
        <div class="note created">{t("social.group.created", longDay(g.created))}</div>
      {:else}
        <div class="section">{t("social.section.description")}</div>
        <div class="description" class:muted={!g.description}>
          {g.description || t("social.group.no_description")}
        </div>
        <div class="section">{t("social.section.roles")}</div>
        <div role="list">
          {#each g.roles as r (r.id)}
            {@const n = g.members.filter((m) => m.role === r.id).length}
            <SocialRow
              title={r.name}
              subtitle={tn("social.members", n) + (r.manage && r.id !== OWNER ? ` · ${t("social.role.manages")}` : "")}
              height={52}>
              {#snippet picture()}<Symbol icon={r.icon} color={r.color} size={36} />{/snippet}
            </SocialRow>
          {/each}
        </div>
        <div class="note space">{t("chat.group.old.hint")}</div>
      {/if}
    </div>
  {:else if partner}
    {@const f = social.friend(partner)}
    {@const p = social.presenceOf(partner)}
    {@const server = sharedServer(p)}
    <div class="titles">
      <div class="grow">
        <div class="big">{social.nameOf(partner)} <RankBadge rank={f?.rank ?? ""} named /></div>
        <div class="under" style:color={modeColor(p)}>● {[presenceText(p), afkText(p, social.now)].filter(Boolean).join(" · ")}</div>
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
        {#if profile}{#key partner}<ProfileView card={profile} name={f.name} />{/key}{/if}
        <div class="section">{t("social.section.friend_since")}</div>
        <div class="description">{longDay(f.since)}</div>
        {#if f.world}
          <div class="section">{t("social.section.world")}</div>
          <div class="description">{worldText(f.world)}</div>
          <button class="wide primary space" disabled={worldFull(f.world)} onclick={() => onworld(f)}>
            <Icon kind="play" size={16} /> {t(worldFull(f.world) ? "social.world.full" : "social.world.join")}
          </button>
        {/if}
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
        {@const shared = social.myGroups.filter((g) => social.state?.circles[g.uuid]?.members.some((m) => m.uuid === partner))}
        {#if common.length + shared.length > 0}
          <div class="section">{t("social.section.shared_groups")}</div>
          <div role="list">
            {#each shared as g (g.uuid)}
              <SocialRow
                title={social.groupName(g)}
                subtitle={tn("social.members", social.state?.circles[g.uuid]?.members.length ?? 0)}
                height={50}
                onclick={() => onselect(social.convOf(g))}>
                {#snippet picture()}<Symbol icon={g.icon ?? "circle"} color={g.color ?? 0x98a1ad} size={34} />{/snippet}
              </SocialRow>
            {/each}
            {#each common as g (g.id)}
              {@const role = roleOf(g, partner)}
              <SocialRow title={g.name} subtitle={role.name} subtitleColor={rgb(role.color)} height={50} onclick={() => onselect(g.conv)}>
                {#snippet picture()}<Symbol icon={g.icon} color={g.color} size={34} />{/snippet}
              </SocialRow>
            {/each}
          </div>
        {/if}
        {#if social.can("profile")}
          <button class="wide last" onclick={async () => social.say(await social.copyProfile(f))}><Icon kind="copy" size={16} /> {t("social.profile.link.copy")}</button>
        {/if}
        {#if social.can("report")}
          <button class="wide {social.can('profile') ? 'space' : 'last'}" onclick={() => onreport(f)}><Icon kind="r_flag" size={16} /> {t("social.report_dots")}</button>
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
