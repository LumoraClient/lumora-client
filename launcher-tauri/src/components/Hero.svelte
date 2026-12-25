<script lang="ts">
  // Start page banner (LauncherWindow.hero + HeroPanel): voxel night scene with the dragon, logo, wordmark, the
  // split play button with the version choice, the overline with version and flavour, and the Quick Play bar.
  import { onMount } from "svelte";
  import { t } from "../lib/i18n";
  import { play } from "../lib/play.svelte";
  import { builds } from "../lib/builds.svelte";
  import { theme } from "../lib/theme";
  import { renderScene, renderTwinkle, renderVeil } from "../lib/heroScene";
  import type { QuickPlayServer } from "../lib/api";
  import logo from "../../resources/icon-256.png";
  import dragonUrl from "../../resources/hero-dragon.png";
  import PlayButton from "./PlayButton.svelte";
  import Icon from "./Icon.svelte";

  let {
    servers = [],
    onplay,
    onpicker,
    onquickplay,
  }: {
    servers?: QuickPlayServer[];
    onplay: () => void;
    onpicker: (anchor: HTMLElement) => void;
    onquickplay: (s: QuickPlayServer) => void;
  } = $props();

  let box: HTMLElement;
  let scene: HTMLCanvasElement;
  let live: HTMLCanvasElement;
  let arrow: HTMLElement;
  let dragon: HTMLImageElement | null = null;

  const veil = document.createElement("canvas");

  function draw() {
    const w = box.clientWidth;
    const h = box.clientHeight;
    if (w <= 0 || h <= 0) return;
    const dpr = window.devicePixelRatio || 1;
    for (const c of [scene, live]) {
      c.width = Math.round(w * dpr);
      c.height = Math.round(h * dpr);
      c.style.width = `${w}px`;
      c.style.height = `${h}px`;
    }
    const g = scene.getContext("2d")!;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.imageSmoothingEnabled = true;
    renderScene(g, w, h, theme, dragon);
    frame(performance.now());
  }

  /** Aurora and twinkling stars (only while visible; paused with reduced motion). */
  function frame(now: number) {
    const w = box.clientWidth;
    const h = box.clientHeight;
    if (w <= 0 || h <= 0) return;
    const time = theme.calm ? 0 : now / 1000;
    const dpr = window.devicePixelRatio || 1;
    const vw = Math.max(8, Math.trunc(w / 6));
    const vh = Math.max(8, Math.trunc(h / 6));
    if (veil.width !== vw || veil.height !== vh) {
      veil.width = vw;
      veil.height = vh;
    }
    renderVeil(veil.getContext("2d")!, vw, vh, time, theme);
    const g = live.getContext("2d")!;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);
    g.imageSmoothingEnabled = true;
    g.imageSmoothingQuality = "low";
    g.drawImage(veil, 0, 0, w, h);
    renderTwinkle(g, w, h, time);
  }

  onMount(() => {
    const img = new Image();
    img.onload = () => {
      dragon = img;
      // the page may be gone by then
      if (box) draw();
    };
    img.src = dragonUrl;
    const ro = new ResizeObserver(() => draw());
    ro.observe(box);
    let raf = 0;
    let last = 0;
    const loop = (now: number) => {
      raf = requestAnimationFrame(loop);
      // ~30 frames per second are enough for the slow drift
      if (theme.calm || document.hidden || now - last < 33) return;
      last = now;
      frame(now);
    };
    raf = requestAnimationFrame(loop);
    return () => {
      ro.disconnect();
      cancelAnimationFrame(raf);
    };
  });
</script>

