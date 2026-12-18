<script lang="ts">
  import { t } from "../lib/i18n";
  import { api, isUiError, type AccountList } from "../lib/api";

  let { accounts, onchange }: { accounts: AccountList; onchange: (l: AccountList) => void } = $props();
  let error = $state<string | null>(null);
  let busy = $state(false);

  async function run(action: () => Promise<AccountList>) {
    busy = true;
    error = null;
    try {
      onchange(await action());
    } catch (e) {
      error = isUiError(e) ? t(e.key) : t("common.failed");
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

<h2>{t("account.accounts")}</h2>
<p class="muted">{t("account.accounts.hint")}</p>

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
