<script lang="ts">
  // Instance card of the grid view, as the Swing launcher's InstanceTile: a large picture (the instance's own icon,
  // else the version family's pixel art), the loader and the Minecraft version as badges in the top right corner,
  // below the name and who made it. Hover shows a play button on the picture; a click elsewhere opens the instance.
  import type { InstanceInfo } from "../lib/api";
  import { t } from "../lib/i18n";
  import { brighter, creator, kindColor, lastPlayed, lumoraSuffix, summary } from "../lib/instanceUi";
  import { family, versionArt } from "../lib/versionArt";
  import Icon from "./Icon.svelte";

  let {
    instance,
    selected,
    onopen,
    onplay,
    onmenu,
  }: {
    instance: InstanceInfo;
    selected: boolean;
    onopen: () => void;
    onplay: () => void;
    onmenu: (e: MouseEvent) => void;
  } = $props();

  const MARKS: Record<string, string> = { fabric: "F", quilt: "Q", forge: "FG", neoforge: "NF" };
  const rgb = (c: number[]) => `rgb(${c.join(",")})`;
</script>

{#snippet loader(kind: string)}
  <span class="badge square">
    {#if kind === "lumora"}
      <Icon kind="r_star" size={14} color={rgb(brighter(kindColor(kind)))} />
    {:else if kind === "vanilla"}
      <Icon kind="cube" size={14} color={rgb(brighter(kindColor(kind)))} />
    {:else}
      <b class:small={MARKS[kind].length > 1} style:color={rgb(kindColor(kind))}>{MARKS[kind]}</b>
    {/if}
  </span>
{/snippet}

<div
  class="tile stepped"
  class:selected
  role="button"
  tabindex="0"
  title={`${instance.name}\n${summary(instance)}\n${lastPlayed(instance)}`}
  onclick={onopen}
  onkeydown={(e) => e.key === "Enter" && onopen()}
  oncontextmenu={(e) => {
    e.preventDefault();
    onmenu(e);
  }}>
  <div class="picture">
    {#if instance.icon}
      <img class="cover" src={instance.icon} alt="" />
    {:else}
      <img class="cover pixel" src={versionArt(family(instance.minecraftVersion))} alt="" />
    {/if}
    <div class="shade"></div>
    <div class="badges">
      {#if lumoraSuffix(instance)}{@render loader("lumora")}{/if}
      {@render loader(instance.kind)}
      <span class="badge"><Icon kind="cube" size={13} />{instance.minecraftVersion}</span>
    </div>
    <button
      class="play"
      aria-label={t("instances.play_tip", instance.name)}
      title={t("instances.play_tip", instance.name)}
      onclick={(e) => {
        e.stopPropagation();
        onplay();
      }}><Icon kind="play" size={18} color="#fff" /></button>
  </div>
  <div class="name">{instance.name}</div>
  <div class="creator">{creator(instance)}</div>
</div>

<style>
  .tile {
    position: relative;
    width: 176px;
    height: 228px;
    flex: none;
    overflow: hidden;
    cursor: pointer;
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--arc);
    outline: none;
  }
  .tile:hover,
  .tile:focus-visible {
    background: var(--surface-2);
    border-color: color-mix(in srgb, var(--text) 27%, transparent);
  }
  .tile.selected {
    border: 2px solid var(--accent);
  }
  .picture {
    position: relative;
    height: 164px;
    overflow: hidden;
  }
  .cover {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .cover.pixel {
    image-rendering: pixelated;
  }
  .shade {
    position: absolute;
    inset: 0 0 auto 0;
    height: 46px;
    background: linear-gradient(rgba(0, 0, 0, 0.43), transparent);
  }
  .badges {
    position: absolute;
    top: 8px;
    right: 8px;
    display: flex;
    gap: 4px;
  }
  .badge {
    height: 24px;
    display: inline-flex;
    align-items: center;
    gap: 4px;
    padding: 0 8px 0 7px;
    font-size: 12.5px;
    font-weight: 700;
    color: var(--text);
    background: rgba(20, 22, 26, 0.84);
    border-radius: 3px;
  }
  .badge.square {
    width: 24px;
    padding: 0;
    justify-content: center;
  }
  .badge b {
    font-size: 13px;
  }
  .badge b.small {
    font-size: 10.5px;
  }
  .play {
    position: absolute;
    right: 10px;
    bottom: 10px;
    width: 40px;
    height: 40px;
    min-height: 0;
    padding: 0 0 0 2px;
    display: none;
    place-items: center;
    border: none;
    border-radius: 50%;
    clip-path: none;
    background: var(--accent);
  }
  .tile:hover .play {
    display: grid;
  }
  .play:hover:not(:disabled) {
    background: var(--accent-hover);
  }
  .name,
  .creator {
    margin: 0 12px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .name {
    margin-top: 10px;
    font-size: 14px;
    font-weight: 700;
  }
  .creator {
    margin-top: 6px;
    font-size: 12.5px;
    color: var(--muted);
  }
</style>
