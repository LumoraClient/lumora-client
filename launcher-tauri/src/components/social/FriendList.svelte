<script lang="ts">
  // The chats of the Social page: friends and groups, the newest first. Pinned and favourite friends and folders have their
  // own sections above, sorted by dragging or with Alt + arrow keys. Only the rows in sight exist.
  import { tick, untrack } from "svelte";
  import { t, te, tn } from "../../lib/i18n";
  import { between, byTime, folderOf, moved, rows, type Place, type Row, type Section } from "../../lib/friendList";
  import {
    activity,
    chatDate,
    COLORS,
    lastSeenText,
    playing,
    rgb,
    sharedServer,
    social,
    symbol,
    upperFirst,
    worldFull,
    worldText,
    type Folder,
    type Friend,
    type Presence,
  } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import VirtualList from "../VirtualList.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import SocialRow, { type RowAction } from "./SocialRow.svelte";
  import Symbol from "./Symbol.svelte";

  let {
    scroller,
    onlineFirst,
    onselect,
    onjoin,
    onworld,
    onmenu,
    onfolder,
  }: {
    /** The element that scrolls the list. */
    scroller: HTMLElement | undefined;
    onlineFirst: boolean;
    onselect: (conv: string) => void;
    onjoin: (p: Presence) => void;
    /** Joins the world of the friend. */
    onworld: (f: Friend) => void;
    onmenu: (x: number, y: number, f: Friend) => void;
    onfolder: (x: number, y: number, f: Folder) => void;
  } = $props();

  /** New messages in a group; muted ones only count when they name the player. */
  const news = (conv: string) => (social.muted(conv) ? (social.groupOf(social.secret(conv))?.mentions ?? 0) : social.unread(conv));

  const HEIGHTS = { friend: 64, group: 64, section: 32, empty: 36 };
  /** The pointer has to go so far before a click becomes a drag. */
  const DRAG_FROM = 8;
  /** Near an edge of the list a drag scrolls it. */
  const EDGE = 44;
  /** So long after a move the keyboard focus follows the friend to the new place (ms). */
  const FOLLOW_MS = 3000;

  interface Target {
    section: Section;
    place: Place | null;
    /** Where the line is drawn, or the header that lights up. */
    line: number | null;
  }

  let list = $state<VirtualList<Row>>();
  let root: HTMLDivElement;
  let drag = $state.raw<{ friend: Friend; from: Section; x: number; y: number; to: Target | null } | null>(null);
  let pressed: { friend: Friend; section: Section; x: number; y: number } | null = null;
  let frame = 0;
  let follow: { key: string; until: number } | null = null;
  let busy = false;
  /** Read out by a screen reader. */
  let told = $state("");

  const s = $derived(social.state);
  const sections = $derived(social.can("friend.meta"));
  const searching = $derived(social.search.trim() !== "");
  const items = $derived(
    s
      ? rows(s.friends, s.folders, {
          sections,
          onlineFirst,
          search: social.search,
          closed: social.closed,
          notes: social.notes,
          groups: social.groupChats,
          last: (uuid) => social.lastAt(uuid),
        })
      : [],
  );
  const movable = $derived(sections && social.online && !searching && items.some((r) => r.kind === "section"));
  /** The player has no say in the order there. */
  const fixed = (section: Section) => onlineFirst || byTime(section);

  function actions(f: Friend): RowAction[] {
    if (f.world && !worldFull(f.world)) {
      return [{ icon: "play", tip: t("social.world.join"), color: "var(--accent-hover)", run: () => onworld(f) }];
    }
    const server = sharedServer(f.presence);
    if (!server) return [];
    return [{ icon: "play", tip: t("social.join_server", server), color: "var(--accent-hover)", run: () => onjoin(f.presence) }];
  }

  function line(f: Friend): string {
    const now = activity(f.presence);
    return upperFirst(social.typingText(f.uuid) || (f.world && worldText(f.world)) || lastSeenText(f, social.now) || [now.text, now.server].filter(Boolean).join(" "));
  }

  function title(section: Section): string {
    const id = folderOf(section);
    return id === null ? t(`social.section.${section}`) : social.folderName(id);
  }

  /** The friends of a section in their order. */
  const members = (section: Section) => items.flatMap((r) => (r.kind === "friend" && r.section === section ? [r.friend.uuid] : []));

  async function move(f: Friend, from: Section, to: Section, place: Place | null) {
    if (busy) return;
    busy = true;
    try {
      await social.sort(f.uuid, moved(f.meta, from, to), place);
    } catch (e) {
      social.say(te(e));
    } finally {
      busy = false;
    }
  }

  // ---- dragging (pointer events: HTML drag and drop belongs to file drops in the window)

  function down(e: PointerEvent, friend: Friend, section: Section) {
    if (e.button !== 0 || !movable || (e.target as Element).closest(".action")) return;
    pressed = { friend, section, x: e.clientX, y: e.clientY };
    window.addEventListener("pointermove", dragged);
    window.addEventListener("pointerup", dropped);
    window.addEventListener("pointercancel", stop);
    window.addEventListener("keydown", cancel, true);
  }

  function dragged(e: PointerEvent) {
    if (!pressed) return;
    if (!drag && Math.hypot(e.clientX - pressed.x, e.clientY - pressed.y) < DRAG_FROM) return;
    if (!drag) frame = requestAnimationFrame(scroll);
    aim(e.clientX, e.clientY);
  }

  function aim(x: number, y: number) {
    if (pressed) drag = { friend: pressed.friend, from: pressed.section, x, y, to: target(x, y, pressed.friend, pressed.section) };
  }

  function target(x: number, y: number, friend: Friend, from: Section): Target | null {
    const box = scroller?.getBoundingClientRect();
    if (!box || x < box.left || x > box.right || y < box.top || y > box.bottom) return null;
    const at = list?.rowAt(y);
    const row = at && items[at.index];
    if (!row) return null;
    if (fixed(row.section) || row.kind !== "friend") {
      if (row.section === from && fixed(from)) return null;
      const place = fixed(row.section) ? null : between(members(row.section), friend.uuid, 0);
      return { section: row.section, place, line: null };
    }
    const after = at.part > 0.5 ? 1 : 0;
    const others = members(row.section);
    const [to, own] = [row.pos - 1 + after, others.indexOf(friend.uuid)];
    const stays = row.section === from && (to === own || to === own + 1);
    return { section: row.section, place: stays ? null : between(others, friend.uuid, to), line: list!.startOf(at.index + after) };
  }

  function scroll() {
    if (!drag || !scroller) return;
    const box = scroller.getBoundingClientRect();
    const up = box.top + EDGE - drag.y;
    const downwards = drag.y - (box.bottom - EDGE);
    if (drag.x >= box.left && drag.x <= box.right && (up > 0 || downwards > 0)) {
      scroller.scrollTop += up > 0 ? -Math.min(up, EDGE) / 3 : Math.min(downwards, EDGE) / 3;
      aim(drag.x, drag.y);
    }
    frame = requestAnimationFrame(scroll);
  }

  function dropped() {
    const d = drag;
    stop();
    if (!d) return;
    // the click that ends a drag opens nothing
    const swallow = (e: MouseEvent) => e.stopPropagation();
    window.addEventListener("click", swallow, { capture: true, once: true });
    setTimeout(() => window.removeEventListener("click", swallow, { capture: true }), 60);
    if (d.to && (d.to.section !== d.from || d.to.place)) move(d.friend, d.from, d.to.section, d.to.place);
  }

  function cancel(e: KeyboardEvent) {
    if (e.key !== "Escape" || !drag) return;
    e.stopPropagation();
    stop();
  }

  function stop() {
    cancelAnimationFrame(frame);
    window.removeEventListener("pointermove", dragged);
    window.removeEventListener("pointerup", dropped);
    window.removeEventListener("pointercancel", stop);
    window.removeEventListener("keydown", cancel, true);
    pressed = null;
    drag = null;
  }

  $effect(() => stop); // the page can go away during a drag

  // ---- keyboard

  function key(e: KeyboardEvent, index: number) {
    const step = e.key === "ArrowUp" ? -1 : e.key === "ArrowDown" ? 1 : 0;
    if (!step || e.ctrlKey || e.shiftKey || e.metaKey) return;
    e.preventDefault();
    const row = items[index];
    if (!e.altKey) {
      let next = index + step;
      while (items[next]?.kind === "empty") next += step;
      if (items[next]) focus(items[next].key);
    } else if (movable && row.kind === "section" && row.folder) {
      follow = { key: row.key, until: performance.now() + FOLLOW_MS };
      social.moveFolder(row.folder.id, step < 0);
    } else if (movable && row.kind === "friend" && !byTime(row.section)) {
      if (onlineFirst) {
        told = t("social.sort.online_first_hint");
        social.say(told);
        return;
      }
      const pos = row.pos + step;
      if (busy || pos < 1 || pos > row.count) return;
      follow = { key: row.key, until: performance.now() + FOLLOW_MS };
      told = t("social.sort.moved", row.friend.name, pos, row.count);
      move(row.friend, row.section, row.section, between(members(row.section), row.friend.uuid, step < 0 ? row.pos - 2 : row.pos + 1));
    }
  }

  async function focus(key: string) {
    list?.reveal(items.findIndex((r) => r.key === key));
    await tick();
    const row = [...root.querySelectorAll<HTMLElement>("[data-key]")].find((el) => el.dataset.key === key);
    row?.querySelector("button")?.focus({ preventScroll: true });
  }

  /** The player went on to another row: the focus stays there. */
  function focused(e: FocusEvent) {
    const row = (e.target as Element).closest<HTMLElement>("[data-key]");
    if (follow && row?.dataset.key !== follow.key) follow = null;
  }

  // a moved row loses the focus on its way to the new place
  $effect(() => {
    void items;
    untrack(() => {
      if (!follow || performance.now() > follow.until) return;
      const now = document.activeElement;
      if (now === document.body || root.contains(now)) focus(follow.key);
    });
  });
