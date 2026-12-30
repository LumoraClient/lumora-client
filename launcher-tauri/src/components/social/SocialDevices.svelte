<script lang="ts">
  // "Geräte und Schlüssel", in place of the chat: set up the keys of this account, the PCs that have some, let a new one
  // in with its code, recovery key, a new identity, and the open connections. It prepares encryption and says so: the
  // chat itself is not encrypted yet.
  import { untrack, type Snippet } from "svelte";
  import { devices, type Pc, type Session } from "../../lib/devices";
  import { dateTime, t, te } from "../../lib/i18n";
  import { clock, longDay, social } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";
  import SocialPanel from "./SocialPanel.svelte";
  import SocialRecovery from "./SocialRecovery.svelte";

  let { toast, onform, onclose }: { toast: Snippet; onform: (f: SocialForm) => void; onclose: () => void } = $props();

  const me = $derived(social.me);
  const api = $derived(devices(me));
  const d = $derived(social.state?.devices);
  const known = $derived(social.can("e2ee.keys"));
  const standing = $derived(d?.error ? "unknown" : (d?.standing ?? "unknown"));
  const code = $derived(d?.code && d.code.expires > social.now ? d.code : null);
  const pending = $derived(d?.pending && d.pending.expires > social.now ? d.pending : null);
  /** Another way in is offered: with a code, with the recovery key, or with a new identity. */
  const outside = $derived(["other", "removed", "changed", "blocked", "unreadable"].includes(standing));
  /** The server shows the identity that is still here, although another one took its place. */
  const replaced = $derived(standing === "rollback" && !!d?.replaced && !!d.ownKey);
  /** Blocked or removed, but with the private key: maybe it was somebody else. */
  const returns = $derived(!!d?.ownKey && (standing === "blocked" || standing === "removed"));

  let pcs = $state.raw<Pc[] | null>(null);
  let sessions = $state.raw<Session[] | null>(null);
  let failure = $state("");
  let sessionsFailure = $state("");
  let busy = $state(0);
  /** A new recovery key is on screen. */
  let recovery = $state(false);

  const wanted = $derived(social.online && standing === "active" ? `${me} ${d?.revision}` : "");
  $effect(() => {
    const run = wanted;
    if (!run) {
      pcs = null;
      recovery = false;
      return;
    }
    untrack(loadPcs);
  });

  // over the REST API: also without a connection
  $effect(() => {
    sessions = null;
    if (me) untrack(loadSessions);
  });

  async function loadPcs() {
    const run = wanted;
    busy++;
    try {
      const all = await api.all();
      if (run === wanted) [pcs, failure] = [all, ""];
    } catch (e) {
      if (run === wanted) failure = te(e);
    }
    busy--;
  }

  async function loadSessions() {
    const who = me;
    busy++;
    try {
      const all = await api.sessions();
      if (who === me) [sessions, sessionsFailure] = [all, ""];
    } catch (e) {
      if (who === me) sessionsFailure = te(e);
    }
    busy--;
  }

  /** A button without a dialog: its failure shows above. */
  async function act(work: () => Promise<unknown>) {
    busy++;
    failure = "";
    try {
      await work();
    } catch (e) {
      failure = te(e);
    }
    busy--;
  }

  const pcName = (p: { name: string }) => p.name || t("devices.unnamed");
  const nameOf = (pc: string | null) => {
    const p = pc && pcs?.find((x) => x.pc === pc);
    return p ? pcName(p) : "";
  };
  /** Never the name of the computer: that one often has the name of a person in it. */
  const freshName = () => {
    for (let n = Math.max(1, (d?.pcs ?? 0) + 1); ; n++) {
      const name = t("devices.name.default", n);
      if (!pcs?.some((p) => p.name === name)) return name;
    }
  };

  function setUp() {
    const replace = standing === "missing";
    onform({
      kind: "device",
      title: t("devices.set_up"),
      text: t(replace ? "devices.missing.sure" : "devices.set_up.text"),
      name: t("devices.name.default", 1),
      danger: replace,
      action: t("devices.set_up"),
      run: async (name) => {
        await api.setUp(name, replace);
        await social.refresh();
        recovery = !!social.state?.devices.manages;
      },
    });
  }

  function join() {
    onform({
      kind: "device",
      title: t("devices.join"),
      text: t("devices.join.text"),
      name: freshName(),
      action: t("devices.join.button"),
      run: (name) => api.join(name),
    });
  }

  /** The blocked PCs that the next list leaves out for good; null when another account is active by now. */
  async function dropped(itself: boolean) {
    const who = me;
    const all = await api.dropped(itself);
    if (who !== me) return null;
    const names = all.map((p) => p.name || t("devices.unnamed_since", longDay(p.since))).join(", ");
    return { pcs: all.map((p) => p.pc), warning: names ? t("devices.approve.drops", names) : "" };
  }

  async function restore() {
    const active = standing === "active";
    const back = standing === "rollback";
    const gone = active ? { pcs: [], warning: "" } : await dropped(true);
    if (!gone) return;
    onform({
      kind: "device",
      title: t("devices.restore"),
      text: t(active ? "devices.restore.text.active" : back ? "devices.old.use.text" : "devices.restore.text"),
      warning: gone.warning,
      danger: back,
      name: active ? null : freshName(),
      typed: { label: t("devices.recovery"), missing: t("devices.restore.required"), max: 120 },
      action: t("devices.restore.button"),
      run: (name, typed) => api.restore(name, typed, gone.pcs),
    });
  }

  async function approve() {
    const gone = await dropped(false);
    if (!gone) return;
    onform({
      kind: "device",
      title: t("devices.approve"),
      text: t("devices.approve.text"),
      warning: gone.warning,
      name: null,
      typed: { label: t("devices.approve.code"), missing: t("devices.approve.required"), max: 40 },
      action: t("devices.approve.button"),
      run: (_, typed) => api.approve(typed, gone.pcs),
    });
  }

  /** With the identity that is here this PC lets itself in again. */
  async function reclaim(title: string, text: string, action: string, danger = false) {
    const gone = await dropped(true);
    if (!gone) return;
    onform({
      kind: "device",
      title,
      text,
      warning: [d?.reset ? t("devices.reclaim.reset") : "", gone.warning].filter(Boolean).join(" "),
      name: freshName(),
      danger,
      action,
      run: (name) => api.reclaim(name, gone.pcs),
    });
  }

  const notMe = () => reclaim(t("devices.blocked.not_me"), t("devices.blocked.not_me.text"), t("devices.blocked.not_me.button"));
  const repair = () => reclaim(t("devices.unreadable.repair"), t("devices.unreadable.repair.text"), t("devices.unreadable.repair.button"));
  const backToReplaced = () => reclaim(t("devices.old.use"), t("devices.old.use.text"), t("devices.old.use"), true);

  async function useOld() {
    const gone = await dropped(true);
    if (!gone) return;
    onform({
      kind: "device",
      title: t("devices.old.use"),
      text: t("devices.old.use.text"),
      warning: gone.warning,
      name: freshName(),
      danger: true,
      action: t("devices.old.use"),
      run: (name) => api.useOld(name, gone.pcs),
    });
  }

  function forgetOld() {
    onform({
      kind: "device",
      title: t("devices.old.forget"),
      text: t("devices.old.forget.text"),
      name: null,
      danger: true,
      action: t("devices.old.forget"),
      run: () => api.forgetOld(),
    });
  }

  /** Nobody typed the code: whoever let this PC in is not the player. */
  function notJoined() {
    onform({
      kind: "device",
      title: t("devices.joined.no"),
      text: t("devices.joined.no.text"),
      name: null,
      action: t("devices.joined.no.button"),
      run: () => api.notJoined(),
    });
  }

  function giveUp() {
    onform({
      kind: "device",
      title: t("devices.blocked.me"),
      text: t("devices.blocked.me.text"),
      warning: d?.recovery ? "" : t("devices.last_key.blocked"),
      name: null,
      danger: true,
      action: t("devices.blocked.me.button"),
      run: () => api.giveUp(),
    });
  }

  function newIdentity() {
    onform({
      kind: "device",
      title: t("devices.identity.new"),
      text: t("devices.identity.new.text"),
      name: t("devices.name.default", 1),
      danger: true,
      action: t("devices.identity.new.button"),
      run: async (name) => {
        const due = await api.newIdentity(name);
        await social.refresh();
        if (due) social.say(t("devices.identity.due", dateTime(due)));
        else recovery = !!social.state?.devices.manages;
      },
    });
  }

  function rename(p: Pc) {
    onform({
      kind: "device",
      title: t("devices.rename"),
      text: t("devices.rename.text"),
      name: p.name,
      action: t("common.save"),
      run: async (name) => {
        await api.rename(p.pc, name);
        await loadPcs();
      },
    });
  }

  function remove(p: Pick<Pc, "pc" | "name" | "own">) {
    onform({
      kind: "removePc",
      title: t("devices.remove.title", pcName(p)),
      own: p.own,
      manages: !!d?.manages,
      recover: p.own && d?.manages && !d.recovery ? () => (recovery = true) : undefined,
      action: t("common.remove"),
      run: async () => {
        await api.remove(p.pc);
        await loadSessions();
      },
    });
  }

  async function end(s: Session) {
    await act(() => api.endSession(s.id));
    await loadSessions();
  }
