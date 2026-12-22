<script lang="ts" module>
  import type { Friend, GroupFields, RoleFields } from "../../lib/social.svelte";

  export type SocialForm =
    | { kind: "friend" }
    | { kind: "group"; title: string; value: GroupFields; action: string; save: (v: GroupFields) => Promise<unknown> }
    /** `fixed`: owner and member role, their rights cannot change. */
    | { kind: "role"; title: string; value: RoleFields; fixed: boolean; action: string; save: (v: RoleFields) => Promise<unknown> }
    | { kind: "pick"; title: string; friends: Friend[]; pick: (f: Friend) => Promise<unknown> }
    | { kind: "confirm"; title: string; text: string; action: string; run: () => void };
</script>

<script lang="ts">
  // Dialogs of the Social page (SocialDialogs.java): add a friend, create or edit a group or role, choose a friend,
  // confirm. Enter confirms, Escape cancels; the dialog stays open with the server's reason when an action fails.
  import { t, te } from "../../lib/i18n";
  import {
    COLORS,
    GROUP_DESCRIPTION_MAX,
    GROUP_NAME_MAX,
    ICONS,
    presenceText,
    rgb,
    ROLE_NAME_MAX,
    social,
    symbol,
  } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import ToggleSwitch from "../ToggleSwitch.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import SocialRow from "./SocialRow.svelte";

  let { form, onclose }: { form: SocialForm; onclose: () => void } = $props();

  // svelte-ignore state_referenced_locally
  const start = form.kind === "group" || form.kind === "role" ? form.value : null;
  let name = $state(start?.name ?? "");
  let description = $state(start && "description" in start ? start.description : "");
  let icon = $state(start?.icon ?? "circle");
  let color = $state(start?.color ?? COLORS[0]);
  let manage = $state(start && "manage" in start ? start.manage : false);
  let chosen = $state.raw<Friend | null>(null);
  let error = $state("");
  let busy = $state(false);

  const title = $derived(form.kind === "friend" ? t("social.add_friend") : form.title);
  const action = $derived(form.kind === "friend" ? t("social.add_friend.send") : form.kind === "pick" ? t("common.add") : form.action);

  /** What is missing, or the action to run. */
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
        const { save, value } = form;
        return n ? () => save({ id: value.id, name: n, icon, color, manage }) : t("social.role.name_required");
      }
      case "pick": {
        const pick = form.pick;
        const f = chosen;
        return f ? () => pick(f) : t("social.pick.required");
      }
      case "confirm": {
        const run = form.run;
        return async () => run();
      }
    }
  }

  async function submit(e: SubmitEvent) {
    e.preventDefault();
    if (busy) return;
    const s = submission();
    error = typeof s === "string" ? s : "";
    if (typeof s === "string") return;
    busy = true;
    try {
      await s();
      onclose();
    } catch (ex) {
      error = te(ex);
    } finally {
      busy = false;
    }
  }

  function first(el: HTMLElement) {
    el.focus();
    if (el instanceof HTMLInputElement) el.select();
  }
</script>

<svelte:window onkeydown={(e) => e.key === "Escape" && onclose()} />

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
  <div class="colors">
    {#each COLORS as c (c)}
      <button type="button" class="color" class:on={c === color} style:--c={rgb(c)} aria-label={rgb(c)} aria-pressed={c === color} onclick={() => (color = c)}></button>
    {/each}
  </div>
{/snippet}

<div class="backdrop" role="presentation">
  <div class="dialog card" role="dialog" aria-modal="true" aria-label={title}>
    <form onsubmit={submit}>
      <div class="title">{title}</div>
      {#if form.kind === "friend"}
        <label class="caption" for="social-name">{t("social.minecraft_name")}</label>
        <input id="social-name" use:first bind:value={name} maxlength="16" spellcheck="false" autocomplete="off" placeholder={t("social.minecraft_name.placeholder")} />
        <div class="hint">{t("social.add_friend.hint")}</div>
      {:else if form.kind === "group"}
        <label class="caption" for="social-name">{t("social.field.name")}</label>
        <input id="social-name" use:first bind:value={name} maxlength={GROUP_NAME_MAX} autocomplete="off" placeholder={t("social.group.name.placeholder")} />
        <label class="caption" for="social-text">{t("social.field.description")}</label>
        <textarea id="social-text" bind:value={description} maxlength={GROUP_DESCRIPTION_MAX} rows="3"></textarea>
        {@render look()}
      {:else if form.kind === "role"}
        <label class="caption" for="social-name">{t("social.field.name")}</label>
        <input id="social-name" use:first bind:value={name} maxlength={ROLE_NAME_MAX} autocomplete="off" placeholder={t("social.role.name.placeholder")} />
        {@render look()}
        {#if !form.fixed}
          <div class="caption">{t("social.field.rights")}</div>
          <div class="rights">
            <div class="hint">{t("social.role.manage")}</div>
            <ToggleSwitch checked={manage} title={t("social.field.rights")} onchange={(on) => (manage = on)} />
          </div>
        {/if}
      {:else if form.kind === "pick"}
        <div class="hint">{t("social.pick.friends_only")}</div>
        {#if form.friends.length === 0}
          <div class="hint">{t("social.pick.none")}</div>
        {:else}
          <div class="friends" role="list">
            {#each form.friends as f (f.uuid)}
              <SocialRow title={f.name} subtitle={presenceText(f.presence)} selected={chosen?.uuid === f.uuid} onclick={() => (chosen = f)}>
                {#snippet picture()}<PlayerFace uuid={f.uuid} name={f.name} size={40} />{/snippet}
              </SocialRow>
            {/each}
          </div>
        {/if}
      {:else}
        <div class="text">{form.text}</div>
      {/if}
      <div class="error" role="alert">{error}</div>
      <div class="buttons">
        <button type="button" onclick={onclose}>{t("common.cancel")}</button>
        {#if form.kind === "confirm"}
          <button type="submit" class="primary" use:first disabled={busy}>{action}</button>
        {:else}
          <button type="submit" class="primary" disabled={busy}>{action}</button>
        {/if}
      </div>
    </form>
  </div>
</div>

<style>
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
  .rights {
    display: flex;
    align-items: flex-start;
    gap: 12px;
  }
  .rights .hint {
    flex: 1;
  }
  .friends {
    max-height: 320px;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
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
