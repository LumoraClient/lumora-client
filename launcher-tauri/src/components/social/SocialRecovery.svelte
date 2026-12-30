<script lang="ts">
  // A new recovery key: shown this one time to be written down, then three groups are asked for. Only then it replaces
  // the old one. It is forgotten as soon as this closes; it reaches clipboard and printer only by a click.
  import { onMount } from "svelte";
  import { devices } from "../../lib/devices";
  import { t, te } from "../../lib/i18n";
  import { social } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";

  /** `old`: identities from before are here, and confirming deletes them. */
  let { replaces, old, onclose }: { replaces: boolean; old: boolean; onclose: (saved: boolean) => void } = $props();

  const api = devices(social.me);
  let groups = $state.raw<string[]>([]);
  let asked = $state.raw<number[]>([]);
  let typed = $state<string[]>([]);
  let checking = $state(false);
  let copyable = $state(false);
  let copied = $state(false);
  let busy = $state(false);
  let error = $state("");

  onMount(() => {
    let closed = false;
    run(async () => {
      const key = await api.newRecovery();
      if (closed) return;
      ({ groups, asked, copy: copyable } = key);
      typed = asked.map(() => "");
    });
    return () => {
      closed = true;
      groups = [];
      typed = [];
      api.dropRecovery().catch(() => {});
    };
  });

  async function run(work: () => Promise<unknown>) {
    if (busy) return;
    busy = true;
    error = "";
    try {
      await work();
    } catch (e) {
      error = te(e);
    }
    busy = false;
  }

  async function copy() {
    await api.copyRecovery();
    copied = true;
  }

  function confirm(e: SubmitEvent) {
    e.preventDefault();
    run(async () => {
      await api.confirmRecovery(typed, old);
      onclose(true);
    });
  }

  const focus = (el: HTMLElement) => el.focus();
</script>

<h3>{t("devices.recovery.new")}</h3>
{#if checking}
  <form onsubmit={confirm}>
    <p>{t("devices.recovery.check")}</p>
    <div class="asked">
      {#each asked as n, i (n)}
        <label>
          {t("devices.recovery.group", n + 1)}
          {#if i === 0}
            <input use:focus bind:value={typed[i]} maxlength="8" spellcheck="false" autocomplete="off" autocapitalize="off" />
          {:else}
            <input bind:value={typed[i]} maxlength="8" spellcheck="false" autocomplete="off" autocapitalize="off" />
          {/if}
        </label>
      {/each}
    </div>
    {#if old}<p class="warned">{t("devices.recovery.old")}</p>{/if}
    <div class="error" role="alert">{error}</div>
    <div class="buttons">
      <button type="submit" class="primary" disabled={busy || typed.some((x) => !x.trim())}>{t("devices.recovery.confirm")}</button>
      <button type="button" disabled={busy} onclick={() => ((checking = false), (error = ""))}>{t("devices.recovery.back")}</button>
    </div>
  </form>
{:else}
  <p>{t("devices.recovery.write")}</p>
  {#if replaces}<p>{t("devices.recovery.replaces")}</p>{/if}
  {#if groups.length > 0}
    <ol class="key">
      {#each groups as g, i (i)}<li><span class="muted">{i + 1}</span> <code>{g}</code></li>{/each}
    </ol>
  {:else if busy}
    <p class="muted">{t("common.loading")}</p>
  {/if}
  <div class="buttons">
    {#if copyable}
      <button disabled={busy} onclick={() => run(copy)}><Icon kind="copy" size={16} /> {t("devices.recovery.copy")}</button>
    {/if}
    <button disabled={busy || !groups.length} onclick={() => run(api.printRecovery)}>{t("devices.recovery.print")}</button>
  </div>
  <div class="muted">{t("devices.recovery.no_file")}</div>
  <div class="muted" role="status">{copied ? t("devices.recovery.copied") : ""}</div>
  <div class="error" role="alert">{error}</div>
  <div class="buttons">
    <button class="primary" disabled={busy || !groups.length} onclick={() => ((checking = true), (error = ""))}>
      {t("devices.recovery.written")}
    </button>
    <button onclick={() => onclose(false)}>{t("devices.recovery.later")}</button>
  </div>
{/if}

<!-- the only thing on the paper -->
{#if groups.length > 0}
  <div class="lumora-sheet" aria-hidden="true">
    <h1>{t("devices.recovery.sheet", social.state?.me.name ?? "")}</h1>
    <p>{t("devices.recovery.sheet.text")}</p>
    <ol>
      {#each groups as g, i (i)}<li>{i + 1}: <code>{g}</code></li>{/each}
    </ol>
  </div>
{/if}

<style>
  .warned {
    color: var(--warn);
  }
  h3 {
    margin: 0 0 10px;
    font-size: 15px;
    font-weight: 700;
  }
  p {
    margin: 0 0 12px;
  }
  .key {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(104px, 1fr));
    gap: 8px;
    margin: 0 0 14px;
    padding: 14px;
    list-style: none;
    border: 1px solid var(--border);
    border-radius: 7px;
    background: var(--surface-2);
  }
  .key li {
    display: flex;
    align-items: baseline;
    gap: 8px;
  }
  .key .muted {
    width: 18px;
    font-size: 11.5px;
    text-align: right;
  }
  .key code {
    font-size: 17px;
    letter-spacing: 1px;
    user-select: none;
  }
  .asked {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
  }
  .asked label {
    display: flex;
    flex-direction: column;
    gap: 5px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .asked input {
    width: 130px;
    font-size: 15px;
  }
  .buttons {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin: 8px 0;
  }
  .buttons button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .error {
    min-height: 18px;
  }
  .lumora-sheet {
    display: none;
  }
  @media print {
    :global(body:has(.lumora-sheet) *) {
      visibility: hidden !important;
    }
    .lumora-sheet,
    .lumora-sheet :global(*) {
      visibility: visible !important;
    }
    .lumora-sheet {
      display: block;
      position: fixed;
      inset: 0;
      z-index: 1000;
      padding: 20mm;
      font-size: 14pt;
      color: #000;
      background: #fff;
    }
    .lumora-sheet code {
      font-size: 17pt;
      letter-spacing: 1pt;
    }
  }
</style>