</script>

<!-- svelte-ignore a11y_no_static_element_interactions (only notices where the focus goes) -->
<div class="friends" bind:this={root} class:dragging={!!drag} onfocusin={focused}>
  <VirtualList bind:this={list} {items} height={(r) => HEIGHTS[r.kind]} {scroller} label={t("social.friends")}>
    {#snippet row(r, index)}
      <!-- svelte-ignore a11y_no_static_element_interactions (the keys belong to the button inside) -->
      <div class="row" data-key={r.key} onkeydown={(e) => key(e, index)}>
        {#if r.kind === "group"}
          {@const old = social.group(r.conv)}
          {@const g = social.groupOf(social.secret(r.conv))}
          {@const muted = social.muted(r.conv)}
          <SocialRow
            title={old ? old.name : social.groupName(g)}
            height={HEIGHTS.group}
            subtitle={old
              ? t("chat.group.old")
              : social.typingText(g?.uuid ?? "") ||
                tn("social.members", s?.circles[g?.uuid ?? ""]?.members.length ?? 0) + (muted ? ` · ${t("social.muted")}` : "")}
            time={chatDate(g?.last?.at ?? 0, social.now)}
            place={{ pos: r.pos, count: r.count }}
            selected={!social.panel && social.selected === r.conv}
            badge={news(r.conv)}
            onclick={() => onselect(r.conv)}>
            {#snippet picture()}
              <Symbol icon={(old ?? g)?.icon ?? "circle"} color={(old ?? g)?.color ?? COLORS[8]} size={40} />
            {/snippet}
          </SocialRow>
        {:else if r.kind === "section"}
          {@const unread = r.open
            ? 0
            : r.friends.reduce((n, f) => n + social.unread(social.dm(f.uuid)), 0) + r.convs.reduce((n, conv) => n + news(conv), 0)}
          <div
            class="section"
            class:over={drag?.to?.section === r.section && drag.to.section !== drag.from}
            role="listitem"
            oncontextmenu={(e) => {
              if (!r.folder) return;
              e.preventDefault();
              onfolder(e.clientX, e.clientY, r.folder);
            }}>
            <button class="toggle" aria-expanded={r.open} disabled={searching} onclick={() => social.toggle(r.section)}>
              <span class="arrow" class:shut={!r.open}><Icon kind="chevron_down" size={13} /></span>
              {#if r.folder}
                <Icon kind={symbol(r.folder.icon)} size={14} color={r.folder.color ? rgb(r.folder.color) : "var(--muted)"} />
              {/if}
              <span class="name">{title(r.section)}</span>
              {#if unread > 0}<span class="unread">{unread > 99 ? "99+" : unread}</span>{/if}
              <span class="count" title={t("social.section.online", r.online, r.friends.length)}>{r.online}/{r.friends.length}</span>
            </button>
            {#if r.folder}
              {@const folder = r.folder}
              <button
                class="more"
                title={t("social.folder.manage")}
                aria-label={t("social.folder.manage")}
                onclick={(e) => {
                  const box = e.currentTarget.getBoundingClientRect();
                  onfolder(box.left, box.bottom + 4, folder);
                }}><Icon kind="more" size={15} /></button>
            {/if}
          </div>
        {:else if r.kind === "empty"}
          <div class="empty" role="listitem">{t("social.folder.empty")}</div>
        {:else}
          {@const f = r.friend}
          {@const online = f.presence.state !== "offline"}
          {@const conv = social.dm(f.uuid)}
          <!-- svelte-ignore a11y_no_static_element_interactions (with the keyboard: Alt + arrow keys) -->
          <div class:away={drag?.friend.uuid === f.uuid && drag.from === r.section} onpointerdown={(e) => down(e, f, r.section)}>
            <SocialRow
              title={f.name}
              rank={f.rank}
              height={HEIGHTS.friend}
              playing={playing(f.presence)}
              time={chatDate(social.lastAt(f.uuid), social.now)}
              subtitle={line(f)}
              status={online ? social.valid(f.statusText) : null}
              mark={f.meta.color ? rgb(f.meta.color) : ""}
              tip={social.notes?.friends[f.uuid]?.note || undefined}
              place={{ pos: r.pos, count: r.count }}

              selected={!social.panel && social.selected === conv}
              badge={social.unread(conv)}
              actions={actions(f)}
              onclick={() => onselect(conv)}
              onmenu={(x, y) => onmenu(x, y, f)}>
              {#snippet picture()}<PlayerFace uuid={f.uuid} name={f.name} size={40} presence={f.presence} />{/snippet}
            </SocialRow>
          </div>
        {/if}
      </div>
    {/snippet}
  </VirtualList>
  {#if drag?.to && drag.to.line !== null}<div class="line" style:top="{drag.to.line}px"></div>{/if}
  <div class="told" aria-live="polite">{told}</div>
  {#if items.length === 0 && s}
    <div class="none">
      {searching ? t("social.search.none") : social.online ? t("social.no_friends") : t("social.not_connected")}
    </div>
  {/if}
</div>

{#if drag}
  <div class="ghost card" style:left="{drag.x + 12}px" style:top="{drag.y + 8}px" aria-hidden="true">
    <PlayerFace uuid={drag.friend.uuid} name={drag.friend.name} size={24} />
    <span>{drag.friend.name}</span>
  </div>
{/if}

<style>
  .friends {
    position: relative;
  }
  .friends.dragging {
    cursor: grabbing;
  }
  .away {
    opacity: 0.4;
  }
  .section {
    height: 32px;
    display: flex;
    align-items: center;
    padding-right: 4px;
    border-radius: 7px;
  }
  .section.over {
    background: color-mix(in srgb, var(--accent) 30%, transparent);
  }
  .toggle {
    flex: 1;
    min-width: 0;
    min-height: 0;
    height: 28px;
    display: flex;
    align-items: center;
    gap: 7px;
    padding: 0 6px 0 10px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
    background: transparent;
    border: none;
  }
  .toggle:disabled {
    opacity: 1;
  }
  .toggle:hover:not(:disabled) {
    color: var(--text);
    background: transparent;
  }
  .arrow {
    display: grid;
  }
  .arrow.shut {
    transform: rotate(-90deg);
  }
  .name {
    min-width: 0;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .count {
    margin-left: auto;
    font-weight: 400;
  }
  .unread {
    min-width: 18px;
    padding: 0 5px;
    border-radius: 5px;
    font-size: 11px;
    line-height: 18px;
    text-align: center;
    background: var(--accent);
    color: var(--on-accent);
  }
  .more {
    flex: none;
    width: 26px;
    height: 26px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
    background: transparent;
    border: none;
  }
  .empty {
    height: 36px;
    padding: 6px 12px 0 30px;
    font-size: 12px;
    color: var(--muted);
  }
  .none {
    padding: 10px 12px;
    font-size: 13px;
    line-height: 1.45;
    color: var(--muted);
  }
  .line {
    position: absolute;
    left: 6px;
    right: 6px;
    height: 2px;
    margin-top: -1px;
    background: var(--accent);
    pointer-events: none;
  }
  .ghost {
    position: fixed;
    z-index: 70;
    max-width: 220px;
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 6px 10px;
    font-weight: 700;
    pointer-events: none;
    box-shadow: 0 8px 24px rgba(0, 0, 0, 0.45);
  }
  .ghost span {
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .told {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
</style>
