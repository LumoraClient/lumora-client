<script lang="ts">
  // On/off switch as the Swing launcher's ToggleSwitch: 44 × 24, accent track when on, border colour when off, white
  // (on) or muted (off) knob; square knob in the pixel design.
  let {
    checked,
    title = undefined,
    disabled = false,
    onchange,
  }: { checked: boolean; title?: string; disabled?: boolean; onchange: (on: boolean) => void } = $props();
</script>

<button
  class="switch"
  class:on={checked}
  role="switch"
  aria-checked={checked}
  aria-label={title}
  {title}
  {disabled}
  onclick={(e) => {
    e.stopPropagation();
    onchange(!checked);
  }}><span class="knob"></span></button>

<style>
  .switch {
    position: relative;
    flex: none;
    width: 44px;
    height: 24px;
    min-height: 0;
    padding: 0;
    border: none;
    border-radius: 999px;
    background: var(--border);
  }
  .switch:hover:not(:disabled) {
    background: var(--border);
    box-shadow: inset 0 0 0 1px color-mix(in srgb, var(--accent-hover) 47%, transparent);
  }
  .switch.on,
  .switch.on:hover:not(:disabled) {
    background: var(--accent);
  }
  .knob {
    position: absolute;
    top: 3px;
    left: 3px;
    width: 18px;
    height: 18px;
    border-radius: 50%;
    background: var(--muted);
    transition: left 0.15s;
  }
  .on .knob {
    left: 23px;
    background: #fff;
  }
  :global(:root.pixel) .switch {
    border-radius: 0;
  }
  :global(:root.pixel) .knob {
    border-radius: 0;
  }
</style>
