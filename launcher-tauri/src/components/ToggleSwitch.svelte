<script lang="ts">
  // On/off switch, 48 × 24: accent track when on, dark when off, white (on) or muted (off) knob. The pixel design has a
  // dark outline and square parts with a light upper and a dark lower edge.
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
    width: 48px;
    height: 24px;
    min-height: 0;
    padding: 0;
    border: 1px solid var(--opt-line);
    border-radius: 999px;
    background: var(--opt-field);
  }
  .switch:hover:not(:disabled) {
    background: var(--opt-field);
    border-color: color-mix(in srgb, var(--accent-hover) 60%, transparent);
  }
  .switch.on,
  .switch.on:hover:not(:disabled) {
    background: var(--accent);
  }
  .knob {
    position: absolute;
    top: 3px;
    left: 4px;
    width: 16px;
    height: 16px;
    border-radius: 50%;
    background: var(--muted);
    transition: left 0.15s;
  }
  .on .knob {
    left: 26px;
    background: #fff;
  }
  :global(:root.pixel) .switch {
    border: 2px solid var(--opt-edge);
    border-radius: 0;
    box-shadow: inset 0 0 0 2px var(--opt-field-line);
    clip-path: var(--px-clip-1);
  }
  :global(:root.pixel) .switch.on {
    box-shadow: inset 0 2px 0 color-mix(in srgb, var(--accent) 78%, #ffffff), inset 0 -2px 0 color-mix(in srgb, var(--accent) 50%, #000000);
  }
  :global(:root.pixel) .switch:hover:not(:disabled) {
    border-color: var(--opt-edge);
  }
  :global(:root.pixel) .knob {
    top: 4px;
    height: 12px;
    border-radius: 0;
    background: linear-gradient(var(--muted) 10px, color-mix(in srgb, var(--muted) 55%, #000000) 10px);
    clip-path: var(--px-clip-1);
  }
  :global(:root.pixel) .on .knob {
    left: 24px;
    background: linear-gradient(#ffffff 10px, #a9adb8 10px);
  }
</style>
