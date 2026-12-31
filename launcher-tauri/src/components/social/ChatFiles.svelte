<script lang="ts">
  // What came with an encrypted message: pictures, other files and the card of a link.
  import { chatFiles, hostOf, isPicture } from "../../lib/chatFiles.svelte";
  import { t, te } from "../../lib/i18n";
  import { formatBytes } from "../../lib/settings";
  import { social, type Line } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import ChatPicture from "./ChatPicture.svelte";

  let { m, active, onlink }: { m: Line; /** It reacts to clicks. */ active: boolean; onlink: (url: string) => void } = $props();

  let saving = $state(-1);
  /** The picture in front of everything. */
  let large = $state<{ index: number; url: string } | null>(null);
  let dialog = $state<HTMLDialogElement>();

  async function save(index: number) {
    if (saving >= 0) return;
    saving = index;
    try {
      const where = await chatFiles.save(social.me, m, index);
      if (where) social.say(t(isPicture(m.files[index]) ? "chat.file.saved" : "chat.file.saved.unchecked", where));
    } catch (e) {
      social.say(te(e));
    }
    saving = -1;
  }

  async function open(index: number) {
    try {
      large = { index, url: await chatFiles.whole(social.me, m, index) };
    } catch (e) {
      social.say(te(e));
    }
  }

  $effect(() => {
    if (large) dialog?.showModal();
  });
</script>

{#each m.files as f, i (f.id)}
  {#if isPicture(f)}
    <div class="one"><ChatPicture {m} index={i} onopen={active ? () => open(i) : null} /></div>
  {:else}
    <div class="one file">
      <Icon kind="archive" size={22} />
      <span class="about"><b title={f.name}>{f.name}</b><span>{formatBytes(f.size)}</span></span>
      {#if active}
        <button
          class="borderless"
          disabled={saving >= 0}
          title={t("chat.file.save")}
          aria-label={t("chat.file.save.name", f.name)}
          onclick={() => save(i)}><Icon kind={saving === i ? "clock" : "download"} size={18} /></button>
      {/if}
    </div>
  {/if}
{/each}
{#if m.link}
  {@const link = m.link}
  <!-- the address is always there: title and text are only what the sender says about it -->
  <div class="card">
    <b>{link.title}</b>
    {#if link.description}<span>{link.description}</span>{/if}
    {#if active}
      <button class="host" title={link.url} onclick={() => onlink(link.url)}><Icon kind="globe" size={13} /> {hostOf(link.url)}</button>
    {:else}
      <span class="host">{hostOf(link.url)}</span>
    {/if}
  </div>
{/if}

{#if large}
  {@const f = m.files[large.index]}
  <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_noninteractive_element_interactions -->
  <dialog
    bind:this={dialog}
    aria-label={f.name}
    onclose={() => (large = null)}
    onclick={(e) => {
      if (e.target === dialog) dialog.close();
    }}
    onkeydown={(e) => e.stopPropagation()}>
    <img src={large.url} alt={f.name} />
    <div class="under">
      <span>{f.name} · {f.width} × {f.height} · {formatBytes(f.size)}</span>
      <button disabled={saving >= 0} onclick={() => save(large!.index)}><Icon kind="download" size={15} /> {t("chat.file.save")}</button>
      <button onclick={() => dialog?.close()}>{t("common.close")}</button>
    </div>
  </dialog>
{/if}

<style>
  .one {
    margin: 2px 0 6px;
  }
  .file {
    display: flex;
    align-items: center;
    gap: 10px;
    min-width: 220px;
    padding: 7px 8px 7px 10px;
    border-radius: 6px;
    background: color-mix(in srgb, var(--bg) 35%, transparent);
  }
  .about {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    font-size: 12px;
  }
  .about b {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 13.5px;
  }
  .file button {
    flex: none;
    width: 32px;
    height: 32px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .card {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 3px;
    margin: 2px 0 6px;
    padding: 7px 10px;
    border-left: 3px solid var(--accent);
    border-radius: 4px;
    font-size: 12.5px;
    line-height: 1.4;
    overflow-wrap: anywhere;
    background: color-mix(in srgb, var(--bg) 35%, transparent);
  }
  .card b {
    font-size: 13.5px;
  }
  .host {
    min-height: 0;
    padding: 0;
    text-align: left;
    font-size: 12px;
    color: var(--accent-hover);
    background: none;
    border: none;
    clip-path: none;
  }
  dialog {
    max-width: 94vw;
    max-height: 94vh;
    padding: 12px;
    color: var(--text);
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: 9px;
  }
  dialog::backdrop {
    background: rgba(0, 0, 0, 0.75);
  }
  dialog img {
    display: block;
    max-width: calc(94vw - 26px);
    max-height: calc(94vh - 80px);
    margin: 0 auto;
    object-fit: contain;
  }
  .under {
    display: flex;
    align-items: center;
    gap: 10px;
    margin-top: 10px;
    font-size: 12.5px;
  }
  .under span {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    color: var(--muted);
  }
</style>
