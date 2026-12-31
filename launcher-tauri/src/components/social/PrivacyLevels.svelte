<script lang="ts">
  // Who may see or do what: one line for each setting, with exactly the levels that have an effect.
  import { t } from "../../lib/i18n";
  import { social, type Action, type Level, type PrivacySetting } from "../../lib/social.svelte";

  let { settings, busy, run }: { settings: PrivacySetting[]; busy: boolean; run: (what: string, action: Action) => Promise<void> } = $props();

  async function choose(key: string, select: HTMLSelectElement) {
    await run(key, { do: "privacyLevel", key, level: select.value as Level });
    // after a refusal the old level is shown again
    select.value = social.state?.privacy?.settings.find((x) => x.key === key)?.level ?? select.value;
  }
</script>

<div class="settings">
  {#each settings as x (x.key)}
    <label for="privacy-{x.key}">
      <span class="name">{t(`social.privacy.${x.key}`)}</span>
      <span class="hint">{t(`social.privacy.${x.key}.hint`)}</span>
    </label>
    <select id="privacy-{x.key}" value={x.level} disabled={busy || !social.online} onchange={(e) => choose(x.key, e.currentTarget)}>
      {#each x.levels as level (level)}
        <option value={level}>{t(`social.privacy.level.${level}`)}{level === x.standard ? ` (${t("common.default")})` : ""}</option>
      {/each}
    </select>
  {/each}
</div>

<style>
  .settings {
    max-width: 720px;
    display: grid;
    grid-template-columns: 1fr minmax(170px, max-content);
    align-items: center;
    gap: 14px 20px;
  }
  .name,
  .hint {
    display: block;
  }
  .name {
    font-weight: 700;
  }
  .hint {
    font-size: 12px;
    color: var(--muted);
  }
</style>
