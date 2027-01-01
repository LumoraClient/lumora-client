<script lang="ts">
  // The friends at the right edge of the start page: head with status, name in the colour of the rank and what the
  // friend is doing. Folded up only the heads stay. A click opens the chat on the "Freunde" page.
  import { t, te } from "../../lib/i18n";
  import { activity, byRank, modeColor, RANKS, sharedServer, social, worldFull, worldText, type Friend } from "../../lib/social.svelte";
  import Avatar from "../Avatar.svelte";
  import ContextMenu, { type MenuEntry } from "../ContextMenu.svelte";
  import Icon from "../Icon.svelte";
  import VirtualList from "../VirtualList.svelte";

  let {
    collapsed,
    ontoggle,
    onchat,
    onopen,
    onjoin,
    onworld,
    onsignin,
  }: {
    collapsed: boolean;
    ontoggle: () => void;
    /** Opens the conversation. */
    onchat: (conv: string) => void;
    /** Opens the "Freunde" page. */
    onopen: () => void;
    onjoin: (address: string, version: string) => void;
    /** Joins the world of the friend. */
    onworld: (f: Friend) => void;
    onsignin: () => void;
  } = $props();

  type Row = { key: string; friend: Friend } | { key: "offline"; friend: null };

  let scroller = $state<HTMLElement>();
  let menu = $state.raw<{ x: number; y: number; entries: MenuEntry[] } | null>(null);

  const s = $derived(social.state);
  const online = $derived(byRank((s?.friends ?? []).filter((f) => f.presence.state !== "offline")));
  const offline = $derived((s?.friends ?? []).filter((f) => f.presence.state === "offline"));
  const rows = $derived.by((): Row[] => {
    const row = (friend: Friend): Row => ({ key: friend.uuid, friend });
    return [...online.map(row), ...(offline.length ? [{ key: "offline" as const, friend: null }] : []), ...offline.map(row)];
  });

  /** Why the list may be old or empty. */
  const problem = $derived.by(() => {
    if (!s || s.status === "online") return "";
    if (s.status === "connecting") return t("social.connecting", s.server);
    if (s.status === "rejected" && s.statusText) return te(s.statusText);
    return t("social.disconnected");
  });

  const toggleText = $derived(t(collapsed ? "friends.sidebar.expand" : "friends.sidebar.collapse"));

  function line(f: Friend): string {
    if (f.world) return worldText(f.world);
    const a = activity(f.presence);
    return a.server ? `${a.text} ${a.server}` : a.text;
  }

  function openMenu(e: MouseEvent, f: Friend) {
    e.preventDefault();
    const server = sharedServer(f.presence);
    menu = {
      x: e.clientX,
      y: e.clientY,
      entries: [
        { icon: "chat", text: t("social.write_message"), action: () => onchat(social.dm(f.uuid)) },
        ...(f.world ? [{ icon: "play" as const, text: t("social.world.join"), disabled: worldFull(f.world), action: () => onworld(f) }] : []),
        ...(server ? [{ icon: "play" as const, text: t("social.join_server_menu", server), action: () => onjoin(server, f.presence.version) }] : []),
      ],
    };
  }
</script>

