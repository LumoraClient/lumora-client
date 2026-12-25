<script lang="ts">
  // The Lumora rank of a player: its symbol, with `named` also its name. Nothing for a normal user.
  import Icon from "../Icon.svelte";
  import { t } from "../../lib/i18n";
  import { RANKS, type Rank } from "../../lib/social.svelte";

  let { rank, named = false }: { rank: Rank; named?: boolean } = $props();
</script>

{#if rank}
  {@const name = t(`rank.${rank}`)}
  <span class="rank" class:named style:--c={RANKS[rank].color} title={t("rank.tip", name)} role="img" aria-label={t("rank.tip", name)}>
    <Icon kind={RANKS[rank].icon} size={14} />{#if named}{name}{/if}
  </span>
{/if}

<style>
  .rank {
    flex: none;
    display: inline-flex;
    align-items: center;
    gap: 4px;
    vertical-align: middle;
    color: var(--c);
  }
  .named {
    padding: 2px 8px 2px 6px;
    border-radius: 5px;
    font-size: 12px;
    font-weight: 700;
    line-height: 16px;
    color: color-mix(in srgb, var(--c) 70%, var(--text));
    background: color-mix(in srgb, var(--c) 18%, transparent);
  }
</style>
