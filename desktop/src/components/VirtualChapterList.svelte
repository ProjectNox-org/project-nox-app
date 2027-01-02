<script lang="ts">
  import { onDestroy } from 'svelte';
  import type { Snippet } from 'svelte';

  interface Props<T> {
    items: T[];
    itemKey: (item: T, index: number) => string;
    estimatedRowHeight?: number;
    overscan?: number;
    maxHeight?: string;
    ariaLabel?: string;
    row: Snippet<[T, number]>;
  }

  let {
    items,
    itemKey,
    estimatedRowHeight = 62,
    overscan = 10,
    maxHeight = '',
    ariaLabel = 'Lista de capítulos',
    row,
  }: Props<any> = $props();

  let scrollerEl = $state<HTMLDivElement | null>(null);
  let viewportHeight = $state(720);
  let scrollTop = $state(0);
  let rafId = 0;

  const useInternalScroll = $derived(Boolean(maxHeight));
  const totalHeight = $derived(items.length * estimatedRowHeight);

  const visibleRange = $derived.by(() => {
    const n = items.length;
    if (n === 0) return { start: 0, end: 0 };
    if (n <= 40) return { start: 0, end: n };
    const start = Math.max(0, Math.floor(scrollTop / estimatedRowHeight) - overscan);
    const visibleCount = Math.ceil(viewportHeight / estimatedRowHeight) + overscan * 2;
    const end = Math.min(n, start + visibleCount);
    return { start, end };
  });

  const topPad = $derived(visibleRange.start * estimatedRowHeight);
  const bottomPad = $derived(Math.max(0, (items.length - visibleRange.end) * estimatedRowHeight));
  const slice = $derived(items.slice(visibleRange.start, visibleRange.end));

  function updateMetrics(target: HTMLElement | null) {
    if (!target) return;
    if (useInternalScroll) {
      scrollTop = target.scrollTop;
      viewportHeight = target.clientHeight || 720;
    } else if (scrollerEl) {
      const rect = scrollerEl.getBoundingClientRect();
      const parentRect = target.getBoundingClientRect();
      const relativeTop = parentRect.top - rect.top;
      scrollTop = Math.max(0, relativeTop);
      viewportHeight = target.clientHeight || window.innerHeight || 720;
    }
  }

  $effect(() => {
    const el = scrollerEl;
    if (!el) return;
    const target = useInternalScroll ? el : ((el.closest('.content-scroll') as HTMLElement | null) || el);
    const onScroll = () => {
      if (rafId) return;
      rafId = requestAnimationFrame(() => {
        rafId = 0;
        updateMetrics(target);
      });
    };
    const ro = typeof ResizeObserver !== 'undefined' ? new ResizeObserver(() => updateMetrics(target)) : null;
    updateMetrics(target);
    target.addEventListener('scroll', onScroll, { passive: true });
    ro?.observe(target);
    return () => {
      target.removeEventListener('scroll', onScroll);
      ro?.disconnect();
      if (rafId) {
        cancelAnimationFrame(rafId);
        rafId = 0;
      }
    };
  });

  onDestroy(() => {
    if (rafId) cancelAnimationFrame(rafId);
  });
</script>

<div
  class="vch-root"
  class:internal-scroll={useInternalScroll}
  style={useInternalScroll ? `max-height:${maxHeight};overflow-y:auto` : ''}
  bind:this={scrollerEl}
  role="list"
  aria-label={ariaLabel}
  data-testid="wd-virtual-chapter-list"
  data-total-items={items.length}
  data-rendered-items={slice.length}
>
  <div class="vch-spacer" style={`height:${topPad}px`} aria-hidden="true"></div>
  {#each slice as item, offset (itemKey(item, visibleRange.start + offset))}
    {@const realIndex = visibleRange.start + offset}
    <div class="vch-item" role="listitem" data-vch-index={realIndex}>
      {@render row(item, realIndex)}
    </div>
  {/each}
  <div class="vch-spacer" style={`height:${bottomPad}px`} aria-hidden="true"></div>
</div>

<style>
  .vch-root {
    display: flex;
    flex-direction: column;
    width: 100%;
    position: relative;
  }
  .vch-root.internal-scroll {
    padding-inline-end: 4px;
    scrollbar-gutter: stable;
  }
  .vch-spacer {
    flex-shrink: 0;
    width: 100%;
    pointer-events: none;
  }
  .vch-item {
    display: flex;
    flex-direction: column;
    width: 100%;
    min-width: 0;
  }
</style>
