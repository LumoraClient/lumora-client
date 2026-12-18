<script lang="ts">
  import { t } from "../lib/i18n";
  import type { AccountList } from "../lib/api";

  let { accounts, sessionError }: { accounts: AccountList; sessionError: string | null } = $props();
  let active = $derived(accounts.accounts.find((a) => a.uuid === accounts.active));
</script>

<section class="hero card">
  <h1>LUMORA</h1>
  {#if active}
    <p>{t("account.signed_in_as", active.username)}</p>
    {#if sessionError}<p class="error">{sessionError}</p>{/if}
  {:else}
    <p class="muted">{t("account.signed_out")}</p>
  {/if}
</section>

<style>
  .hero {
    padding: 34px;
    background: linear-gradient(135deg, color-mix(in srgb, var(--accent-deep) 45%, var(--surface)), var(--surface) 70%);
  }

  h1 {
    font-size: 34px;
    background: linear-gradient(90deg, var(--accent), var(--accent-2));
    -webkit-background-clip: text;
    background-clip: text;
    color: transparent;
  }

  p {
    margin: 12px 0 0;
    font-size: 15px;
  }
</style>
