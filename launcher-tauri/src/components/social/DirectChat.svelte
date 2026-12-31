<script lang="ts" module>
  import type { Line } from "../../lib/social.svelte";

  export type DirectMode = "chat" | "search" | "pins" | "report";

  type Item = { key: string; day: string | null; m: Line; tail: boolean; header: boolean };
</script>

<script lang="ts">
  // The encrypted chat with a friend or in a group (DirectChat.java): its messages come from the database on this computer.
  // Answers, reactions, editing, deleting, forwarding, pins, mentions, invitations, the search and choosing messages for a
  // report, files, link cards and emotes. Text is only ever put in as text, never as HTML.
  import { onDestroy, onMount, tick, untrack } from "svelte";
  import { addressIn, chatFiles, FILES_MAX, hostOf, type Chosen, type LinkCard } from "../../lib/chatFiles.svelte";
  import { emoji, emojiParts } from "../../lib/emoji.svelte";
  import { dateTime, t, te, tn } from "../../lib/i18n";
  import { formatBytes } from "../../lib/settings";
  import {
    clock,
    dayLabel,
    DIRECT_MAX,
    mentionParts,
    profileParts,
    mentionsIn,
    nameColor,
    REACTIONS,
    REPORT_MESSAGES_MAX,
    rgb,
    RIGHTS,
    roleName,
    social,
    symbol,
    type Profile,
  } from "../../lib/social.svelte";
  import type { MenuEntry } from "../ContextMenu.svelte";
  import Icon from "../Icon.svelte";
  import ChatFiles from "./ChatFiles.svelte";
  import EmojiIcon from "./EmojiIcon.svelte";
  import EmojiPicker from "./EmojiPicker.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";

  let {
    uuid,
    onmenu,
    onform,
    onreport,
    onselect,
  }: {
    /** The friend or the group. */
    uuid: string;
    onmenu: (e: MouseEvent, entries: MenuEntry[]) => void;
    onform: (f: SocialForm) => void;
    /** `who`: whose messages they are; others in between are own ones. */
    onreport: (who: string, messages: Line[]) => void;
    onselect: (conv: string) => void;
  } = $props();

  /** The search waits until the player stops typing. */
  const SEARCH_MS = 200;
  /** Messages of one player closer together than this share one header. */
  const RUN_MS = 5 * 60_000;
  /** So many names are offered after an @. */
  const NAMES_MAX = 6;

  let view: HTMLDivElement;
  let content: HTMLDivElement;
  let input = $state<HTMLInputElement>();
  let searchInput = $state<HTMLInputElement>();
  let mode = $state<DirectMode>("chat");
  let answered = $state.raw<Line | null>(null);
  let edited = $state.raw<Line | null>(null);
  let chosen = $state.raw<ReadonlyMap<string, Line>>(new Map());
  /** The message whose reactions are open. */
  let reacting = $state<string | null>(null);
  let marked = $state<string | null>(null);
  let wanted = $state("");
  let found = $state.raw<Line[]>([]);
  let foundAll = $state(true);
  let sending = $state(false);
  /** The invitation that is being answered. */
  let answering = $state("");
  /** What stands behind the @ before the cursor, null without one. */
  let mention = $state<string | null>(null);
  let offered = $state(0);
  let picking = $state(false);
  /** Files are being read. */
  let reading = $state(0);
  /** Files are on their way to the server. */
  let uploading = $state(false);
  let card = $state.raw<LinkCard | null>(null);
  let looking = $state(false);
  let atBottom = true;
  let last = { n: 0, height: 0 };
  let searchTimer: ReturnType<typeof setTimeout> | undefined;
  let markTimer: ReturnType<typeof setTimeout> | undefined;

  const group = $derived(social.groupOf(uuid));
  const circle = $derived(social.state?.circles[uuid]);
  const conv = $derived(group || circle ? `g:${uuid}` : social.dm(uuid));
  const name = $derived(group ? social.groupName(group) : social.nameOf(uuid));
  const chat = $derived(social.direct?.uuid === uuid ? social.direct : null);
  const info = $derived(social.directOf(uuid));
  const draft = $derived(social.drafts[conv] ?? "");
  const files = $derived<Chosen[]>(social.attached[conv] ?? []);
  const attachable = $derived(!!chat && !edited && !uploading && !group?.gone && !social.mutedUntil && social.online && social.can("files"));
  /** The address in the text that could get a card. */
  const address = $derived(edited || uploading ? null : addressIn(draft));
  const plainNew = $derived(social.plainUnread(conv));
  /** Everything a friend can do in a direct chat; in a group it depends on the role. */
  const may = $derived((right: number) => !group || ((group.rights ?? 0) & right) !== 0);
  /** Who can be mentioned. */
  const people = $derived<Profile[]>(circle ? circle.members.filter((m) => m.uuid !== social.me) : []);
  const names = $derived.by(() => {
    if (mention === null) return [];
    const wanted = mention.toLowerCase();
    return people.filter((p) => p.name.toLowerCase().startsWith(wanted)).slice(0, NAMES_MAX);
  });
  /** Role of a member, for the line above their messages; nothing for plain members. */
  const roles = $derived.by(() => {
    const r = chat?.roster;
    return new Map((r?.players ?? []).filter((p) => p.role !== 3).map((p) => [p.uuid, r!.roles.find((x) => x.id === p.role)]));
  });

  /** Why nothing goes out right now, with what helps. */
  const notice = $derived.by((): { text: string; action?: string; run?: () => void } | null => {
    const devices = { action: t("devices.title"), run: () => social.open("devices") };
    if (!chat) return null;
    if (group?.gone) return { text: t("chat.group.gone") };
    if (!social.online) return { text: t("chat.waits") };
    if (!social.can(group ? "e2ee.groups" : "e2ee.chat")) return { text: t("chat.old_server") };
    if (group?.who.length && info?.problem) {
      const who = group.who.map((x) => social.nameOf(x)).join(", ");
      const show = {
        action: t("social.info.show"),
        run: () => {
          social.infoTab = "members";
          social.infoWanted = true;
        },
      };
      if (info.problem === "changed") return { text: t("chat.group.changed", who), ...show };
      if (info.problem === "no_identity") return { text: t("chat.group.no_identity", who), ...show };
    }
    switch (info?.problem) {
      case "outside":
        return { text: t("chat.group.outside") };
      case "no_device":
        return { text: t("chat.problem.no_device", name) };
      case "no_identity":
        return { text: t("chat.problem.no_identity", name) };
      case "changed":
        return { text: t("chat.problem.changed", name), action: t("social.info.show"), run: () => (social.infoWanted = true) };
      case "own":
        return { text: t("chat.problem.own"), ...devices };
    }
    if (group && !group.name) return { text: t("chat.group.outside") };
    return info?.held ? { text: t("chat.held", info.held) } : null;
  });

  const shown = $derived(mode === "search" ? found : mode === "pins" ? (chat?.pins ?? []) : (chat?.messages ?? []));

  const items = $derived.by(() => {
    const out: Item[] = [];
    const many = !!group || mode === "search";
    let day = "";
    shown.forEach((m, i) => {
      const d = new Date(m.at).toDateString();
      const [before, next] = [shown[i - 1], shown[i + 1]];
      const starts = !before || d !== day || before.kind === "event" || before.sender !== m.sender || before.mine !== m.mine;
      const header = many && !m.mine && m.kind !== "event" && (starts || m.at - before.at > RUN_MS);
      // the last own message of a run carries the tail, and the first one of somebody else
      const tail = m.mine ? !next?.mine || next.kind === "event" : starts || header;
      out.push({ key: m.id, day: d === day ? null : dayLabel(m.at), m, tail, header });
      day = d;
    });
    return out;
  });

  onMount(() => {
    const ro = new ResizeObserver(() => {
      if (atBottom && mode === "chat") toBottom();
      last.height = view.scrollHeight;
    });
    ro.observe(view);
    ro.observe(content);
    emoji.load();
    input?.focus();
    return () => ro.disconnect();
  });

  // dropped files belong to the chat while it can take some
  $effect(() => {
    social.dropped = attachable && mode === "chat" ? (paths) => attach(paths.length, () => chatFiles.add(social.me, paths)) : null;
  });

  // the card belongs to the address in the text
  $effect(() => {
    if (card && address === null) card = null;
  });

  onDestroy(() => {
    social.dropped = null;
    clearTimeout(searchTimer);
    clearTimeout(markTimer);
  });

  function toBottom() {
    view.scrollTop = view.scrollHeight;
  }

  // older messages above keep the place; new ones are followed only by who was at the newest message
  $effect(() => {
    const first = items[0]?.m.n ?? 0;
    if (mode !== "chat" || !view) return;
    tick().then(() => {
      if (!view || mode !== "chat") return;
      if (atBottom) toBottom();
      else if (last.n > 0 && first > 0 && first < last.n) view.scrollTop += view.scrollHeight - last.height;
      last = { n: first, height: view.scrollHeight };
    });
  });

  // what is answered, edited or chosen can be deleted meanwhile
  $effect(() => {
    const now = new Map((chat?.messages ?? []).map((m) => [m.id, m]));
    untrack(() => {
      const gone = (m: Line | null) => !!m && now.has(m.id) && now.get(m.id)!.kind !== "text";
      if (gone(answered)) answered = null;
      if (gone(edited)) stopEditing();
      if ([...chosen.values()].some(gone)) chosen = new Map([...chosen].filter(([, m]) => !gone(m)));
    });
  });

  function scrolled() {
    if (mode !== "chat" || !view) return;
    atBottom = view.scrollTop + view.clientHeight >= view.scrollHeight - 30;
    if (view.scrollTop < 60) social.older();
  }

  export function focus() {
    input?.focus();
  }

  export async function open(next: DirectMode) {
    mode = next;
    reacting = null;
    chosen = new Map();
    atBottom = next === "chat";
    last = { n: 0, height: 0 };
    if (next === "search") {
      wanted = "";
      found = [];
      foundAll = true;
    }
    await tick();
    if (next !== "chat") view.scrollTop = 0;
    (next === "search" ? searchInput : input)?.focus();
  }

  // ---- search

  function searched() {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => search(0), SEARCH_MS);
  }

  async function search(before: number) {
    const text = wanted.trim();
    if (!text) {
      found = [];
      foundAll = true;
      return;
    }
    try {
      const more = await social.searchDirect(uuid, text, before);
      if (text !== wanted.trim() || mode !== "search") return;
      found = before ? [...found, ...more] : more;
      foundAll = more.length < 50;
    } catch (e) {
      social.say(te(e));
    }
  }

  /** Shows a message in the chat; loads older ones until it is there. */
  async function jump(id: string, n?: number) {
    if (mode !== "chat") await open("chat");
    atBottom = false;
    const there = () => social.direct?.messages.some((m) => m.id === id) ?? false;
    while (!there()) {
      const first = social.direct?.messages[0]?.n;
      if (social.partner !== uuid || !first || social.direct!.complete || (n !== undefined && first <= n)) break;
      const before = social.direct;
      social.older();
      for (let i = 0; i < 100 && social.direct === before; i++) await new Promise((r) => setTimeout(r, 20));
      if (social.direct === before) break;
    }
    await tick();
    const target = there() ? content?.querySelector(`[data-id="${CSS.escape(id)}"]`) : null;
    if (!target) return social.say(t("chat.gone"));
    target.scrollIntoView({ block: "center" });
    marked = id;
    clearTimeout(markTimer);
    markTimer = setTimeout(() => (marked = null), 1600);
  }

  // ---- writing

  function setDraft(text: string) {
    social.drafts[conv] = text;
  }

  function typed(text: string) {
    setDraft(text);
    if (text && !edited) social.typed(uuid);
    const at = input?.selectionStart ?? text.length;
    mention = group && !edited ? (/(?:^|[^A-Za-z0-9_])@([A-Za-z0-9_]{0,16})$/.exec(text.slice(0, at))?.[1] ?? null) : null;
    offered = 0;
  }

  /** Puts the whole name in the place of what was typed after the @. */
  async function complete(p: Profile) {
    const at = input?.selectionStart ?? draft.length;
    const start = at - (mention?.length ?? 0);
    const text = `${draft.slice(0, start)}${p.name} ${draft.slice(at).trimStart()}`;
    mention = null;
    if (text.length > DIRECT_MAX) return;
    setDraft(text);
    await tick();
    const end = start + p.name.length + 1;
    input?.focus();
    input?.setSelectionRange(end, end);
  }

  function mentionKey(e: KeyboardEvent) {
    if (names.length === 0) return;
    if (e.key === "ArrowDown" || e.key === "ArrowUp") offered = (offered + (e.key === "ArrowDown" ? 1 : names.length - 1)) % names.length;
    else if (e.key === "Enter" || e.key === "Tab") complete(names[offered]);
    else if (e.key === "Escape") mention = null;
    else return;
    e.preventDefault();
    e.stopPropagation();
  }

  function stopEditing() {
    edited = null;
    setDraft("");
  }

  // ---- files, link cards and emotes

  /** `from`: where the files come from; `n`: how many there will be, if that is known. */
  async function attach(n: number, from: () => Promise<Chosen[]>) {
    if (!attachable) return;
    if (files.length + n > FILES_MAX) return social.say(t("chat.file.too_many", FILES_MAX));
    const me = social.me;
    const at = conv;
    reading++;
    try {
      const got = await from();
      if (me !== social.me) return;
      const all = [...(social.attached[at] ?? []), ...got];
      const over = all.slice(FILES_MAX);
      if (over.length) {
        chatFiles.leave(me, over.map((f) => f.token));
        social.say(t("chat.file.too_many", FILES_MAX));
      }
      social.attached[at] = all.slice(0, FILES_MAX);
    } catch (e) {
      social.say(te(e));
    } finally {
      reading--;
    }
    input?.focus();
  }

  function detach(f: Chosen) {
    chatFiles.leave(social.me, [f.token]);
    social.attached[conv] = files.filter((x) => x.token !== f.token);
  }

  function pasted(e: ClipboardEvent) {
    const pictures = [...(e.clipboardData?.files ?? [])].filter((f) => f.type.startsWith("image/"));
    if (pictures.length === 0 || !attachable) return;
    e.preventDefault();
    for (const p of pictures.slice(0, FILES_MAX)) attach(1, () => chatFiles.paste(social.me, p));
  }

  async function look() {
    const url = address;
    if (!url || looking) return;
    looking = true;
    try {
      const found = await chatFiles.look(social.me, url);
      if (address === url) card = found;
    } catch (e) {
      social.say(te(e));
    }
    looking = false;
  }

  const openLink = (url: string) =>
    onform({
      kind: "confirm",
      title: t("chat.link.open"),
      text: t("chat.link.open.confirm", url),
      action: t("chat.link.open.button"),
      run: () => void chatFiles.openLink(url).catch((e) => social.say(te(e))),
    });

  async function pick(name: string) {
    const at = input?.selectionStart ?? draft.length;
    const end = input?.selectionEnd ?? at;
    const gap = /[^\s]$/.test(draft.slice(0, at)) ? " " : "";
    const put = `${gap}:${name}: `;
    const text = draft.slice(0, at) + put + draft.slice(end);
    if (text.length > DIRECT_MAX) return;
    setDraft(text);
    await tick();
    input?.setSelectionRange(at + put.length, at + put.length);
  }

  async function send(e: SubmitEvent) {
    e.preventDefault();
    const text = draft.trim();
    const tokens = edited ? [] : files.map((f) => f.token);
    if ((!text && tokens.length === 0) || sending || reading || !chat) return;
    if (social.mutedUntil) return social.say(social.muteText);
    if (!group && !circle && !social.friend(uuid)) return social.say(t("social.friends_only"));
    const target = edited;
    const quote = answered?.id ?? null;
    const mentions = mentionsIn(text, people);
    const link = card;
    const at = conv; // files take their time, and another chat can be open by then
    sending = true;
    uploading = tokens.length > 0;
    picking = false;
    atBottom = true;
    const done = await (target
      ? social.write(uuid, { do: "edit", id: target.id, text })
      : tokens.length
        ? social.sendFiles(uuid, { tokens, text, quote, mentions, link })
        : social.write(uuid, { do: "say", text, quote, mentions, link }));
    sending = false;
    uploading = false;
    if (!done) return; // the text and the files stay
    if (social.drafts[at]?.trim() === text) social.drafts[at] = "";
    if (tokens.length) social.attached[at] = (social.attached[at] ?? []).filter((f) => !tokens.includes(f.token));
    answered = null;
    edited = null;
    card = null;
  }

  function key(e: KeyboardEvent) {
    if (e.key !== "Escape") return;
    if (picking) picking = false;
    else if (reacting) reacting = null;
    else if (edited) stopEditing();
    else if (answered) answered = null;
    else if (mode !== "chat") open("chat");
    else return;
    e.stopPropagation();
  }

  const reacted = (m: Line, code: number) => m.reactions.some((r) => r.code === code && r.by.includes(social.me));

  function react(m: Line, code: number) {
    reacting = null;
    social.write(uuid, { do: "react", id: m.id, code: reacted(m, code) ? 0 : code });
  }

  const author = (m: { mine: boolean; sender: string | null }) => (m.mine ? t("chat.you") : m.sender ? social.nameOf(m.sender) : name);

  async function answer(id: string, accept: boolean) {
    answering = id;
    try {
      await social.act({ do: accept ? "acceptInvite" : "declineInvite", id });
    } catch (e) {
      social.say(te(e));
    }
    answering = "";
  }

  function eventText(e: Line["events"][number], m: Line): string {
    const who = e.who.map((x) => social.nameOf(x)).join(", ");
    if (e.what !== "renamed" && e.what !== "created") return t(`chat.event.${e.what}`, who);
    return m.mine ? t(`chat.event.${e.what}.me`, e.text ?? "") : t(`chat.event.${e.what}`, author(m), e.text ?? "");
  }

  function forward(m: Line) {
    onform({
      kind: "pick",
      title: t("chat.forward.to"),
      action: t("chat.forward"),
      friends: social.state?.friends ?? [],
      pick: async (f) => {
        if (await social.write(f.uuid, { do: "forward", from: m.uuid, id: m.id })) {
          social.say(t("chat.forward.done", f.name));
        }
      },
    });
  }

  function confirm(title: string, text: string, run: () => void) {
    onform({ kind: "confirm", title, text, action: title, run });
  }

  /** Only what has arrived can be answered or changed. */
  function entries(m: Line): MenuEntry[] {
    const text = m.kind === "text";
    const arrived = text && m.state === "sent" && !group?.gone;
    const out: MenuEntry[] = [];
    if (text && m.state === "failed") {
      out.push({ icon: "refresh", text: t("chat.retry_now"), action: () => void social.write(uuid, { do: "retry", id: m.id }) });
    }
    if (arrived) {
      out.push({
        icon: "chat",
        text: t("chat.reply"),
        action: () => {
          if (edited) stopEditing();
          answered = m;
          input?.focus();
        },
      });
      if (m.mine) {
        out.push({
          icon: "edit",
          text: t("chat.edit"),
          disabled: !!social.mutedUntil,
          action: () => {
            answered = null;
            edited = m;
            setDraft(m.text ?? "");
            input?.focus();
          },
        });
      }
      if (may(RIGHTS.pin)) {
        out.push({ text: t(m.pinned ? "chat.unpin" : "chat.pin"), action: () => void social.write(uuid, { do: "pin", id: m.id, on: !m.pinned }) });
      }
    }
    if (text) out.push({ icon: "send", text: t("chat.forward"), action: () => forward(m) });
    if (text && !m.mine && m.provable && social.can("report")) {
      out.push({
        icon: "r_flag",
        text: t("chat.report"),
        action: async () => {
          await open("report");
          chosen = new Map([[m.id, m]]);
        },
      });
    }
    if (out.length) out.push("separator");
    if (arrived && (m.mine || (group && may(RIGHTS.delete)))) {
      const title = t(group ? "chat.delete.all" : "chat.delete");
      out.push({
        icon: "trash",
        text: title,
        danger: true,
        action: () => confirm(title, group ? t("chat.delete.all.confirm") : t("chat.delete.confirm", name), () => void social.write(uuid, { do: "delete", id: m.id })),
      });
    }
    out.push({
      icon: "x",
      text: t("chat.forget"),
      danger: true,
      action: () => confirm(t("chat.forget"), t("chat.forget.confirm"), () => void social.write(uuid, { do: "forget", id: m.id })),
    });
    return out;
  }

  /** Whose messages are chosen: a report is about one player. */
  const accused = $derived([...chosen.values()].find((m) => !m.mine)?.sender ?? null);
  const reportable = (m: Line) => m.kind === "text" && m.state === "sent" && m.provable && (m.mine || !accused || m.sender === accused);

  function choose(m: Line) {
    const next = new Map(chosen);
    if (!next.delete(m.id)) {
      if (next.size >= REPORT_MESSAGES_MAX) return social.say(t("chat.report.full", REPORT_MESSAGES_MAX));
      next.set(m.id, m);
    }
    chosen = next;
  }

  function report() {
    onreport(accused ?? uuid, [...chosen.values()].sort((a, b) => a.n - b.n));
    open("chat");
  }

  /** A message in one line, also one that is only files. */
  const brief = (m: { text: string | null; files: number }) => m.text || (m.files ? tn("chat.file.count", m.files) : "");

  /** What stands in the bubble instead of a text. */
  const instead = (m: Line) => t(m.kind === "deleted" ? "chat.deleted" : m.kind === "newer" ? "chat.newer" : "chat.unreadable");