<section class="hero" bind:this={box}>
  <canvas class="layer" bind:this={scene}></canvas>
  <canvas class="layer" bind:this={live}></canvas>
  <div class="content">
    <div class="logo"><img src={logo} alt="" /></div>
    <div class="wordmark"><span>LUMORA</span></div>
    <div class="controls">
      <PlayButton
        part="split"
        width={290}
        text={play.button.text === t("play.play") ? t("play.start_game") : play.button.text}
        showIcon={play.button.enabled}
        progress={play.button.progress}
        disabled={!play.button.enabled}
        onclick={() => onplay()} />
      <span bind:this={arrow}>
        <PlayButton
          part="arrow"
          width={46}
          title={t("play.choose_version")}
          disabled={!play.button.enabled}
          onclick={() => onpicker(arrow)} />
      </span>
    </div>
    <div class="overline">{play.overline}{builds.label && play.overline ? `  ·  LUMORA ${builds.label.toUpperCase()}` : ""}</div>
    {#if servers.length > 0}
      <div class="quick">
        <span class="quick-title">{t("home.quick_play")}</span>
        {#each servers as s (s.address + s.name)}
          <button class="borderless server" title={t("home.quick_play.tip", s.address)} onclick={() => onquickplay(s)}>
            {#if s.icon}
              <img src={s.icon} alt="" width="20" height="20" />
            {:else}
              <Icon kind="server" size={18} color="var(--muted)" />
            {/if}
            <span>{s.name.length > 24 ? s.name.slice(0, 23) + "…" : s.name}</span>
          </button>
        {/each}
      </div>
    {/if}
  </div>
</section>

<style>
  .hero {
    position: relative;
    flex: none;
    border-radius: 20px;
    overflow: hidden;
  }

  :global(:root.pixel) .hero {
    border-radius: 0;
  }

  .hero::after {
    content: "";
    position: absolute;
    inset: 0;
    border: 1px solid color-mix(in srgb, var(--accent-hover) 16%, transparent);
    border-radius: inherit;
    pointer-events: none;
  }

  .layer {
    position: absolute;
    left: 0;
    top: 0;
    pointer-events: none;
  }

  .content {
    position: relative;
    display: flex;
    flex-direction: column;
    align-items: center;
    padding: 18px 24px 14px;
  }

  .logo {
    position: relative;
    width: 64px;
    height: 64px;
  }

  .logo::before {
    content: "";
    position: absolute;
    left: -32px;
    top: -32px;
    width: 128px;
    height: 128px;
    border-radius: 50%;
    background: radial-gradient(closest-side, color-mix(in srgb, var(--accent-hover) 22%, transparent), transparent 75%);
  }

  .logo img {
    position: relative;
    width: 64px;
    height: 64px;
  }

  .wordmark {
    height: 58px;
    display: flex;
    align-items: flex-start;
    justify-content: center;
  }

  /* Inter: white to accent gradient with a soft shadow */
  .wordmark span {
    font-family: var(--font);
    font-size: 48px;
    font-weight: 700;
    font-style: italic;
    line-height: 1;
    margin-top: 2px;
    background: linear-gradient(90deg, #fff, var(--accent-hover));
    -webkit-background-clip: text;
    background-clip: text;
    color: transparent;
    filter: drop-shadow(3px 4px 0 rgba(0, 0, 0, 0.47));
  }

  /* pixel design: like the logo of the game's Lumora main menu, white pixel letters on a stepped accent shadow */
  :global(:root.pixel) .wordmark {
    height: 70px;
    align-items: flex-end;
    padding-bottom: 8px;
  }

  :global(:root.pixel) .wordmark span {
    font-family: "Silkscreen", var(--font);
    font-size: 52px;
    font-weight: 400;
    font-style: normal;
    background: none;
    color: #fff;
    filter: none;
    text-shadow:
      4px 4px 0 var(--accent-deep),
      8px 8px 0 rgba(0, 0, 0, 0.55);
  }

  .controls {
    margin-top: 12px;
    display: flex;
    align-items: stretch;
  }

  .overline {
    margin-top: 14px;
    min-height: 16px;
    font-size: 12px;
    font-weight: 700;
    color: var(--accent-text);
    white-space: pre;
  }

  .quick {
    margin-top: 10px;
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: center;
    gap: 4px;
    padding: 4px;
    border-radius: 10px;
    background: rgba(7, 11, 20, 0.745);
    border: 1px solid rgba(34, 49, 79, 0.86);
  }

  :global(:root.pixel) .quick {
    border-radius: 0;
    clip-path: var(--px-clip);
  }

  .quick-title {
    padding: 0 8px 0 10px;
    font-family: var(--display);
    font-size: 11px;
    font-weight: 700;
    color: var(--accent-hover);
  }

  :global(:root.pixel) .quick-title {
    font-size: 16px;
    font-weight: 400;
  }

  .server {
    display: flex;
    align-items: center;
    gap: 7px;
    font-size: 12.5px;
    font-weight: 700;
  }

  .server img {
    image-rendering: auto;
  }
</style>
