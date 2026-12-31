<script lang="ts">
  // What stands below the banner of an encrypted group (GroupInfo.java): description and roles, members and invitations,
  // settings with links. Name, roles and links come from the members, who is in the group from the server. What the player
  // may not do is not offered; all others check it again.
  import { t, tn, dateTime } from "../../lib/i18n";
  import {
    COLORS,
    FIXED_ROLES,
    LINKS_MAX,
    longDay,
    rgb,
    RIGHTS,
    roleName,
    ROLES_MAX,
    social,
    type GroupRole,
    type Profile,
    type RoleFields,
    type Roster,
  } from "../../lib/social.svelte";
  import type { MenuEntry } from "../ContextMenu.svelte";
  import Icon from "../Icon.svelte";
  import type { Snippet } from "svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";
  import SocialRow, { type RowAction } from "./SocialRow.svelte";
  import SocialSafety from "./SocialSafety.svelte";
  import Symbol from "./Symbol.svelte";

  let {
    id,
    notifications,
    onselect,
    onform,
    onmenu,
    onreport,
  }: {
    id: string;
    notifications: Snippet;
    onselect: (conv: string) => void;
    onform: (f: SocialForm) => void;
    onmenu: (e: MouseEvent, entries: MenuEntry[]) => void;
    onreport: (who: Profile) => void;
  } = $props();

  const MEMBER = FIXED_ROLES.indexOf("member");

  const info = $derived(social.groupOf(id));
  const roster = $derived(social.direct?.uuid === id ? social.direct.roster : null);
  const circle = $derived(social.state?.circles[id]);
  const name = $derived(social.groupName(info));
  const owner = $derived(circle?.owner === social.me);
  const may = $derived((right: number) => social.online && ((roster?.rights ?? 0) & right) !== 0);

  type Entry = Profile & { role: GroupRole | undefined; under: boolean };

  /** The owner first, then by role: whoever may do more stands higher. */
  const members = $derived.by((): Entry[] => {
    const players = new Map((roster?.players ?? []).map((p) => [p.uuid, p]));
    const weight = (e: Entry) => (e.uuid === circle?.owner ? 1000 : (e.role?.rights ?? 0) + (e.role && e.role.id !== MEMBER ? 200 : 0));
    return (circle?.members ?? [])
      .map((m) => {
        const p = players.get(m.uuid);
        return { ...m, role: roster?.roles.find((r) => r.id === (p?.role ?? MEMBER)), under: p?.under ?? false };
      })
      .sort((a, b) => weight(b) - weight(a) || a.name.localeCompare(b.name, undefined, { sensitivity: "base" }));
  });

  function confirm(title: string, text: string, action: string, run: () => void) {
    onform({ kind: "confirm", title, text, action, run });
  }

  function editGroup(r: Roster) {
    onform({
      kind: "group",
      title: t("social.group.edit"),
      value: { name: r.name, description: r.description, icon: r.icon, color: r.color },
      action: t("common.save"),
      save: (look) => social.changeGroup(id, { do: "info", look }),
    });
  }

  const saveRole = (role: number | null) => (v: RoleFields) =>
    social.changeGroup(id, { do: "role", role, rights: v.rights, look: { name: v.name, icon: v.icon, color: v.color } });

  function newRole() {
    onform({
      kind: "role",
      title: t("social.role.new"),
      value: { name: "", icon: "star", color: COLORS[1], rights: 0 },
      own: roster?.rights ?? 0,
      owner,
      action: t("common.create"),
      save: saveRole(null),
    });
  }

  function editRole(r: GroupRole) {
    onform({
      kind: "role",
      title: t("social.role.edit"),
      value: { name: roleName(r), icon: r.icon, color: r.color, rights: r.rights },
      own: roster?.rights ?? 0,
      owner,
      fallback: r.id <= MEMBER ? roleName({ id: r.id, name: "" }) : undefined,
      action: t("common.save"),
      save: saveRole(r.id),
      remove: r.id > MEMBER ? () => social.changeGroup(id, { do: "dropRole", role: r.id }) : undefined,
    });
  }

  function invite() {
    const there = new Set([...(circle?.members ?? []), ...(circle?.invites ?? [])].map((p) => p.uuid));
    onform({
      kind: "pick",
      title: t("social.group.invite"),
      action: t("social.group.invite.button"),
      friends: (social.state?.friends ?? []).filter((f) => !there.has(f.uuid)),
      pick: (f) => social.changeGroup(id, { do: "invite", who: f.uuid }).then(() => social.say(t("social.group.invited", f.name))),
    });
  }

  function newLink() {
    onform({
      kind: "link",
      title: t("chat.link.new"),
      action: t("common.create"),
      save: (uses, until) => social.changeGroup(id, { do: "link", uses, until }),
    });
  }

  async function copy(code: string) {
    try {
      await navigator.clipboard.writeText(code);
      social.say(t("chat.link.copied"));
    } catch {
      social.say(t("common.failed"));
    }
  }

  function leave() {
    const text = t("social.group.leave.confirm", name) + (owner && members.length > 1 ? ` ${t("chat.group.leave.owner")}` : "");
    confirm(t("social.group.leave"), `${text} ${t("chat.group.leave.keeps")}`, t("social.group.leave.button"), () =>
      social.run({ do: "leaveGroup", id }),
    );
  }

  /** What the player may do with a member; empty for nothing. */
  function memberMenu(m: Entry): MenuEntry[] {
    if (m.uuid === social.me) return [];
    const out: MenuEntry[] = [];
    if (social.friend(m.uuid)) out.push({ icon: "chat", text: t("social.write_message"), action: () => onselect(social.dm(m.uuid)) });
    if (m.under && may(RIGHTS.roles)) {
      out.push({
        icon: "r_shield",
        text: t("social.role"),
        children: (roster?.roles ?? [])
          .filter((r) => r.under || r.id === m.role?.id)
          .map((r) => ({
            text: roleName(r),
            checked: r.id === m.role?.id,
            action: () => social.runGroup(id, { do: "assign", who: m.uuid, role: r.id }),
          })),
      });
    }
    if (owner) {
      out.push({
        icon: "r_crown",
        text: t("social.group.make_owner"),
        action: () =>
          confirm(t("social.group.transfer"), t("chat.group.transfer.confirm", m.name, name), t("social.group.transfer.button"), () =>
            social.runGroup(id, { do: "assign", who: m.uuid, role: 0 }),
          ),
      });
    }
    if (social.can("report")) {
      if (out.length) out.push("separator");
      out.push({ icon: "r_flag", text: t("social.report_dots"), action: () => onreport(m) });
    }
    if (m.under && may(RIGHTS.kick)) {
      if (out.at(-2) !== "separator") out.push("separator");
      out.push({
        icon: "trash",
        text: t("social.group.kick"),
        danger: true,
        action: () =>
          confirm(t("social.group.kick.title"), `${t("social.group.kick.confirm", m.name, name)} ${t("chat.group.kick.new")}`, t("common.remove"), () =>
            social.run({ do: "kickMember", id, uuid: m.uuid }),
          ),
      });
    }
    return out;
  }

  function memberActions(m: Entry): RowAction[] {
    const entries = memberMenu(m);
    return entries.length ? [{ icon: "more", tip: t("social.group.manage_member"), color: "var(--muted)", run: (e) => onmenu(e, entries) }] : [];
  }
