<script lang="ts">
  // Messages from the time before encryption, of a group or with a friend, only to read (ChatView.java): day separators, the
  // sender's face, name and role above a run of messages from the same player, own messages on the right with time and ticks
  // (one: delivered, two: read by someone else). Encrypted chats are in DirectChat.svelte.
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
  } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import PlayerFace from "./PlayerFace.svelte";

  type Item =
    | { kind: "day"; key: string; label: string }
    | { kind: "message"; key: string; m: ChatMessage; own: boolean; header: boolean; tail: boolean; read: boolean };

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
    // the last own message of a run carries the tail
    out.forEach((it, i) => {
      const next = out[i + 1];
      if (it.kind === "message" && it.own) it.tail = !(next?.kind === "message" && next.own);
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
</script>

{#snippet tailShape(own: boolean)}
  <svg class="tail" class:own width="18" height="14" viewBox="0 0 18 14" aria-hidden="true"><path d={own ? "M0 12L18 14L10 0Z" : "M18 2L0 0L8 14Z"} /></svg>
{/snippet}

<div class="chat-view" bind:this={view} onscroll={scrolled}>
  <div class="content" bind:this={content}>
    {#if items.length === 0 && social.selected}
      <div class="empty">{social.chat.loaded ? t("chat.empty") : social.chat.error ? te(social.chat.error) : t("chat.loading")}</div>
    {/if}
    {#each items as it (it.key)}
      {#if it.kind === "day"}
        <div class="day"><span>{it.label}</span></div>
      {:else}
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
      {/if}
    {/each}
  </div>
</div>
