<script lang="ts">
  // Start page banner: the player's own skin in front of a voxel night sky, below it the split play button with the
  // version choice and the Quick Play bar.
  import { onMount } from "svelte";
  import { t } from "../lib/i18n";
  import { play } from "../lib/play.svelte";
  import { theme } from "../lib/theme";
  import { account, defaultSkin } from "../lib/account";
  import { renderClouds, renderScene, renderTwinkle } from "../lib/heroScene";
  import { plainSkin } from "../lib/plainSkin";
  import type { QuickPlayServer } from "../lib/api";
  import PlayButton from "./PlayButton.svelte";
  import SkinViewer from "./SkinViewer.svelte";
  import Icon from "./Icon.svelte";

  let {
    uuid,
    servers = [],
    onplay,
    onpicker,
    onquickplay,
  }: {
    /** The active account, null when signed out. */
    uuid: string | null;
    servers?: QuickPlayServer[];
    onplay: () => void;
    onpicker: (anchor: HTMLElement) => void;
    onquickplay: (s: QuickPlayServer) => void;
  } = $props();

  let box: HTMLElement;
  let scene: HTMLCanvasElement;
  let live: HTMLCanvasElement;
  let arrow: HTMLElement;
  let skin = $state.raw<{ png: string | null; slim: boolean }>({ png: null, slim: false });

  // the own skin; without one, signed out or offline Steve or Alex, before the first Minecraft a plain one
  $effect(() => {
    const id = uuid;
    let alive = true;
    (async () => {
      const own = id ? await account.skinOf(id).catch(() => null) : null;
      const slim = own?.slim ?? false;
      const png = own?.png ?? (await defaultSkin(slim));
      if (alive) skin = png ? { png, slim } : { png: plainSkin(), slim: false };
    })();
    return () => {
      alive = false;
    };
  });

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
    renderScene(g, w, h, theme);
    frame(performance.now());
  }

  /** Clouds and twinkling stars (they stand still with reduced motion). */
  function frame(now: number) {
    const w = box.clientWidth;
    const h = box.clientHeight;
    if (w <= 0 || h <= 0) return;
    const time = theme.calm ? 0 : now / 1000;
    const dpr = window.devicePixelRatio || 1;
    const g = live.getContext("2d")!;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);
    renderTwinkle(g, w, h, time);
    renderClouds(g, w, h, time, theme);
  }

  onMount(() => {
    const ro = new ResizeObserver(() => draw());
    ro.observe(box);
    // while the player reads the news further down nothing has to be drawn
    let visible = true;
    const io = new IntersectionObserver(([e]) => (visible = e.isIntersecting));
    io.observe(box);
    let raf = 0;
    let last = 0;
    const loop = (now: number) => {
      raf = requestAnimationFrame(loop);
      // ~30 frames per second are enough for the slow drift
      if (theme.calm || !visible || document.hidden || now - last < 33) return;
      last = now;
      frame(now);
    };
    raf = requestAnimationFrame(loop);
    return () => {
      ro.disconnect();
      io.disconnect();
      cancelAnimationFrame(raf);
    };
  });
</script>

<section class="hero" bind:this={box}>
  <canvas class="layer" bind:this={scene}></canvas>
  <canvas class="layer" bind:this={live}></canvas>
  <div class="stage">
    <div class="figure"><SkinViewer png={skin.png} slim={skin.slim} front /></div>
  </div>
  <div class="content">
    <div class="controls">
      <PlayButton
        part="split"
        width={290}
        text={play.button.text}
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
    display: flex;
    flex-direction: column;
    height: clamp(380px, 57vh, 820px);
    overflow: hidden;
    border-radius: 20px;
  }

  :global(:root.pixel) .hero {
    border-radius: 0;
  }

  .layer {
    position: absolute;
    left: 0;
    top: 0;
    pointer-events: none;
  }

  /* the skin stands behind the play button, which hides its feet */
  .stage {
    position: relative;
    flex: 1;
    min-height: 0;
    margin-bottom: -30px;
    overflow: hidden;
    pointer-events: none;
  }

  .figure {
    position: absolute;
    top: 11%;
    left: 50%;
    height: 118%;
    aspect-ratio: 24 / 36;
    transform: translateX(-50%);
    pointer-events: auto;
  }

  .content {
    position: relative;
    display: flex;
    flex: none;
    flex-direction: column;
    align-items: center;
    min-height: 104px;
    padding: 0 24px 8px;
    pointer-events: none;
  }

  .content > * {
    pointer-events: auto;
  }

  .controls {
    display: flex;
    align-items: stretch;
  }

  .quick {
    margin-top: 8px;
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