</script>

{#snippet words(text: string, active: boolean)}
  {#each profileParts(text) as part, i (i)}{#if part.player && active}<button class="profile" title={part.text} onclick={() => (social.viewed = part.player)}
        >{t("social.profile.link.open")}</button
      >{:else}{@render emotes(part.text)}{/if}{/each}
{/snippet}

{#snippet emotes(text: string)}
  {#if text.includes(":")}
    {#each emojiParts(text) as part, i (i)}{#if part.name && emoji.index(part.name) !== undefined}<EmojiIcon name={part.name} size={20} />{:else}{part.text}{/if}{/each}
  {:else}{text}{/if}
{/snippet}

{#snippet written(m: Line, active: boolean)}
  {#if m.mentions.length && m.text}
    {#each mentionParts(m.text, m.mentions.map((x) => social.nameOf(x))) as part, i (i)}{#if part.name}<b class="mention">{part.text}</b
        >{:else}{@render words(part.text, active)}{/if}{/each}
  {:else if m.text?.includes("lumora:player/") && social.can("profile")}{@render words(m.text, active)}{:else}{@render emotes(m.text ?? "")}{/if}
{/snippet}

{#snippet bubble(m: Line, active: boolean)}
  {#if m.forwarded && m.kind === "text"}<div class="hint">{t("chat.forwarded")}</div>{/if}
  {#if m.quote}
    {@const q = m.quote}
    {@const who = author(q)}
    {#if active && q.text !== null}
      <button class="quote" onclick={() => jump(q.id)}><b>{who}</b><span>{brief(q)}</span></button>
    {:else}
      <div class="quote"><b>{who}</b><span>{q.text === null ? t("chat.quote.gone") : brief(q)}</span></div>
    {/if}
  {/if}
  {#if m.files.length || m.link}<ChatFiles {m} {active} onlink={openLink} />{/if}
  <span class="text"
    >{#if m.kind === "text"}{@render written(m, active)}{:else if m.kind === "invite"}{m.mine
        ? t("chat.invite.sent", m.text ?? "")
        : t("chat.invite", author(m), m.text ?? "")}{:else}{instead(m)}{/if}</span
  ><span class="meta"
    >{#if m.pinned}<span title={t("chat.pinned")}><Icon kind="r_star" size={11} /></span>{/if}{#if m.edited && m.kind === "text"}{t("chat.edited")} ·{" "}{/if}{mode === "chat" || mode === "report" ? clock(m.at) : dateTime(m.at)}{#if m.mine && m.state === "waiting"}<Icon
        kind="clock"
        size={12} />{:else if m.mine && m.state === "failed"}<b>!</b>{:else if m.mine}<svg
        class="ticks"
        class:read={m.read}
        width="16"
        height="10"
        viewBox="0 0 16 10"
        aria-hidden="true"><path d="M1 5L4 8L10 1" />{#if m.read}<path d="M6 5L9 8L15 1" />{/if}</svg
      >{/if}</span>
{/snippet}

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="direct" onkeydown={key}>
  {#if mode === "search"}
    <div class="bar">
      <Icon kind="search" size={16} color="var(--muted)" />
      <input
        class="grow"
        bind:this={searchInput}
        bind:value={wanted}
        oninput={searched}
        maxlength="100"
        autocomplete="off"
        spellcheck="false"
        aria-label={t("chat.search")}
        placeholder={t("chat.search.hint")} />
      <button onclick={() => open("chat")}>{t("chat.back")}</button>
    </div>
  {:else if mode === "pins"}
    <div class="bar">
      <b class="grow">{t("chat.pins")}</b>
      <button onclick={() => open("chat")}>{t("chat.back")}</button>
    </div>
  {:else if mode === "report"}
    <div class="bar">
      <b class="grow" role="status">{t("chat.report.chosen", chosen.size)}{#if group && accused}{" · "}{social.nameOf(accused)}{/if}</b>
      <button onclick={() => open("chat")}>{t("common.cancel")}</button>
      <button class="primary" disabled={chosen.size === 0 || (!!group && !accused)} onclick={report}>{t("chat.report.next")}</button>
    </div>
  {:else if plainNew > 0}
    <div class="bar">
      <span class="grow" role="status">{t("chat.plain.new", plainNew)}</span>
      <button onclick={() => social.showPlain(true)}>{t("chat.plain.show")}</button>
    </div>
  {/if}

  <div class="chat-view" bind:this={view} onscroll={scrolled}>
    <div class="content" bind:this={content}>
      {#if items.length === 0}
        <div class="empty">
          {#if social.directError}
            {social.state?.devices.available === false ? t("devices.unavailable") : t("chat.keys_needed")}
            <div class="help"><button onclick={() => social.open("devices")}>{t("devices.title")}</button></div>
          {:else if !chat}
            {t("chat.loading")}
          {:else if mode === "search"}
            {wanted.trim() ? t("chat.search.none") : t("chat.search.where")}
          {:else if mode === "pins"}
            {t("chat.pins.none")}
          {:else}
            {t(group ? "chat.group.empty" : "chat.empty.encrypted")}
          {/if}
        </div>
      {/if}
      {#each items as { key: id, day, m, tail, header } (id)}
        {#if day}<div class="day"><span>{day}</span></div>{/if}
        {#if m.kind === "event"}
          <div class="event" data-id={id}>
            {#each m.events as e, i (i)}<div>{eventText(e, m)}</div>{/each}
          </div>
        {:else}
          <div
            class="message"
            class:many={!!group}
            class:header
            class:called={m.mentioned && !m.mine}
            class:own={m.mine}
            class:failed={m.state === "failed"}
            class:marked={marked === id}
            class:chosen={chosen.has(id)}
            data-id={id}>
            {#if header && m.sender && group}
              {@const role = roles.get(m.sender)}
              <span class="who"><PlayerFace uuid={m.sender} name={social.nameOf(m.sender)} size={36} /></span>
              <div class="name" style:color={nameColor(m.sender)}>
                {social.nameOf(m.sender)}
                {#if role}<span class="role" style:color={rgb(role.color)}><Icon kind={symbol(role.icon)} size={14} /> {roleName(role)}</span>{/if}
              </div>
            {/if}
            <div class="line">
              {#if tail}
                <svg class="tail" class:own={m.mine} width="18" height="14" viewBox="0 0 18 14" aria-hidden="true"
                  ><path d={m.mine ? "M0 12L18 14L10 0Z" : "M18 2L0 0L8 14Z"} /></svg>
              {/if}
              {#if mode === "chat"}
                <!-- svelte-ignore a11y_no_static_element_interactions -->
                <div
                  class="bubble stepped"
                  class:deleted={m.kind !== "text" && m.kind !== "invite"}
                  oncontextmenu={(e) => {
                    e.preventDefault();
                    onmenu(e, entries(m));
                  }}>
                  {@render bubble(m, true)}
                  {#if m.kind === "invite" && m.invite && !m.mine}
                    {@const id = m.invite}
                    <div class="invite">
                      {#if social.state?.circles[id]}
                        <button onclick={() => onselect(`g:${id}`)}>{t("chat.invite.open")}</button>
                      {:else if social.state?.groupInvites.some((x) => x.id === id)}
                        <button class="primary" disabled={answering === id} onclick={() => answer(id, true)}>{t("social.invite.accept")}</button>
                        <button disabled={answering === id} onclick={() => answer(id, false)}>{t("social.invite.decline")}</button>
                      {:else}
                        <span class="hint">{t("chat.invite.over")}</span>
                      {/if}
                    </div>
                  {/if}
                </div>
                <div class="actions" class:open={reacting === id}>
                  {#if m.kind === "text" && m.state === "sent" && !group?.gone}
                    <button
                      class="borderless"
                      title={t("chat.react")}
                      aria-label={t("chat.react")}
                      aria-expanded={reacting === id}
                      onclick={() => (reacting = reacting === id ? null : id)}><Icon kind="r_heart" size={14} /></button>
                  {/if}
                  <button class="borderless" title={t("chat.more")} aria-label={t("chat.more")} onclick={(e) => onmenu(e, entries(m))}>
                    <Icon kind="more" size={14} />
                  </button>
                </div>
              {:else if mode === "report"}
                <button
                  class="bubble stepped"
                  class:deleted={m.kind !== "text"}
                  disabled={!reportable(m)}
                  aria-pressed={chosen.has(id)}
                  onclick={() => choose(m)}>{@render bubble(m, false)}</button>
              {:else}
                <button class="bubble stepped" onclick={() => jump(id, m.n)}>{@render bubble(m, false)}</button>
              {/if}
            </div>
            {#if reacting === id}
              <div class="choices" role="group" aria-label={t("chat.react")}>
                {#each REACTIONS as r, i (r)}
                  <button class="borderless" class:on={reacted(m, i + 1)} onclick={() => react(m, i + 1)}><EmojiIcon name={r} size={22} /></button>
                {/each}
              </div>
            {/if}
            {#if m.reactions.length}
              <div class="reactions">
                {#each m.reactions as { code, by } (code)}
                  <span class:on={by.includes(social.me)} title={by.map((x) => (x === social.me ? t("chat.you") : social.nameOf(x))).join(", ")}>
                    {#if REACTIONS[code - 1]}<EmojiIcon name={REACTIONS[code - 1]} size={16} />{:else}?{/if}{#if by.length > 1}<b>{by.length}</b>{/if}
                  </span>
                {/each}
              </div>
            {/if}
            {#if m.state === "failed" && mode === "chat"}
              <button class="again borderless" onclick={() => social.write(uuid, { do: "retry", id: m.id })}>{t("chat.retry", t("chat.not_sent"))}</button>
            {/if}
          </div>
        {/if}
      {/each}
      {#if mode === "search" && !foundAll}
        <button class="more" onclick={() => search(found[found.length - 1].n)}>{t("chat.search.more")}</button>
      {/if}
    </div>
  </div>

  {#if mode === "chat"}
    {#if notice}
      <div class="bar low" role="status">
        <Icon kind="lock" size={16} color="var(--warn)" />
        <span class="grow">{notice.text}</span>
        {#if notice.run}<button onclick={notice.run}>{notice.action}</button>{/if}
      </div>
    {/if}
    {#if answered || edited}
      <div class="bar low">
        <span class="grow cut">
          <b>{edited ? t("chat.editing") : t("chat.replying", answered ? author(answered) : "")}</b>
          {#if edited ?? answered}{@const m = (edited ?? answered)!}{brief({ text: m.text, files: m.files.length })}{/if}
        </span>
        <button
          class="borderless"
          title={t("common.cancel")}
          aria-label={t("common.cancel")}
          onclick={() => (edited ? stopEditing() : (answered = null))}><Icon kind="x" size={14} /></button>
      </div>
    {/if}
    {#if uploading}
      <div class="bar low" role="status">
        <progress class="grow" max="100" value={social.sending} aria-label={t("chat.file.sending", social.sending)}></progress>
        <span>{t("chat.file.sending", social.sending)}</span>
        <button onclick={() => chatFiles.stop(social.me)}>{t("common.cancel")}</button>
      </div>
    {:else if !edited && (files.length > 0 || reading > 0)}
      <div class="bar low attached">
        {#each files as f (f.token)}
          <span class="chosen-file" title={f.name}>
            {#if f.preview}<img src={f.preview} alt="" />{:else}<Icon kind="archive" size={20} />{/if}
            <span><b>{f.name}</b>{formatBytes(f.size)}</span>
            <button
              class="borderless"
              title={t("chat.file.remove")}
              aria-label={t("chat.file.remove.name", f.name)}
              onclick={() => detach(f)}><Icon kind="x" size={13} /></button>
          </span>
        {/each}
        {#if reading > 0}<span class="cut" role="status">{t("chat.file.reading")}</span>{/if}
      </div>
    {/if}
    {#if card}
      <div class="bar low">
        <Icon kind="globe" size={16} />
        <span class="grow cut"><b>{card.title}</b> {hostOf(card.url)}</span>
        <button class="borderless" title={t("chat.link.preview.remove")} aria-label={t("chat.link.preview.remove")} onclick={() => (card = null)}
          ><Icon kind="x" size={14} /></button>
      </div>
    {:else if address && social.can("files")}
      <div class="bar low">
        <span class="grow cut">{t("chat.link.preview.hint", hostOf(address))}</span>
        <button disabled={looking} onclick={look}>{t(looking ? "chat.link.preview.looking" : "chat.link.preview.add")}</button>
      </div>
    {/if}
    {#if group?.gone}
      <!-- only to read -->
    {:else if social.mutedUntil}
      <div class="chat-write">
        <div class="chat-field stepped silenced">
          <Icon kind="bell_off" size={18} />
          <span class="grow" role="status">{social.muteText}</span>
          <button class="borderless" onclick={() => social.open("account")}>{t("social.account.details")}</button>
        </div>
      </div>
    {:else}
      <form class="chat-write" onsubmit={send} onpaste={pasted}>
        {#if picking}
          <div class="emotes"><EmojiPicker chosen="" onpick={pick} /></div>
        {/if}
        {#if names.length > 0}
          <div class="names" id="chat-names" role="listbox" aria-label={t("chat.mention")}>
            {#each names as p, i (p.uuid)}
              <button
                type="button"
                class="borderless"
                role="option"
                aria-selected={i === offered}
                class:on={i === offered}
                onpointerdown={(e) => e.preventDefault()}
                onclick={() => complete(p)}><PlayerFace uuid={p.uuid} name={p.name} size={22} /> {p.name}</button>
            {/each}
          </div>
        {/if}
        <div class="chat-field stepped">
          {#if social.can("files")}
            <button
              type="button"
              class="borderless tool"
              disabled={!attachable || files.length >= FILES_MAX}
              title={t("chat.file.attach.hint", FILES_MAX, social.state?.limits.fileSize ?? 0)}
              aria-label={t("chat.file.attach")}
              onclick={() => attach(0, () => chatFiles.pick(social.me))}><Icon kind="plus" size={18} /></button>
          {/if}
          <input
            bind:this={input}
            value={draft}
            role={group ? "combobox" : undefined}
            aria-expanded={group ? names.length > 0 : undefined}
            aria-controls={group ? "chat-names" : undefined}
            onkeydown={mentionKey}
            onblur={() => (mention = null)}
            oninput={(e) => typed(e.currentTarget.value)}
            maxlength={DIRECT_MAX}
            disabled={!chat}
            autocomplete="off"
            aria-label={t("social.write_message")}
            placeholder={t("chat.write.encrypted")} />
          {#if draft.length > DIRECT_MAX - 100}<span class="chat-count">{draft.length} / {DIRECT_MAX}</span>{/if}
          <button
            type="button"
            class="borderless tool"
            disabled={!chat}
            title={t("chat.emotes")}
            aria-label={t("chat.emotes")}
            aria-expanded={picking}
            onclick={() => (picking = !picking)}><EmojiIcon name="lumi" size={20} /></button>
        </div>
        <button type="submit" class="primary chat-send" title={t("social.send")} aria-label={t("social.send")} disabled={!chat || sending || reading > 0}>
          <Icon kind={edited ? "check" : "send"} size={22} color="var(--bg)" />
        </button>
      </form>
    {/if}
  {/if}
</div>

<style>
  .direct {
    flex: 1;
    min-height: 0;
    display: flex;
    flex-direction: column;
  }
  .grow {
    flex: 1;
    min-width: 0;
  }
  .bar {
    flex: none;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 9px 16px;
    font-size: 13px;
    line-height: 1.4;
    border-bottom: 1px solid var(--border);
  }
  .bar.low {
    border-bottom: none;
    border-top: 1px solid var(--border);
  }
  .bar button {
    flex: none;
  }
  .bar input {
    min-height: 0;
    height: 32px;
  }
  .cut {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    color: var(--muted);
  }
  .cut b {
    color: var(--text);
  }
  .help {
    margin-top: 14px;
  }
  .attached {
    flex-wrap: wrap;
    max-height: 128px;
    overflow-y: auto;
  }
  .chosen-file {
    display: flex;
    align-items: center;
    gap: 8px;
    max-width: 220px;
    padding: 4px 4px 4px 8px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 7px;
  }
  .chosen-file img {
    flex: none;
    width: 36px;
    height: 36px;
    object-fit: cover;
    border-radius: 4px;
  }
  .chosen-file > span {
    min-width: 0;
    display: flex;
    flex-direction: column;
    font-size: 11.5px;
    color: var(--muted);
  }
  .chosen-file b {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 12.5px;
    color: var(--text);
  }
  progress {
    height: 6px;
    accent-color: var(--accent);
  }
  .tool {
    flex: none;
    width: 34px;
    height: 34px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .emotes {
    position: absolute;
    right: 16px;
    bottom: calc(100% - 6px);
    z-index: 5;
    width: min(460px, calc(100% - 32px));
    padding: 10px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 9px;
  }
  .emotes :global(input) {
    width: 100%;
  }
  .direct .message:not(.many) {
    padding-left: 0;
  }
  .event {
    align-self: center;
    padding: 2px 12px;
    font-size: 12.5px;
    line-height: 1.5;
    text-align: center;
    overflow-wrap: anywhere;
    color: var(--muted);
  }
  .mention {
    color: var(--accent-hover);
  }
  .profile {
    display: inline;
    min-height: 0;
    padding: 0;
    font: inherit;
    color: inherit;
    text-decoration: underline;
    background: none;
    border: none;
    clip-path: none;
  }
  .own .mention {
    color: #fff;
  }
  .called .bubble {
    box-shadow: inset 3px 0 0 var(--warn);
  }
  .invite {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 8px;
  }
  .direct form {
    position: relative;
  }
  .names {
    position: absolute;
    left: 16px;
    bottom: calc(100% - 6px);
    z-index: 5;
    min-width: 200px;
    padding: 4px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 9px;
  }
  .names button {
    width: 100%;
    display: flex;
    align-items: center;
    gap: 9px;
    text-align: left;
  }
  .names .on {
    background: color-mix(in srgb, var(--accent) 30%, transparent);
  }
  .hint {
    font-size: 11.5px;
    font-style: italic;
    color: var(--muted);
  }
  .own .hint {
    color: #b5dce3;
  }
  .quote {
    display: flex;
    flex-direction: column;
    width: 100%;
    min-height: 0;
    margin-bottom: 5px;
    padding: 4px 9px;
    border: none;
    border-left: 3px solid var(--accent);
    border-radius: 4px;
    text-align: left;
    font-size: 12.5px;
    line-height: 1.35;
    background: color-mix(in srgb, var(--bg) 35%, transparent);
  }
  .quote span {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .actions {
    position: absolute;
    top: 2px;
    left: calc(100% + 6px);
    display: flex;
    opacity: 0;
  }
  .own .actions {
    left: auto;
    right: calc(100% + 6px);
  }
  .line:hover .actions,
  .actions:focus-within,
  .actions.open {
    opacity: 1;
  }
  .actions button {
    width: 28px;
    height: 28px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .choices {
    display: flex;
    margin-top: 4px;
    padding: 3px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 9px;
  }
  .choices button {
    width: 34px;
    height: 34px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .choices .on {
    background: color-mix(in srgb, var(--accent) 30%, transparent);
  }
  .reactions {
    display: flex;
    flex-wrap: wrap;
    gap: 4px;
    margin-top: 3px;
  }
  .reactions span {
    padding: 1px 6px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: 9px;
  }
  .reactions .on {
    border-color: var(--accent);
  }
  .reactions b {
    margin-left: 4px;
    font-size: 11.5px;
  }
  .marked .bubble,
  .chosen .bubble {
    outline: 2px solid var(--accent);
  }
  .again {
    min-height: 0;
    margin-top: 3px;
    padding: 0;
    font-size: 11.5px;
    color: var(--fail);
  }
  .more {
    align-self: center;
  }
</style>
