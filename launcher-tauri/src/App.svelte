<script lang="ts">
  // Launcher window as in the Swing launcher (LauncherWindow): navigation rail on the left, the page in the middle
  // (fading in), the play bar at the bottom, on a deep navy backdrop with one soft accent light at the top right.
  import { onDestroy, onMount } from "svelte";
  import { getCurrentWebview } from "@tauri-apps/api/webview";
  import type { UnlistenFn } from "@tauri-apps/api/event";
  import { importFlow } from "./lib/importFlow.svelte";
  import ImportFlow from "./components/ImportFlow.svelte";
  import { t, te } from "./lib/i18n";
  import { api, type AccountList, type QuickPlayServer } from "./lib/api";
  import { applyAppearance } from "./lib/theme";
  import { play } from "./lib/play.svelte";
  import NavRail, { type NavEntry } from "./components/NavRail.svelte";
  import PlayBar from "./components/PlayBar.svelte";
  import LoginDialog from "./components/LoginDialog.svelte";
  import MessageDialog from "./components/MessageDialog.svelte";
  import InstancePicker from "./components/InstancePicker.svelte";
  import CreateInstanceDialog from "./components/CreateInstanceDialog.svelte";
  import type { PlayEvent } from "./lib/api";
  import HomePage from "./pages/HomePage.svelte";
  import AccountPage from "./pages/AccountPage.svelte";
  import InstancesPage from "./pages/InstancesPage.svelte";
  import DiscoverPage from "./pages/DiscoverPage.svelte";
  import type { ProjectType } from "./lib/content";
  import type { InstanceInfo } from "./lib/api";

  // The pages of the Swing launcher's rail, in its order; each appears as soon as it is ported.
  const ALL: NavEntry[] = [
    { kind: "item", id: "home", label: t("nav.home_page"), icon: "home" },
    { kind: "item", id: "instances", label: t("nav.instances"), icon: "cube" },
    { kind: "item", id: "browser", label: t("nav.browser"), icon: "compass" },
    { kind: "item", id: "performance", label: t("nav.performance"), icon: "chart" },
    { kind: "item", id: "library", label: t("nav.library"), icon: "puzzle" },
    { kind: "item", id: "account", label: t("nav.account"), icon: "user" },
    { kind: "item", id: "settings", label: t("nav.settings"), icon: "gear" },
    { kind: "separator" },
    { kind: "item", id: "social", label: t("nav.social"), icon: "users" },
    { kind: "item", id: "servers", label: t("nav.servers"), icon: "globe" },
    { kind: "glue" },
    { kind: "item", id: "news", label: t("nav.news"), icon: "bell" },
    { kind: "item", id: "crashes", label: t("nav.crashes"), icon: "alert" },
  ];
  const READY = new Set(["home", "instances", "browser", "account"]);

  /** Items of the ported pages; a separator only when both of its groups have an item. */
  function visible(): NavEntry[] {
    const sep = ALL.findIndex((e) => e.kind === "separator");
    const glue = ALL.findIndex((e) => e.kind === "glue");
    const has = (from: number, to: number) => ALL.slice(from, to).some((e) => e.kind === "item" && READY.has(e.id));
    return ALL.filter((e, i) => {
      if (e.kind === "item") return READY.has(e.id);
      if (i === sep) return has(0, sep) && has(sep + 1, glue);
      return true;
    });
  }
  const entries = visible();

  let page = $state("home");
  let fade = $state(0);
  let accounts = $state<AccountList>({ active: null, accounts: [] });
  let status = $state<string | null>(null);
  let signingIn = $state(false);
  let servers = $state<QuickPlayServer[]>([]);

  function show(id: string) {
    page = id;
    fade++;
  }

  async function checkSession() {
    try {
      await api.ensureSession();
      status = null;
    } catch (e) {
      status = te(e);
    }
  }

  function accountsChanged(l: AccountList) {
    accounts = l;
    checkSession();
  }

  function loginClosed(list?: AccountList) {
    signingIn = false;
    if (list) {
      accountsChanged(list);
      const a = list.accounts.find((x) => x.uuid === list.active);
      if (a) status = t("account.signed_in_as", a.username);
    }
  }

  /** Play: without an account the sign-in comes first. */
  function startPlay(repair = false) {
    if (!accounts.active) {
      signingIn = true;
      return;
    }
    play.start(repair);
  }

  function quickPlay(s: QuickPlayServer) {
    if (!accounts.active) {
      signingIn = true;
      return;
    }
    play.start(false, { kind: "multiplayer", target: s.address });
  }

  /** Instance choice: below the banner's arrow, above the play bar's instance button. */
  let picker = $state<{ anchor: HTMLElement; above: boolean } | null>(null);
  let creating = $state(false);
  /** Instance whose page the instances page shows (null: the list). */
  let openInstance = $state<string | null>(null);

  /** What the Discover page shows when it is opened from an instance (content type, instance, project). */
  let discover = $state<{ type: ProjectType; instance: string | null; project: { platform: string; id: string } | null; stamp: number } | null>(null);

  function showDiscover(instance: string, type: ProjectType, project: { platform: string; id: string } | null = null) {
    discover = { type, instance, project, stamp: Date.now() };
    show("browser");
  }

  function showInstance(key: string) {
    openInstance = key;
    show("instances");
  }

  async function playInstance(i: InstanceInfo, repair = false) {
    await play.choose(i.key);
    startPlay(repair);
  }
  function togglePicker(anchor: HTMLElement, above: boolean) {
    picker = picker?.anchor === anchor ? null : { anchor, above };
  }

  /** Start failure (LauncherWindow.error) and crash (showCrashDialog) as modal dialogs, wherever the player is. */
  let message = $state<{ title: string; text: string; options: string[]; restart: boolean } | null>(null);
  let seen: PlayEvent | null = null;
  $effect(() => {
    const e = play.last;
    if (!e || e === seen) return;
    seen = e;
    if (e.state === "failed" && e.error) {
      message = { title: t("play.failed"), text: t(e.error[0], ...e.error[1]), options: [t("common.close")], restart: false };
    } else if (e.state === "exited" && e.exitCode !== null && e.exitCode !== 0) {
      let text = `${t("crash.dialog.exited")} (Code ${e.exitCode})`;
      if (e.crashReport) text += "\n\n" + t("play.status.crash_report", e.crashReport);
      message = { title: t("crash.dialog.title"), text, options: [t("crash.dialog.restart"), t("common.close")], restart: true };
    }
  });

  function messageChosen(i: number) {
    const restart = message?.restart && i === 0;
    message = null;
    if (restart) startPlay();
  }

  async function refreshQuickPlay() {
    try {
      servers = await api.quickPlayServers();
    } catch {
      servers = [];
    }
  }

  // servers added in the game appear after it ended; another version has its own list
  $effect(() => {
    void play.instanceId;
    void play.running.length;
    refreshQuickPlay();
  });

  // files dragged onto the window from outside (Explorer): modpacks, archives, launcher folders, mods and packs
  let dragging = $state(false);
  let unlistenDrop: UnlistenFn | null = null;
  onDestroy(() => unlistenDrop?.());

  onMount(async () => {
    applyAppearance(await api.appearance());
    unlistenDrop = await getCurrentWebview().onDragDropEvent((e) => {
      const p = e.payload;
      if (p.type === "enter") dragging = true;
      else if (p.type === "leave") dragging = false;
      else if (p.type === "drop") {
        dragging = false;
        importFlow.open(p.paths, page === "instances" ? openInstance : null);
      }
    });
    await play.init();
    accounts = await api.accounts();
    await checkSession();
  });
