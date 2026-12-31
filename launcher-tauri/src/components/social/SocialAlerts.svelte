<script lang="ts">
  // "Hinweise", in place of the chat: what happened (the part of the server and what this launcher saw since its start)
  // and what the player wants to be told about, with quiet hours. The settings are only on this computer; the game uses
  // the same file, so they are read again when the window comes back.
  import type { Snippet } from "svelte";
  import { dateTime, t, te } from "../../lib/i18n";
  import { ago } from "../../lib/instanceUi";
  import { settings } from "../../lib/settings";
  import { social, SOUNDS, type AlertChange, type AlertSettings, type HistoryEntry } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import ToggleSwitch from "../ToggleSwitch.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import SocialPanel from "./SocialPanel.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";

  let {
    toast,
    onform,
    onclose,
    onselect,
    onrequests,
  }: {
    toast: Snippet;
    onform: (f: SocialForm) => void;
    onclose: () => void;
    onselect: (conv: string) => void;
    /** Shows what waits for an answer. */
    onrequests: () => void;
  } = $props();

  const FILTERS = ["all", "messages", "friends", "groups"] as const;

  let tab = $state<"history" | "settings">("history");
  let filter = $state<(typeof FILTERS)[number]>("all");
  let chosen = $state.raw<AlertSettings | null>(null);
  /** The level under Einstellungen › Chat, which counts first. */
  let level = $state("all");
  let failure = $state("");

  const history = $derived(social.state?.history ?? []);
  const shown = $derived(filter === "all" ? history : history.filter((e) => e.category === filter));

  function load() {
    social.alertSettings().then((s) => (chosen = s), (e) => (failure = te(e)));
    settings.get().then((s) => (level = s.values.notificationLevel), () => {});
  }
  load();

  async function change(what: AlertChange) {
    failure = "";
    try {
      chosen = await social.changeAlerts(what);
    } catch (e) {
      failure = te(e);
      load();
    }
  }

  function mark(ids: number[] | null, remove: boolean) {
    failure = "";
    social.markAlerts(ids, remove).catch((e) => (failure = te(e)));
  }

  function clear() {
    onform({
      kind: "confirm",
      title: t("social.history.delete"),
      text: t("social.history.delete.confirm"),
      action: t("social.history.delete"),
      run: () => mark(null, true),
    });
  }

  function text(e: HistoryEntry): string {
    if (e.notice) return te(e.notice);
    if (e.name !== null) return t(`social.alert.${e.kind}.group`, e.name);
    return t(`social.alert.${e.kind}`, e.player?.name ?? "");
  }

  function open(e: HistoryEntry) {
    if (!e.read) mark([e.id], false);
    if (e.conv) onselect(e.conv);
    else if (e.kind === "friend_request" || e.kind === "group_invite") onrequests();
    else if (e.player && social.friend(e.player.uuid)) onselect(social.dm(e.player.uuid));
    else if (e.player && social.can("profile")) social.viewed = e.player.uuid;
  }

  /** Minutes of the day as the field shows them. */
  const clock = (m: number) => `${String(Math.floor(m / 60)).padStart(2, "0")}:${String(m % 60).padStart(2, "0")}`;

  function quiet(part: Partial<AlertSettings["quiet"]>) {
    if (chosen) change({ do: "quiet", quiet: { ...chosen.quiet, ...part } });
  }

  function time(which: "from" | "to", input: HTMLInputElement) {
    const [h, m] = input.value.split(":").map(Number);
    if (Number.isInteger(h) && Number.isInteger(m)) quiet({ [which]: h * 60 + m });
    else if (chosen) input.value = clock(chosen.quiet[which]);
  }
</script>

<svelte:window onfocus={load} />

