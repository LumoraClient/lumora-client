<script lang="ts">
  // "Mein Social-Konto", in place of the chat: who the player is for Lumora Social, punishments in force, export and
  // deletion of the data. Loaded over the REST API when it opens, so it also works for a banned account.
  import { untrack, type Snippet } from "svelte";
  import { dateTime, t, te } from "../../lib/i18n";
  import { longDay, social } from "../../lib/social.svelte";
  import Icon from "../Icon.svelte";
  import PlayerFace from "./PlayerFace.svelte";
  import RankBadge from "./RankBadge.svelte";
  import type { SocialForm } from "./SocialDialog.svelte";
  import SocialPanel from "./SocialPanel.svelte";

  let { toast, onform, onclose }: { toast: Snippet; onform: (f: SocialForm) => void; onclose: () => void } = $props();

  let loading = $state(false);
  let failure = $state("");

  let run = 0;

  const uuid = $derived(social.me);
  const me = $derived(social.details ?? social.state?.me);
  const deletion = $derived(social.state?.account.deletion ?? null);


  // again when the account changes while the section is open
  $effect(() => {
    if (uuid) untrack(load);
  });

  async function load() {
    const mine = ++run;
    loading = true;
    failure = "";
    try {
      await social.loadDetails();
    } catch (e) {
      if (mine === run) failure = te(e);
    }
    if (mine === run) loading = false;
  }

  function remove() {
    onform({
      kind: "deleteAccount",
      title: t("social.account.delete"),
      name: social.state?.me.name ?? "",
      action: t("social.account.delete.button"),
      run: (typed) => social.deleteAccount(typed),
    });
  }
</script>

<SocialPanel id="social-account-title" title={t("social.account.title")} busy={loading} {toast} {onclose}>
  <div class="content">
    {#if me}
      <div class="who">
        <PlayerFace uuid={me.uuid} name={me.name} size={64} />
        <div class="name">{me.name}</div>
      </div>
      <dl>
        <dt>{t("social.account.rank")}</dt>
        <dd>{#if me.rank}<RankBadge rank={me.rank} named />{:else}{t("social.account.no_rank")}{/if}</dd>
        <dt>{t("social.account.since")}</dt>
        <dd>
          {#if social.details}
            {social.details.firstSeen ? longDay(social.details.firstSeen) : t("common.unknown")}
          {:else}
            {loading ? t("common.loading") : "–"}
          {/if}
        </dd>
      </dl>
    {/if}
    {#if failure}
      <div class="failure">
        <div class="error" role="alert">{failure}</div>
        <button onclick={load}><Icon kind="refresh" size={16} /> {t("common.retry")}</button>
      </div>
    {/if}

    {#if social.details && social.details.sanctions.length > 0}
      <h3>{t("social.account.sanctions")}</h3>
      <ul>
        {#each social.details.sanctions as s, i (i)}
          <li>
            <b>{t(`social.account.sanction.${s.kind}`)}</b>
            <span class="note">{s.expires ? t("social.account.sanction.until", dateTime(s.expires)) : s.kind === "warning" ? longDay(s.issued) : t("social.account.sanction.forever")}</span>
            {#if s.reason}<div>{t("social.account.reason", s.reason)}</div>{/if}
          </li>
        {/each}
      </ul>
    {/if}

    <h3>{t("social.account.data")}</h3>
    <p>{t("social.account.export.text")}</p>
    <button disabled={social.exported?.busy} onclick={() => social.exportData()}><Icon kind="download" size={16} /> {t("social.account.export")}</button>
    <div class="result" role="status">
      {#if social.exported?.busy}
        {t("social.account.export.running")}
      {:else if social.exported?.file}
        {t("social.account.export.done", social.exported.file)}
      {/if}
    </div>
    {#if social.exported?.error}<div class="error" role="alert">{social.exported.error}</div>{/if}

    <h3>{t("social.section.danger")}</h3>
    {#if deletion}
      <p>{t("social.account.deletion.pending", dateTime(deletion.due))}</p>
    {:else}
      <p>{t("social.account.delete.text")}</p>
      <button class="danger fail" onclick={remove}><Icon kind="trash" size={16} /> {t("social.account.delete_dots")}</button>
    {/if}
  </div>
</SocialPanel>

<style>
  .content > * {
    max-width: 620px;
  }
  .who {
    display: flex;
    align-items: center;
    gap: 16px;
  }
  .name {
    min-width: 0;
    font-size: 20px;
    font-weight: 700;
    overflow-wrap: anywhere;
  }
  dl {
    display: grid;
    grid-template-columns: max-content 1fr;
    gap: 8px 20px;
    margin: 16px 0 0;
  }
  dt {
    color: var(--muted);
  }
  dd {
    margin: 0;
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
  }
  ul {
    display: flex;
    flex-direction: column;
    gap: 10px;
    margin: 0;
    padding: 0;
    list-style: none;
  }
  li {
    overflow-wrap: anywhere;
  }
  .note {
    margin-left: 6px;
    color: var(--muted);
  }
  .content button {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .fail {
    color: var(--fail);
  }
  .failure {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-top: 14px;
  }
  .result {
    margin-top: 8px;
    overflow-wrap: anywhere;
  }
  .result:empty {
    display: none;
  }
</style>
