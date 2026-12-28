<script lang="ts" generics="T extends { key: string }">
  // A long list that only builds the rows in sight and a few around them. The rows have known heights; the scrolling
  // element can be a parent that holds more than this list.
  import { onMount, type Snippet } from "svelte";

  let {
    items,
    height,
    scroller,
    label = undefined,
    row,
  }: {
    items: T[];
    height: (item: T) => number;
    scroller: HTMLElement | undefined;
    label?: string;
    row: Snippet<[T, number]>;
  } = $props();

  /** So far (px) beyond the edge rows are built, so that the Tab key and fast scrolling always find one. */
  const MARGIN = 300;

  let root: HTMLDivElement;
  /** The visible part, measured from the start of the list. */
  let top = $state(0);
  let size = $state(0);

  /** Where every row starts, and the end of the last one. */
  const starts = $derived.by(() => {
    const out = [0];
    for (const item of items) out.push(out[out.length - 1] + height(item));
    return out;
  });
  const first = $derived(Math.min(at(top - MARGIN), Math.max(0, items.length - 1)));
  const end = $derived(Math.min(items.length, at(top + size + MARGIN) + 1));

  /** The row at a height. */
  function at(y: number): number {
    let [lo, hi] = [0, starts.length - 1];
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (starts[mid] <= y) lo = mid;
      else hi = mid - 1;
    }
    return lo;
  }

  function look() {
    if (!scroller || !root) return;
    const box = scroller.getBoundingClientRect();
    top = box.top - root.getBoundingClientRect().top;
    size = box.height;
  }

  $effect(() => {
    const el = scroller;
    if (!el) return;
    look();
    el.addEventListener("scroll", look, { passive: true });
    const sizes = new ResizeObserver(look); // also what stands before the list in the same element
    sizes.observe(el);
    if (root.parentElement && root.parentElement !== el) sizes.observe(root.parentElement);
    return () => {
      el.removeEventListener("scroll", look);
      sizes.disconnect();
    };
  });

  // a shorter list can move the scroll position without a scroll event
  $effect(() => {
    void starts;
    look();
  });

  onMount(look);

  /** Scrolls as far as needed to see a row. */
  export function reveal(index: number) {
    if (!scroller || index < 0 || index >= items.length) return;
    look();
    if (starts[index] < top) scroller.scrollTop -= top - starts[index];
    else if (starts[index + 1] > top + size) scroller.scrollTop += starts[index + 1] - top - size;
    look();
  }

  /** The row at a point of the window and how far (0 to 1) down in it; beyond the ends the first or last one. */
  export function rowAt(clientY: number): { index: number; part: number } | null {
    if (items.length === 0) return null;
    const y = clientY - root.getBoundingClientRect().top;
    const index = Math.max(0, Math.min(at(y), items.length - 1));
    return { index, part: Math.max(0, Math.min(1, (y - starts[index]) / (starts[index + 1] - starts[index]))) };
  }

  /** Where a row starts, from the start of the list; `items.length` gives the end. */
  export const startOf = (index: number) => starts[Math.min(index, items.length)];
</script>

<div class="all" bind:this={root} style:height="{starts[items.length]}px" role="list" aria-label={label}>
  {#each items.slice(first, end) as item, i (item.key)}
    <div class="item" style:transform="translateY({starts[first + i]}px)" style:height="{height(item)}px" role="presentation">
      {@render row(item, first + i)}
    </div>
  {/each}
</div>

<style>
  .all {
    position: relative;
  }
  .item {
    position: absolute;
    left: 0;
    right: 0;
    top: 0;
  }
</style>
