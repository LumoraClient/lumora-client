<script lang="ts">
  import { t, te } from "../lib/i18n";
  import { api, type AccountList } from "../lib/api";
  import LoginDialog from "../components/LoginDialog.svelte";

  let { accounts, onchange }: { accounts: AccountList; onchange: (l: AccountList) => void } = $props();
  let error = $state<string | null>(null);
  let busy = $state(false);
  let signingIn = $state(false);

  function loginClosed(list?: AccountList) {
    signingIn = false;
    if (list) onchange(list);
  }

  async function run(action: () => Promise<AccountList>) {
    busy = true;
    error = null;
    try {
      onchange(await action());
    } catch (e) {
      error = te(e);
    } finally {
      busy = false;
    }
  }

  function remove(uuid: string, name: string) {
    if (confirm(t("account.remove.confirm", name))) {
      run(() => api.remove(uuid));
    }
  }

  function lastUsed(ms: number): string {
    return ms > 0 ? t("account.last_used", new Date(ms).toLocaleDateString()) : "";
  }
</script>

<div class="head">
  <div>
    <h2>{t("account.accounts")}</h2>
    <p class="muted">{t("account.accounts.hint")}</p>
  </div>
  <button class="primary" disabled={busy} onclick={() => (signingIn = true)}>
    {accounts.accounts.length === 0 ? t("account.sign_in_microsoft") : t("account.add")}
  </button>
</div>

{#if signingIn}<LoginDialog onclose={loginClosed} />{/if}

{#if error}<p class="error">{error}</p>{/if}

{#if accounts.accounts.length === 0}
  <div class="card">
    <h3>{t("account.none")}</h3>
    <p class="muted">{t("account.none.text")}</p>
  </div>
{:else}
  <div class="list">
    {#each accounts.accounts as a (a.uuid)}
      <div class="card row">
        <div class="who">
          <strong>{a.username}</strong>
          {#if a.uuid === accounts.active}<span class="chip">{t("account.active_chip")}</span>{/if}
          <div class="muted small">{lastUsed(a.lastUsed)}</div>
        </div>
        {#if a.uuid !== accounts.active}
          <button disabled={busy} onclick={() => run(() => api.setActive(a.uuid))}>{t("account.switch")}</button>
        {/if}
        <button class="danger" disabled={busy} onclick={() => remove(a.uuid, a.username)}>{t("account.sign_out")}</button>
      </div>
    {/each}
  </div>
{/if}

<style>
  .head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 16px;
  }

  h2 {
    font-size: 22px;
  }

  .list {
    display: flex;
    flex-direction: column;
    gap: 10px;
    margin-top: 16px;
  }

  .row {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 14px 18px;
  }

  .who {
    flex: 1;
  }

  .small {
    font-size: 12px;
    margin-top: 3px;
  }

  h3 {
    font-size: 15px;
  }
</style>
