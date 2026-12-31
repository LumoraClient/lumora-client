<script lang="ts" module>
  import type { IconKind } from "../../lib/icons";

  export interface RowAction {
    icon: IconKind;
    tip: string;
    color: string;
    run: (e: MouseEvent) => void;
  }
</script>

<script lang="ts">
  // One row of the chat lists (SocialRow.java: friend, group, request, member, role): picture, title, line below, and
  // on the right a counter or small round buttons.
  import type { Snippet } from "svelte";
  import Icon from "../Icon.svelte";
  import type { Rank, StatusText } from "../../lib/social.svelte";
  import EmojiIcon from "./EmojiIcon.svelte";
  import RankBadge from "./RankBadge.svelte";

  let {
    title,
    rank = "",
    subtitle = "",
    strong = "",
    status = null,
    mark = "",
    place = null,
    titleColor = "var(--text)",
    subtitleColor = "var(--muted)",
    height = 58,
    badge = 0,
    time = undefined,
    playing = false,
    selected = false,
    actions = [],
    tip = undefined,
    onclick,
    onmenu,
    picture,
  }: {
    title: string;
    /** Lumora rank of the player, shown behind the name. */
    rank?: Rank;
    subtitle?: string;
    /** Bold end of the line below, e.g. the server in "spielt auf hypixel.net". */
    strong?: string;
    /** What the player wrote about himself, after the line below. */
    status?: StatusText | null;
    /** Colour the player gave this friend. */
    mark?: string;
    /** The place in a list of which only a part is drawn. */
    place?: { pos: number; count: number } | null;
    titleColor?: string;
    subtitleColor?: string;
    height?: number;
    badge?: number;
    /** A row of the chats: when the newest message came ("" for never). The counter goes below it, and the buttons come only
     *  with the mouse or the keyboard. */
    time?: string;
    /** A small gamepad behind the name. */
    playing?: boolean;
    selected?: boolean;
    actions?: RowAction[];
    tip?: string;
    onclick?: () => void;
    onmenu?: (x: number, y: number) => void;
    picture: Snippet;
  } = $props();
</script>

<div
  class="row stepped"
  class:selected
  class:link={!!onclick}
  class:chat={time !== undefined}
  style:height="{height}px"
  title={tip}
  role="listitem"
  aria-posinset={place?.pos}
  aria-setsize={place?.count}
  oncontextmenu={(e) => {
    if (!onmenu) return;
    e.preventDefault();
    onmenu(e.clientX, e.clientY);
  }}>
  {#if onclick}<button class="hit plain" aria-label={title} aria-current={selected} {onclick}></button>{/if}
  {@render picture()}
  <div class="texts">
    <div class="head">
      <span class="title" style:color={titleColor}>{title}</span><RankBadge {rank} />
      {#if mark}<span class="mark" style:background={mark}></span>{/if}
      {#if playing}<span class="playing"><Icon kind="gamepad" size={14} /></span>{/if}
      {#if time}<span class="time">{time}</span>{/if}
    </div>
    {#if subtitle || (badge > 0 && time !== undefined)}
      <div class="below">
        <div class="sub" style:color={subtitleColor}>
          {subtitle}{#if strong}{" "}<b>{strong}</b>{/if}{#if status}{" · "}<EmojiIcon name={status.emoji} size={15} /> {status.text}{/if}
        </div>
        {#if badge > 0 && time !== undefined}<span class="badge">{badge > 99 ? "99+" : badge}</span>{/if}
      </div>
    {/if}
  </div>
  {#if badge > 0 && time === undefined}<span class="badge">{badge > 99 ? "99+" : badge}</span>{/if}
  {#each actions as a (a.icon)}
    <button class="action plain" style:--c={a.color} title={a.tip} aria-label={a.tip} onclick={a.run}><Icon kind={a.icon} size={16} /></button>
  {/each}
</div>

<style>
  .row {
    position: relative;
    flex: none;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 0 10px 0 12px;
    border-radius: 7px;
  }
  .row.link:hover {
    background: color-mix(in srgb, var(--surface-2) 67%, transparent);
  }
  .row.selected,
  .row.selected:hover {
    background: color-mix(in srgb, var(--accent) 22%, var(--surface));
  }
  .row.selected::before {
    content: "";
    position: absolute;
    left: 0;
    top: 12px;
    bottom: 12px;
    width: 3px;
    background: var(--accent);
  }
  .hit {
    position: absolute;
    inset: 0;
    background: transparent !important;
    border: none;
  }
  .texts {
    flex: 1;
    min-width: 0;
    pointer-events: none;
  }
  .head {
    display: flex;
    align-items: center;
    gap: 6px;
  }
  .title {
    min-width: 0;
    font-size: 14.5px;
    font-weight: 700;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .playing {
    flex: none;
    display: grid;
    color: var(--muted);
  }
  .time {
    flex: none;
    margin-left: auto;
    padding-left: 6px;
    font-size: 11.5px;
    color: var(--muted);
  }
  .below {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-top: 2px;
  }
  .sub {
    flex: 1;
    min-width: 0;
    font-size: 12.5px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .sub b {
    color: var(--text);
  }
  .mark {
    flex: none;
    width: 8px;
    height: 8px;
    border-radius: 50%;
  }
  .badge {
    flex: none;
    min-width: 22px;
    height: 22px;
    padding: 0 6px;
    border-radius: 5px;
    font-size: 11.5px;
    font-weight: 700;
    line-height: 22px;
    text-align: center;
    background: var(--accent);
    color: var(--on-accent);
    pointer-events: none;
  }
  .chat .badge {
    min-width: 18px;
    height: 18px;
    padding: 0 5px;
    font-size: 11px;
    line-height: 18px;
  }
  .chat:not(:hover, :focus-within) .action {
    display: none;
  }
  .action {
    position: relative;
    flex: none;
    width: 30px;
    height: 30px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    border: none;
    border-radius: 50%;
    clip-path: none !important;
    color: var(--c);
    background: color-mix(in srgb, var(--c) 16%, transparent);
  }
  .action:hover:not(:disabled) {
    background: color-mix(in srgb, var(--c) 32%, transparent);
  }
  .action + .action,
  .badge + .action {
    margin-left: -6px;
  }
</style>
