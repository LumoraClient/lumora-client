<script lang="ts">
  // "Mein Profil", in place of the chat: text, look, names at other services, favourite servers and the counted time.
  // Who sees what is decided under "Privatsphäre". What was typed stays while the launcher runs, until it is saved.
  import { onDestroy, untrack, type Snippet } from "svelte";
  import { t, te } from "../../lib/i18n";
  import {
    BANNERS,
    COLORS,
    INTERESTS,
    INTERESTS_MAX,
    interestText,
    nameColor,
    PROFILE_ABOUT_MAX,
    PROFILE_SERVERS_MAX,
    rgb,
    SERVICES,
    social,
    type ProfileInfo,
    type ServiceId,
  } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import ToggleSwitch from "../ToggleSwitch.svelte";
  import ProfileBanner from "./ProfileBanner.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";
  import SocialPanel from "./SocialPanel.svelte";

  let { toast, onform, onclose }: { toast: Snippet; onform: (f: SocialForm) => void; onclose: () => void } = $props();

  interface Draft {
    about: string;
    color: number;
    banner: string;
    links: Record<string, string>;
    servers: string[];
    interests: string[];
  }

  /** The panel closes with a change of the account, too: what was typed belongs to the one before. */
  const me = social.me;
  const services = Object.keys(SERVICES) as ServiceId[];

  const draftOf = (p: ProfileInfo): Draft => ({
    about: p.about,
    color: p.color,
    banner: p.banner,
    links: Object.fromEntries(services.map((id) => [id, p.links.find((l) => l.service === id)?.name ?? ""])),
    servers: Array.from({ length: PROFILE_SERVERS_MAX }, (_, i) => p.servers[i] ?? ""),
    interests: INTERESTS.filter((x) => p.interests.includes(x)),
  });

  const saved = $derived(social.state?.profile ?? null);
  /** Only its text: every change of a friend brings a new state. */
  const base = $derived(saved ? JSON.stringify(draftOf(saved)) : "");
  let draft = $state<Draft | null>(null);
  const dirty = $derived(!!draft && JSON.stringify(draft) !== base);
  let from = "";
  let busy = $state(false);
  let failure = $state("");
  let said = $state("");

  // what the server says counts, unless something was typed that is not saved yet
  $effect.pre(() => {
    const now = base;
    if (!now) return;
    untrack(() => {
      if (!draft) draft = JSON.parse(social.profileDraft?.me === me ? social.profileDraft.draft : now);
      else if (JSON.stringify(draft) === from) draft = JSON.parse(now);
      from = now;
    });
  });
  onDestroy(() => (social.profileDraft = dirty ? { me, draft: JSON.stringify(draft) } : null));

  async function run(action: Parameters<typeof social.act>[0], done: string) {
    if (busy) return;
    busy = true;
    failure = said = "";
    try {
      await social.act(action);
      said = done;
    } catch (e) {
      failure = te(e);
    }
    busy = false;
  }

  function like(d: Draft, id: string) {
    d.interests = INTERESTS.filter((x) => (x === id) !== d.interests.includes(x));
  }

  function save(e: SubmitEvent) {
    e.preventDefault();
    if (!draft) return;
    const d = draft;
    const links = services.filter((id) => d.links[id].trim()).map((id) => ({ service: id, name: d.links[id] }));
    const before = base;
    const { about, color, banner, servers, interests } = $state.snapshot(d);
    run({ do: "profile", about, color, banner, links, servers, interests }, t("social.profile.saved")).then(() => {
      if (failure) return;
      // what the server made of it (a name without the @) is shown: it is here already, or the effect above waits for it
      if (base !== before) draft = JSON.parse(base);
      else from = JSON.stringify(draft);
    });
  }

  function count(on: boolean) {
    if (on) return run({ do: "countTime", on }, t("social.profile.time.on"));
    onform({
      kind: "confirm",
      title: t("social.profile.time"),
      text: t("social.profile.time.confirm"),
      action: t("social.profile.time.off"),
      run: () => run({ do: "countTime", on }, t("social.profile.time.deleted")),
    });
  }
</script>