<SocialPanel id="social-alerts-title" title={t("social.alerts.title")} {toast} {onclose}>
  <div class="bar" role="tablist">
    <button role="tab" aria-selected={tab === "history"} class:on={tab === "history"} onclick={() => (tab = "history")}>
      <Icon kind="clock" size={16} /> {t("social.history.title")}
    </button>
    <button role="tab" aria-selected={tab === "settings"} class:on={tab === "settings"} onclick={() => (tab = "settings")}>
      <Icon kind="sliders" size={16} /> {t("settings.title")}
    </button>
  </div>
  {#if failure}<div class="error" role="alert">{failure}</div>{/if}

  {#if tab === "history"}
    <div class="bar">
      <select aria-label={t("social.history.filter")} bind:value={filter}>
        {#each FILTERS as f (f)}<option value={f}>{t(`social.history.${f}`)}</option>{/each}
      </select>
      <span class="grow"></span>
      <button disabled={history.every((e) => e.read)} onclick={() => mark(null, false)}><Icon kind="check" size={16} /> {t("social.history.read")}</button>
      <button disabled={history.length === 0} onclick={clear}><Icon kind="trash" size={16} /> {t("social.history.delete")}</button>
    </div>
    <div class="hint">{t("social.history.hint")}</div>
    {#if shown.length === 0}
      <div class="none">{t("social.history.none")}</div>
    {:else}
      <ul>
        {#each shown as e (e.id)}
          <li class:new={!e.read && !e.passing}>
            <button class="entry borderless" onclick={() => open(e)}>
              {#if e.player}<PlayerFace uuid={e.player.uuid} name={e.player.name} size={30} />{:else}<span class="sign"><Icon kind="users" size={18} /></span>{/if}
              <span class="what">{text(e)}</span>
              <span class="hint" title={dateTime(e.at)}>{ago(e.at, social.now)}</span>
            </button>
            <button class="remove borderless" title={t("common.remove")} aria-label={t("common.remove")} onclick={() => mark([e.id], true)}>
              <Icon kind="x" size={14} />
            </button>
          </li>
        {/each}
      </ul>
    {/if}
  {:else if chosen}
    {@const c = chosen}
    <p>{t("social.alerts.text")}</p>
    {#if level !== "all"}<p class="warn">{t(level === "none" ? "social.alerts.level.none" : "social.alerts.level.messages")}</p>{/if}
    <div class="setting">
      <div>
        <div class="name">{t("social.alerts.mute")}</div>
        <div class="hint">{t("social.alerts.mute.hint")}</div>
      </div>
      <ToggleSwitch checked={c.mute} title={t("social.alerts.mute")} onchange={(on) => change({ do: "mute", on })} />
    </div>
    <div class="setting">
      <div>
        <div class="name">{t("social.alerts.quiet")}</div>
        <div class="hint">{t("social.alerts.quiet.hint")}</div>
        <div class="times">
          <label>{t("social.alerts.quiet.from")} <input type="time" value={clock(c.quiet.from)} disabled={!c.quiet.on} onchange={(e) => time("from", e.currentTarget)} /></label>
          <label>{t("social.alerts.quiet.to")} <input type="time" value={clock(c.quiet.to)} disabled={!c.quiet.on} onchange={(e) => time("to", e.currentTarget)} /></label>
        </div>
      </div>
      <ToggleSwitch checked={c.quiet.on} title={t("social.alerts.quiet")} onchange={(on) => quiet({ on })} />
    </div>
    <table>
      <thead>
        <tr>
          <th scope="col">{t("social.alerts.kinds")}</th>
          <th scope="col">{t("social.alerts.desktop")}</th>
          <th scope="col">{t("social.alerts.game")}</th>
          <th scope="col">{t("social.alerts.sound")}</th>
        </tr>
      </thead>
      <tbody>
        {#each c.kinds as k (k.kind)}
          {@const name = t(`social.alerts.kind.${k.kind}`)}
          <tr>
            <th scope="row">{name}</th>
            <td><ToggleSwitch checked={k.desktop} title="{name}: {t('social.alerts.desktop')}" onchange={(desktop) => change({ do: "kind", kind: k.kind, desktop })} /></td>
            <td><ToggleSwitch checked={k.game} title="{name}: {t('social.alerts.game')}" onchange={(game) => change({ do: "kind", kind: k.kind, game })} /></td>
            <td class="sound">
              <select value={k.sound} aria-label="{name}: {t('social.alerts.sound')}" onchange={(e) => change({ do: "kind", kind: k.kind, sound: e.currentTarget.value })}>
                {#each SOUNDS as s (s)}<option value={s}>{t(`social.alerts.sound.${s}`)}</option>{/each}
              </select>
              <button class="try borderless" disabled={k.sound === "none"} title={t("social.alerts.try")} aria-label={t("social.alerts.try")} onclick={() => social.trySound(k.sound)}>
                <Icon kind="play" size={14} />
              </button>
            </td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</SocialPanel>

<style>
  p {
    max-width: 620px;
    margin: 0 0 14px;
  }
  .warn {
    color: var(--warn);
  }
  .bar {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
    margin-bottom: 14px;
  }
  .bar button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .bar button.on {
    outline: 2px solid var(--accent);
    outline-offset: -2px;
  }
  .grow {
    flex: 1;
  }
  .error {
    margin-bottom: 12px;
  }
  .hint {
    font-size: 12px;
    line-height: 1.45;
    color: var(--muted);
  }
  .none {
    padding: 28px 0;
    text-align: center;
    color: var(--muted);
  }
  ul {
    margin: 10px 0 0;
    padding: 0;
    list-style: none;
  }
  li {
    display: flex;
    align-items: center;
    content-visibility: auto;
    contain-intrinsic-size: auto 46px;
    border-left: 3px solid transparent;
  }
  li.new {
    border-left-color: var(--accent);
  }
  .entry {
    flex: 1;
    min-width: 0;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 7px 8px;
    text-align: left;
  }
  .what {
    flex: 1;
    min-width: 0;
    overflow-wrap: anywhere;
  }
  .new .what {
    font-weight: 700;
  }
  .sign {
    width: 30px;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .remove,
  .try {
    flex: none;
    width: 28px;
    height: 28px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .setting {
    max-width: 620px;
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 20px;
    margin-bottom: 18px;
  }
  .name {
    font-weight: 700;
  }
  .times {
    display: flex;
    flex-wrap: wrap;
    gap: 16px;
    margin-top: 8px;
  }
  table {
    width: 100%;
    max-width: 720px;
    border-collapse: collapse;
  }
  th,
  td {
    padding: 6px 12px 6px 0;
    text-align: left;
  }
  thead th {
    font-size: 12px;
    color: var(--muted);
  }
  tbody th {
    font-weight: 400;
  }
  .sound {
    display: flex;
    align-items: center;
    gap: 6px;
  }
</style>
