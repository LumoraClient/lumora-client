<script lang="ts" module>
  import type { Friend, GroupFields, GroupPreview, Line, Profile, RoleFields } from "../../lib/social.svelte";

  export type SocialForm =
    | { kind: "friend" }
    | { kind: "group"; title: string; value: GroupFields; action: string; save: (v: GroupFields) => Promise<unknown> }
    /** `own`: the rights of this player, who can only give away less. `fallback`: the name when the player sets none. */
    | {
        kind: "role";
        title: string;
        value: RoleFields;
        own: number;
        owner: boolean;
        fallback?: string;
        action: string;
        save: (v: RoleFields) => Promise<unknown>;
        remove?: () => Promise<unknown>;
      }
    /** A new link into a group. */
    | { kind: "link"; title: string; action: string; save: (uses: number, until: number) => Promise<unknown> }
    /** Into a group with the code of a link. */
    | { kind: "join"; title: string; action: string; joined: (id: string) => void }
    | { kind: "folder"; title: string; value: { name: string; icon: string; color: number }; action: string; save: SaveFolder }
    | { kind: "pick"; title: string; friends: Friend[]; action?: string; pick: (f: Friend) => Promise<unknown> }
    /** Note, tags and colour of a friend. */
    | { kind: "note"; title: string; friend: Friend; action: string }
    /** The own status text. */
    | { kind: "status"; title: string; action: string }
    /** `messages`: of an encrypted chat, chosen by the player. */
    | { kind: "report"; title: string; who: Profile; messages: Line[]; action: string }
    /** A privacy rule for one player. */
    | { kind: "exception"; title: string; people: Profile[]; action: string }
    | { kind: "confirm"; title: string; text: string; action: string; run: () => void }
    /** A step of "Geräte und Schlüssel"; `name`: of the PC, null for none. `typed`: a code or key. */
    | {
        kind: "device";
        title: string;
        text: string;
        warning?: string;
        name: string | null;
        typed?: { label: string; missing: string; max: number };
        danger?: boolean;
        action: string;
        run: (name: string, typed: string) => Promise<unknown>;
      }
    /** `recover`: this PC may have the last key, and first makes a recovery key instead. */
    | { kind: "removePc"; title: string; own: boolean; manages: boolean; recover?: () => void; action: string; run: () => Promise<unknown> }
    /** Confirmed by typing the own name. */
    | { kind: "deleteAccount"; title: string; name: string; action: string; run: (typed: string) => Promise<unknown> };

  type SaveFolder = (v: { name: string; icon: string; color: number }) => Promise<unknown>;
</script>