<SocialPanel id="social-profile-title" title={t("social.profile.title")} {busy} {toast} {onclose}>
  <p>{t("social.profile.text")}</p>
  <div class="buttons first">
    <button onclick={() => (social.viewed = social.me)}><Icon kind="user" size={16} /> {t("social.profile.view")}</button>
    <button onclick={async () => social.state && social.say(await social.copyProfile(social.state.me))}>
      <Icon kind="copy" size={16} /> {t("social.profile.link.copy")}
    </button>
    {#if social.state?.privacy}
      <button onclick={() => social.open("privacy")}><Icon kind="lock" size={16} /> {t("social.privacy.title")}</button>
    {/if}
  </div>
  {#if draft && saved}
    {@const d = draft}
    <form onsubmit={save}>
      <h3>{t("social.profile.look")}</h3>
      <div class="banners" role="radiogroup" aria-label={t("social.profile.look")}>
        {#each BANNERS as id (id)}
          <button type="button" class="pick" class:on={d.banner === id} role="radio" aria-checked={d.banner === id} onclick={() => (d.banner = id)}>
            <ProfileBanner color={d.color ? rgb(d.color) : nameColor(social.me)} banner={id} height={44} />
            <span>{t(`social.profile.banner.${id}`)}</span>
          </button>
        {/each}
      </div>
      <div class="colors" role="radiogroup" aria-label={t("social.profile.color")}>
        {#each [0, ...COLORS] as c (c)}
          <button
            type="button"
            class="color"
            class:on={d.color === c}
            role="radio"
            aria-checked={d.color === c}
            aria-label={c ? rgb(c) : t("social.profile.color.name")}
            title={c ? undefined : t("social.profile.color.name")}
            style:background={c ? rgb(c) : nameColor(social.me)}
            onclick={() => (d.color = c)}>{#if !c}<Icon kind="user" size={14} color="#fff" />{/if}</button>
        {/each}
      </div>

      <h3><label for="profile-about">{t("social.profile.about")}</label></h3>
      <textarea id="profile-about" rows="4" maxlength={PROFILE_ABOUT_MAX} placeholder={t("social.profile.about.hint")} bind:value={d.about}></textarea>
      <div class="hint right">{d.about.length} / {PROFILE_ABOUT_MAX}</div>

      {#if social.can("discover")}
        <h3>{t("social.profile.interests.choose", INTERESTS_MAX)}</h3>
        <div class="interests" role="group" aria-label={t("social.profile.interests")}>
          {#each INTERESTS as id (id)}
            {@const on = d.interests.includes(id)}
            <button type="button" class:on aria-pressed={on} disabled={!on && d.interests.length >= INTERESTS_MAX} onclick={() => like(d, id)}>
              {interestText(id)}
            </button>
          {/each}
        </div>
      {/if}

      <h3>{t("social.profile.links")}</h3>
      <div class="hint">{t("social.profile.links.hint")}</div>
      <div class="fields">
        {#each services as id (id)}
          <label for="profile-{id}">{SERVICES[id].name}</label>
          <input id="profile-{id}" maxlength="40" spellcheck="false" autocomplete="off" bind:value={d.links[id]} />
        {/each}
      </div>

      <h3>{t("social.profile.servers")}</h3>
      <div class="fields one">
        {#each d.servers as _, i (i)}
          <input
            maxlength="70"
            spellcheck="false"
            autocomplete="off"
            aria-label="{t('social.profile.server')} {i + 1}"
            placeholder={t("social.profile.server")}
            bind:value={d.servers[i]} />
        {/each}
      </div>
      {#if failure}<div class="error" role="alert">{failure}</div>{/if}
      {#if said && !dirty}<div class="said" role="status">{said}</div>{/if}
      <div class="buttons">
        <button class="primary" type="submit" disabled={!dirty || busy || !social.online}>{t("common.save")}</button>
        <button type="button" disabled={!dirty || busy} onclick={() => (draft = JSON.parse(base))}>{t("social.profile.discard")}</button>
      </div>
    </form>

    <h3>{t("social.profile.time")}</h3>
    <div class="setting">
      <div>
        <div class="name">{t("social.profile.time.count")}</div>
        <div class="hint">{t("social.profile.time.hint")}</div>
      </div>
      <ToggleSwitch checked={saved.count} disabled={busy || !social.online} title={t("social.profile.time.count")} onchange={count} />
    </div>
  {/if}
</SocialPanel>

<style>
  p {
    max-width: 620px;
    margin: 0 0 14px;
  }
  form,
  .setting {
    max-width: 620px;
  }
  h3 {
    padding: 24px 0 8px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  .banners {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(130px, 1fr));
    gap: 10px;
  }
  .pick {
    min-height: 0;
    padding: 4px 4px 6px;
    font-size: 12px;
    overflow: hidden;
    outline-offset: -2px;
  }
  .pick span {
    display: block;
    margin-top: 5px;
  }
  .pick.on {
    outline: 2px solid var(--accent);
  }
  .colors {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 12px;
  }
  .color {
    width: 28px;
    height: 28px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    outline-offset: 2px;
  }
  .color.on {
    outline: 2px solid var(--text);
  }
  .interests {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
  .interests button {
    min-height: 0;
    padding: 5px 10px;
    font-size: 12.5px;
    outline-offset: -2px;
  }
  .interests button.on {
    outline: 2px solid var(--accent);
  }
  textarea {
    width: 100%;
    resize: vertical;
  }
  .hint {
    font-size: 12px;
    line-height: 1.45;
    color: var(--muted);
  }
  .right {
    text-align: right;
  }
  .fields {
    display: grid;
    grid-template-columns: 110px 1fr;
    align-items: center;
    gap: 8px 14px;
    margin-top: 10px;
  }
  .fields.one {
    grid-template-columns: 1fr;
    margin-top: 0;
  }
  .error,
  .said {
    margin-top: 12px;
  }
  .said {
    color: var(--ok);
  }
  .buttons {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    margin-top: 16px;
  }
  .buttons.first {
    margin-top: 0;
  }
  .buttons button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .setting {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 20px;
  }
  .name {
    font-weight: 700;
  }
</style>
