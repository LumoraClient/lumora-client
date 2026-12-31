<script lang="ts">
  // "Privatsphäre", in place of the chat: who may see and do what, and rules for single players. Shows exactly the
  // levels that have an effect; what is not known to the server counts as "nobody".
  import type { Snippet } from "svelte";
  import { t, te } from "../../lib/i18n";
  import { social, type Action, type Profile } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import PrivacyLevels from "./PrivacyLevels.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";
  import SocialPanel from "./SocialPanel.svelte";

  let { toast, onform, onclose }: { toast: Snippet; onform: (f: SocialForm) => void; onclose: () => void } = $props();

  const privacy = $derived(social.state?.privacy);
  const exceptions = $derived([...(privacy?.exceptions ?? [])].sort((a, b) => a.profile.name.localeCompare(b.profile.name)));
  /** The setting or rule that is being changed. */
  let busy = $state("");
  let failure = $state("");

  async function run(what: string, action: Action) {
    if (busy) return;
    busy = what;
    failure = "";
    try {
      await social.act(action);
    } catch (e) {
      failure = te(e);
    }
    busy = "";
  }

  /** Friends and members of the own groups: the players this page knows. */
  function people(): Profile[] {
    const all = new Map<string, Profile>();
    for (const p of [...(social.state?.friends ?? []), ...(social.state?.groups ?? []).flatMap((g) => g.members), ...Object.values(social.state?.circles ?? {}).flatMap((c) => c.members)]) all.set(p.uuid, p);
    all.delete(social.me);
    return [...all.values()].sort((a, b) => a.name.localeCompare(b.name));
  }

  function add() {
    onform({ kind: "exception", title: t("social.privacy.exception.title"), people: people(), action: t("common.add") });
  }

  function reset() {
    onform({
      kind: "confirm",
      title: t("social.privacy.reset"),
      text: t("social.privacy.reset.confirm"),
      action: t("common.reset"),
      run: () => run("reset", { do: "privacyReset" }),
    });
  }
</script>

<SocialPanel id="social-privacy-title" title={t("social.privacy.title")} busy={!!busy} {toast} {onclose}>
  <p>{t("social.privacy.text")}</p>
  {#if failure}<div class="error" role="alert">{failure}</div>{/if}
  {#if privacy}
    <PrivacyLevels settings={privacy.settings} busy={!!busy} {run} />

    <h3>{t("social.privacy.exceptions")}</h3>
    <p>{t("social.privacy.exceptions.text")}</p>
    {#if exceptions.length > 0}
      <ul>
        {#each exceptions as e (`${e.profile.uuid}/${e.key}`)}
          {@const what = `${e.profile.uuid}/${e.key}`}
          <li>
            <PlayerFace uuid={e.profile.uuid} name={e.profile.name} size={30} />
            <div class="rule">
              <b>{e.profile.name}</b>
              <span class="hint">{t(`social.privacy.${e.key}`)}</span>
            </div>
            <span class={e.allow ? "yes" : "no"}>
              {e.allow ? t("social.privacy.exception.always") : t("social.privacy.exception.never")}
            </span>
            <button
              class="borderless remove"
              title={t("social.privacy.exception.remove")}
              aria-label={t("social.privacy.exception.remove")}
              disabled={!!busy || !social.online}
              onclick={() => run(what, { do: "privacyException", uuid: e.profile.uuid, key: e.key, allow: null })}>
              <Icon kind="trash" size={15} />
            </button>
          </li>
        {/each}
      </ul>
    {/if}
    <div class="buttons">
      <button disabled={!!busy || !social.online} onclick={add}><Icon kind="plus" size={16} /> {t("social.privacy.exception.add")}</button>
      <button disabled={!!busy || !social.online} onclick={reset}>
        <Icon kind="refresh" size={16} /> {t("social.privacy.reset_dots")}
      </button>
    </div>
  {/if}
</SocialPanel>

<style>
  p {
    max-width: 620px;
    margin: 0 0 14px;
  }
  .error {
    margin-bottom: 12px;
  }
  .hint {
    display: block;
    font-size: 12px;
    color: var(--muted);
  }
  h3 {
    padding: 26px 0 8px;
    font-size: 12px;
    font-weight: 700;
    color: var(--muted);
  }
  ul {
    max-width: 720px;
    margin: 0 0 14px;
    padding: 0;
    list-style: none;
  }
  li {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 6px 0;
    content-visibility: auto;
    contain-intrinsic-size: auto 46px;
  }
  .rule {
    flex: 1;
    min-width: 0;
    overflow-wrap: anywhere;
  }
  .yes {
    color: var(--ok);
  }
  .no {
    color: var(--fail);
  }
  .remove {
    width: 30px;
    height: 30px;
    min-height: 0;
    padding: 0;
    display: grid;
    place-items: center;
    color: var(--muted);
  }
  .buttons {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
  }
  .buttons button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
</style>
