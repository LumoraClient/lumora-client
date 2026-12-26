<script lang="ts">
  // Messages of one conversation (ChatView.java): day separators, the sender's face, name and role above a run of
  // messages from the same player, own messages on the right with time and ticks (one: delivered, two: read by someone
  // else), pending ones with a clock, failed ones in red (click = send again).
  import { onMount, tick } from "svelte";
  import { t, te } from "../../lib/i18n";
  import {
    clock,
    dayLabel,
    MEMBER,
    nameColor,
    rgb,
    roleOf,
    social,
    symbol,
    type ChatMessage,
    type Pending,
  } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import PlayerFace from "./PlayerFace.svelte";

  type Item =
    | { kind: "day"; key: string; label: string }
    | { kind: "message"; key: string; m: ChatMessage; own: boolean; header: boolean; tail: boolean; read: boolean }
    | { kind: "pending"; key: string; p: Pending; tail: boolean };

  /** Messages of one player closer together than this share one header. */
  const GROUP_MS = 5 * 60_000;

  let view: HTMLDivElement;
  let content: HTMLDivElement;
  let atBottom = true;
  let last: { conv: string | null; first: number; height: number } = { conv: null, first: 0, height: 0 };

  const group = $derived(social.selected ? social.group(social.selected) : undefined);

  const items = $derived.by(() => {
    const out: Item[] = [];
    const othersRead = (social.selected && social.state?.conversations[social.selected]?.othersRead) || 0;
    let day = "";
    let sender = "";
    let at = 0;
    for (const m of social.chat.messages) {
      const d = new Date(m.at).toDateString();
      if (d !== day) {
        out.push({ kind: "day", key: `d${m.id}`, label: dayLabel(m.at) });
        day = d;
        sender = "";
      }
      const own = m.sender === social.me;
      const header = !own && (m.sender !== sender || m.at - at > GROUP_MS);
      out.push({ kind: "message", key: `m${m.id}`, m, own, header, tail: header, read: othersRead >= m.id });
      sender = m.sender;
      at = m.at;
    }
    for (const p of social.chat.pending) out.push({ kind: "pending", key: p.nonce, p, tail: false });
    // the last own message of a run carries the tail
    out.forEach((it, i) => {
      const next = out[i + 1];
      const own = (x: Item | undefined) => !!x && (x.kind === "pending" || (x.kind === "message" && x.own));
      if (it.kind !== "day" && own(it)) it.tail = !own(next);
    });
    return out;
  });

  function toBottom() {
    view.scrollTop = view.scrollHeight;
  }

  // a new conversation starts at its newest message; older messages above keep the place; new ones are followed only
  // by who was at the newest message
  $effect(() => {
    void items;
    const conv = social.selected;
    const first = social.chat.messages[0]?.id ?? 0;
    tick().then(() => {
      if (!view) return;
      if (conv !== last.conv || atBottom) toBottom();
      else if (last.first > 0 && first > 0 && first < last.first) view.scrollTop += view.scrollHeight - last.height;
      last = { conv, first, height: view.scrollHeight };
    });
  });

  onMount(() => {
    // another width wraps the texts differently: whoever was at the newest message stays there
    const ro = new ResizeObserver(() => {
      if (atBottom) toBottom();
      last.height = view.scrollHeight;
    });
    ro.observe(view);
    ro.observe(content);
    return () => ro.disconnect();
  });

  function scrolled() {
    atBottom = view.scrollTop + view.clientHeight >= view.scrollHeight - 30;
    if (view.scrollTop < 60) social.older();
  }

  /** After sending: the own message comes into view. */
  export function follow() {
    atBottom = true;
  }
</script>