<aside class="friends" class:collapsed aria-label={t("nav.social")}>
  <div class="head">
    {#if !collapsed}<span class="caption">{t("social.friends")}</span>{/if}
    <button class="toggle borderless" title={toggleText} aria-label={toggleText} aria-expanded={!collapsed} onclick={ontoggle}>
      <span class="arrow" class:left={collapsed}><Icon kind="chevron_down" size={15} /></span>
    </button>
  </div>

  {#if !s}
    {#if !collapsed}
      <div class="empty">
        <p>{t("friends.sidebar.signed_out")}</p>
        <button class="primary" onclick={onsignin}>{t("account.sign_in")}</button>
      </div>
    {/if}
  {:else}
    {#if problem}
      <div class="problem" title={problem}>
        <Icon kind="alert" size={14} color="var(--warn)" />{#if !collapsed}<span>{problem}</span>{/if}
      </div>
    {/if}
    {#if s.friends.length === 0 && !problem && !collapsed}
      <div class="empty">
        <p>{t("friends.sidebar.none")}</p>
        <button onclick={onopen}>{t("social.add_friend")}</button>
      </div>
    {/if}
    <div class="list" bind:this={scroller}>
      <VirtualList items={rows} height={(r) => (r.friend ? 42 : 28)} {scroller} label={t("nav.social")}>
        {#snippet row(r)}
          {#if r.friend}
            {@const f = r.friend}
            {@const a = activity(f.presence)}
            {@const unread = social.unread(social.dm(f.uuid))}
            <div class="cell" role="listitem">
              <button
                class="friend"
                class:off={f.presence.state === "offline"}
                title={collapsed ? `${f.name}\n${line(f)}` : f.rank ? t("rank.tip", t(`rank.${f.rank}`)) : undefined}
                aria-label={`${f.name}, ${line(f)}`}
                onclick={() => onchat(social.dm(f.uuid))}
                oncontextmenu={(e) => openMenu(e, f)}>
                <span class="face">
                  <Avatar uuid={f.uuid} name={f.name} size={30} />
                  <span class="dot" style:background={modeColor(f.presence)}></span>
                  {#if unread > 0}<span class="unread">{unread > 99 ? "99+" : unread}</span>{/if}
                </span>
                {#if !collapsed}
                  <span class="texts">
                    <span class="name" style:color={f.rank ? RANKS[f.rank].color : null}>{f.name}</span>
                    <span class="doing">{#if f.world}{worldText(f.world)}{:else}{a.text}{#if a.server}{" "}<b>{a.server}</b>{/if}{/if}</span>
                  </span>
                {/if}
              </button>
            </div>
          {:else}
            <div class="divider" role="presentation">{#if !collapsed}<span>{t("presence.offline")} ({offline.length})</span>{/if}</div>
          {/if}
        {/snippet}
      </VirtualList>
    </div>
  {/if}
</aside>

{#if menu}
  <ContextMenu x={menu.x} y={menu.y} entries={menu.entries} onclose={() => (menu = null)} />
{/if}

<style>
  .friends {
    flex: none;
    display: flex;
    flex-direction: column;
    width: 272px;
    min-height: 0;
    background: color-mix(in srgb, var(--surface) 80%, #1a1d26);
    border-left: 1px solid var(--border);
  }
  .friends.collapsed {
    width: 58px;
  }
  .head {
    flex: none;
    display: flex;
    align-items: center;
    justify-content: space-between;
    height: 40px;
    padding: 0 8px 0 12px;
  }
  .collapsed .head {
    justify-content: center;
    padding: 0;
  }
  .caption {
    font-family: var(--display);
    font-size: 13px;
    font-weight: 700;
    color: var(--accent-hover);
  }
  :global(:root.pixel) .caption {
    font-size: 16px;
    font-weight: 400;
  }
  .toggle {
    display: grid;
    place-items: center;
    width: 30px;
    height: 28px;
    min-height: 0;
    padding: 0;
    color: var(--muted);
  }
  .toggle:hover {
    color: var(--text);
  }
  .arrow {
    display: grid;
    transform: rotate(-90deg);
  }
  .arrow.left {
    transform: rotate(90deg);
  }
  .list {
    flex: 1;
    min-height: 0;
    overflow: hidden auto;
    scrollbar-gutter: stable;
  }
  .collapsed .list {
    scrollbar-width: none;
    scrollbar-gutter: auto;
  }
  .collapsed .list::-webkit-scrollbar {
    display: none;
  }
  .cell {
    height: 100%;
  }
  .friend {
    display: flex;
    align-items: center;
    gap: 9px;
    width: 100%;
    height: 100%;
    min-height: 0;
    padding: 0 6px 0 12px;
    text-align: left;
    background: transparent;
    border: none;
    border-radius: 0;
    clip-path: none !important;
  }
  .collapsed .friend {
    justify-content: center;
    padding: 0;
  }
  .friend:hover:not(:disabled) {
    background: color-mix(in srgb, var(--text) 6%, transparent);
  }
  .friend:focus-visible {
    outline-offset: -1px;
  }
  .face {
    position: relative;
    flex: none;
  }
  .dot {
    position: absolute;
    right: -3px;
    bottom: -3px;
    width: 9px;
    height: 9px;
    border-radius: 50%;
    box-shadow: 0 0 0 1.5px var(--bg);
  }
  :global(:root.pixel) .dot {
    border-radius: 0;
  }
  .unread {
    position: absolute;
    left: -6px;
    top: -5px;
    min-width: 15px;
    height: 15px;
    padding: 0 3px;
    border-radius: 4px;
    font-size: 9.5px;
    font-weight: 700;
    line-height: 15px;
    text-align: center;
    background: var(--accent);
    color: var(--on-accent);
  }
  .texts {
    display: flex;
    flex: 1;
    flex-direction: column;
    min-width: 0;
  }
  .name,
  .doing {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  .name {
    font-size: 14.5px;
    font-weight: 700;
    line-height: 18px;
  }
  .doing {
    font-size: 12px;
    line-height: 15px;
    color: color-mix(in srgb, var(--text) 35%, var(--muted));
  }
  .off .face,
  .off .texts {
    opacity: 0.5;
  }
  .off:hover .face,
  .off:hover .texts {
    opacity: 0.85;
  }
  .divider {
    display: flex;
    align-items: flex-end;
    height: 100%;
    margin: 0 12px;
    padding-bottom: 5px;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
  }
  .collapsed .divider {
    align-items: center;
    padding: 0;
  }
  .collapsed .divider::before {
    content: "";
    flex: 1;
    height: 1px;
    background: var(--border);
  }
  .problem {
    flex: none;
    display: flex;
    align-items: flex-start;
    gap: 7px;
    padding: 2px 12px 8px;
    font-size: 12px;
    line-height: 16px;
    color: var(--muted);
  }
  .collapsed .problem {
    justify-content: center;
    padding: 2px 0 8px;
  }
  .empty {
    padding: 4px 12px 12px;
    font-size: 13px;
    line-height: 18px;
    color: var(--muted);
  }
  .empty p {
    margin: 0 0 12px;
  }
</style>