</script>

<div class="window">
  <NavRail
    {entries}
    selected={page}
    onselect={(id) => {
      if (id === "browser") discover = null;
      show(id);
    }} />
  <div class="main">
    <div class="page">
      {#key fade}
        <div class="fade">
          {#if page === "home"}
            <HomePage {servers} onplay={() => startPlay()} onpicker={(a) => togglePicker(a, false)} onquickplay={quickPlay} />
          {:else if page === "instances"}
            <InstancesPage
              bind:open={openInstance}
              onplay={(i) => playInstance(i)}
              onrepair={(i) => playInstance(i, true)}
              oncreate={() => (creating = true)}
              ondiscover={showDiscover} />
          {:else if page === "browser"}
            <DiscoverPage request={discover} />
          {:else if page === "account"}
            <AccountPage {accounts} onchange={accountsChanged} />
          {/if}
        </div>
      {/key}
    </div>
    <PlayBar
      {accounts}
      {status}
      showPlay={page !== "home"}
      onaccount={() => show("account")}
      onsignin={() => (signingIn = true)}
      onpicker={(a) => togglePicker(a, true)}
      onplay={() => startPlay()} />
  </div>
</div>

<ImportFlow onopen={showInstance} />
{#if dragging}
  <div class="dropzone" role="presentation">
    <div class="zone card">
      <div class="ztitle">{page === "instances" && openInstance ? t("drop.title") : t("drop.zone.import")}</div>
      <div class="zhint">{t("drop.zone.import.hint")}</div>
    </div>
  </div>
{/if}
{#if signingIn}
  <LoginDialog onclose={loginClosed} />
{/if}
{#if picker}
  <InstancePicker
    anchor={picker.anchor}
    above={picker.above}
    onclose={() => (picker = null)}
    onselect={(i) => {
      picker = null;
      play.choose(i.key);
    }}
    onplay={async (i) => {
      picker = null;
      await play.choose(i.key);
      startPlay();
    }}
    onopen={(i) => {
      picker = null;
      showInstance(i.key);
    }}
    oncreate={() => {
      picker = null;
      creating = true;
    }}
    onrepair={() => {
      picker = null;
      startPlay(true);
    }} />
{/if}
{#if creating}
  <CreateInstanceDialog
    onclose={() => (creating = false)}
    onmodpack={() => {
      creating = false;
      showDiscover(play.instanceId ?? "", "modpack");
    }}
    oncreated={async (i) => {
      creating = false;
      await play.refresh();
      showInstance(i.key);
    }} />
{/if}
{#if message}
  <MessageDialog title={message.title} text={message.text} options={message.options} onchoose={messageChosen} />
{/if}

<style>
  .dropzone {
    position: fixed;
    inset: 0;
    z-index: 60;
    display: grid;
    place-items: center;
    background: rgba(0, 0, 0, 0.35);
    pointer-events: none;
  }
  .zone {
    padding: 28px 40px;
    border: 2px dashed var(--accent);
    text-align: center;
  }
  .ztitle {
    font-size: 17px;
    font-weight: 700;
    color: var(--accent-hover);
  }
  .zhint {
    margin-top: 4px;
    font-size: 13px;
    color: var(--muted);
  }
  .window {
    display: flex;
    height: 100%;
    background:
      radial-gradient(circle at 95% -10%, color-mix(in srgb, var(--accent) 8%, transparent), transparent 60vmax),
      var(--bg);
  }

  .main {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
  }

  .page {
    flex: 1;
    min-height: 0;
    overflow: auto;
    padding: 20px 26px 16px;
  }

  .fade {
    height: 100%;
    animation: page-in 0.22s ease-out;
  }

  @keyframes page-in {
    from {
      opacity: 0;
      transform: translateY(6px);
    }
    to {
      opacity: 1;
      transform: none;
    }
  }
</style>