</script>

{#if !circle}
  <div class="note first">{t("chat.group.gone")}</div>
{:else if social.infoTab === "members"}
  {#if may(RIGHTS.invite)}
    <button class="wide first" onclick={invite}><Icon kind="user_plus" size={16} /> {t("social.group.invite_dots")}</button>
  {/if}
  {#if info?.problem === "changed"}
    {#each info.who as uuid (uuid)}
      <div class="stranger">
        <b>{social.nameOf(uuid)}</b>
        <SocialSafety {uuid} name={social.nameOf(uuid)} {onform} />
      </div>
    {/each}
  {/if}
  <div class="section">{t("social.group.members_count", members.length)}</div>
  <div role="list">
    {#each members as m (m.uuid)}
      {@const me = m.uuid === social.me}
      <SocialRow
        title={me ? t("social.you", m.name) : m.name}
        rank={m.rank}
        subtitle={m.role ? roleName(m.role) : ""}
        subtitleColor={m.role ? rgb(m.role.color) : undefined}
        height={52}
        actions={memberActions(m)}>
        {#snippet picture()}
          <PlayerFace uuid={m.uuid} name={m.name} size={36} presence={me || social.friend(m.uuid) ? social.presenceOf(m.uuid) : null} />
        {/snippet}
      </SocialRow>
    {/each}
  </div>
  {#if circle.invites.length > 0}
    <div class="section">{t("social.section.invited", circle.invites.length)}</div>
    <div role="list">
      {#each circle.invites as p (p.uuid)}
        <SocialRow
          title={p.name}
          rank={p.rank}
          subtitle={t("social.account.sanction.until", dateTime(p.until))}
          height={48}
          actions={may(RIGHTS.invite)
            ? [{ icon: "x", tip: t("social.invite.withdraw"), color: "var(--muted)", run: () => social.run({ do: "uninvite", id, uuid: p.uuid }) }]
            : []}>
          {#snippet picture()}<PlayerFace uuid={p.uuid} name={p.name} size={32} />{/snippet}
        </SocialRow>
      {/each}
    </div>
  {/if}
{:else if social.infoTab === "settings"}
  {@render notifications()}
  {#if roster && may(RIGHTS.info)}
    <div class="section">{t("social.section.group")}</div>
    <button class="wide" title={t("social.group.edit.tip")} onclick={() => editGroup(roster!)}><Icon kind="edit" size={16} /> {t("social.group.edit_dots")}</button>
  {/if}
  {#if roster && may(RIGHTS.roles)}
    <div class="section">{t("social.section.roles")}</div>
    <button class="wide" disabled={roster.roles.length >= ROLES_MAX} onclick={newRole}><Icon kind="plus" size={16} /> {t("social.role.new_dots")}</button>
    <div class="note space">{t("chat.group.roles.hint")}</div>
  {/if}
  {#if may(RIGHTS.links) || circle.links.length > 0}
    <div class="section">{t("chat.links")}</div>
    <div role="list">
      {#each circle.links as l (l.id)}
        {@const code = roster?.links.find((x) => x.id === l.id)?.code}
        <SocialRow
          title={l.uses ? t("chat.link.used", l.used, l.uses) : t("chat.link.used.any", l.used)}
          subtitle={`${social.nameOf(l.by)} · ${t("social.account.sanction.until", dateTime(l.until))}`}
          height={50}
          actions={[
            ...(code ? [{ icon: "copy" as const, tip: t("chat.link.copy"), color: "var(--text)", run: () => void copy(code) }] : []),
            ...(may(RIGHTS.links)
              ? [{ icon: "x" as const, tip: t("chat.link.close"), color: "var(--muted)", run: () => social.runGroup(id, { do: "unlink", link: l.id }) }]
              : []),
          ]}>
          {#snippet picture()}<Icon kind="user_plus" size={22} color="var(--muted)" />{/snippet}
        </SocialRow>
      {/each}
    </div>
    {#if may(RIGHTS.links)}
      <button class="wide space" disabled={circle.links.length >= LINKS_MAX} onclick={newLink}><Icon kind="plus" size={16} /> {t("chat.link.new_dots")}</button>
      <div class="note space">{t("chat.links.hint")}</div>
    {/if}
  {/if}
  <div class="section">{t("social.section.danger")}</div>
  <button class="wide fail" disabled={!social.online} onclick={leave}><Icon kind="logout" size={16} /> {t("social.group.leave")}</button>
  {#if owner}
    <button
      class="wide fail space"
      disabled={!social.online}
      onclick={() =>
        confirm(t("social.group.delete"), t("chat.group.delete.confirm", name), t("social.group.delete.button"), () =>
          social.run({ do: "deleteGroup", id }),
        )}><Icon kind="trash" size={16} /> {t("social.group.delete")}</button>
  {/if}
  <div class="note space">{t("social.group.created", longDay(circle.created))}</div>
{:else if roster}
  <div class="section">{t("social.section.description")}</div>
  <div class="description" class:muted={!roster.description}>
    {roster.description || t(may(RIGHTS.info) ? "social.group.no_description_manage" : "social.group.no_description")}
  </div>
  <div class="section">{t("social.section.roles")}</div>
  <div role="list">
    {#each roster.roles as r (r.id)}
      {@const rights = Object.entries(RIGHTS).filter(([, bit]) => (r.rights & bit) !== 0)}
      <SocialRow
        title={roleName(r)}
        subtitle={tn("social.members", members.filter((m) => m.role?.id === r.id).length)}
        tip={rights.map(([key]) => t(`social.right.${key}`)).join("\n") || t("social.role.no_rights")}
        height={52}
        onclick={r.under && may(RIGHTS.roles) ? () => editRole(r) : undefined}>
        {#snippet picture()}<Symbol icon={r.icon} color={r.color} size={36} />{/snippet}
      </SocialRow>
    {/each}
  </div>
  <div class="note space">{t("chat.group.encrypted")}</div>
{:else}
  <div class="note first">{t("chat.group.outside")}</div>
{/if}

<style>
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
  .note {
    font-size: 12px;
    line-height: 1.45;
    color: var(--muted);
  }
  .stranger {
    margin-top: 14px;
    padding: 10px 12px;
    border: 1px solid var(--warn);
    border-radius: 7px;
  }
  .wide {
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
  }
  .fail {
    color: var(--fail);
  }
  .first {
    margin-top: 14px;
  }
  .space {
    margin-top: 8px;
  }
</style>
