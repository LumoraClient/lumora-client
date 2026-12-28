<script lang="ts">
  // Launcher settings as the Swing launcher's SettingsPage: one tab per category, search, "Erweiterter Modus" for the
  // settings marked "Erweitert". Settings with their own control are sections (icon, title, description, control
  // below), on/off switches compact boxes in two columns. Every change is saved by Rust right away (no save button).
  import { onMount } from "svelte";
  import { t, te, tn, isMac, language } from "../lib/i18n";
  import { applyAppearance } from "../lib/theme";
  import { ACCENT_PRESETS, settings as api, type Settings, type SettingsValues } from "../lib/settings";
  import type { IconKind } from "../lib/icons";
  import Icon from "../components/Icon.svelte";
  import TabBar from "../components/TabBar.svelte";
  import ToggleSwitch from "../components/ToggleSwitch.svelte";
  import { builds, type ChannelId } from "../lib/builds.svelte";
  import { launcherUpdate } from "../lib/launcherUpdate.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";
  import InputDialog from "../components/InputDialog.svelte";
  import StoragePanel from "../components/StoragePanel.svelte";
  import BuildsPage from "./BuildsPage.svelte";
  import PerformancePage from "./PerformancePage.svelte";

  let {
    category: initial = "general",
    onnavigate,
    onchanged,
    onplay,
  }: {
    category?: string;
    /** Opens another page (logs, diagnostics, crashes). */
    onnavigate: (page: string) => void;
    /** A setting changed that other parts of the window show (look, Quick Play, instances). */
    onchanged: (key: string) => void;
    /** Starts the selected instance (builds). */
    onplay: () => void;
  } = $props();

  const CATEGORIES = ["general", "appearance", "game", "performance", "storage", "builds", "chat", "integrations", "debug"];
  /** Tabs with a page of their own; the search leads there. */
  const PAGES = ["performance", "builds"];
  const MIN_MEMORY_MB = 1024;
  const MAX_MEMORY_MB = 65536;
  const REPOSITORY = "LumoraClient/lumora-client";

  /** A setting: switches (`bool`) become boxes, everything else a section with the control `id` renders. */
  interface Setting {
    id: string;
    cat: string;
    icon: IconKind;
    title: string;
    desc: string | null;
    adv: boolean;
    bool?: { get: () => boolean; set: (on: boolean) => void; disabled?: boolean };
    wide?: boolean;
  }

  let s = $state<Settings | null>(null);
  // svelte-ignore state_referenced_locally
  let category = $state(CATEGORIES.includes(initial) ? initial : "general");
  let query = $state("");
  let message = $state<{ title: string; text: string; kind: "error" | "info" | "warning"; options: string[]; onchoose: (i: number) => void } | null>(null);
  let input = $state<{ title: string; text: string; value: string; multiline: boolean; onclose: (v: string | null) => void } | null>(null);
  let cfKey = $state("");
  let cfState = $state<{ text: string; tone: "ok" | "fail" | "muted" } | null>(null);
  let storage = $state<{ refresh: () => Promise<void> }>();

  const v = $derived(s?.values as SettingsValues | undefined);

  onMount(async () => {
    // whether this account may choose the snapshot channel is up to the server; without an answer nothing is offered
    builds.init().then(() => builds.refresh()).catch(() => {});
    try {
      s = await api.get();
    } catch (e) {
      error(t("settings.title"), te(e));
    }
  });

  function info(title: string, text: string) {
    message = { title, text, kind: "info", options: [t("common.ok")], onchoose: () => (message = null) };
  }

  function error(title: string, text: string) {
    message = { title, text, kind: "error", options: [t("common.ok")], onchoose: () => (message = null) };
  }

  function ask(title: string, text: string, kind: "info" | "warning", run: () => void) {
    message = { title, text, kind, options: [t("common.ok"), t("common.cancel")], onchoose: (i) => ((message = null), i === 0 && run()) };
  }

  /** Saves one setting; the page shows what Rust stored. */
  async function set(key: string, value: unknown, title = t("settings.title")) {
    try {
      s = await api.set(key, value);
      changed(key);
    } catch (e) {
      error(title, te(e));
      s = await api.get();
    }
  }

  function changed(key: string) {
    if (!s) return;
    if (["accentColor", "pixelStyle", "reduceMotion", "quickPlay"].includes(key)) {
      applyAppearance({ accentColor: s.values.accentColor, pixelStyle: s.values.pixelStyle, reduceMotion: s.values.reduceMotion, quickPlay: s.values.quickPlay });
    }
    onchanged(key);
  }

  const restartHint = (title: string) => info(title, t("common.restart_hint"));

  // ---- release channel of the Lumora builds

  /** The channels to choose from. Someone who lost the permission can still leave the snapshot channel. */
  const channels = $derived.by((): ChannelId[] => {
    const st = builds.state;
    if (!st) return [];
    const ids = st.channels.map((c) => c.id);
    return ids.includes(st.channel) ? ids : [...ids, st.channel];
  });
  let switching = $state(false);

  async function setChannel(id: ChannelId) {
    if (id === builds.state?.channel) return;
    switching = true;
    try {
      await builds.setChannel(id);
    } catch (e) {
      error(t("settings.general.build_channel.title"), te(e));
    } finally {
      switching = false;
      await builds.load();
    }
  }

  // ---- actions

  async function pickFolder(which: "data" | "game") {
    try {
      const r = await api.pickFolder(which);
      if (!r) return;
      s = r;
      if (which === "data") info(t("settings.general.data_dir.title"), t("settings.general.data_dir.moved"));
    } catch (e) {
      error(t("settings.general.data_dir.title"), te(e));
    }
  }

  function openFolder(which: "data" | "game" | "launcher" | "logs") {
    api.openFolder(which).catch((e) => error(t("settings.title"), te(e)));
  }

  async function setAutostart(on: boolean) {
    try {
      await api.autostart(on);
      s = await api.get();
    } catch (e) {
      error(t("settings.general.autostart.short"), te(e));
      s = await api.get();
    }
  }

  function ingame() {
    message = {
      title: t("settings.general.ingame.title"),
      text: t("settings.ingame.question"),
      kind: "info",
      options: [t("settings.ingame.lumora"), t("settings.ingame.minecraft"), t("common.cancel")],
      onchoose: (i) => {
        message = null;
        if (i === 0 || i === 1) api.ingameTheme(i === 0).catch((e) => error(t("settings.general.ingame.title"), te(e)));
      },
    };
  }

  function editJvm() {
    if (!v) return;
    input = {
      title: t("settings.game.jvm.title"),
      text: t("settings.game.jvm.dialog"),
      value: v.extraJvmArgs.join("\n"),
      multiline: true,
      onclose: (r) => {
        input = null;
        if (r !== null) set("extraJvmArgs", r, t("settings.game.jvm.title"));
      },
    };
  }

  function editEnv() {
    if (!v) return;
    input = {
      title: t("settings.game.env.title"),
      text: t("settings.game.env.dialog"),
      value: v.environmentVariables.join("\n"),
      multiline: true,
      onclose: (r) => {
        input = null;
        if (r !== null) set("environmentVariables", r, t("settings.game.env.title"));
      },
    };
  }

  function windowSize(width: number | null, height: number | null) {
    set("windowSize", { width, height });
  }

  function parseSize(text: string): number | null {
    const n = Number(text.trim());
    return text.trim() && Number.isInteger(n) ? n : null;
  }

  async function saveCurseforge() {
    const key = cfKey.trim();
    if (!key) return;
    try {
      await api.curseforgeSet(key);
      cfKey = "";
      cfState = null;
      s = await api.get();
    } catch (e) {
      error(t("settings.integrations.curseforge.title"), te(e));
    }
  }

  async function testCurseforge() {
    cfState = { text: t("common.loading"), tone: "muted" };
    try {
      await api.curseforgeTest();
      cfState = { text: t("settings.integrations.curseforge.ok"), tone: "ok" };
    } catch (e) {
      cfState = { text: te(e), tone: "fail" };
    }
  }

  async function removeCurseforge() {
    try {
      await api.curseforgeSet("");
      cfState = null;
      s = await api.get();
    } catch (e) {
      error(t("settings.integrations.curseforge.title"), te(e));
    }
  }

  function resetClient() {
    ask(t("settings.debug.client_reset.title"), t("settings.debug.client_reset.confirm"), "warning", async () => {
      try {
        const n = await api.resetClient();
        info(t("settings.debug.client_reset.short"), n === 0 ? t("settings.debug.client_reset.none") : tn("settings.debug.client_reset.done", n));
      } catch (e) {
        error(t("settings.debug.client_reset.short"), te(e));
      }
    });
  }

  async function restoreInstances() {
    try {
      const added = await api.restoreInstances();
      if (added.length > 0) onchanged("instances");
      info(t("settings.debug.restore.title_short"), added.length === 0 ? t("settings.debug.restore.none") : t("settings.debug.restore.done", added.join(", ")));
    } catch (e) {
      error(t("settings.debug.restore.title_short"), te(e));
    }
  }

  function resetDefaults() {
    ask(t("settings.debug.reset.title"), t("settings.debug.reset.confirm"), "warning", async () => {
      try {
        s = await api.resetDefaults();
        for (const k of ["accentColor", "quickPlay", "multipleInstances"]) changed(k);
        info(t("settings.debug.reset.title"), t("settings.debug.reset.done"));
      } catch (e) {
        error(t("settings.debug.reset.title"), te(e));
      }
    });
  }

  function toggleVersion(id: string) {
    if (!s || !v) return;
    const all = s.profiles.map((p) => p.id);
    const shown = v.visibleProfiles.length === 0 ? all : v.visibleProfiles;
    const next = shown.includes(id) ? shown.filter((x) => x !== id) : [...shown, id];
    if (next.length === 0) return; // at least one version stays
    set("visibleProfiles", all.filter((x) => next.includes(x)));
  }

  // ---- the list

  const b = (key: keyof SettingsValues, after?: (on: boolean) => void) => ({
    get: () => Boolean(v?.[key]),
    set: async (on: boolean) => {
      await set(key as string, on);
      after?.(on);
    },
  });

  /** Settings without effect on a Mac: login items and the Dock belong to the system, the web view has no such switch. */
  const NOT_ON_MAC = new Set(["autostart", "tray", "hw"]);

  const list = $derived.by((): Setting[] => {
    if (!s) return [];
    const st = s;
    const all: Setting[] = [
      // Allgemein
      { id: "data_dir", cat: "general", icon: "folder", title: t("settings.general.data_dir.title"), desc: t("settings.general.data_dir.desc"), adv: false },
      { id: "game_dir", cat: "general", icon: "folder", title: t("settings.general.game_dir.title"), desc: t("settings.general.game_dir.desc"), adv: false },
      { id: "version", cat: "general", icon: "rocket", title: t("settings.general.version.title", st.version), desc: t("settings.general.version.desc", `github.com/${REPOSITORY}`), adv: false },
      ...(channels.length > 1
        ? [{ id: "build_channel", cat: "general", icon: "archive" as IconKind, title: t("settings.general.build_channel.title"), desc: t("settings.general.build_channel.desc"), adv: false }]
        : []),
      { id: "update_auto", cat: "general", icon: "refresh", title: t("settings.general.update_auto.title"), desc: t("settings.general.update_auto.desc"), adv: false, bool: b("checkForUpdates") },
      { id: "language", cat: "general", icon: "globe", title: t("settings.general.language.title"), desc: t("settings.general.language.desc"), adv: false },
      { id: "channel", cat: "general", icon: "bolt", title: t("settings.general.channel.title"), desc: t("settings.general.channel.desc"), adv: true },
      {
        id: "autostart",
        cat: "general",
        icon: "play",
        title: t("settings.general.autostart.title"),
        desc: t("settings.general.autostart.desc") + (st.autostart === null ? t("settings.general.autostart.installed_only") : ""),
        adv: false,
        bool: { get: () => s?.autostart === true, set: setAutostart, disabled: st.autostart === null },
      },
      { id: "tray", cat: "general", icon: "archive", title: t("settings.general.tray.title"), desc: t("settings.general.tray.desc"), adv: false, bool: b("minimizeToTray") },
      { id: "downloads", cat: "general", icon: "archive", title: t("settings.general.downloads.title"), desc: t("settings.general.downloads.desc"), adv: true },
      { id: "ingame", cat: "general", icon: "palette", title: t("settings.general.ingame.title"), desc: t("settings.general.ingame.desc"), adv: false },
      // Darstellung
      { id: "start_page", cat: "appearance", icon: "monitor", title: t("settings.appearance.start_page.title"), desc: t("settings.appearance.start_page.desc"), adv: false },
      { id: "snapshots", cat: "appearance", icon: "library", title: t("settings.appearance.snapshots.title"), desc: t("settings.appearance.snapshots.desc"), adv: false, bool: b("showSnapshots") },
      { id: "quick_play", cat: "appearance", icon: "server", title: t("settings.appearance.quick_play.title"), desc: t("settings.appearance.quick_play.desc"), adv: false, bool: b("quickPlay") },
      { id: "accent", cat: "appearance", icon: "palette", title: t("settings.appearance.accent.title"), desc: t("settings.appearance.accent.desc_live"), adv: false, wide: true },
      { id: "pixel", cat: "appearance", icon: "cube", title: t("settings.appearance.pixel.title"), desc: t("settings.appearance.pixel.desc"), adv: false, bool: b("pixelStyle") },
      { id: "motion", cat: "appearance", icon: "pulse", title: t("settings.appearance.motion.title"), desc: t("settings.appearance.motion.desc"), adv: false, bool: b("reduceMotion") },
      {
        id: "hw",
        cat: "appearance",
        icon: "chip",
        title: t("settings.appearance.hw.title"),
        desc: t("settings.appearance.hw.desc"),
        adv: true,
        bool: b("hardwareAcceleration", () => restartHint(t("settings.appearance.hw.title"))),
      },
      // Spiel
      { id: "versions", cat: "game", icon: "cube", title: t("settings.game.versions.title"), desc: t("settings.game.versions.desc"), adv: false, wide: true },
      { id: "instances", cat: "game", icon: "archive", title: t("settings.game.instances.title"), desc: t("settings.game.instances.desc"), adv: false, bool: b("multipleInstances") },
      { id: "after_launch", cat: "game", icon: "rocket", title: t("settings.game.after_launch.title"), desc: t("settings.game.after_launch.desc"), adv: false },
      { id: "memory", cat: "game", icon: "memory", title: t("settings.game.memory.title"), desc: t("settings.game.memory.desc", Math.floor(totalRam / 1024)), adv: false },
      { id: "resolution", cat: "game", icon: "monitor", title: t("settings.game.resolution.title"), desc: t("settings.game.resolution.desc"), adv: false },
      { id: "fullscreen", cat: "game", icon: "monitor", title: t("settings.game.fullscreen.title"), desc: t("settings.game.fullscreen.desc"), adv: false, bool: b("forceFullscreen") },
      { id: "perf", cat: "game", icon: "bolt", title: t("settings.game.perf.title"), desc: t("settings.game.perf.desc"), adv: false, bool: b("performanceFlags") },
      { id: "backend", cat: "game", icon: "monitor", title: t("settings.game.backend.title"), desc: t("settings.game.backend.desc"), adv: false },
      { id: "patch", cat: "game", icon: "cube", title: t("settings.game.patch.title"), desc: t("settings.game.patch.desc"), adv: false, bool: b("rememberPatch") },
      { id: "jvm", cat: "game", icon: "terminal", title: t("settings.game.jvm.title"), desc: t("settings.game.jvm.desc"), adv: true },
      { id: "env", cat: "game", icon: "terminal", title: t("settings.game.env.title"), desc: t("settings.game.env.desc"), adv: true },
      { id: "java", cat: "game", icon: "chip", title: t("settings.game.java.title"), desc: t("settings.game.java.desc"), adv: true },
      // tabs of their own: found by the search
      { id: "open_performance", cat: "performance", icon: "chart", title: t("nav.performance"), desc: t("settings.performance.desc"), adv: false },
      { id: "open_builds", cat: "builds", icon: "archive", title: t("nav.builds"), desc: t("builds.subtitle"), adv: false },
      // Speicher
      { id: "usage", cat: "storage", icon: "harddrive", title: t("settings.storage.usage.title"), desc: t("settings.storage.usage.desc"), adv: false, wide: true },
      { id: "cache", cat: "storage", icon: "harddrive", title: t("settings.storage.cache.title"), desc: t("settings.storage.cache.desc"), adv: false },
      { id: "log_keep", cat: "storage", icon: "terminal", title: t("settings.storage.logs.title"), desc: t("settings.storage.logs.desc"), adv: false },
      // Freunde & Chat
      { id: "share_server", cat: "chat", icon: "server", title: t("settings.chat.share_server.title"), desc: t("settings.chat.share_server.desc"), adv: false, bool: b("socialShareServer") },
      {
        id: "online_first",
        cat: "chat",
        icon: "users",
        title: t("settings.chat.online_first.title"),
        desc: t("settings.chat.online_first.desc"),
        adv: false,
        bool: b("socialOnlineFirst"),
      },
      { id: "badge", cat: "chat", icon: "bell", title: t("settings.chat.badge.title"), desc: t("settings.chat.badge.desc"), adv: false, bool: b("unreadBadge") },
      { id: "notify", cat: "chat", icon: "chat", title: t("settings.chat.notify.title"), desc: t("settings.chat.notify.desc"), adv: false },
      // Integrationen
      { id: "discord", cat: "integrations", icon: "discord", title: t("settings.integrations.discord.title"), desc: t("settings.integrations.discord.desc"), adv: false, bool: b("discordShowServer") },
      { id: "curseforge", cat: "integrations", icon: "lock", title: t("settings.integrations.curseforge.title"), desc: t("settings.integrations.curseforge.desc"), adv: false },
      { id: "stats", cat: "integrations", icon: "chart", title: t("settings.integrations.stats.title"), desc: t("settings.integrations.stats.desc"), adv: false, bool: b("anonymousStats") },
      { id: "news", cat: "integrations", icon: "globe", title: t("settings.integrations.news.title"), desc: t("settings.integrations.news.desc"), adv: false },
      // Fehlersuche
      { id: "logs", cat: "debug", icon: "terminal", title: t("settings.debug.logs.title"), desc: t("settings.debug.logs.desc"), adv: false },
      { id: "diag", cat: "debug", icon: "pulse", title: t("settings.debug.diag.title"), desc: t("settings.debug.diag.desc"), adv: false },
      { id: "crashes", cat: "debug", icon: "alert", title: t("settings.debug.crashes.title"), desc: t("settings.debug.crashes.desc"), adv: false },
      { id: "heap", cat: "debug", icon: "memory", title: t("settings.debug.heap.title"), desc: t("settings.debug.heap.desc"), adv: true, bool: b("heapDumpOnOom") },
      { id: "threads", cat: "debug", icon: "chip", title: t("settings.debug.threads.title"), desc: t("settings.debug.threads.desc"), adv: true, bool: b("hangDump") },
      { id: "debug_mode", cat: "debug", icon: "bug", title: t("settings.debug.mode.title"), desc: t("settings.debug.mode.desc"), adv: true },
      { id: "debug_address", cat: "debug", icon: "bug", title: t("settings.debug.address.title"), desc: t("settings.debug.address.desc"), adv: true },
      { id: "client_reset", cat: "debug", icon: "refresh", title: t("settings.debug.client_reset.title"), desc: t("settings.debug.client_reset.desc"), adv: true },
      { id: "restore", cat: "debug", icon: "archive", title: t("settings.debug.restore.title"), desc: t("settings.debug.restore.desc"), adv: true },
      { id: "reset", cat: "debug", icon: "refresh", title: t("settings.debug.reset.title"), desc: t("settings.debug.reset.desc"), adv: true },
    ];
    return isMac ? all.filter((x) => !NOT_ON_MAC.has(x.id)) : all;
  });

  const totalRam = $derived(Math.max(4096, s?.totalRamMb ?? 8192));
  const maxSlider = $derived(Math.min(MAX_MEMORY_MB, Math.max(2048, totalRam - 1024)));
  const advanced = $derived(v?.advancedSettings === true);
  const q = $derived(query.trim().toLowerCase());

  /** The groups shown: the chosen tab, or every category with a match while searching. */
  const groups = $derived.by(() => {
    const out: { cat: string; sections: Setting[]; switches: Setting[] }[] = [];
    for (const cat of CATEGORIES) {
      const inCat = list.filter(
        (x) =>
          x.cat === cat &&
          (!x.adv || advanced) &&
          (q === "" ? cat === category : `${x.title} ${x.desc ?? ""} ${x.cat}`.toLowerCase().includes(q)),
      );
      if (inCat.length > 0) out.push({ cat, sections: inCat.filter((x) => !x.bool), switches: inCat.filter((x) => x.bool) });
    }
    return out;
  });
  const hidden = $derived(advanced ? 0 : list.filter((x) => x.adv && (q !== "" || x.cat === category)).length);

  function openCategory(c: string) {
    category = c;
    query = "";
    if (c === "storage") storage?.refresh();
  }

  const memoryLabel = (mb: number) => `${(mb / 1024).toLocaleString(language.replace("_", "-"), { minimumFractionDigits: 1, maximumFractionDigits: 1 })} GB`;
  let memory = $state(4096);
  $effect(() => {
    if (v) memory = Math.min(v.maxMemoryMb, maxSlider);
  });

  let downloads = $state(8);
  let cache = $state(8);
  $effect(() => {
    if (v) {
      downloads = v.parallelDownloads;
      cache = v.downloadCacheGb;
    }
  });

  let colorInput = $state<HTMLInputElement>();
  const custom = $derived(v ? !ACCENT_PRESETS.some((p) => p.hex.toLowerCase() === v.accentColor.toLowerCase()) : false);
