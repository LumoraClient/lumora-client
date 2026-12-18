<script lang="ts">
  // Tabs as the Swing launcher's TabBar: control-high outlined tabs with upper-case bold labels; the chosen one is
  // tinted with the accent and outlined in its hover colour.
  let {
    tabs,
    selected,
    onselect,
  }: { tabs: { id: string; label: string }[]; selected: string; onselect: (id: string) => void } = $props();
</script>

<div class="tabs" role="tablist">
  {#each tabs as tab (tab.id)}
    <button class="tab" class:on={tab.id === selected} role="tab" aria-selected={tab.id === selected} onclick={() => onselect(tab.id)}>
      {tab.label}
    </button>
  {/each}
</div>

<style>
  .tabs {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
  .tab {
    height: 30px;
    min-height: 0;
    margin: 2px 0;
    padding: 0 13px;
    font-size: 11.5px;
    font-weight: 700;
    letter-spacing: 0.1em;
    text-transform: uppercase;
    color: color-mix(in srgb, var(--muted) 65%, var(--text));
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: calc(var(--arc) * 0.8);
  }
  .tab:hover:not(:disabled) {
    color: var(--text);
    background: color-mix(in srgb, var(--text) 5%, var(--surface));
  }
  .tab.on,
  .tab.on:hover:not(:disabled) {
    color: var(--text);
    background: color-mix(in srgb, var(--accent) 16%, var(--surface));
    border: 1.5px solid var(--accent-hover);
  }
</style>