{#snippet tailShape(own: boolean)}
  <svg class="tail" class:own width="18" height="14" viewBox="0 0 18 14" aria-hidden="true"><path d={own ? "M0 12L18 14L10 0Z" : "M18 2L0 0L8 14Z"} /></svg>
{/snippet}

<div class="view" bind:this={view} onscroll={scrolled}>
  <div class="content" bind:this={content}>
    {#if items.length === 0 && social.selected}
      <div class="empty">{social.chat.loaded ? t("chat.empty") : social.chat.error ? te(social.chat.error) : t("chat.loading")}</div>
    {/if}
    {#each items as it (it.key)}
      {#if it.kind === "day"}
        <div class="day"><span>{it.label}</span></div>
      {:else if it.kind === "message"}
        {@const m = it.m}
        <div class="message" class:own={it.own} class:header={it.header}>
          {#if it.header}
            {@const role = group && roleOf(group, m.sender)}
            <span class="who"><PlayerFace uuid={m.sender} name={social.nameOf(m.sender)} size={36} /></span>
            <div class="name" style:color={nameColor(m.sender)}>
              {social.nameOf(m.sender)}
              {#if role && role.id !== MEMBER}
                <span class="role" style:color={rgb(role.color)}><Icon kind={symbol(role.icon)} size={14} /> {role.name}</span>
              {/if}
            </div>
          {/if}
          <div class="line">
            {#if it.tail}{@render tailShape(it.own)}{/if}
            <div class="bubble stepped" class:deleted={m.deleted}
              ><span class="text">{m.deleted ? t("chat.deleted") : m.text}</span><span class="meta"
                >{#if m.edited && !m.deleted}{t("chat.edited")} · {/if}{clock(m.at)}{#if it.own}<svg
                    class="ticks"
                    class:read={it.read}
                    width="16"
                    height="10"
                    viewBox="0 0 16 10"
                    aria-hidden="true"><path d="M1 5L4 8L10 1" />{#if it.read}<path d="M6 5L9 8L15 1" />{/if}</svg
                  >{/if}</span
              ></div>
          </div>
        </div>
      {:else}
        {@const p = it.p}
        <div class="message own" class:failed={!!p.error}>
          <div class="line">
            {#if it.tail}{@render tailShape(true)}{/if}
            {#if p.error}
              <button class="bubble stepped" onclick={() => social.retry(p.nonce)}
                ><span class="text">{p.text}</span><span class="meta">{clock(p.at)} <b>!</b></span></button>
            {:else}
              <div class="bubble stepped"
                ><span class="text">{p.text}</span><span class="meta">{clock(p.at)} <Icon kind="clock" size={12} /></span></div>
            {/if}
          </div>
          {#if p.error}<div class="error">{t("chat.retry", te(p.error, "chat.not_sent"))}</div>{/if}
        </div>
      {/if}
    {/each}
  </div>
</div>

<style>
  .view {
    flex: 1;
    min-height: 0;
    /* the place is kept by the script above */
    overflow-anchor: none;
    overflow-x: hidden;
    overflow-y: auto;
  }
  .content {
    display: flex;
    flex-direction: column;
    gap: 5px;
    padding: 18px 22px;
  }
  .empty {
    padding-top: 34px;
    text-align: center;
    font-size: 14px;
    color: var(--muted);
  }
  .day {
    display: flex;
    align-items: center;
    gap: 16px;
    margin: 5px 40px;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--muted);
  }
  .day::before,
  .day::after {
    content: "";
    flex: 1;
    height: 1px;
    background: var(--border);
  }
  .message {
    position: relative;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    padding-left: 48px;
  }
  .message.own {
    align-items: flex-end;
  }
  .message.header:not(:first-child) {
    margin-top: 7px;
  }
  .who {
    position: absolute;
    left: 0;
    top: 2px;
  }
  .name {
    height: 22px;
    display: flex;
    align-items: baseline;
    gap: 10px;
    font-size: 13.5px;
    font-weight: 700;
  }
  .role {
    font-size: 12.5px;
  }
  .line {
    position: relative;
    max-width: min(560px, 78%);
    --bubble: var(--surface-2);
  }
  .own .line {
    --bubble: #0f5e6b;
  }
  .failed .line {
    --bubble: #5a1f24;
  }
  .bubble {
    position: relative;
    display: flow-root;
    width: 100%;
    min-height: 0;
    padding: 9px 14px;
    border: none;
    border-radius: 9px;
    text-align: left;
    font-size: 14px;
    line-height: 1.35;
    background: var(--bubble);
    user-select: text;
  }
  button.bubble:hover:not(:disabled) {
    background: color-mix(in srgb, var(--bubble) 85%, var(--text));
  }
  .text {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
  .deleted .text {
    font-style: italic;
    opacity: 0.7;
  }
  /* on the last line when there is room, else on a line of its own */
  .meta {
    float: right;
    display: flex;
    align-items: center;
    gap: 4px;
    margin: 4px 0 -2px 12px;
    font-size: 11.5px;
    white-space: nowrap;
    color: var(--muted);
    user-select: none;
  }
  .own .meta {
    color: #b5dce3;
  }
  .meta b {
    color: var(--fail);
  }
  .ticks {
    fill: none;
    stroke: #9bc7cf;
    stroke-width: 1.6;
    stroke-linecap: round;
    stroke-linejoin: round;
  }
  .ticks.read {
    stroke: #6ee7f9;
  }
  .tail {
    position: absolute;
    left: -6px;
    top: -2px;
    fill: var(--bubble);
  }
  .tail.own {
    left: auto;
    top: auto;
    right: -6px;
    bottom: -2px;
  }
  .error {
    margin-top: 3px;
    max-width: 78%;
    text-align: right;
    font-size: 11.5px;
    color: var(--fail);
  }
</style>
