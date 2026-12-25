<script lang="ts">
  // Konto (AccountPage.java): tabs Allgemein / Sicherheit / Verlauf. Allgemein shows the 3D skin preview with a player
  // lookup on the left; on the right the signed-in accounts, skin & cape changes for the active account (straight at
  // Mojang, with the account's fresh token that never leaves Rust) and the local skin library.
  import { t, te, tn } from "../lib/i18n";
  import { api, type AccountList } from "../lib/api";
  import { account, type PlayerSkin, type SavedSkin, type SkinProfile } from "../lib/account";
  import { ago } from "../lib/instanceUi";
  import { social } from "../lib/social.svelte";
  import Avatar from "../components/Avatar.svelte";
  import Icon from "../components/Icon.svelte";
  import MessageDialog from "../components/MessageDialog.svelte";
  import SkinViewer from "../components/SkinViewer.svelte";
  import RankBadge from "../components/social/RankBadge.svelte";
  import TabBar from "../components/TabBar.svelte";
  import SecurityTab from "./account/SecurityTab.svelte";
  import HistoryTab from "./account/HistoryTab.svelte";

  let {
    accounts,
    tab = "general",
    onchange,
    onsignin,
    onjoin,
  }: {
    accounts: AccountList;
    tab?: string;
    onchange: (l: AccountList) => void;
    onsignin: () => void;
    onjoin: (address: string) => void;
  } = $props();

  // svelte-ignore state_referenced_locally
  let current = $state(tab);
  /** Bumped whenever the tabs should reload (account changes, tab switch). */
  let stamp = $state(0);

  // ---------------------------------------------------------------- preview

  let preview = $state<{ png: string | null; slim: boolean }>({ png: null, slim: false });
  let skinTitle = $state("");
  let skinHint = $state("");
  let lookup = $state("");
  let generation = 0;
  const defaults = new Map<boolean, Promise<string | null>>();

  function defaultSkin(slim: boolean): Promise<string | null> {
    if (!defaults.has(slim)) defaults.set(slim, account.skinDefault(slim).catch(() => null));
    return defaults.get(slim)!;
  }

  async function apply(s: PlayerSkin, label: string, gen: number) {
    const png = s.png ?? (await defaultSkin(s.slim));
    if (gen !== generation) return;
    skinTitle = s.name || skinTitle;
    preview = { png, slim: s.slim };
    skinHint = [label, t(s.slim ? "account.skin.slim_arms" : "account.skin.classic_arms"), ...(s.png ? [] : [t("account.skin.default")]), t("account.skin.drag")].join("  ·  ");
  }

  async function showByUuid(uuid: string, name: string, label: string) {
    const gen = ++generation;
    skinTitle = name;
    skinHint = t("account.skin.loading");
    try {
      await apply(await account.skinOf(uuid), label, gen);
    } catch (e) {
      if (gen !== generation) return;
      skinHint = t("account.skin.unavailable", te(e));
      preview = { png: await defaultSkin(false), slim: false };
    }
  }

  async function showByName() {
    const name = lookup.trim();
    if (!name) return;
    const gen = ++generation;
    skinTitle = name;
    skinHint = t("account.skin.loading");
    try {
      await apply(await account.skinLookup(name), t("account.player"), gen);
    } catch (e) {
      if (gen === generation) skinHint = te(e);
    }
  }

  async function showDefault() {
    const gen = ++generation;
    skinTitle = t("account.none_short");
    skinHint = `${t("account.skin.default")}  ·  ${t("account.skin.drag")}`;
    const png = await defaultSkin(false);
    if (gen === generation) preview = { png, slim: false };
  }

  // ---------------------------------------------------------------- accounts

  const activeAccount = $derived(accounts.accounts.find((a) => a.uuid === accounts.active) ?? null);
  let error = $state<{ title: string; text: string } | null>(null);
  let ask = $state<{ title: string; text: string; yes: () => void } | null>(null);

  async function change(action: () => Promise<AccountList>, failKey: string) {
    try {
      onchange(await action());
      stamp++;
    } catch (e) {
      error = { title: t(failKey), text: te(e) };
    }
  }

  function use(uuid: string) {
    change(() => api.setActive(uuid), "account.switch.failed");
  }

  function remove(uuid: string, name: string) {
    ask = { title: t("account.sign_out"), text: t("account.remove.confirm", name), yes: () => change(() => api.remove(uuid), "account.sign_out.failed") };
  }

  // ---------------------------------------------------------------- skin & cape

  let profile = $state<SkinProfile | null>(null);
  let skinStatus = $state(" ");
  let library = $state<SavedSkin[]>([]);
  let busy = $state(false);

  async function refreshSkinTools() {
    library = await account.library().catch(() => []);
    profile = null;
    if (!accounts.active) {
      skinStatus = t("account.skin.sign_in");
      return;
    }
    try {
      const p = await account.profile();
      profile = p;
      skinStatus = p.capes.length === 0 ? t("account.cape.none_owned") : tn("account.cape.owned", p.capes.length);
    } catch (e) {
      skinStatus = te(e);
    }
  }

  /** A profile change with the fresh token (renewed silently in Rust; never shown or logged). */
  async function withToken(busyText: string, call: () => Promise<SkinProfile>, done: string) {
    if (!accounts.active) {
      onsignin();
      return;
    }
    busy = true;
    skinStatus = busyText;
    try {
      profile = await call();
      library = await account.library().catch(() => library);
      skinStatus = done;
    } catch (e) {
      skinStatus = " ";
      error = { title: t("account.skin_cape"), text: te(e) };
    } finally {
      busy = false;
    }
  }

  const activeCape = $derived(profile?.capes.find((c) => c.state.toUpperCase() === "ACTIVE")?.id ?? "");

  function chooseCape(id: string) {
    withToken(t("account.cape.changing"), () => account.cape(id || null), id ? t("account.cape.changed") : t("account.cape.hidden"));
  }

  function resetSkin() {
    ask = {
      title: t("account.skin"),
      text: t("account.skin.reset.confirm"),
      yes: () => withToken(t("account.skin.resetting"), () => account.reset(), t("account.skin.reset.done")),
    };
  }

  /** The upload dialog: model, keep in the library and its name. */
  let upload = $state<{ png: string; slim: boolean; keep: boolean; name: string } | null>(null);
  let restore: { png: string | null; slim: boolean } | null = null;

  async function chooseAndUpload() {
    try {
      const f = await account.pickFile();
      if (!f) return;
      restore = preview;
      upload = { png: f.png, slim: false, keep: true, name: f.name };
      preview = { png: f.png, slim: false };
    } catch (e) {
      error = { title: t("account.skin"), text: te(e) };
    }
  }

  function closeUpload(ok: boolean) {
    const u = upload;
    upload = null;
    if (!u) return;
    if (!ok) {
      if (restore) preview = restore;
      return;
    }
    preview = { png: u.png, slim: u.slim };
    withToken(t("account.skin.uploading"), () => account.upload(u.png, u.slim, u.keep ? u.name : null), t("account.skin.changed"));
  }

  function applySaved(s: SavedSkin) {
    preview = { png: s.png, slim: s.slim };
    withToken(t("account.skin.uploading"), () => account.libraryApply(s.id), t("account.skin.changed"));
  }

  function previewSaved(s: SavedSkin) {
    generation++;
    preview = { png: s.png, slim: s.slim };
    skinTitle = s.name;
    skinHint = t("account.skin.preview_library");
  }

  function deleteSaved(s: SavedSkin) {
    ask = {
      title: t("account.skin_library"),
      text: t("account.skin_library.delete.confirm", s.name),
      yes: async () => {
        try {
          library = await account.libraryDelete(s.id);
        } catch (e) {
          error = { title: t("account.skin_library"), text: te(e) };
        }
      },
    };
  }

  // reload when the accounts change (sign-in, switch, sign-out)
  $effect(() => {
    const a = activeAccount;
    if (a) showByUuid(a.uuid, a.username, t("account.active"));
    else showDefault();
    refreshSkinTools();
  });

  function select(id: string) {
    current = id;
    stamp++;
  }
