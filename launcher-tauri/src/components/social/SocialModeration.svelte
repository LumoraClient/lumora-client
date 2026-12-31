<script lang="ts">
  // "Moderation", in place of the chat, only for accounts the server gave the right: open reports, punishments of a
  // player, limits of the server. The server checks and logs every request.
  import { untrack, type Snippet } from "svelte";
  import { account } from "../../lib/account";
  import { isPicture, type ChatFile } from "../../lib/chatFiles.svelte";
  import { dateTime, t, te } from "../../lib/i18n";
  import { moderation, type Entry, type Limit, type Report, type Who } from "../../lib/moderation";
  import { formatBytes } from "../../lib/settings";
  import { SERVICES, social, type ProfileInfo } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import TabBar from "../TabBar.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";
  import SocialPanel from "./SocialPanel.svelte";

  let { toast, onform, onclose }: { toast: Snippet; onform: (f: SocialForm) => void; onclose: () => void } = $props();

  /** The page starts this anew for another account. */
  const admin = moderation(social.me);
  /** So many reports the server gives at once. */
  const PAGE = 50;
  const KINDS = ["warning", "mute", "ban"] as const;
  /** Minutes; "" = for good. */
  const DURATIONS = [60, 1440, 4320, 10_080, 43_200, 129_600];

  const tabs = $derived([
    ...(social.rights.moderate
      ? [
          { id: "reports", label: t("social.moderation.reports") },
          { id: "player", label: t("social.moderation.player") },
        ]
      : []),
    ...(social.rights.limits ? [{ id: "limits", label: t("social.moderation.limits") }] : []),
  ]);
  let chosen = $state("");
  const tab = $derived(tabs.some((x) => x.id === chosen) ? chosen : (tabs[0]?.id ?? ""));

  let busy = $state(0);
  let failure = $state("");

  let reports = $state.raw<Report[] | null>(null);
  let more = $state(false);
  let notes = $state<Record<number, string>>({});
  /** Reported pictures that were opened, by report and file. */
  let pictures = $state.raw<Record<string, string>>({});

  let name = $state("");
  let player = $state.raw<Who | null>(null);
  let entries = $state.raw<Entry[] | null>(null);
  let profile = $state.raw<ProfileInfo | null>(null);
  const written = $derived(!!profile && (!!profile.about || profile.links.length > 0 || profile.servers.length > 0));
  let kind = $state<(typeof KINDS)[number]>("warning");
  let reason = $state("");
  let minutes = $state("");

  let limits = $state.raw<Limit[] | null>(null);
  let values = $state<Record<string, number | null>>({});

  /** Runs one request; true when it worked. */
  async function run(work: () => Promise<void>): Promise<boolean> {
    busy++;
    failure = "";
    try {
      await work();
      return true;
    } catch (e) {
      failure = te(e);
      return false;
    } finally {
      busy--;
    }
  }

  const look_at = (r: Report, f: ChatFile) =>
    run(async () => {
      pictures = { ...pictures, [`${r.id} ${f.id}`]: await admin.picture(r.id, f.id) };
    });

  const keep = (r: Report, f: ChatFile) =>
    run(async () => {
      const where = await admin.save(r.id, f.id);
      if (where) social.say(t("chat.file.saved.unchecked", where));
    });

  const loadReports = (before: number | null) =>
    run(async () => {
      const page = await admin.reports(before);
      const old = before === null ? [] : (reports ?? []);
      reports = [...old, ...page.filter((r) => !old.some((x) => x.id === r.id))];
      more = page.length >= PAGE;
    });

  const loadLimits = () => run(async () => showLimits(await admin.limits()));

  function showLimits(all: Limit[]) {
    limits = all;
    values = Object.fromEntries(all.map((l) => [l.key, l.value]));
  }

  // each tab asks when it is opened the first time
  $effect(() => {
    const now = tab;
    untrack(() => {
      failure = "";
      if (now === "reports" && !reports) loadReports(null);
      if (now === "limits" && !limits) loadLimits();
    });
  });

  const called = (w: Who) => w.name || social.nameOf(w.uuid);

  const close = (r: Report) =>
    run(async () => {
      await admin.close(r.id, notes[r.id] ?? "");
      delete notes[r.id];
      reports = (reports ?? []).filter((x) => x.id !== r.id);
    });

  function look(w: Who) {
    chosen = "player";
    name = w.name;
    show({ uuid: w.uuid, name: called(w) });
  }

  function show(w: Who) {
    player = w;
    entries = null;
    profile = null;
    return run(async () => {
      const [list, wrote] = await Promise.all([admin.sanctions(w.uuid), social.can("profile") ? admin.profile(w.uuid) : null]);
      if (player?.uuid !== w.uuid) return;
      entries = list;
      profile = wrote;
    });
  }

  function clearProfile(who: Who) {
    onform({
      kind: "confirm",
      title: t("social.moderation.profile.clear"),
      text: t("social.moderation.profile.clear.confirm", who.name),
      action: t("social.moderation.profile.clear"),
      run: async () => {
        if ((await run(() => admin.clearProfile(who.uuid))) && player?.uuid === who.uuid) show(who);
      },
    });
  }

  function find(e: SubmitEvent) {
    e.preventDefault();
    const wanted = name.trim();
    if (!wanted || busy) return;
    run(async () => {
      const { uuid, name: found } = await account.skinLookup(wanted);
      await show({ uuid, name: found });
    });
  }

  function punish(e: SubmitEvent) {
    e.preventDefault();
    const who = player;
    if (!who || busy) return;
    if (!reason.trim()) {
      failure = t("social.moderation.reason_required");
      return;
    }
    const what = { uuid: who.uuid, kind, reason, minutes: minutes ? Number(minutes) : null };
    const until = what.minutes ? t("social.moderation.for", span(what.minutes)) : t("social.account.sanction.forever");
    onform({
      kind: "confirm",
      title: t(`social.account.sanction.${kind}`),
      text: t("social.moderation.confirm", who.name, `${t(`social.account.sanction.${kind}`)} (${until})`, reason.trim()),
      action: t("social.moderation.punish"),
      run: async () => {
        if (await run(() => admin.punish(what))) reason = "";
        if (player?.uuid === who.uuid && !failure) show(who);
      },
    });
  }

  async function lift(x: Entry) {
    const who = player;
    if ((await run(() => admin.lift(x.id))) && who && player?.uuid === who.uuid) show(who);
  }

  function span(min: number): string {
    return min < 1440 ? t("social.moderation.hours", min / 60) : t("social.moderation.days", min / 1440);
  }

  const ends = (x: Entry) => (x.expires ? t("social.account.sanction.until", dateTime(x.expires)) : t("social.account.sanction.forever"));

  /** A limit of a newer server has no name here yet: its key says what it is. */
  function limitName(key: string): string {
    const id = `social.limit.${key}`;
    const name = t(id);
    return name === id ? key : name;
  }

  const over = (x: Entry) => x.lifted > 0 || (x.expires > 0 && x.expires <= social.now);

  function saveLimit(e: SubmitEvent, l: Limit) {
    e.preventDefault();
    const value = values[l.key];
    if (busy || value === null || !Number.isSafeInteger(value) || value === l.value) return;
    run(async () => showLimits(await admin.setLimit(l.key, value)));
  }