<script lang="ts">
  // Dialogs of the Social page (SocialDialogs.java): add a friend, create or edit a group or role, choose a friend,
  // confirm, delete the own account, folders, notes, the status text, reports and privacy rules. Enter confirms, Escape
  // cancels; the dialog stays open with the server's reason when an action fails. Tab stays inside, and the focus goes
  // back to where it was.
  import { onMount } from "svelte";
  import { PC_NAME_MAX } from "../../lib/devices";
  import { dateTime, t, te, tn } from "../../lib/i18n";
  import {
    COLORS,
    FOLDER_NAME_MAX,
    ICONS,
    mayGive,
    NOTE_MAX,
    presenceText,
    REPORT_REASONS,
    REPORT_TEXT_MAX,
    rgb,
    RIGHTS,
    ROLE_NAME_MAX,
    social,
    STATUS_TEXT_MAX,
    symbol,
    TAG_MAX,
    TAGS_MAX,
  } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import ToggleSwitch from "../ToggleSwitch.svelte";
  import VirtualList from "../VirtualList.svelte";
  import EmojiIcon from "./EmojiIcon.svelte";
  import EmojiPicker from "./EmojiPicker.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import SocialRow from "./SocialRow.svelte";
  import Symbol from "./Symbol.svelte";

  let { form, onclose }: { form: SocialForm; onclose: () => void } = $props();

  // svelte-ignore state_referenced_locally
  const start: { name: string; icon: string; color: number; description?: string; rights?: number } | null =
    form.kind === "group" || form.kind === "role" || form.kind === "folder" ? form.value : null;
  // svelte-ignore state_referenced_locally
  const friend = form.kind === "note" ? form.friend : null;
  /** What the file says about the friend; the fields come only once that is known. */
  let written = $state.raw<{ note: string; tags: string[] }>();
  let ready = $state(!friend);
  const me = social.me;
  // svelte-ignore state_referenced_locally
  const status = form.kind === "status" ? social.valid(social.state?.ownStatus) : null;
  // svelte-ignore state_referenced_locally
  let name = $state(start?.name ?? status?.text ?? (form.kind === "device" ? form.name : "") ?? "");
  let typed = $state("");
  let description = $state(start?.description ?? "");
  let icon = $state(start?.icon ?? "circle");
  let color = $state(start?.color ?? friend?.meta.color ?? COLORS[0]);
  let rights = $state(start?.rights ?? 0);
  /** How often and how long a link can be used: 0 = any number, days. */
  let uses = $state(0);
  let days = $state(7);
  /** The group behind the code that was typed. */
  let found = $state.raw<GroupPreview | null>(null);
  let chosen = $state.raw<Profile | null>(null);
  let tags = $state.raw<string[]>([]);
  let tag = $state("");
  let emojiName = $state(status?.emoji ?? "");
  let emojiOpen = $state(false);
  /** Minutes, "today", "stays" or "same" (the end from before). */
  let lasts = $state(status?.until ? "same" : "stays");
  let reason = $state("");
  // svelte-ignore state_referenced_locally
  const keys = form.kind === "exception" ? (social.state?.privacy?.settings.map((x) => x.key) ?? []) : [];
  let key = $state(keys[0] ?? "");
  let allow = $state(false);
  let search = $state("");
  let scroller = $state<HTMLDivElement>();
  let error = $state("");
  let busy = $state(false);
  let dialog: HTMLDivElement;
  let closed = false;
  const opener = document.activeElement;
  const limits = social.state?.limits;

  $effect.pre(() => {
    if (ready || !friend || !social.notesKnown) return;
    written = social.notes?.friends[friend.uuid] ?? { note: "", tags: [] };
    description = written.note;
    tags = written.tags;
    ready = true;
  });

  onMount(() => () => {
    closed = true;
    const now = document.activeElement;
    if (opener instanceof HTMLElement && opener.isConnected && (now === document.body || dialog?.contains(now))) opener.focus();
  });

  const title = $derived(form.kind === "friend" ? t("social.add_friend") : form.title);
  const action = $derived(form.kind === "join" && !found ? t("chat.link.look") : form.kind === "friend" ? t("social.add_friend.send") : form.kind === "pick" ? (form.action ?? t("common.add")) : form.action);

  /** The end of the own status text (ms), 0 = stays. */
  function until(): number {
    if (lasts === "same") return status?.until ?? 0;
    if (lasts === "stays") return 0;
    const now = new Date();
    if (lasts === "today") return new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1).getTime();
    return now.getTime() + Number(lasts) * 60_000;
  }

  function addTag() {
    const next = tag.trim();
    if (next && tags.length < TAGS_MAX && !tags.some((x) => x.toLowerCase() === next.toLowerCase())) tags = [...tags, next];
    tag = "";
  }

  function tagKey(e: KeyboardEvent) {
    if ((e.key === "Enter" && tag.trim()) || e.key === ",") {
      e.preventDefault();
      addTag();
    } else if (e.key === "Backspace" && !tag && tags.length) {
      tags = tags.slice(0, -1);
    }
  }

  async function saveNote(f: Friend) {
    if (!written) return;
    addTag();
    const old = written.tags;
    const same = tags.length === old.length && tags.every((x, i) => x === old[i]);
    const change = { note: description === written.note ? undefined : description, tags: same ? undefined : tags };
    if (change.note !== undefined || change.tags) await social.setNote(f.uuid, change, me);
    if (color !== f.meta.color) await social.sort(f.uuid, { color }, null, me);
  }

  async function clearStatus() {
    if (busy) return;
    busy = true;
    try {
      await social.act({ do: "statusText", text: "", emoji: "", until: 0 });
      if (!closed) onclose();
    } catch (ex) {
      error = te(ex);
    }
    busy = false;
  }

  async function removeRole(run: () => Promise<unknown>) {
    if (busy) return;
    busy = true;
    try {
      await run();
      if (!closed) onclose();
    } catch (ex) {
      error = te(ex);
    }
    busy = false;
  }

  /** What is missing, or the action to run; that gives `false` when the dialog goes on. */
  function submission(): string | (() => Promise<unknown>) {
    const n = name.trim();
    switch (form.kind) {
      case "friend":
        return () => social.act({ do: "addFriend", name: n }).then(() => social.say(t("social.request_sent", n)));
      case "group": {
        const save = form.save;
        return n ? () => save({ name: n, description, icon, color }) : t("social.group.name_required");
      }
      case "role": {
        const { save, own, owner, fallback } = form;
        if (!n && !fallback) return t("social.role.name_required");
        if (!mayGive(own, owner, rights)) return t("social.role.too_much");
        return () => save({ name: n === fallback ? "" : n, icon, color, rights });
      }
      case "link": {
        const save = form.save;
        return () => save(uses, Date.now() + days * 86_400_000);
      }
      case "join": {
        const joined = form.joined;
        const code = typed.trim();
        if (!code) return t("chat.link.missing");
        if (!found)
          return async () => {
            found = await social.previewGroup(code);
            return false;
          };
        if (found.member) return async () => joined(found!.id);
        return () => social.joinGroup(code).then(joined);
      }
      case "folder": {
        const save = form.save;
        return n ? () => save({ name: n, icon, color }) : t("social.folder.name_required");
      }
      case "pick": {
        const { pick, friends } = form;
        const f = friends.find((x) => x.uuid === chosen?.uuid);
        return f ? () => pick(f) : t("social.pick.required");
      }
      case "note": {
        const f = form.friend;
        return () => saveNote(f);
      }
      case "status":
        if (social.mutedUntil && (n || emojiName)) return social.muteText;
        return () => social.act({ do: "statusText", text: n, emoji: emojiName, until: n || emojiName ? until() : 0 });
      case "report": {
        const { uuid, name: who } = form.who;
        if (!reason) return t("social.report.reason_required");
        const messages = form.messages.map((m) => ({ mine: m.mine, at: m.at, text: m.text ?? "" }));
        return () => social.act({ do: "report", uuid, reason, text: description, messages }).then(() => social.say(t("social.report.sent", who)));
      }
      case "exception": {
        const uuid = chosen?.uuid;
        return uuid ? () => social.act({ do: "privacyException", uuid, key, allow }) : t("social.privacy.exception.required");
      }
      case "confirm": {
        const run = form.run;
        return async () => run();
      }
      case "device": {
        const { run, typed: field } = form;
        if (form.name !== null && !n) return t("devices.error.name");
        return field && !typed.trim() ? field.missing : () => run(n, typed);
      }
      case "removePc":
        return reason ? form.run : t("devices.remove.reason_required");
      case "deleteAccount": {
        const run = form.run;
        return n.toLowerCase() === form.name.toLowerCase() ? () => run(n) : t("social.account.delete.wrong_name");
      }
    }
  }

  async function submit(e: SubmitEvent) {
    e.preventDefault();
    if (busy || !ready) return;
    const s = submission();
    error = typeof s === "string" ? s : "";
    if (typeof s === "string") return;
    busy = true;
    try {
      if ((await s()) !== false && !closed) onclose();
    } catch (ex) {
      error = te(ex);
      if (closed) social.say(error);
    } finally {
      busy = false;
    }
  }

  function first(el: HTMLElement) {
    el.focus();
    if (el instanceof HTMLInputElement) el.select();
  }

  function pressed(e: KeyboardEvent) {
    if (e.key === "Escape") onclose();
    if (e.key !== "Tab") return;
    const all = [...dialog.querySelectorAll<HTMLElement>("button, input, select, textarea")].filter((el) => !el.matches(":disabled"));
    const now = document.activeElement;
    const edge = e.shiftKey ? all[0] : all[all.length - 1];
    if (now === edge || !dialog.contains(now)) {
      e.preventDefault();
      (e.shiftKey ? all[all.length - 1] : all[0])?.focus();
    }
  }