</script>

<div class="page">
  <div class="top">
    <div class="page-title">{t("nav.account")}</div>
    <div class="page-subtitle">{t("account.subtitle")}</div>
    <div class="tabs">
      <TabBar
        tabs={[
          { id: "general", label: t("account.tab.general") },
          { id: "security", label: t("account.tab.security") },
          { id: "history", label: t("account.tab.history") },
        ]}
        selected={current}
        onselect={select} />
    </div>
  </div>

  {#if current === "general"}
    <div class="body">
      <div class="card skin">
        <div class="heading">{skinTitle}</div>
        <div class="skin-hint muted">{skinHint}</div>
        <div class="viewer"><SkinViewer png={preview.png} slim={preview.slim} /></div>
        <form
          class="lookup"
          onsubmit={(e) => {
            e.preventDefault();
            showByName();
          }}>
          <span class="field">
            <Icon kind="search" size={16} color="var(--muted)" />
            <input bind:value={lookup} placeholder={t("account.skin.lookup")} maxlength="16" spellcheck="false" />
          </span>
          <button type="submit">{t("common.view")}</button>
        </form>
      </div>

      <div class="right">
        <div class="section">
          <div class="section-head"><span class="section-title">{t("account.accounts")}</span><span class="muted">{t("account.accounts.hint")}</span></div>
          <button class="add" onclick={onsignin}><Icon kind="plus" size={15} />{t("account.add")}</button>
        </div>
        {#if accounts.accounts.length === 0}
          <div class="card row">
            <Icon kind="user" size={26} color="var(--accent-hover)" />
            <div class="who">
              <div class="name">{t("account.none")}</div>
              <div class="muted text">{t("account.none.text")}</div>
            </div>
          </div>
        {/if}
        {#each accounts.accounts as a (a.uuid)}
          {@const active = a.uuid === accounts.active}
          <div class="card row" class:selected={active}>
            <Avatar name={a.username} uuid={a.uuid} size={40} />
            <div class="who">
              <div class="line">
                <span class="name">{a.username}</span>
                {#if active}<span class="chip">{t("account.active_chip")}</span>{/if}
                {#if social.me === a.uuid.replaceAll("-", "").toLowerCase()}<RankBadge rank={social.state?.me.rank ?? ""} named />{/if}
              </div>
              <div class="muted sub" title={`UUID ${a.uuid}`}>{t("account.last_used", ago(a.lastUsed))}</div>
            </div>
            <div class="buttons">
              <button class="icon" title={t("account.skin.view")} aria-label={t("account.skin.view")} onclick={() => showByUuid(a.uuid, a.username, t("nav.account"))}>
                <Icon kind="user" size={15} />
              </button>
              {#if !active}<button onclick={() => use(a.uuid)}>{t("account.use")}</button>{/if}
              <button onclick={() => remove(a.uuid, a.username)}>{t("account.sign_out")}</button>
            </div>
          </div>
        {/each}

        <div class="section-head gap"><span class="section-title">{t("account.skin_cape")}</span><span class="muted">{t("account.skin_cape.hint")}</span></div>
        <div class="card tools">
          <div class="tool-buttons">
            <button disabled={busy} onclick={chooseAndUpload}><Icon kind="shirt" size={15} />{t("account.skin.upload_dots")}</button>
            <button disabled={busy} onclick={resetSkin}><Icon kind="refresh" size={15} />{t("account.skin.default")}</button>
          </div>
          <label class="cape">
            <span>{t("account.cape")}</span>
            <select value={activeCape} disabled={busy || !profile || profile.capes.length === 0} onchange={(e) => chooseCape(e.currentTarget.value)}>
              <option value="">{t("account.cape.none")}</option>
              {#each profile?.capes ?? [] as c (c.id)}
                <option value={c.id}>{c.alias ?? t("account.cape")}</option>
              {/each}
            </select>
          </label>
          <div class="muted status">{skinStatus}</div>
        </div>

        <div class="section-head gap"><span class="section-title">{t("account.skin_library")}</span><span class="muted">{t("account.skin_library.hint")}</span></div>
        {#if library.length === 0}
          <p class="muted text">{t("account.skin_library.empty")}</p>
        {/if}
        {#each library as s (s.id)}
          <div class="card saved">
            <span class="face" style:background-image="url({s.png})"><span style:background-image="url({s.png})"></span></span>
            <div class="who">
              <div class="name">{s.name}</div>
              <div class="muted small">{t(s.slim ? "account.skin.slim_short" : "account.skin.wide_short")}</div>
            </div>
            <div class="buttons">
              <button class="icon" title={t("account.skin.preview")} aria-label={t("account.skin.preview")} onclick={() => previewSaved(s)}><Icon kind="user" size={14} /></button>
              <button disabled={busy} onclick={() => applySaved(s)}>{t("account.skin.apply")}</button>
              <button class="icon danger" title={t("account.skin_library.delete_tip")} aria-label={t("account.skin_library.delete_tip")} onclick={() => deleteSaved(s)}>
                <Icon kind="trash" size={14} />
              </button>
            </div>
          </div>
        {/each}
      </div>
    </div>
  {:else if current === "security"}
    <div class="scroll"><SecurityTab {stamp} onuse={use} onremove={remove} /></div>
  {:else}
    <div class="scroll"><HistoryTab {stamp} {onjoin} /></div>
  {/if}
</div>

{#if upload}
  <div class="backdrop" role="presentation">
    <div class="dialog card" role="dialog" aria-modal="true" aria-label={t("account.skin.upload")}>
      <div class="title">{t("account.skin.upload")}</div>
      <p>{t("account.skin.model")}</p>
      <label class="choice"><input type="radio" name="model" checked={!upload.slim} onchange={() => { upload!.slim = false; preview = { png: upload!.png, slim: false }; }} />{t("account.skin.wide")}</label>
      <label class="choice"><input type="radio" name="model" checked={upload.slim} onchange={() => { upload!.slim = true; preview = { png: upload!.png, slim: true }; }} />{t("account.skin.slim")}</label>
      <label class="choice keep"><input type="checkbox" bind:checked={upload.keep} />{t("account.skin.keep")}</label>
      <input class="name-field" bind:value={upload.name} maxlength="40" disabled={!upload.keep} />
      <div class="dialog-buttons">
        <button class="primary" onclick={() => closeUpload(true)}>{t("common.ok")}</button>
        <button onclick={() => closeUpload(false)}>{t("common.cancel")}</button>
      </div>
    </div>
  </div>
{/if}

{#if ask}
  {@const q = ask}
  <MessageDialog
    title={q.title}
    text={q.text}
    kind="warning"
    options={[t("common.yes"), t("common.no")]}
    onchoose={(i) => {
      ask = null;
      if (i === 0) q.yes();
    }} />
{/if}

{#if error}
  <MessageDialog title={error.title} text={error.text} options={[t("common.ok")]} onchoose={() => (error = null)} />
{/if}

<style>
  .page {
    display: flex;
    flex-direction: column;
    height: 100%;
    min-height: 0;
  }

  .tabs {
    margin-top: 14px;
  }

  .body {
    flex: 1;
    min-height: 0;
    display: grid;
    grid-template-columns: 360px minmax(0, 1fr);
    gap: 18px;
    margin-top: 18px;
  }

  .card.skin {
    display: flex;
    flex-direction: column;
    gap: 4px;
    padding: 16px;
    min-height: 0;
  }

  .skin-hint {
    font-size: 12.5px;
  }

  .viewer {
    flex: 1;
    min-height: 300px;
    margin: 6px 0 10px;
  }

  .lookup {
    display: flex;
    gap: 8px;
  }

  .field {
    flex: 1;
    display: flex;
    align-items: center;
    gap: 8px;
    padding-left: 10px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    border-radius: var(--arc);
  }

  .field:focus-within {
    border-color: color-mix(in srgb, var(--accent) 63%, transparent);
  }

  .field input {
    flex: 1;
    min-width: 0;
    border: none;
    background: transparent;
    padding-left: 0;
  }

  .right,
  .scroll {
    min-height: 0;
    overflow-y: auto;
    padding-right: 4px;
  }

  .scroll {
    flex: 1;
  }

  .section {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
  }

  .section-head {
    display: flex;
    align-items: baseline;
    gap: 12px;
    padding-bottom: 10px;
    font-size: 13px;
  }

  .section-head.gap {
    margin-top: 18px;
  }

  .add {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    color: #fff;
    background: var(--accent-pressed, var(--accent));
    border-color: transparent;
  }

  .row,
  .saved {
    display: flex;
    align-items: center;
    gap: 14px;
    margin-bottom: 8px;
    padding: 12px 16px 12px 14px;
  }

  .saved {
    gap: 12px;
    margin-bottom: 6px;
    padding: 8px 10px 8px 12px;
  }

  .who {
    flex: 1;
    min-width: 0;
  }

  .line {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .name {
    font-size: 15px;
    font-weight: 700;
  }

  .saved .name {
    font-size: 14px;
  }

  .sub,
  .small {
    margin-top: 2px;
    font-size: 12px;
  }

  .text {
    font-size: 13px;
  }

  .buttons,
  .tool-buttons {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .tool-buttons {
    gap: 8px;
  }

  .buttons button,
  .tool-buttons button {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }

  button.icon {
    width: 34px;
    padding: 0;
    justify-content: center;
  }

  button.icon.danger {
    color: var(--fail);
  }

  .card.tools {
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 14px 16px;
  }

  .cape {
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 13.5px;
    font-weight: 700;
  }

  .cape select {
    width: 220px;
    font-weight: 400;
  }

  .status {
    font-size: 12.5px;
    white-space: pre-wrap;
  }

  /* 32 px head: face (8,8) and hat (40,8) of the 64×64 skin */
  .face,
  .face > span {
    width: 32px;
    height: 32px;
    flex: none;
    background-size: 256px auto;
    background-position: -32px -32px;
    background-repeat: no-repeat;
    image-rendering: pixelated;
  }

  .face {
    position: relative;
  }

  .face > span {
    position: absolute;
    inset: 0;
    background-position: -160px -32px;
  }

  .backdrop {
    position: fixed;
    inset: 0;
    z-index: 50;
    display: grid;
    place-items: center;
    background: rgba(0, 0, 0, 0.5);
  }

  .dialog {
    width: 380px;
    display: flex;
    flex-direction: column;
    gap: 6px;
    padding: 20px 22px;
  }

  .dialog .title {
    font-weight: 700;
    font-size: 15px;
    margin-bottom: 6px;
  }

  .choice {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 13.5px;
  }

  .choice.keep {
    margin-top: 8px;
  }

  .dialog-buttons {
    display: flex;
    justify-content: flex-end;
    gap: 8px;
    margin-top: 12px;
  }
</style>