</script>

<SocialPanel id="social-moderation-title" title={t("social.moderation.title")} busy={busy > 0} {toast} {onclose}>
  <TabBar {tabs} selected={tab} onselect={(id) => (chosen = id)} />
  {#if failure}<div class="error" role="alert">{failure}</div>{/if}

  {#if tab === "reports"}
    <div class="bar">
      <button disabled={busy > 0} onclick={() => loadReports(null)}><Icon kind="refresh" size={16} /> {t("common.refresh")}</button>
    </div>
    {#if reports}
      {#each reports as r (r.id)}
        <div class="entry">
          <div class="top">
            <b>{t(`social.report.reason.${r.reason}`)}</b>
            <span class="muted">{dateTime(r.created)}</span>
          </div>
          <div>{t("social.moderation.about", called(r.target))}</div>
          <div class="muted">{r.reporter ? t("social.moderation.from", called(r.reporter)) : t("social.moderation.from_deleted")}</div>
          {#if r.text}<div class="text">{r.text}</div>{/if}
          {#if r.messages.length}
            <div class="caption">{t("social.moderation.messages")}</div>
            <div class="said">
              {#each r.messages as m, i (i)}
                <div>
                  <b>{m.mine ? (r.reporter ? called(r.reporter) : t("social.moderation.reporter")) : called(r.target)}</b>
                  <span class="muted">{dateTime(m.at)}{#if m.edited}{" · "}{t("chat.edited")}{/if}</span>
                  <div class="words">{m.text}</div>
                  {#if m.link}<div class="muted words">{m.link}</div>{/if}
                  {#each m.files as f (f.id)}
                    {@const shown = pictures[`${r.id} ${f.id}`]}
                    <div class="act with">
                      <span class="words"><Icon kind={isPicture(f) ? "image" : "archive"} size={14} /> {f.name} · {formatBytes(f.size)}</span>
                      {#if isPicture(f) && !shown}<button disabled={busy > 0} onclick={() => look_at(r, f)}>{t("social.moderation.file.show")}</button>{/if}
                      <button disabled={busy > 0} onclick={() => keep(r, f)}>{t("chat.file.save")}</button>
                    </div>
                    {#if shown}<img src={shown} alt={f.name} />{/if}
                  {/each}
                </div>
              {/each}
            </div>
          {/if}
          <div class="act">
            <input
              bind:value={notes[r.id]}
              maxlength="500"
              autocomplete="off"
              aria-label={t("social.moderation.note")}
              placeholder={t("social.moderation.note")} />
            <button disabled={busy > 0} onclick={() => close(r)}>{t("social.moderation.close")}</button>
            <button disabled={busy > 0} onclick={() => look(r.target)}>{t("social.moderation.look")}</button>
          </div>
        </div>
      {:else}
        <p class="muted">{t("social.moderation.no_reports")}</p>
      {/each}
      {#if more && reports.length > 0}
        <button disabled={busy > 0} onclick={() => loadReports(reports![reports!.length - 1].id)}>{t("social.moderation.older")}</button>
      {/if}
    {:else if busy}
      <p class="muted">{t("common.loading")}</p>
    {/if}
  {:else if tab === "player"}
    <form class="act" onsubmit={find}>
      <input
        bind:value={name}
        maxlength="16"
        spellcheck="false"
        autocomplete="off"
        aria-label={t("social.minecraft_name")}
        placeholder={t("social.minecraft_name")} />
      <button type="submit" class="primary" disabled={busy > 0 || !name.trim()}>{t("social.moderation.find")}</button>
    </form>
    {#if player}
      {@const who = player}
      <h3>{player.name}</h3>
      {#if profile && written}
        <div class="entry">
          <b>{t("social.profile.title.other")}</b>
          {#if profile.about}<div class="text">{profile.about}</div>{/if}
          {#each profile.links as l (l.service)}<div>{SERVICES[l.service].name}: {l.name}</div>{/each}
          {#each profile.servers as address (address)}<div>{address}</div>{/each}
          <div class="act"><button disabled={busy > 0} onclick={() => clearProfile(who)}>{t("social.moderation.profile.clear")}</button></div>
        </div>
      {/if}
      {#if entries}
        {#each entries as x (x.id)}
          <div class="entry" class:over={over(x)}>
            <div class="top">
              <b>{t(`social.account.sanction.${x.kind}`)}</b>
              <span class="muted">
                {dateTime(x.issued)} · {ends(x)}
              </span>
            </div>
            <div class="text">{x.reason}</div>
            {#if x.by}<div class="muted">{t("social.moderation.by", called(x.by))}</div>{/if}
            {#if x.lifted}
              <div class="muted">
                {x.liftedBy
                  ? t("social.moderation.lifted_by", dateTime(x.lifted), called(x.liftedBy))
                  : t("social.moderation.lifted", dateTime(x.lifted))}
              </div>
            {:else if !over(x)}
              <div class="act"><button disabled={busy > 0} onclick={() => lift(x)}>{t("social.moderation.lift")}</button></div>
            {/if}
          </div>
        {:else}
          <p class="muted">{t("social.moderation.no_entries")}</p>
        {/each}
        <h3>{t("social.moderation.new")}</h3>
        <form class="new" onsubmit={punish}>
          <select bind:value={kind} aria-label={t("social.moderation.kind")}>
            {#each KINDS as k (k)}<option value={k}>{t(`social.account.sanction.${k}`)}</option>{/each}
          </select>
          <select bind:value={minutes} aria-label={t("social.moderation.duration")}>
            <option value="">{t("social.account.sanction.forever")}</option>
            {#each DURATIONS as m (m)}<option value={String(m)}>{span(m)}</option>{/each}
          </select>
          <input
            class="reason"
            bind:value={reason}
            maxlength="500"
            autocomplete="off"
            aria-label={t("social.moderation.reason")}
            placeholder={t("social.moderation.reason")} />
          <button type="submit" class="danger" disabled={busy > 0}>{t("social.moderation.punish_dots")}</button>
        </form>
      {:else if busy}
        <p class="muted">{t("common.loading")}</p>
      {/if}
    {/if}
  {:else if tab === "limits"}
    <p class="muted">{t("social.moderation.limits.text")}</p>
    {#each limits ?? [] as l (l.key)}
      <form class="limit" onsubmit={(e) => saveLimit(e, l)}>
        <label for="limit-{l.key}">
          <span class="name">{limitName(l.key)}</span>
          <span class="muted"><code>{l.key}</code> · {t("social.moderation.limits.range", l.standard, l.min, l.max)}</span>
        </label>
        <input id="limit-{l.key}" type="number" bind:value={values[l.key]} min={l.min} max={l.max} step="1" required />
        <button type="submit" disabled={busy > 0 || values[l.key] === l.value}>{t("common.save")}</button>
      </form>
    {/each}
    {#if !limits && busy}<p class="muted">{t("common.loading")}</p>{/if}
  {/if}
</SocialPanel>

<style>
  .error {
    margin-top: 10px;
  }
  .bar {
    margin: 14px 0;
  }
  .bar button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .entry {
    max-width: 760px;
    margin-bottom: 10px;
    padding: 10px 12px;
    border: 1px solid var(--border);
    border-radius: 7px;
  }
  .entry.over {
    opacity: 0.65;
  }
  .top {
    display: flex;
    flex-wrap: wrap;
    justify-content: space-between;
    gap: 4px 14px;
  }
  .text {
    margin-top: 6px;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    user-select: text;
  }
  .caption {
    margin-top: 10px;
    font-size: 12.5px;
  }
  .said {
    max-height: 240px;
    display: flex;
    flex-direction: column;
    gap: 8px;
    margin-top: 6px;
    padding: 10px 12px;
    overflow-y: auto;
    font-size: 13px;
    line-height: 1.4;
    background: var(--surface-2);
    border-radius: 7px;
  }
  .words {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    user-select: text;
  }
  .act {
    max-width: 760px;
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 10px;
  }
  .with {
    align-items: center;
    margin-top: 6px;
  }
  .said img {
    display: block;
    max-width: 100%;
    max-height: 420px;
    margin-top: 6px;
  }
  .act input {
    flex: 1;
    min-width: 160px;
  }
  form.act {
    margin-top: 14px;
  }
  h3 {
    margin: 18px 0 10px;
    font-size: 15px;
    font-weight: 700;
    overflow-wrap: anywhere;
  }
  p {
    margin: 14px 0;
  }
  .new {
    max-width: 760px;
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .reason {
    flex: 1;
    min-width: 200px;
  }
  .limit {
    max-width: 760px;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 5px 0;
  }
  .limit label {
    flex: 1;
    min-width: 0;
  }
  .limit .name {
    display: block;
    overflow-wrap: anywhere;
  }
  .limit code {
    font-size: 11.5px;
  }
  .limit label .muted {
    font-size: 12px;
  }
  .limit input {
    width: 130px;
  }
</style>
