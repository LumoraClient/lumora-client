<script lang="ts">
  // The safety number of a friend: both see the same one when the keys really belong to them. It may have changed; it is
  // then accepted only by the player, and never when the server shows something outdated or unsigned.
  import { untrack } from "svelte";
  import { devices, type Decision, type Safety } from "../../lib/devices";
  import { longDay, social } from "../../lib/social.svelte";
  import { t, te } from "../../lib/i18n";
  import type { SocialForm } from "./SocialDialog.svelte";

  let { uuid, name, onform }: { uuid: string; name: string; onform: (f: SocialForm) => void } = $props();

  const keys = $derived(social.state?.devices);
  const ready = $derived(social.online && keys?.standing === "active");
  /** What is shown belongs to this; anything new is asked for again. */
  const wanted = $derived(ready ? `${social.me} ${uuid} ${keys?.revision}` : "");
  let found = $state.raw<{ of: string; safety: Safety } | null>(null);
  let failure = $state("");
  const safety = $derived(found?.of === uuid ? found.safety : null);

  $effect(() => {
    const run = wanted;
    failure = "";
    if (!run) {
      found = null;
      return;
    }
    const of = uuid;
    untrack(() => devices(social.me).safety(of)).then(
      (s) => {
        if (run === wanted) found = { of, safety: s };
      },
      (e) => {
        if (run === wanted) failure = te(e);
      },
    );
  });

  function ask(title: string, text: string, action: string, decision: Decision, danger = false) {
    const of = uuid;
    const number = safety?.number;
    if (!number) return;
    onform({
      kind: "device",
      title,
      text,
      name: null,
      danger,
      action,
      run: async () => {
        const s = await devices(social.me).decide(of, number, decision);
        found = { of, safety: s };
      },
    });
  }
</script>

{#snippet keep(primary: boolean)}
  <button
    class="wide"
    class:primary
    onclick={() => ask(t("devices.safety.keep"), t("devices.safety.keep.sure", name), t("devices.safety.keep"), "kept", !primary)}>
    {t("devices.safety.keep")}
  </button>
{/snippet}

<div class="section">{t("devices.safety")}</div>
{#if !ready}
  <div class="note">{t("devices.safety.own_missing")}</div>
{:else if failure}
  <div class="note">{failure}</div>
{:else if !safety}
  <div class="note">{t("common.loading")}</div>
{:else if safety.state === "none"}
  <div class="note">{t("devices.safety.none")}</div>
{:else if safety.state === "hidden"}
  <div class="warn">{t("devices.safety.hidden", name)}</div>
{:else if safety.state === "rollback"}
  <div class="warn">{t("devices.safety.rollback", name)}</div>
{:else if safety.state === "invalid"}
  <div class="warn">{t("devices.safety.invalid", name)}</div>
{:else}
  {#if safety.state === "changed"}
    <div class="warn" role="status">
      {t("devices.safety.changed", name)}
      {#if safety.wasVerified}<b>{t("devices.safety.changed.verified")}</b>{/if}
    </div>
  {:else if safety.state === "back"}
    <div class="warn" role="status">
      {t("devices.safety.back", name)}
      {#if safety.wasVerified}<b>{t("devices.safety.changed.verified")}</b>{/if}
    </div>
  {/if}
  {#if safety.number && safety.state === "back"}
    <!-- without the number: it belongs to the other keys, which the server does not show any more -->
    {@render keep(true)}
  {:else if safety.number}
    <div class="number">{#each safety.number.match(/\d{1,5}/g) ?? [] as part, i (i)}<span>{part}</span>{/each}</div>
    {#if safety.state === "same" && safety.verified}
      <div class="note">{t("devices.safety.verified")}</div>
      <button
        class="wide"
        onclick={() => ask(t("devices.safety.forget"), t("devices.safety.forget.text", name), t("devices.safety.forget"), "notCompared")}>
        {t("devices.safety.forget")}
      </button>
    {:else}
      <div class="note">
        {t("devices.safety.hint")}
        {#if safety.state !== "same"}{t("devices.safety.hint.new")}{/if}
      </div>
      <button
        class="wide"
        onclick={() => ask(t("devices.safety.compare"), t("devices.safety.compare.sure"), t("devices.safety.compare"), "compared")}>
        {t("devices.safety.compare")}
      </button>
      {#if safety.state === "changed"}{@render keep(false)}{/if}
      {#if safety.state !== "same"}
        <button
          class="wide"
          onclick={() => ask(t("devices.safety.accept"), t("devices.safety.accept.sure", name), t("devices.safety.accept"), "accepted", true)}>
          {t("devices.safety.accept")}
        </button>
      {/if}
    {/if}
  {:else}
    <div class="note">{t("devices.safety.own_missing")}</div>
  {/if}
  {#if safety.since}<div class="note">{t("devices.safety.since", longDay(safety.since))}</div>{/if}
{/if}
<div class="note">{t("devices.safety.encrypted")}</div>

<style>
  .section {
    padding: 16px 0 8px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .note {
    margin-top: 4px;
    font-size: 12px;
    line-height: 1.45;
    color: var(--muted);
  }
  .warn {
    margin-bottom: 8px;
    font-size: 13px;
    line-height: 1.45;
    color: var(--warn);
    overflow-wrap: anywhere;
  }
  .number {
    display: grid;
    margin-top: 8px;
    grid-template-columns: repeat(4, 1fr);
    gap: 4px 8px;
    font-family: monospace;
    font-size: 14.5px;
    user-select: text;
  }
  .wide {
    width: 100%;
    margin-top: 8px;
  }
</style>