</script>

{#snippet identityButton()}
  <h3>{t("social.section.danger")}</h3>
  <p>{t("devices.identity.when")}</p>
  <button class="danger fail" disabled={busy > 0} onclick={newIdentity}>{t("devices.identity.new_dots")}</button>
{/snippet}

{#snippet pendingBox()}
  {#if pending}
    <div class="box">
      <p>{t("devices.pending", pending.name || t("devices.unnamed"), clock(pending.expires))}</p>
      <div class="buttons">
        <button class="primary" disabled={busy > 0} onclick={() => act(approve)}>{t("devices.approve_dots")}</button>
        <button disabled={busy > 0} onclick={() => act(() => api.reject())}>{t("devices.reject")}</button>
      </div>
    </div>
  {/if}
{/snippet}

{#snippet oldBox()}
  {#if d?.old || replaced}
    <h3>{t("devices.old")}</h3>
    <p>{t(d?.oldKey || replaced ? "devices.old.shown" : "devices.old.there")}</p>
    <div class="buttons">
      {#if d?.oldKey || replaced}
        <button disabled={busy > 0} onclick={() => act(replaced ? backToReplaced : useOld)}>{t("devices.old.use_dots")}</button>
      {/if}
      {#if d?.old}<button class="danger fail" disabled={busy > 0} onclick={forgetOld}>{t("devices.old.forget_dots")}</button>{/if}
    </div>
  {/if}
{/snippet}

<SocialPanel id="social-devices-title" title={t("devices.title")} busy={busy > 0} {toast} {onclose}>
  <div class="content">
    {#if failure}<div class="error" role="alert">{failure}</div>{/if}
    {#if recovery}
      <SocialRecovery replaces={!!d?.recovery} old={!!d?.old} onclose={() => (recovery = false)} />
    {:else}
      {#if d?.reset}
        <div class="box warn" role="status">
          <p>
            {d.resetHere
              ? t("devices.reset.here", dateTime(d.reset))
              : t(d.resetLost ? "devices.reset.lost" : "devices.reset.other", dateTime(d.reset))}
          </p>
          {#if !d.resetHere}<p>{t("devices.reset.advice")}</p>{/if}
          {#if d.signedIn || d.manages}
            <button class={d.resetHere ? "" : "primary"} disabled={busy > 0} onclick={() => act(() => api.refuseIdentity())}>
              {d.resetHere ? t("devices.reset.withdraw") : t("devices.reset.refuse")}
            </button>
          {/if}
        </div>
      {/if}

      {#if d && !d.available}
        <p>{t("devices.unavailable")}</p>
      {:else if !social.online}
        <p>{t("social.not_connected")}</p>
      {:else if !known}
        <p>{t("devices.old_server")}</p>
      {:else if d?.error}
        <div class="error" role="alert">{te(d.error)}</div>
      {:else if standing === "unknown"}
        <p class="muted">{t("common.loading")}</p>
      {:else if standing === "waiting"}
        <p>{t("devices.waits_for_game")}</p>
      {:else if standing === "none"}
        <p>{t("devices.intro")}</p>
        <p>{t("devices.not_encrypted")}</p>
        <button class="primary" disabled={busy > 0} onclick={setUp}>{t("devices.set_up_dots")}</button>
      {:else if standing === "missing"}
        <p class="warned">{t("devices.missing")}</p>
        <button disabled={busy > 0} onclick={setUp}>{t("devices.missing.set_up")}</button>
      {:else if standing === "rollback"}
        <p class="warned">{t(d?.replaced ? "devices.rollback.replaced" : "devices.rollback")}</p>
        {@render pendingBox()}
        {@render oldBox()}
        {#if d?.replaced && d.recovery}
          <h3>{t("devices.recovery")}</h3>
          <p>{t("devices.rollback.recovery")}</p>
          <button disabled={busy > 0} onclick={() => act(restore)}>{t("devices.restore_dots")}</button>
        {/if}
        {@render identityButton()}
      {:else if standing === "back"}
        <p class="warned">{t(d?.ownNew ? "devices.back.own" : "devices.back")}</p>
        <button class={d?.ownNew ? "" : "primary"} disabled={busy > 0} onclick={() => act(() => api.keepIdentity())}>
          {t(d?.ownNew ? "devices.back.own.keep" : "devices.back.keep")}
        </button>
      {:else if standing === "invalid"}
        <p class="warned">{t("devices.invalid")}</p>
      {:else if returns}
        <div class="box warn">
          <h3>{t(standing === "removed" ? "devices.removed.title" : "devices.blocked.title")}</h3>
          <p>{t(standing === "removed" ? "devices.removed.text" : "devices.blocked.text")}</p>
          <p>{t("devices.microsoft")}</p>
          <div class="buttons">
            <button class="primary" disabled={busy > 0} onclick={() => act(notMe)}>{t("devices.blocked.not_me_dots")}</button>
            <button disabled={busy > 0} onclick={giveUp}>{t("devices.blocked.me_dots")}</button>
          </div>
        </div>
      {:else if outside}
        {#if code}
          <h3>{t("devices.join.waiting")}</h3>
          <p>{t("devices.join.show")}</p>
          <p>{t("devices.join.unsure")}</p>
          <div class="code">{code.code}</div>
          <p class="muted">{t("devices.join.until", clock(code.expires))}</p>
          <button disabled={busy > 0} onclick={() => act(() => api.cancelJoin())}>{t("common.cancel")}</button>
        {:else}
          {#if standing === "changed"}
            <p class="warned">{t("devices.changed")}</p>
            <p>{t("devices.microsoft")}</p>
            {@render pendingBox()}
          {:else if standing === "removed" || standing === "blocked"}
            <p>{t("devices.removed")}</p>
          {:else if standing === "unreadable"}
            <p class="warned">{t(d?.ownKey ? "devices.unreadable.own" : "devices.unreadable")}</p>
          {:else}
            <p>{t("devices.other")}</p>
          {/if}
          {#if d?.joining}<p>{t("devices.join.again")}</p>{/if}
          <div class="buttons">
            {#if standing === "unreadable" && d?.ownKey}
              <button class="primary" disabled={busy > 0} onclick={() => act(repair)}>{t("devices.unreadable.repair_dots")}</button>
              <button disabled={busy > 0} onclick={join}>{t("devices.join_dots")}</button>
            {:else}
              <button class="primary" disabled={busy > 0} onclick={join}>{t("devices.join_dots")}</button>
            {/if}
            {#if d?.recovery}<button disabled={busy > 0} onclick={() => act(restore)}>{t("devices.restore_dots")}</button>{/if}
            {#if d?.joining}<button disabled={busy > 0} onclick={() => act(() => api.cancelJoin())}>{t("devices.join.cancel")}</button>{/if}
          </div>
          {@render oldBox()}
          {@render identityButton()}
        {/if}
      {:else if d?.joined}
        <div class="box warn">
          <h3>{t("devices.joined")}</h3>
          <p>{t("devices.joined.text")}</p>
          <div class="buttons">
            <button class="primary" disabled={busy > 0} onclick={() => act(() => api.confirmJoined())}>{t("devices.joined.yes")}</button>
            <button disabled={busy > 0} onclick={notJoined}>{t("devices.joined.no")}</button>
          </div>
        </div>
      {:else}
        {#if d?.strangers.length}
          {@const strangers = d.strangers}
          <div class="box warn">
            <h3>{t("devices.stranger", strangers.map(pcName).join(", "))}</h3>
            <p>{t("devices.stranger.text")}</p>
            <p>{t("devices.stranger.advice")}</p>
            <div class="buttons">
              <button disabled={busy > 0} onclick={() => act(() => api.recognize(strangers.flatMap((s) => s.devices)))}>
                {t("devices.blocked.me")}
              </button>
              {#each strangers as s (s.pc)}
                <button class="danger fail" disabled={busy > 0} onclick={() => remove({ ...s, own: false })}>
                  {t("devices.remove.title_dots", pcName(s))}
                </button>
              {/each}
            </div>
          </div>
        {/if}
        <p><b>{t("devices.prepared")}</b> {t("devices.not_encrypted")}</p>
        {#if d?.waitsForGame}<p class="warned">{t("devices.waits_for_game")}</p>{/if}
        {@render pendingBox()}

        <h3>{t("devices.pcs")}</h3>
        {#if pcs}
          <ul>
            {#each pcs as p (p.pc)}
              <li>
                <div class="grow">
                  <b>{pcName(p)}</b>
                  {#if p.own}<span class="mark">{t("devices.this_pc")}</span>{/if}
                  {#if p.blocked}<span class="mark fail">{t("devices.is_blocked")}</span>{/if}
                  <div class="muted">
                    {t("devices.since", longDay(p.since))}{p.lastActive ? ` · ${t("devices.last_active", longDay(p.lastActive))}` : ""}
                  </div>
                </div>
                <button disabled={busy > 0} onclick={() => rename(p)}>{t("devices.rename_dots")}</button>
                {#if pcs.length > 1}
                  <button class="danger fail" disabled={busy > 0} onclick={() => remove(p)}>{t("devices.remove_dots")}</button>
                {/if}
              </li>
            {/each}
          </ul>
        {:else if busy}
          <p class="muted">{t("common.loading")}</p>
        {/if}
        <p class="muted">{d?.manages ? t("devices.add") : t("devices.no_rights")}</p>

        <h3>{t("devices.recovery")}</h3>
        {#if d?.manages}
          <p class:warned={!d.recovery}>{d.recovery ? t("devices.recovery.there") : t("devices.recovery.missing")}</p>
          <button class={d.recovery ? "" : "primary"} disabled={busy > 0} onclick={() => (recovery = true)}>
            {d.recovery ? t("devices.recovery.replace") : t("devices.recovery.create")}
          </button>
        {:else}
          <p>{d?.recovery ? t("devices.recovery.enter") : t("devices.recovery.none")}</p>
          {#if d?.recovery}<button disabled={busy > 0} onclick={() => act(restore)}>{t("devices.restore_dots")}</button>{/if}
        {/if}

        {#if d?.old}
          <h3>{t("devices.old")}</h3>
          <p>{t("devices.old.there")}</p>
          <button class="danger fail" disabled={busy > 0} onclick={forgetOld}>{t("devices.old.forget_dots")}</button>
        {/if}
        {@render identityButton()}
      {/if}

      <h3>{t("devices.sessions")}</h3>
      <p>{t("devices.sessions.text")}</p>
      {#if sessionsFailure}<div class="error" role="alert">{sessionsFailure}</div>{/if}
      {#if sessions}
        <ul>
          {#each sessions as x (x.id)}
            <li>
              <div class="grow">
                <b>{x.kind === "game" ? t("devices.session.game") : t("devices.session.launcher")}</b>
                {#if x.own}<span class="mark">{t("devices.session.own")}</span>{/if}
                <div class="muted">{[nameOf(x.pc), t("devices.session.since", dateTime(x.since))].filter(Boolean).join(" · ")}</div>
              </div>
              {#if !x.own}<button disabled={busy > 0} onclick={() => end(x)}>{t("devices.session.end")}</button>{/if}
            </li>
          {:else}
            <li class="muted">{t("devices.sessions.none")}</li>
          {/each}
        </ul>
      {/if}
      <button disabled={busy > 0} onclick={loadSessions}><Icon kind="refresh" size={16} /> {t("common.refresh")}</button>
    {/if}
  </div>
</SocialPanel>

<style>
  .content {
    max-width: 680px;
  }
  h3 {
    margin: 0;
    padding: 24px 0 8px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  p {
    margin: 0 0 12px;
    overflow-wrap: anywhere;
  }
  .content button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .buttons {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }
  .box {
    margin-bottom: 14px;
    padding: 12px 14px;
    border: 1px solid var(--border);
    border-radius: 7px;
  }
  .box h3 {
    padding-top: 0;
    font-size: 15px;
    color: var(--text);
  }
  .box.warn {
    border-color: var(--warn);
  }
  .warned {
    color: var(--warn);
  }
  .fail {
    color: var(--fail);
  }
  .code {
    margin: 4px 0 12px;
    font-family: monospace;
    font-size: 26px;
    font-weight: 700;
    letter-spacing: 1px;
    user-select: text;
  }
  ul {
    display: flex;
    flex-direction: column;
    gap: 8px;
    margin: 0 0 12px;
    padding: 0;
    list-style: none;
  }
  li {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }
  .grow {
    flex: 1;
    min-width: 180px;
    overflow-wrap: anywhere;
  }
  .mark {
    margin-left: 6px;
    padding: 2px 7px;
    border-radius: 5px;
    font-size: 11.5px;
    background: var(--surface-2);
  }
  .error {
    margin-bottom: 10px;
  }
</style>
