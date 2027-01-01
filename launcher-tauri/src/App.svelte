<script lang="ts">
  // Launcher window as in the Swing launcher (LauncherWindow): navigation rail on the left, the page in the middle
  // (fading in), the play bar at the bottom, on a deep navy backdrop with one soft accent light at the top right.
  import { onDestroy, onMount } from "svelte";
  import { getCurrentWebview } from "@tauri-apps/api/webview";
  import type { UnlistenFn } from "@tauri-apps/api/event";
  import { importFlow } from "./lib/importFlow.svelte";
  import ImportFlow from "./components/ImportFlow.svelte";
  import { t, te } from "./lib/i18n";
  import { api, type AccountList, type QuickPlay, type QuickPlayServer } from "./lib/api";
  import { applyAppearance } from "./lib/theme";
  import { play } from "./lib/play.svelte";
  import FriendsSidebar from "./components/social/FriendsSidebar.svelte";
  import NavRail, { type NavEntry } from "./components/NavRail.svelte";
  import PlayBar from "./components/PlayBar.svelte";
  import LoginDialog from "./components/LoginDialog.svelte";
  import MessageDialog from "./components/MessageDialog.svelte";
  import InstancePicker from "./components/InstancePicker.svelte";
  import CreateInstanceDialog from "./components/CreateInstanceDialog.svelte";
  import type { PlayEvent } from "./lib/api";
  import HomePage from "./pages/HomePage.svelte";
  import AccountPage from "./pages/AccountPage.svelte";
  import LibraryPage from "./pages/LibraryPage.svelte";
  import NewsPage from "./pages/NewsPage.svelte";
  import ArticleView from "./components/ArticleView.svelte";
  import SocialPage from "./pages/SocialPage.svelte";
  import { news } from "./lib/news.svelte";
  import { social, type Friend } from "./lib/social.svelte";
  import { launcherUpdate } from "./lib/launcherUpdate.svelte";
  import InstancesPage from "./pages/InstancesPage.svelte";
  import DiscoverPage from "./pages/DiscoverPage.svelte";
  import { builds } from "./lib/builds.svelte";
  import SettingsPage from "./pages/SettingsPage.svelte";
  import CrashesPage from "./pages/CrashesPage.svelte";
  import DiagnosticsPage from "./pages/DiagnosticsPage.svelte";
  import LogsPage from "./pages/LogsPage.svelte";
  import { diagnostics } from "./lib/diagnostics";
  import { listen } from "@tauri-apps/api/event";
  import { settings as settingsApi } from "./lib/settings";
  import type { ProjectType } from "./lib/content";
  import type { InstanceInfo } from "./lib/api";

  // The pages of the Swing launcher's rail, in its order; each appears as soon as it is ported.
  const ALL: NavEntry[] = [
    { kind: "item", id: "home", label: t("nav.home_page"), icon: "home" },
    { kind: "item", id: "instances", label: t("nav.instances"), icon: "cube" },
    { kind: "item", id: "browser", label: t("nav.browser"), icon: "compass" },
    { kind: "item", id: "library", label: t("nav.library"), icon: "puzzle" },
    { kind: "item", id: "account", label: t("nav.account"), icon: "user" },
    { kind: "item", id: "settings", label: t("nav.settings"), icon: "gear" },
    { kind: "separator" },
    { kind: "item", id: "social", label: t("nav.social"), icon: "users" },
    { kind: "glue" },
    { kind: "item", id: "crashes", label: t("nav.crashes"), icon: "alert" },
  ];
  /** Pages that are a tab of another one: that page and its tab. */
  const TABS: Record<string, [string, string]> = { performance: ["settings", "performance"], builds: ["settings", "builds"], servers: ["browser", "servers"] };
  // not on the rail: logs and diagnostics (the settings page and the play bar open them) and news (the start page does)
  const READY = new Set(["home", "library", "performance", "builds", "news", "social", "servers", "instances", "browser", "account", "settings", "crashes", "logs", "diagnostics"]);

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
  const shown = visible();
  /** The entries with their marks: unread messages or friends online, unread Lumora news (below the start page's banner). */
  const entries = $derived(
    shown.map((e): NavEntry => {
      if (e.kind !== "item") return e;
      if (e.id === "social") return { ...e, badge: social.badge.count, online: social.badge.quiet };
      if (e.id === "home") return { ...e, dot: news.unseen };
      return e;
    }),
  );

  let page = $state("home");
  /** Tab the page opens on, null for its first one. */
  let tab = $state<string | null>(null);
  let fade = $state(0);
  let accounts = $state<AccountList>({ active: null, accounts: [] });
  let status = $state<string | null>(null);
  let signingIn = $state(false);
  let servers = $state<QuickPlayServer[]>([]);

  function show(id: string) {
    news.close();
    [page, tab] = TABS[id] ?? [id, null];
    fade++;
  }

  $effect(() => {
    if (news.unseen && (page === "home" || page === "news")) news.markSeen();
  });

  /** null until the settings are read: the friends then appear in their width right away. */
  let friendsCollapsed = $state<boolean | null>(null);

  function toggleFriends() {
    friendsCollapsed = !friendsCollapsed;
    settingsApi.set("friendsCollapsed", friendsCollapsed).catch(() => {}); // only for the next start
  }

  function openChat(conv: string) {
    social.select(conv);
    show("social");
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

  /** Join from the connection history (Konto › Verlauf): straight onto the server with Quick Play. */
  function joinServer(address: string) {
    quickStart({ kind: "multiplayer", target: address });
  }

  /** Join from the server page. */
  function joinListed(address: string) {
    quickStart({ kind: "multiplayer", target: address }, { title: "play.already_running.title", text: "servers.join.game_running" });
  }

  /** Join a friend: with the Lumora version the friend plays, if it is on the list. A running game cannot be sent to
   *  another server from outside: the address goes to the clipboard then. */
  async function joinFriend(address: string, version: string) {
    if (play.running.length > 0) {
      await navigator.clipboard.writeText(address).catch(() => {});
      message = { title: t("social.join.title"), text: t("social.join.copied", address), options: [t("common.close")], crash: false, kind: "info" };
      return;
    }
    if (version && play.selected?.minecraftVersion !== version) {
      const i = play.instances.find((x) => x.builtIn && x.kind === "lumora" && x.minecraftVersion === version);
      if (i) await play.choose(i.key);
    }
    quickStart({ kind: "multiplayer", target: address });
  }

  /** Join the world of a friend: only Lumora with the same Minecraft version can. A running game has to do it itself. */
  async function joinWorld(f: Friend) {
    const version = f.world?.version;
    if (!version) return;
    const say = (text: string) => (message = { title: t("social.world.join"), text, options: [t("common.close")], crash: false, kind: "info" });
    if (play.running.length > 0) {
      say(t("social.world.running", f.name));
      return;
    }
    const fits = (x: InstanceInfo) => x.kind === "lumora" && x.minecraftVersion === version;
    if (!play.selected || !fits(play.selected)) {
      const i = play.instances.find((x) => x.builtIn && fits(x));
      if (!i) {
        say(t("social.world.version", f.name, version));
        return;
      }
      await play.choose(i.key);
    }
    quickStart({ kind: "world", target: f.uuid });
  }

  /** Starts the selected instance straight into a world or onto a server (Minecraft Quick Play). */
  function quickStart(q: QuickPlay, running = { title: "social.join.title", text: "history.game_running" }) {
    if (play.running.length > 0 && !(play.selection?.multipleInstances ?? false)) {
      message = { title: t(running.title), text: t(running.text), options: [t("common.close")], crash: false };
      return;
    }
    if (!accounts.active) {
      signingIn = true;
      return;
    }
    play.start(false, q);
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
  let message = $state<{ title: string; text: string; options: string[]; crash: boolean; kind?: "error" | "info"; then?: (index: number) => void } | null>(null);
  let seen: PlayEvent | null = null;
  $effect(() => {
    const e = play.last;
    if (!e || e === seen) return;
    seen = e;
    if (e.state === "failed" && e.error) {
      startFailed(...e.error);
    } else if (e.state === "exited" && e.exitCode !== null && e.exitCode !== 0) {
      showCrash(e.instanceId, e.exitCode, e.crashReport, e.fallback);
    }
  });

  /** A start that failed because of the Lumora build offers the way out. */
  function startFailed(key: string, args: string[]) {
    const title = t("play.failed");
    const text = t(key, ...args);
    if (key === "builds.error.data_newer" || key === "builds.error.no_backup") {
      const backup = key === "builds.error.data_newer";
      const options = [...(backup ? [t("builds.data.backup")] : []), t("builds.data.separate"), t("common.cancel")];
      const again = async (useBackup: boolean) => {
        await builds.dataChoice(useBackup);
        startPlay();
      };
      message = { title, text, options, crash: false, kind: "info", then: (i) => i >= 0 && i < options.length - 1 && again(backup && i === 0) };
    } else if (key === "builds.error.blocked" && args[2]) {
      const [, , instead] = args;
      const again = async () => {
        await builds.use(builds.state?.channel ?? "production", instead, false);
        startPlay();
      };
      const failed = (e: unknown) => (message = { title, text: te(e), options: [t("common.close")], crash: false });
      message = { title, text, options: [t("builds.fallback.use", instead), t("builds.open"), t("common.close")], crash: false, then: (i) => (i === 0 ? again().catch(failed) : i === 1 && show("builds")) };
    } else if (key.startsWith("builds.error.")) {
      message = { title, text, options: [t("builds.open"), t("common.close")], crash: false, then: (i) => i === 0 && show("builds") };
    } else {
      message = { title, text, options: [t("common.close")], crash: false };
    }
  }

  /** showCrashDialog: headline, exception, likely cause and tips of the report, then view / start again / close. */
  async function showCrash(instance: string, code: number, file: string | null, fallback: string | null) {
    let text = `${t("crash.dialog.exited")} (Code ${code})`;
    if (file) {
      try {
        const r = await diagnostics.crashLoad(instance, file);
        text = `${r.description} (Code ${code})`;
        if (r.exception) text += `\n\n${r.exception}`;
        const s = r.suspects[0];
        if (s) text += `\n\n${t("crash.dialog.cause")} ${s.name}\n(${s.reason})`;
        for (const h of r.hints) text += `\n\n${t("crash.dialog.tip")} ${h.title}: ${h.advice}`;
      } catch {
        // the short text stays
      }
    }
    if (fallback) {
      const channel = builds.state?.channel ?? "production";
      message = {
        title: t("crash.dialog.title"),
        text: `${text}\n\n${t("builds.fallback", fallback)}`,
        options: [t("builds.fallback.use", fallback), t("crash.dialog.view"), t("common.close")],
        crash: false,
        then: async (i) => {
          if (i === 1) show("crashes");
          if (i !== 0) return;
          try {
            await builds.use(channel, fallback);
          } catch (e) {
            message = { title: t("nav.builds"), text: te(e), options: [t("common.close")], crash: false };
          }
        },
      };
      return;
    }
    message = { title: t("crash.dialog.title"), text, options: [t("crash.dialog.view"), t("crash.dialog.restart"), t("common.close")], crash: true };
  }

  function messageChosen(i: number) {
    const { crash, then } = message ?? {};
    message = null;
    then?.(i);
    if (crash && i === 0) show("crashes");
    else if (crash && i === 1) startPlay();
  }

  /** Crash page: start (or repair) a crashed instance. */
  async function playCrashed(instance: string, repair: boolean) {
    await play.choose(instance);
    startPlay(repair);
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
  /** Files dropped now belong into the open chat. */
  const toChat = $derived(page === "social" && social.dropped !== null);
  let unlistenDrop: UnlistenFn | null = null;
  let unlistenQuit: UnlistenFn | null = null;
  onDestroy(() => {
    unlistenDrop?.();
    unlistenQuit?.();
  });

  /** Closing (window or tray) while a game runs: ask first, the game keeps running. */
  let quitting = $state(false);

  /** A setting changed that other parts of the window show. */
  function settingChanged(key: string) {
    if (key === "quickPlay") refreshQuickPlay();
    if (key === "unreadBadge") loadBadgeSetting();
    if (key === "multipleInstances" || key === "instances" || key === "visibleProfiles") play.refresh();
  }

  async function loadBadgeSetting() {
    social.unreadBadge = (await settingsApi.get()).values.unreadBadge;
  }

  onMount(async () => {
    applyAppearance(await api.appearance());
    social.init().catch(() => {});
    news.checkUnseen();
    builds.init().catch(() => {});
    unlistenQuit = await listen("quit-requested", () => (quitting = true));
    // Einstellungen › Darstellung › Startseite (pages not ported yet open the start page)
    try {
      const { startPage: start, unreadBadge, checkForUpdates, friendsCollapsed: folded } = (await settingsApi.get()).values;
      social.unreadBadge = unreadBadge;
      friendsCollapsed = folded;
      if (READY.has(start)) show(start);
      if (checkForUpdates) {
        launcherUpdate.check(false);
        builds.auto();
        launcherUpdate.checkComponents();
      }
    } catch {
      // the start page stays
      friendsCollapsed ??= false;
    }
    unlistenDrop = await getCurrentWebview().onDragDropEvent((e) => {
      const p = e.payload;
      if (p.type === "enter") dragging = true;
      else if (p.type === "leave") dragging = false;
      else if (p.type === "drop") {
        dragging = false;
        if (toChat) social.dropped!(p.paths);
        else importFlow.open(p.paths, page === "instances" ? openInstance : null);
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
    selected={page === "news" ? "home" : page}
    onselect={(id) => {
      if (id === "browser") discover = null;
      show(id);
    }} />
  <div class="main">
    <div class="middle">
      <div class="page" class:home={page === "home"}>
        {#key fade}
          <div class="fade">
            {#if page === "home"}
              <HomePage
                uuid={accounts.active}
                {servers}
                onplay={() => startPlay()}
                onpicker={(a) => togglePicker(a, false)}
                onquickplay={quickPlay}
                onnavigate={(p) => READY.has(p) && show(p)} />
            {:else if page === "instances"}
              <InstancesPage
                bind:open={openInstance}
                onplay={(i) => playInstance(i)}
                onrepair={(i) => playInstance(i, true)}
                oncreate={() => (creating = true)}
                ondiscover={showDiscover} />
            {:else if page === "browser"}
              <DiscoverPage request={discover} servers={tab === "servers"} onjoin={joinListed} />
            {:else if page === "account"}
              <AccountPage {accounts} onchange={accountsChanged} onsignin={() => (signingIn = true)} onjoin={joinServer} />
            {:else if page === "settings"}
              <SettingsPage category={tab ?? undefined} onplay={() => startPlay()} onnavigate={(p) => READY.has(p) && show(p)} onchanged={settingChanged} />
            {:else if page === "library"}
              <LibraryPage onquickplay={quickStart} />
            {:else if page === "news"}
              <NewsPage />
            {:else if page === "social"}
              <SocialPage onsignin={() => (signingIn = true)} onjoin={joinFriend} onworld={joinWorld} />
            {:else if page === "crashes"}
              <CrashesPage
                onplay={playCrashed}
                onsignin={() => (signingIn = true)}
                onlibrary={(key) => (READY.has("library") ? show("library") : showInstance(key))}
                onchanged={settingChanged} />
            {:else if page === "diagnostics"}
              <DiagnosticsPage onrepair={() => startPlay(true)} />
            {:else if page === "logs"}
              <LogsPage />
            {/if}
          </div>
        {/key}
      </div>
      {#if page === "home" && friendsCollapsed !== null}
        <FriendsSidebar
          collapsed={friendsCollapsed}
          ontoggle={toggleFriends}
          onchat={openChat}
          onopen={() => show("social")}
          onjoin={joinFriend}
          onworld={joinWorld}
          onsignin={() => (signingIn = true)} />
      {/if}
    </div>
    <PlayBar
      {accounts}
      {status}
      showPlay={page !== "home"}
      onaccount={() => show("account")}
      onsignin={() => (signingIn = true)}
      onpicker={(a) => togglePicker(a, true)}
      onplay={() => startPlay()}
      onlog={() => show("logs")} />
  </div>
</div>

{#if news.article}
  {#key news.article}<ArticleView article={news.article} />{/key}
{/if}
<ImportFlow onopen={showInstance} />
{#if dragging}
  <div class="dropzone" role="presentation">
    <div class="zone card">
      <div class="ztitle">{toChat ? t("chat.file.drop") : page === "instances" && openInstance ? t("drop.title") : t("drop.zone.import")}</div>
      <div class="zhint">{t(toChat ? "chat.file.drop.hint" : "drop.zone.import.hint")}</div>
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
{#if quitting}
  <MessageDialog
    title={t("quit.title")}
    text={t("quit.game_running")}
    kind="warning"
    options={[t("common.close"), t("common.cancel")]}
    onchoose={(i) => {
      quitting = false;
      if (i === 0) settingsApi.quit();
    }} />
{/if}
{#if launcherUpdate.dialog}
  {@const d = launcherUpdate.dialog}
  <MessageDialog title={d.title} text={d.text} kind={d.kind} options={d.options} onchoose={d.onchoose} />
{/if}
{#if message}
  <MessageDialog title={message.title} text={message.text} kind={message.kind} options={message.options} onchoose={messageChosen} />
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

  .middle {
    flex: 1;
    display: flex;
    min-height: 0;
  }

  .page {
    flex: 1;
    min-width: 0;
    overflow: auto;
    padding: 20px 26px 16px;
  }

  /* the banner reaches up to the title bar */
  .page.home {
    padding-top: 0;
    padding-bottom: 0;
  }

  .fade {
    height: 100%;
    animation: page-in 0.22s ease-out;
  }

  /* reduced motion pauses animations; paused at its start this one would stay invisible */
  :global(:root.calm) .fade {
    animation: none;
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
