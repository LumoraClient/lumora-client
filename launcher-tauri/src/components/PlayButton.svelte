<script lang="ts">
  // The large accent play button of the Swing launcher (PlayButton.java): a slowly flowing accent gradient with a
  // light sweep and a breathing glow (pixel design: a darker bottom edge instead), play glyph, and an optional
  // progress fill with moving stripes. `part` makes the halves of a split button (play + arrow).
  import Icon from "./Icon.svelte";

  let {
    text = "",
    showIcon = true,
    progress = -1,
    part = "whole",
    disabled = false,
    width = 240,
    title = undefined,
    onclick,
  }: {
    text?: string;
    showIcon?: boolean;
    progress?: number;
    part?: "whole" | "split" | "arrow";
    disabled?: boolean;
    width?: number;
    title?: string;
    onclick?: (e: MouseEvent) => void;
  } = $props();
</script>

<button class="play {part}" {disabled} {title} style:width="{width}px" {onclick}>
  <span class="shadow"></span>
  <span class="body">
    {#if progress >= 0}
      <span class="fill" style:width="{Math.min(1, progress) * 100}%"></span>
    {/if}
    <span class="content">
      {#if part === "arrow"}
        <Icon kind="chevron_down" size={18} />
      {:else}
        {#if showIcon && !disabled}<Icon kind="play" size={18} />{/if}
        <span class="text">{text}</span>
      {/if}
    </span>
  </span>
  {#if part === "arrow"}<span class="divider"></span>{/if}
</button>

<style>
  .play {
    position: relative;
    height: 56px;
    padding: 0;
    border: none;
    background: transparent !important;
    color: var(--on-accent);
    flex: none;
    clip-path: none !important;
    --r: 16px;
    --rl: var(--r);
    --rr: var(--r);
  }

  .play.split {
    --rr: 0px;
  }

  .play.arrow {
    --rl: 0px;
  }

  :global(:root.pixel) .play {
    --r: 0px;
  }

  .body,
  .shadow {
    position: absolute;
    left: 0;
    right: 0;
    top: 0;
    height: calc(100% - 4px);
    border-radius: var(--rl) var(--rr) var(--rr) var(--rl);
  }

  /* breathing glow under the button (stronger under the mouse) */
  .shadow {
    left: 2px;
    right: 2px;
    top: 6px;
    border-radius: calc(var(--rl) + 2px) calc(var(--rr) + 2px) calc(var(--rr) + 2px) calc(var(--rl) + 2px);
    background: var(--accent);
    opacity: 0.18;
    animation: breathe 3s ease-in-out infinite;
  }

  .play:hover .shadow {
    opacity: 0.33;
    animation-name: breathe-hover;
  }

  /* pixel design: Minecraft-like darker bottom edge instead of the glow */
  :global(:root.pixel) .shadow {
    left: 0;
    right: 0;
    top: 4px;
    opacity: 1;
    animation: none;
    background: var(--accent-deep);
  }

  .body {
    overflow: hidden;
    display: flex;
    align-items: center;
    justify-content: center;
    /* flowing gradient: accent → ice blue → accent, drifting slowly to the right */
    background: linear-gradient(105deg, var(--accent) 0%, var(--accent-2) 25%, var(--accent) 50%, var(--accent-2) 75%, var(--accent) 100%);
    background-size: 280% 100%;
    animation: flow 8.3s linear infinite;
  }

  :global(:root.pixel) .play.whole .body,
  :global(:root.pixel) .play.whole .shadow {
    clip-path: var(--px-clip);
  }

  /* light sweep every few seconds and the top highlight */
  .body::before {
    content: "";
    position: absolute;
    inset: 0;
    background: linear-gradient(110deg, transparent 0%, rgba(255, 255, 255, 0.22) 50%, transparent 100%) no-repeat;
    background-size: 35% 100%;
    animation: sweep 3.6s linear infinite;
  }

  .body::after {
    content: "";
    position: absolute;
    inset: 0 0 50% 0;
    background: linear-gradient(rgba(255, 255, 255, 0.16), rgba(255, 255, 255, 0));
  }

  .play:hover:not(:disabled) .content::before,
  .play:active:not(:disabled) .content::before {
    content: "";
    position: absolute;
    inset: 0;
    background: rgba(255, 255, 255, 0.1);
  }

  .play:active:not(:disabled) .content::before {
    background: rgba(0, 0, 0, 0.2);
  }

  .play:disabled .body {
    background: var(--surface-2);
    animation: none;
  }

  .play:disabled .body::before,
  .play:disabled .body::after,
  .play:disabled .shadow {
    display: none;
  }

  .play:disabled {
    color: var(--muted);
    opacity: 1;
  }

  .content {
    position: relative;
    z-index: 1;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 10px;
    width: 100%;
    height: 100%;
  }

  .text {
    font-family: var(--display);
    font-size: 20px;
    font-weight: 700;
    letter-spacing: 0.3px;
    white-space: nowrap;
  }

  :global(:root.pixel) .text {
    font-size: 24px;
    font-weight: 400;
  }

  /* download / install progress with moving stripes */
  .fill {
    position: absolute;
    left: 0;
    top: 0;
    bottom: 0;
    background:
      repeating-linear-gradient(-45deg, rgba(255, 255, 255, 0.1) 0 12px, transparent 12px 24px),
      rgba(255, 255, 255, 0.16);
    background-size: 34px 100%, auto;
    animation: stripes 0.85s linear infinite;
    transition: width 0.2s;
  }

  .divider {
    position: absolute;
    left: 0;
    top: 6px;
    width: 1px;
    height: calc(100% - 16px);
    background: rgba(0, 0, 0, 0.24);
    z-index: 2;
  }

  @keyframes flow {
    from {
      background-position: 0% 0;
    }
    to {
      background-position: -280% 0;
    }
  }

  @keyframes sweep {
    from {
      background-position: -60% 0;
    }
    to {
      background-position: 160% 0;
    }
  }

  @keyframes breathe {
    0%,
    100% {
      opacity: 0.18;
    }
    50% {
      opacity: 0.29;
    }
  }

  @keyframes breathe-hover {
    0%,
    100% {
      opacity: 0.33;
    }
    50% {
      opacity: 0.45;
    }
  }

  @keyframes stripes {
    to {
      background-position: 34px 0, 0 0;
    }
  }
</style>