</script>

<svelte:window onkeydown={pressed} />

{#snippet colors(none: boolean)}
  <div class="colors">
    {#if none}
      <button
        type="button"
        class="color none"
        class:on={color === 0}
        title={t("social.color.none")}
        aria-label={t("social.color.none")}
        aria-pressed={color === 0}
        onclick={() => (color = 0)}><Icon kind="x" size={14} /></button>
    {/if}
    {#each COLORS as c (c)}
      <button
        type="button"
        class="color"
        class:on={c === color}
        style:--c={rgb(c)}
        aria-label={rgb(c)}
        aria-pressed={c === color}
        onclick={() => (color = c)}></button>
    {/each}
  </div>
{/snippet}

{#snippet people(all: Profile[])}
  {@const wanted = search.trim().toLowerCase()}
  {@const rows = all.filter((p) => p.name.toLowerCase().includes(wanted)).map((p) => ({ key: p.uuid, p }))}
  <input
    bind:value={search}
    maxlength="16"
    spellcheck="false"
    autocomplete="off"
    aria-label={t("social.search_player")}
    placeholder={t("social.search_player")} />
  <div class="friends" bind:this={scroller}>
    <VirtualList items={rows} height={() => 58} {scroller} label={t("social.friends")}>
      {#snippet row({ p }, i)}
        {@const f = social.friend(p.uuid)}
        <SocialRow
          title={p.name}
          subtitle={f ? presenceText(f.presence) : t("social.group.tab.members")}
          selected={chosen?.uuid === p.uuid}
          place={{ pos: i + 1, count: rows.length }}
          onclick={() => (chosen = p)}>
          {#snippet picture()}<PlayerFace uuid={p.uuid} name={p.name} size={40} />{/snippet}
        </SocialRow>
      {/snippet}
    </VirtualList>
  </div>
{/snippet}

{#snippet look()}
  <div class="caption">{t("social.field.icon_color")}</div>
  <div class="icons">
    {#each ICONS as key (key)}
      <button
        type="button"
        class="icon"
        class:on={key === icon}
        style:--c={rgb(color)}
        aria-label={key}
        aria-pressed={key === icon}
        onclick={() => (icon = key)}><Icon kind={symbol(key)} size={18} /></button>
    {/each}
  </div>
  {@render colors(false)}
{/snippet}

<div class="backdrop" role="presentation">
  <div class="dialog card" bind:this={dialog} role="dialog" aria-modal="true" aria-label={title}>
    <form onsubmit={submit}>
      <div class="title">{title}</div>
      {#if form.kind === "friend"}
        <label class="caption" for="social-name">{t("social.minecraft_name")}</label>
        <input id="social-name" use:first bind:value={name} maxlength="16" spellcheck="false" autocomplete="off" placeholder={t("social.minecraft_name.placeholder")} />
        <div class="hint">{t("social.add_friend.hint")}</div>
      {:else if form.kind === "group"}
        <label class="caption" for="social-name">{t("social.field.name")}</label>
        <input id="social-name" use:first bind:value={name} maxlength={Math.min(limits?.groupName ?? 32, 32)} autocomplete="off" placeholder={t("social.group.name.placeholder")} />
        <label class="caption" for="social-text">{t("social.field.description")}</label>
        <textarea id="social-text" bind:value={description} maxlength={Math.min(limits?.groupDescription ?? 300, 300)} rows="3"></textarea>
        {@render look()}
      {:else if form.kind === "role"}
        <label class="caption" for="social-name">{t("social.field.name")}</label>
        <input id="social-name" use:first bind:value={name} maxlength={ROLE_NAME_MAX} autocomplete="off" placeholder={t("social.role.name.placeholder")} />
        {@render look()}
        <div class="caption">{t("social.field.rights")}</div>
        {#each Object.entries(RIGHTS).filter(([, bit]) => form.owner || (form.own & bit) !== 0) as [key, bit] (key)}
          <div class="rights">
            <div class="hint">{t(`social.right.${key}`)}</div>
            <ToggleSwitch checked={(rights & bit) !== 0} title={t(`social.right.${key}`)} onchange={(on) => (rights = on ? rights | bit : rights & ~bit)} />
          </div>
        {/each}
      {:else if form.kind === "link"}
        <label class="caption" for="social-uses">{t("chat.link.uses")}</label>
        <select id="social-uses" use:first bind:value={uses}>
          <option value={0}>{t("chat.link.uses.any")}</option>
          {#each [1, 5, 10, 25, 50] as n (n)}<option value={n}>{n}</option>{/each}
        </select>
        <label class="caption" for="social-days">{t("chat.link.lasts")}</label>
        <select id="social-days" bind:value={days}>
          {#each [1, 7, 30] as n (n)}<option value={n}>{tn("chat.link.days", n)}</option>{/each}
        </select>
        <div class="hint">{t("chat.link.hint")}</div>
      {:else if form.kind === "join"}
        <label class="caption" for="social-typed">{t("chat.link.code")}</label>
        <input
          id="social-typed"
          use:first
          bind:value={typed}
          oninput={() => (found = null)}
          maxlength="80"
          spellcheck="false"
          autocomplete="off"
          autocapitalize="off"
          placeholder="lumi1…" />
        {#if found}
          <SocialRow title={found.name} subtitle={tn("social.members", found.members)}>
            {#snippet picture()}<Symbol icon={found!.icon} color={found!.color} size={40} />{/snippet}
          </SocialRow>
          {#if found.description}<div class="text">{found.description}</div>{/if}
          <div class="hint">{t(found.member ? "chat.link.member" : "chat.link.join.hint")}</div>
        {:else}
          <div class="hint">{t("chat.link.join.what")}</div>
        {/if}
      {:else if form.kind === "pick"}
        <div class="hint">{t("social.pick.friends_only")}</div>
        {#if form.friends.length === 0}
          <div class="hint">{t("social.pick.none")}</div>
        {:else}
          {@render people(form.friends)}
        {/if}
      {:else if form.kind === "folder"}
        <label class="caption" for="social-name">{t("social.field.name")}</label>
        <input
          id="social-name"
          use:first
          bind:value={name}
          maxlength={FOLDER_NAME_MAX}
          autocomplete="off"
          placeholder={t("social.folder.name.placeholder")} />
        <div class="hint">{t("social.folder.local")}</div>
        {@render look()}
      {:else if form.kind === "note" && !ready}
        <div class="hint" role="status">{social.notes?.unreadable ? t("social.notes.unreadable") : t("common.loading")}</div>
      {:else if form.kind === "note"}
        <label class="caption" for="social-text">{t("social.note")}</label>
        <textarea id="social-text" use:first bind:value={description} maxlength={NOTE_MAX} rows="5"></textarea>
        <label class="caption" for="social-tag">{t("social.tags")}</label>
        {#if tags.length > 0}
          <div class="tags">
            {#each tags as x (x)}
              <button
                type="button"
                class="tag"
                title={t("social.tag.remove", x)}
                aria-label={t("social.tag.remove", x)}
                onclick={() => (tags = tags.filter((y) => y !== x))}>
                {x} <Icon kind="x" size={11} />
              </button>
            {/each}
          </div>
        {/if}
        <input
          id="social-tag"
          bind:value={tag}
          onkeydown={tagKey}
          maxlength={TAG_MAX}
          disabled={tags.length >= TAGS_MAX}
          autocomplete="off"
          placeholder={tags.length >= TAGS_MAX ? t("social.tags.full", TAGS_MAX) : t("social.tags.placeholder")} />
        <div class="hint">{t("social.note.local")}</div>
        {#if social.can("friend.meta")}
          <div class="caption">{t("social.color")}</div>
          {@render colors(true)}
        {/if}
      {:else if form.kind === "status"}
        <label class="caption" for="social-name">{t("social.status_text.field")}</label>
        <div class="line">
          <button
            type="button"
            class="pick"
            title={t("social.emoji.choose")}
            aria-label={t("social.emoji.choose")}
            aria-expanded={emojiOpen}
            onclick={() => (emojiOpen = !emojiOpen)}>
            {#if emojiName}<EmojiIcon name={emojiName} size={22} />{:else}<Icon kind="plus" size={16} />{/if}
          </button>
          <input
            id="social-name"
            use:first
            bind:value={name}
            maxlength={STATUS_TEXT_MAX}
            autocomplete="off"
            placeholder={t("social.status_text.placeholder")} />
        </div>
        {#if emojiOpen}
          <EmojiPicker
            chosen={emojiName}
            onpick={(e) => {
              emojiName = e;
              emojiOpen = false;
            }} />
        {/if}
        {#if emojiName}
          <div><button type="button" class="borderless small" onclick={() => (emojiName = "")}>{t("social.emoji.remove")}</button></div>
        {/if}
        <label class="caption" for="social-lasts">{t("social.status_text.lasts")}</label>
        <select id="social-lasts" bind:value={lasts}>
          {#if status?.until}<option value="same">{t("social.account.sanction.until", dateTime(status.until))}</option>{/if}
          <option value="stays">{t("social.status_text.stays")}</option>
          <option value="30">{t("social.status_text.minutes", 30)}</option>
          <option value="60">{t("social.status_text.hour")}</option>
          <option value="240">{t("social.status_text.hours", 4)}</option>
          <option value="today">{t("social.status_text.today")}</option>
        </select>
        <div class="hint">{social.mutedUntil ? social.muteText : t("social.status_text.who")}</div>
      {:else if form.kind === "report"}
        <label class="caption" for="social-reason">{t("social.report.reason")}</label>
        <select id="social-reason" use:first bind:value={reason}>
          <option value="" disabled>{t("social.report.choose")}</option>
          {#each REPORT_REASONS as r (r)}<option value={r}>{t(`social.report.reason.${r}`)}</option>{/each}
        </select>
        <label class="caption" for="social-text">{t("social.report.text")}</label>
        <textarea id="social-text" bind:value={description} maxlength={REPORT_TEXT_MAX} rows="5"></textarea>
        {#if form.messages.length}
          <div class="caption">{t("chat.report.sees")}</div>
          <div class="said">
            {#each form.messages as m (m.id)}
              <div><b>{m.mine ? t("chat.you") : form.who.name}</b> <span class="when">{dateTime(m.at)}</span><br />{m.text}</div>
            {/each}
          </div>
        {/if}
        <div class="hint">{t("social.report.hint", form.who.name)}</div>
      {:else if form.kind === "exception"}
        {#if form.people.length === 0}
          <div class="hint">{t("social.privacy.exception.nobody")}</div>
        {:else}
          {@render people(form.people)}
          <label class="caption" for="social-key">{t("social.privacy.exception.what")}</label>
          <select id="social-key" bind:value={key}>
            {#each keys as k (k)}<option value={k}>{t(`social.privacy.${k}`)}</option>{/each}
          </select>
          <label class="caption" for="social-allow">{t("social.privacy.exception.rule")}</label>
          <select id="social-allow" bind:value={allow}>
            <option value={false}>{t("social.privacy.exception.never")}</option>
            <option value={true}>{t("social.privacy.exception.always")}</option>
          </select>
        {/if}
      {:else if form.kind === "deleteAccount"}
        <div class="text">{t("social.account.delete.what")}</div>
        <ul class="text">
          <li>{t("social.account.delete.friends")}</li>
          <li>{t("social.account.delete.messages")}</li>
          <li>{t("social.account.delete.groups")}</li>
          <li>{t("social.account.delete.notes")}</li>
        </ul>
        <div class="text">{t("social.account.delete.when")}</div>
        <div class="hint">{t("social.account.delete.stays")}</div>
        <label class="caption" for="social-name">{t("social.account.delete.type_name", form.name)}</label>
        <input id="social-name" use:first bind:value={name} maxlength="16" spellcheck="false" autocomplete="off" />
      {:else if form.kind === "device"}
        <div class="text">{form.text}</div>
        {#if form.warning}<div class="text warned">{form.warning}</div>{/if}
        {#if form.name !== null}
          <label class="caption" for="social-name">{t("devices.name")}</label>
          <input id="social-name" use:first bind:value={name} maxlength={PC_NAME_MAX} spellcheck="false" autocomplete="off" />
          <div class="hint">{t("devices.name.hint")}</div>
        {/if}
        {#if form.typed}
          <label class="caption" for="social-typed">{form.typed.label}</label>
          {#if form.name === null}
            <input
              id="social-typed"
              use:first
              bind:value={typed}
              maxlength={form.typed.max}
              spellcheck="false"
              autocomplete="off"
              autocapitalize="off" />
          {:else}
            <input id="social-typed" bind:value={typed} maxlength={form.typed.max} spellcheck="false" autocomplete="off" autocapitalize="off" />
          {/if}
        {/if}
      {:else if form.kind === "removePc"}
        <label class="caption" for="social-reason">{t("devices.remove.reason")}</label>
        <select id="social-reason" use:first bind:value={reason}>
          <option value="" disabled>{t("social.report.choose")}</option>
          <option value="old">{t("devices.remove.old")}</option>
          <option value="stolen">{t("devices.remove.stolen")}</option>
        </select>
        <div class="text">{form.own ? t("devices.remove.own") : t("devices.remove.text")}</div>
        {#if form.recover}
          {@const recover = form.recover}
          <div class="text warned">{t("devices.last_key")}</div>
          <button type="button" class="offer" onclick={() => (onclose(), recover())}>{t("devices.recovery.create")}</button>
        {:else if form.own && form.manages}
          <div class="text">{t("devices.remove.own_manages")}</div>
        {/if}
        {#if !form.own && !form.manages}<div class="text">{t("devices.remove.blocks")}</div>{/if}
        {#if reason === "stolen"}
          <div class="text warned">{t("devices.remove.stolen.session")}</div>
          <div class="text">{t("devices.remove.stolen.identity")}</div>
        {:else if reason === "old" && !form.own}
          <div class="text warned">{t("devices.remove.old.text")}</div>
        {/if}
      {:else}
        <div class="text">{form.text}</div>
      {/if}
      <div class="error" role="alert">{error}</div>
      <div class="buttons">
        {#if form.kind === "status" && status}
          <button type="button" class="left" disabled={busy} onclick={clearStatus}>{t("social.status_text.clear")}</button>
        {/if}
        {#if form.kind === "role" && form.remove}
          {@const remove = form.remove}
          <button type="button" class="left fail" disabled={busy} onclick={() => removeRole(remove)}>{t("social.role.delete")}</button>
        {/if}
        <button type="button" onclick={onclose}>{t("common.cancel")}</button>
        {#if form.kind === "confirm"}
          <button type="submit" class="primary" use:first disabled={busy}>{action}</button>
        {:else if form.kind === "deleteAccount" || form.kind === "removePc" || (form.kind === "device" && form.danger)}
          <button type="submit" class="danger fail" disabled={busy}>{action}</button>
        {:else}
          <button type="submit" class="primary" disabled={busy || !ready}>{action}</button>
        {/if}
      </div>
    </form>
  </div>
</div>

<style>
  /* exactly what leaves this computer */
  .said {
    max-height: 180px;
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding: 10px 12px;
    overflow-y: auto;
    font-size: 13px;
    line-height: 1.4;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 7px;
  }
  .when {
    font-size: 11.5px;
    color: var(--muted);
  }
  .backdrop {
    position: fixed;
    inset: 0;
    z-index: 50;
    display: grid;
    place-items: center;
    background: rgba(0, 0, 0, 0.45);
  }
  .dialog {
    width: min(480px, calc(100vw - 80px));
    padding: 20px 22px 18px;
    box-shadow: 0 18px 50px rgba(0, 0, 0, 0.5);
  }
  form {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .title {
    margin-bottom: 6px;
    font-family: var(--display);
    font-size: 19px;
    font-weight: 700;
  }
  :global(:root.pixel) .title {
    font-size: 16px;
    font-weight: 400;
  }
  .caption {
    margin-top: 8px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  input {
    height: 36px;
    font-size: 14px;
  }
  textarea {
    resize: none;
    font-size: 14px;
  }
  .hint {
    font-size: 12.5px;
    line-height: 1.45;
  }
  .text {
    font-size: 13.5px;
    line-height: 1.45;
    overflow-wrap: anywhere;
  }
  ul {
    margin: 0;
    padding-left: 20px;
  }
  .fail {
    color: var(--fail);
  }
  .offer {
    justify-self: start;
    margin-bottom: 10px;
  }
  .warned {
    color: var(--warn);
  }
  .icons {
    display: grid;
    grid-template-columns: repeat(12, 1fr);
    gap: 6px;
  }
  .icon {
    height: 34px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
    border-color: transparent;
  }
  .icon.on {
    color: color-mix(in srgb, var(--c) 75%, #fff);
    border-color: var(--c);
    background: color-mix(in srgb, var(--c) 27%, transparent);
  }
  .colors {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 4px;
  }
  .color {
    width: 28px;
    height: 28px;
    min-height: 0;
    padding: 0;
    border: 2px solid transparent;
    border-radius: 50%;
    clip-path: none !important;
    background: var(--c) content-box !important;
    padding: 2px;
  }
  .color.on {
    border-color: var(--text);
  }
  .color.none {
    display: grid;
    place-items: center;
    color: var(--muted);
    background: var(--surface-2) !important;
  }
  select {
    height: 36px;
    font-size: 14px;
  }
  .tags {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
  .tag {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    min-height: 0;
    max-width: 100%;
    padding: 4px 9px;
    font-size: 12.5px;
    overflow-wrap: anywhere;
  }
  .line {
    display: flex;
    gap: 8px;
  }
  .line input {
    flex: 1;
    min-width: 0;
  }
  .pick {
    flex: none;
    width: 40px;
    height: 36px;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .small {
    min-height: 0;
    padding: 4px 8px;
    font-size: 12.5px;
  }
  .left {
    margin-right: auto;
  }
  .rights {
    display: flex;
    align-items: flex-start;
    gap: 12px;
  }
  .rights .hint {
    flex: 1;
  }
  .friends {
    height: min(290px, 40vh);
    overflow-y: auto;
  }
  .error {
    min-height: 18px;
    font-size: 12.5px;
  }
  .buttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
  }
</style>
