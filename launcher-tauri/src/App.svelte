<script lang="ts">
  import { onMount } from "svelte";
  import { t, te } from "./lib/i18n";
  import { api, type AccountList, type AppInfo } from "./lib/api";
  import logo from "../../launcher-app/src/main/resources/lumora/icon-64.png";
  import HomePage from "./pages/HomePage.svelte";
  import AccountPage from "./pages/AccountPage.svelte";
  import { play } from "./lib/play.svelte";

  // Only pages that already work are listed; the others follow with the next stages.
  const pages = [
    { id: "home", label: "nav.home_page" },
    { id: "account", label: "nav.account" },
  ] as const;
  type PageId = (typeof pages)[number]["id"];

  let page = $state<PageId>("home");
  let accounts = $state<AccountList>({ active: null, accounts: [] });
  let info = $state<AppInfo | null>(null);
  let sessionError = $state<string | null>(null);

  async function checkSession() {
    sessionError = null;
    try {
      await api.ensureSession();
    } catch (e) {
      sessionError = te(e);
    }
  }

  function accountsChanged(l: AccountList) {
    accounts = l;
    checkSession();
  }

  async function refresh() {
    accounts = await api.accounts();
  }

  onMount(async () => {
    info = await api.appInfo();
    await play.init();
    await refresh();
    await checkSession();
  });
</script>

<div class="shell">
  <nav class="rail">
    <div class="brand">
      <img src={logo} alt="" width="32" height="32" />
      <span>LUMORA</span>
    </div>
    {#each pages as p}
      <button class="nav" class:active={page === p.id} onclick={() => (page = p.id)}>{t(p.label)}</button>
    {/each}
    <div class="grow"></div>
    {#if info}<div class="version muted">{t("common.version")} {info.version}</div>{/if}
  </nav>
  <main>
    {#if page === "home"}
      <HomePage {accounts} {sessionError} />
    {:else if page === "account"}
      <AccountPage {accounts} onchange={accountsChanged} />
    {/if}
  </main>
</div>

<style>
  .shell {
    display: flex;
    height: 100%;
  }

  .rail {
    width: 210px;
    display: flex;
    flex-direction: column;
    gap: 4px;
    padding: 16px 12px;
    background: var(--surface);
    border-right: 1px solid var(--border);
  }

  .brand {
    display: flex;
    align-items: center;
    gap: 10px;
    font-family: var(--display);
    font-size: 18px;
    margin: 0 4px 18px;
  }

  .brand img {
    image-rendering: pixelated;
  }

  .nav {
    text-align: left;
    border-color: transparent;
    background: transparent;
    font-family: var(--display);
    font-size: 13px;
  }

  .nav.active {
    background: color-mix(in srgb, var(--accent) 20%, transparent);
    border-color: color-mix(in srgb, var(--accent) 55%, transparent);
    color: var(--accent-text);
  }

  .grow {
    flex: 1;
  }

  .version {
    font-size: 12px;
    padding: 0 6px;
  }

  main {
    flex: 1;
    overflow: auto;
    padding: 28px 32px;
    background: radial-gradient(1200px 500px at 85% -10%, color-mix(in srgb, var(--accent-deep) 28%, transparent), transparent 70%);
  }
</style>