</script>

<div class="page">
  <div class="head">
    <div class="page-title">{t("settings.title")}</div>
    <div class="right">
      <button class="square" title={s?.dataDir ?? ""} aria-label={t("common.open_folder")} onclick={() => openFolder("data")}>
        <Icon kind="folder" size={16} />
      </button>
      <label class="search">
        <Icon kind="search" size={16} />
        <input bind:value={query} placeholder={t("settings.search")} spellcheck="false" />
      </label>
      <span class="muted">{t("settings.advanced")}</span>
      <ToggleSwitch checked={advanced} title={t("settings.advanced")} onchange={(on) => set("advancedSettings", on)} />
      {#if s}<span class="muted">v{s.version}</span>{/if}
    </div>
  </div>

  <div class="tabs" class:searching={q !== ""}>
    <TabBar tabs={CATEGORIES.map((c) => ({ id: c, label: t(`settings.category.${c}`) }))} selected={q === "" ? category : ""} onselect={openCategory} />
  </div>
  <div class="line"></div>

  {#if q === "" && PAGES.includes(category)}
    <div class="embedded">
      {#if category === "performance"}<PerformancePage />{:else}<BuildsPage {onplay} />{/if}
    </div>
  {:else}
  <div class="list">
    {#if s && v}
      {#each groups as g, gi (g.cat)}
        {#if q !== ""}
          <div class="caps group" class:first={gi === 0}>{t(`settings.category.${g.cat}`)}</div>
        {/if}
        {#each g.sections as x (x.id)}
          {#if x.id === "usage"}
            <div class="card calm usage">
              <StoragePanel bind:this={storage} />
            </div>
          {:else}
            <section class="section">
              <div class="stitle">
                <Icon kind={x.icon} size={17} />
                <span class="caps">{x.title}</span>
                {#if x.adv}<span class="chip">{t("settings.advanced")}</span>{/if}
              </div>
              {#if x.desc}<p class="desc">{x.desc}</p>{/if}
              <div class="control" class:wide={x.wide}>
                {@render control(x.id)}
              </div>
            </section>
          {/if}
        {/each}
        {#if g.switches.length > 0}
          <div class="switches">
            {#each g.switches as x (x.id)}
              <div class="box" title={x.desc ?? ""}>
                <span class="bname">{x.title}</span>
                {#if x.adv}<span class="chip">{t("settings.advanced")}</span>{/if}
                <span class="grow"></span>
                <ToggleSwitch checked={x.bool!.get()} title={x.title} disabled={x.bool!.disabled} onchange={x.bool!.set} />
              </div>
            {/each}
          </div>
        {/if}
      {:else}
        <p class="muted">{q === "" ? t("settings.search.empty_category") : t("settings.search.no_match", query.trim())}</p>
      {/each}
      {#if hidden > 0}
        <p class="hidden-hint">{tn("settings.hidden_advanced", hidden)}</p>
      {/if}
    {/if}
  </div>
  {/if}
</div>

{#snippet control(id: string)}
  {#if s && v}
    {#if id === "data_dir"}
      <div class="row">
        <input class="path" readonly value={s.installDir} />
        <button onclick={() => openFolder("data")}>{t("common.open")}</button>
        <button onclick={() => pickFolder("data")}>{t("settings.change_dir")}</button>
      </div>
    {:else if id === "game_dir"}
      <div class="row">
        <input class="path" readonly value={s.standardDir} />
        <button onclick={() => openFolder("game")}>{t("common.open")}</button>
        <button onclick={() => pickFolder("game")}>{t("common.change")}</button>
      </div>
    {:else if id === "version"}
      <button disabled={launcherUpdate.checking || launcherUpdate.loading !== null} onclick={() => launcherUpdate.check(true)}>{launcherUpdate.checking ? t("common.loading") : t("settings.general.update.check")}</button>
    {:else if id === "language"}
      <div class="segmented">
        {#each ["de_de", "en_us"] as l (l)}
          <button
            class:on={v.language === l}
            onclick={async () => {
              if (v.language === l) return;
              await set("language", l);
              restartHint(t("settings.general.language.title"));
            }}>{t(`settings.general.language.${l}`)}</button>
        {/each}
      </div>
    {:else if id === "build_channel"}
      <div class="row">
        <div class="segmented" role="group" aria-label={t("settings.general.build_channel.title")}>
          {#each channels as c (c)}
            <button class:on={builds.state?.channel === c} aria-pressed={builds.state?.channel === c} disabled={switching} onclick={() => setChannel(c)}>{t(`builds.channel.${c}`)}</button>
          {/each}
        </div>
        <span class="hint">{switching && builds.state?.loading ? t("builds.loading", builds.state.loading[1]) : `Lumora ${builds.label}`}</span>
        <button onclick={() => openCategory("builds")}>{t("builds.open")}</button>
      </div>
    {:else if id === "channel"}
      <div class="segmented">
        <button class:on={!v.prereleases} onclick={() => set("prereleases", false)}>{t("settings.general.channel.stable")}</button>
        <button class:on={v.prereleases} onclick={() => set("prereleases", true)}>{t("settings.general.channel.pre")}</button>
      </div>
    {:else if id === "downloads"}
      <div class="row">
        <input type="range" min="1" max="16" bind:value={downloads} onchange={() => set("parallelDownloads", downloads)} />
        <input class="num" type="number" min="1" max="16" bind:value={downloads} onchange={() => set("parallelDownloads", downloads)} />
      </div>
    {:else if id === "ingame"}
      <button onclick={ingame}>{t("settings.general.ingame.button")}</button>
    {:else if id === "start_page"}
      <select value={v.startPage} onchange={(e) => set("startPage", e.currentTarget.value)}>
        <option value="home">{t("nav.home_page")}</option>
        <option value="news">{t("nav.news")}</option>
        <option value="servers">{t("nav.servers")}</option>
        <option value="social">{t("nav.social")}</option>
      </select>
    {:else if id === "accent"}
      <div class="accent">
        <div class="tiles">
          {#each ACCENT_PRESETS as p (p.hex)}
            <button
              class="tile"
              class:sel={p.hex.toLowerCase() === v.accentColor.toLowerCase()}
              style:--c={p.hex}
              title={t(`settings.accent.${p.name}`)}
              aria-label={t(`settings.accent.${p.name}`)}
              onclick={() => set("accentColor", p.hex)}></button>
          {/each}
        </div>
        <button class="own" class:sel={custom} title={t("settings.accent.custom_tip")} onclick={() => colorInput?.click()}>
          <span class="swatch" style:background={v.accentColor}></span>
          <span class="otext"><b>{t("settings.accent.custom")}</b><small>{v.accentColor.toUpperCase()}</small></span>
        </button>
        <input
          class="picker"
          type="color"
          tabindex="-1"
          aria-hidden="true"
          bind:this={colorInput}
          value={v.accentColor.toLowerCase()}
          onchange={(e) => set("accentColor", e.currentTarget.value.toUpperCase())} />
      </div>
    {:else if id === "versions"}
      <div class="chips">
        {#each s.profiles as p (p.id)}
          <button class:on={v.visibleProfiles.length === 0 || v.visibleProfiles.includes(p.id)} onclick={() => toggleVersion(p.id)}>{p.minecraftVersion}</button>
        {/each}
        <button onclick={() => set("visibleProfiles", s!.profiles.map((p) => p.id))}>{t("common.all")}</button>
      </div>
    {:else if id === "after_launch"}
      <div class="segmented">
        {#each ["keep", "hide", "close"] as a (a)}
          <button class:on={v.afterLaunch === a} onclick={() => set("afterLaunch", a)}>{t(`settings.game.after_launch.${a}`)}</button>
        {/each}
      </div>
    {:else if id === "memory"}
      <div class="row">
        <b class="mem">{memoryLabel(memory)}</b>
        <input class="wide-range" type="range" min={MIN_MEMORY_MB} max={maxSlider} step="256" bind:value={memory} onchange={() => set("maxMemoryMb", memory)} />
      </div>
    {:else if id === "resolution"}
      {@const w = v.windowWidth}
      {@const h = v.windowHeight}
      <div class="row">
        <input
          class="num6"
          placeholder={t("settings.game.resolution.width")}
          value={w ?? ""}
          onchange={(e) => windowSize(parseSize(e.currentTarget.value), h)} />
        <span class="muted">×</span>
        <input
          class="num6"
          placeholder={t("settings.game.resolution.height")}
          value={h ?? ""}
          onchange={(e) => windowSize(w, parseSize(e.currentTarget.value))} />
        <button onclick={() => windowSize(Math.round(screen.width * devicePixelRatio), Math.round(screen.height * devicePixelRatio))}>
          {t("settings.game.resolution.native")}
        </button>
        <button class="square" title={t("settings.game.resolution.default")} aria-label={t("settings.game.resolution.default")} onclick={() => windowSize(null, null)}>
          <Icon kind="refresh" size={14} />
        </button>
      </div>
    {:else if id === "backend"}
      <select class="w150" value={v.graphicsBackend} onchange={(e) => set("graphicsBackend", e.currentTarget.value)}>
        <option value="default">{t("common.default")}</option>
        <option value="vulkan">Vulkan</option>
        <option value="opengl">OpenGL</option>
      </select>
    {:else if id === "jvm"}
      <div class="row">
        <input
          class="mid"
          placeholder={t("settings.game.jvm.placeholder")}
          value={v.extraJvmArgs.join(" ")}
          spellcheck="false"
          onchange={(e) => set("extraJvmArgs", e.currentTarget.value, t("settings.game.jvm.title"))} />
        <button class="with-icon" onclick={editJvm}><Icon kind="edit" size={14} />{t("common.edit")}</button>
      </div>
    {:else if id === "env"}
      <div class="row">
        <input class="mid" readonly placeholder="KEY=VALUE" value={v.environmentVariables.join(", ")} />
        <button class="with-icon" onclick={editEnv}><Icon kind="edit" size={14} />{t("common.edit")}</button>
      </div>
    {:else if id === "java"}
      <div class="row">
        <input
          class="mid"
          placeholder={t("settings.game.java.placeholder")}
          value={v.javaPath ?? ""}
          spellcheck="false"
          onchange={(e) => set("javaPath", e.currentTarget.value, t("settings.game.java.title"))} />
        <button
          onclick={async () => {
            try {
              const r = await api.pickJava();
              if (r) s = r;
            } catch (e) {
              error(t("settings.game.java.title"), te(e));
            }
          }}>{t("settings.change_dir")}</button>
      </div>
    {:else if id === "cache"}
      <div class="row">
        <input type="range" min="0" max="32" bind:value={cache} onchange={() => set("downloadCacheGb", cache)} />
        <input class="num" type="number" min="0" max="256" bind:value={cache} onchange={() => set("downloadCacheGb", cache)} />
      </div>
    {:else if id === "log_keep"}
      <select class="w170" value={String(v.logRetentionDays)} onchange={(e) => set("logRetentionDays", Number(e.currentTarget.value))}>
        <option value="0">{t("settings.storage.logs.keep")}</option>
        <option value="3">{t("settings.storage.logs.days3")}</option>
        <option value="7">{t("settings.storage.logs.days7")}</option>
        <option value="14">{t("settings.storage.logs.days14")}</option>
        <option value="30">{t("settings.storage.logs.days30")}</option>
      </select>
    {:else if id === "notify"}
      <select class="w190" value={v.notificationLevel} onchange={(e) => set("notificationLevel", e.currentTarget.value)}>
        <option value="all">{t("settings.chat.notify.all")}</option>
        <option value="messages">{t("settings.chat.notify.messages")}</option>
        <option value="none">{t("common.off")}</option>
      </select>
    {:else if id === "curseforge"}
      <div class="cf">
        <div class="row">
          <input
            class="mid"
            type="password"
            autocomplete="off"
            spellcheck="false"
            maxlength="200"
            placeholder={s.curseforge ? t("settings.integrations.curseforge.stored") : t("settings.integrations.curseforge.placeholder")}
            bind:value={cfKey}
            onkeydown={(e) => e.key === "Enter" && saveCurseforge()} />
          <button class="with-icon" disabled={!cfKey.trim()} onclick={saveCurseforge}><Icon kind="check" size={14} />{t("common.save")}</button>
          <button class="with-icon" disabled={!s.curseforge} onclick={testCurseforge}><Icon kind="refresh" size={14} />{t("settings.integrations.curseforge.test")}</button>
          <button class="with-icon" disabled={!s.curseforge} onclick={removeCurseforge}><Icon kind="trash" size={14} />{t("common.remove")}</button>
          <button class="with-icon" onclick={() => api.openPage("curseforge_console").catch((e) => error(t("settings.integrations.curseforge.title"), te(e)))}>
            <Icon kind="globe" size={14} />{t("settings.integrations.curseforge.get")}
          </button>
        </div>
        <div
          class="cfstate"
          class:ok={cfState ? cfState.tone === "ok" : s.curseforge}
          class:fail={cfState?.tone === "fail"}>
          {cfState ? cfState.text : s.curseforge ? t("settings.integrations.curseforge.state_on") : t("settings.integrations.curseforge.state_off")}
        </div>
      </div>
    {:else if id === "open_performance" || id === "open_builds"}
      <button onclick={() => openCategory(id.slice(5))}>{t("common.open")}</button>
    {:else if id === "logs"}
      <div class="row">
        <button onclick={() => onnavigate("logs")}>{t("settings.debug.logs.view")}</button>
        <button class="square" title={t("common.open_folder")} aria-label={t("common.open_folder")} onclick={() => openFolder("logs")}>
          <Icon kind="folder" size={15} />
        </button>
      </div>
    {:else if id === "diag"}
      <button onclick={() => onnavigate("diagnostics")}>{t("settings.debug.diag.open")}</button>
    {:else if id === "crashes"}
      <button onclick={() => onnavigate("crashes")}>{t("settings.debug.crashes.open")}</button>
    {:else if id === "debug_mode"}
      <div class="segmented">
        <button class:on={v.debugMode === "off"} onclick={() => set("debugMode", "off")}>{t("common.off")}</button>
        <button class:on={v.debugMode === "listen"} onclick={() => set("debugMode", "listen")}>{t("settings.debug.mode.listen")}</button>
        <button class:on={v.debugMode === "attach"} onclick={() => set("debugMode", "attach")}>{t("settings.debug.mode.attach")}</button>
      </div>
    {:else if id === "debug_address"}
      <div class="row">
        <input
          class="mid"
          placeholder="127.0.0.1:5005"
          value={v.debugAddress}
          spellcheck="false"
          onchange={(e) => set("debugAddress", e.currentTarget.value, t("settings.debug.address.title"))} />
        <button onclick={() => set("debugAddress", "127.0.0.1:5005")}>{t("common.reset")}</button>
      </div>
    {:else if id === "client_reset"}
      <button class="danger-text" onclick={resetClient}>{t("common.reset")}</button>
    {:else if id === "restore"}
      <button onclick={restoreInstances}>{t("settings.debug.restore.button")}</button>
    {:else if id === "reset"}
      <button class="danger-text" onclick={resetDefaults}>{t("common.reset")}</button>
    {/if}
  {/if}
{/snippet}

{#if input}
  <InputDialog title={input.title} text={input.text} value={input.value} multiline={input.multiline} maxlength={20000} onclose={input.onclose} />
{/if}
{#if message}
  <MessageDialog title={message.title} text={message.text} kind={message.kind} options={message.options} onchoose={message.onchoose} />
{/if}

<style>
  .page {
    display: flex;
    flex-direction: column;
    height: 100%;
    min-height: 0;
  }
  .head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    padding-bottom: 16px;
  }
  .right {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .square {
    width: 34px;
    height: 34px;
    padding: 0;
    display: grid;
    place-items: center;
  }
  .search {
    display: flex;
    align-items: center;
    gap: 6px;
    width: 230px;
    height: 34px;
    padding: 0 8px 0 10px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: var(--arc);
    color: var(--muted);
  }
  .search:focus-within {
    border-color: color-mix(in srgb, var(--accent) 63%, transparent);
  }
  .search input {
    flex: 1;
    min-width: 0;
    border: none;
    background: transparent;
    padding: 0;
    min-height: 0;
  }
  .muted {
    color: var(--muted);
    font-size: 13px;
  }
  .tabs.searching :global(.tab) {
    opacity: 0.85;
  }
  /* all tabs in one row in the smallest window */
  @media (max-width: 1290px) {
    .tabs :global(.tab) {
      padding: 0 11px;
    }
  }
  .line {
    height: 1px;
    margin: 16px 0 20px;
    background: var(--border);
    flex: none;
  }
  .embedded {
    flex: 1;
    min-height: 0;
  }
  .list {
    flex: 1;
    min-height: 0;
    overflow: auto;
    padding-right: 6px;
  }
  .caps {
    text-transform: uppercase;
    letter-spacing: 0.08em;
    font-weight: 700;
    font-size: 13.5px;
  }
  :global(:root.pixel) .caps {
    font-family: var(--display);
    font-weight: 400;
    font-size: 16px;
    letter-spacing: 0;
  }
  .group {
    font-size: 12px;
    color: var(--muted);
    margin: 6px 0 12px;
  }
  .group.first {
    margin-top: 0;
  }
  .section {
    margin-bottom: 24px;
  }
  .stitle {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  .desc {
    margin: 8px 0 0;
    font-size: 13.5px;
    line-height: 1.45;
    color: var(--muted);
    max-width: 900px;
  }
  .control {
    margin-top: 12px;
  }
  .row {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }
  .row button,
  .control > button,
  select {
    height: 34px;
  }
  .path {
    width: 340px;
    height: 34px;
    color: var(--muted);
  }
  .mid {
    width: 300px;
    height: 34px;
  }
  .num {
    width: 64px;
    height: 34px;
  }
  .num6 {
    width: 90px;
    height: 34px;
  }
  .w150 {
    width: 150px;
  }
  .w170 {
    width: 170px;
  }
  .w190 {
    width: 190px;
  }
  select {
    min-width: 150px;
  }
  input[type="range"] {
    width: 150px;
    accent-color: var(--accent);
    padding: 0;
    min-height: 0;
    border: none;
    background: transparent;
  }
  .wide-range {
    width: 260px !important;
  }
  .mem {
    min-width: 64px;
    font-size: 14px;
  }
  .with-icon {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }
  .danger-text {
    color: var(--fail);
  }
  .usage {
    padding: 18px 20px 14px 18px;
    margin-bottom: 24px;
  }
  .switches {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 10px 14px;
    margin-bottom: 24px;
  }
  .box {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 9px 12px 9px 14px;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--arc);
  }
  .bname {
    font-size: 14px;
  }
  .grow {
    flex: 1;
  }
  .hidden-hint {
    margin: 0 0 12px 2px;
    font-size: 12.5px;
    color: var(--muted);
  }
  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
  .chips button {
    height: 34px;
    font-size: 13px;
    font-weight: 700;
  }
  .chips button.on {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--on-accent);
  }
  .accent {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .tiles {
    flex: 1;
    display: flex;
    flex-wrap: wrap;
    gap: 2px 4px;
  }
  .tile {
    width: 38px;
    height: 38px;
    min-height: 0;
    padding: 0;
    border: 2px solid transparent;
    background: var(--c) content-box;
    border-radius: 10px;
    padding: 1px;
  }
  .tile:hover:not(:disabled) {
    background: var(--c) content-box;
    border-color: var(--border);
  }
  .tile.sel,
  .tile.sel:hover:not(:disabled) {
    border-color: var(--text);
  }
  :global(:root.pixel) .tile {
    border-radius: 0;
  }
  .own {
    display: flex;
    align-items: center;
    gap: 10px;
    width: 132px;
    height: 46px;
    padding: 0 10px;
    background: transparent;
    border: 1px dashed var(--border);
  }
  .own.sel {
    border-color: var(--text);
  }
  .swatch {
    width: 26px;
    height: 26px;
    flex: none;
    border-radius: 6px;
  }
  :global(:root.pixel) .swatch {
    border-radius: 0;
  }
  .otext {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    line-height: 1.2;
  }
  .otext b {
    font-size: 13px;
  }
  .otext small {
    font-size: 11.5px;
    color: var(--muted);
  }
  .picker {
    position: absolute;
    width: 0;
    height: 0;
    opacity: 0;
    pointer-events: none;
    border: none;
    padding: 0;
    min-height: 0;
  }
  .cf {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .cfstate {
    font-size: 12.5px;
    color: var(--muted);
  }
  .cfstate.ok {
    color: var(--ok);
  }
  .cfstate.fail {
    color: var(--fail);
  }
</style>
