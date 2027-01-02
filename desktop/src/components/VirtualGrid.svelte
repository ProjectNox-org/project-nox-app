<script lang="ts" generics="T">
  import type { Snippet } from 'svelte';

  interface Props {
    items: T[];
    minItemWidth?: number;
    itemHeight?: number;
    gap?: number;
    aspectRatio?: number;
    extraRowHeight?: number;
    scrollEl?: HTMLElement | null;
    overscanRows?: number;
    columnsOverride?: number;
    className?: string;
    getKey: (item: T) => string;
    onVisibleRangeChange?: (range: { startIdx: number; endIdx: number; cols: number; cellWidth: number }) => void;
    children: Snippet<[T, number]>;
  }

  let {
    items,
    minItemWidth = 176,
    itemHeight = 264,
    gap = 14,
    aspectRatio = 0,
    extraRowHeight = 0,
    scrollEl = null,
    overscanRows = 2,
    columnsOverride = 0,
    className = '',
    getKey,
    onVisibleRangeChange,
    children,
  }: Props = $props();

  let rootEl: HTMLDivElement | undefined = $state();
  let containerWidth = $state(0);
  let scrollTop = $state(0);
  let viewportHeight = $state(720);
  let gridOffset = $state(0);

  const safeGap = $derived(Math.max(0, gap));
  const safeItemHeight = $derived(Math.max(32, itemHeight));
  const safeMinWidth = $derived(Math.max(60, minItemWidth));
  const safeOverscan = $derived(Math.max(1, Math.floor(overscanRows)));

  const cols = $derived.by(() => {
    if (columnsOverride > 0) return Math.max(1, Math.floor(columnsOverride));
    if (containerWidth <= 0) return 1;
    return Math.max(1, Math.floor((containerWidth + safeGap) / (safeMinWidth + safeGap)));
  });

  const cellWidth = $derived.by(() => {
    if (containerWidth <= 0) return safeMinWidth;
    return Math.max(48, (containerWidth - safeGap * (cols - 1)) / cols);
  });

  const effectiveItemHeight = $derived.by(() => {
    if (aspectRatio && aspectRatio > 0) {
      return Math.max(48, Math.round(cellWidth / aspectRatio) + Math.max(0, extraRowHeight));
    }
    return safeItemHeight;
  });

  const rowStride = $derived(effectiveItemHeight + safeGap);
  const totalRows = $derived(Math.ceil(items.length / cols));
  const totalHeight = $derived(totalRows > 0 ? totalRows * rowStride - safeGap : 0);

  const startRow = $derived.by(() => {
    if (totalRows === 0) return 0;
    const localTop = Math.max(0, scrollTop - gridOffset);
    const raw = Math.floor(localTop / rowStride) - safeOverscan;
    return Math.max(0, Math.min(totalRows - 1, raw));
  });

  const endRow = $derived.by(() => {
    if (totalRows === 0) return 0;
    const localBottom = Math.max(0, scrollTop + viewportHeight - gridOffset);
    const raw = Math.ceil(localBottom / rowStride) + safeOverscan;
    return Math.max(startRow, Math.min(totalRows, raw));
  });

  const startIdx = $derived(startRow * cols);
  const endIdx = $derived(Math.min(items.length, endRow * cols));
  const offsetY = $derived(startRow * rowStride);
  const visibleItems = $derived.by(() => {
    if (items.length === 0) return [] as T[];
    return items.slice(startIdx, endIdx);
  });

  $effect(() => {
    if (!onVisibleRangeChange) return;
    onVisibleRangeChange({ startIdx, endIdx, cols, cellWidth });
  });

  let offsetMeasured = false;

  function measureMetrics(target: HTMLElement | null, measureLayout = false) {
    if (!rootEl) return;
    if (target) {
      const nextScroll = target.scrollTop;
      if (Math.abs(nextScroll - scrollTop) >= 1) scrollTop = nextScroll;
      if (measureLayout || !offsetMeasured) {
        const gridRect = rootEl.getBoundingClientRect();
        const targetRect = target.getBoundingClientRect();
        const nextViewport = target.clientHeight || window.innerHeight || 720;
        const nextOffset = gridRect.top - targetRect.top + nextScroll;
        if (Math.abs(nextViewport - viewportHeight) >= 1) viewportHeight = nextViewport;
        if (Math.abs(nextOffset - gridOffset) >= 1) gridOffset = nextOffset;
        offsetMeasured = true;
      }
    } else {
      const nextScroll = window.scrollY || 0;
      if (Math.abs(nextScroll - scrollTop) >= 1) scrollTop = nextScroll;
      if (measureLayout || !offsetMeasured) {
        const gridRect = rootEl.getBoundingClientRect();
        const nextViewport = window.innerHeight || 720;
        const nextOffset = gridRect.top + nextScroll;
        if (Math.abs(nextViewport - viewportHeight) >= 1) viewportHeight = nextViewport;
        if (Math.abs(nextOffset - gridOffset) >= 1) gridOffset = nextOffset;
        offsetMeasured = true;
      }
    }
  }

  function handleGridKeydown(e: KeyboardEvent) {
    if (!rootEl || items.length === 0) return;
    if (!['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Home', 'End'].includes(e.key)) return;
    const target = e.target as HTMLElement | null;
    if (!target || target.tagName === 'INPUT' || target.tagName === 'TEXTAREA') return;
    const cell = target.closest('.vgrid-cell') as HTMLElement | null;
    if (!cell) return;
    const pos = Number(cell.getAttribute('aria-posinset') || '0') - 1;
    if (pos < 0) return;
    let nextPos = pos;
    if (e.key === 'ArrowRight') nextPos = Math.min(items.length - 1, pos + 1);
    else if (e.key === 'ArrowLeft') nextPos = Math.max(0, pos - 1);
    else if (e.key === 'ArrowDown') nextPos = Math.min(items.length - 1, pos + cols);
    else if (e.key === 'ArrowUp') nextPos = Math.max(0, pos - cols);
    else if (e.key === 'Home') nextPos = 0;
    else if (e.key === 'End') nextPos = items.length - 1;
    if (nextPos === pos) return;
    e.preventDefault();
    const targetRow = Math.floor(nextPos / cols);
    const desiredTop = gridOffset + targetRow * rowStride;
    if (scrollEl) {
      if (desiredTop < scrollEl.scrollTop || desiredTop + effectiveItemHeight > scrollEl.scrollTop + viewportHeight) {
        scrollEl.scrollTop = Math.max(0, desiredTop - 24);
      }
    }
    requestAnimationFrame(() => {
      const nextEl = rootEl?.querySelector(`.vgrid-cell[aria-posinset="${nextPos + 1}"] button, .vgrid-cell[aria-posinset="${nextPos + 1}"] [tabindex="0"]`) as HTMLElement | null;
      nextEl?.focus();
    });
  }

  $effect(() => {
    const el = rootEl;
    if (!el) return;
    const initialW = el.clientWidth;
    if (initialW > 0 && initialW !== containerWidth) containerWidth = initialW;
    let roRaf = 0;
    const ro = new ResizeObserver((entries) => {
      const width = entries[0]?.contentRect.width ?? el.clientWidth;
      if (roRaf) return;
      roRaf = requestAnimationFrame(() => {
        roRaf = 0;
        if (Math.abs(width - containerWidth) >= 1) {
          containerWidth = width;
        }
        measureMetrics(scrollEl, true);
      });
    });
    ro.observe(el);
    return () => {
      if (roRaf) cancelAnimationFrame(roRaf);
      ro.disconnect();
    };
  });

  $effect(() => {
    void items.length;
    measureMetrics(scrollEl, true);
  });

  $effect(() => {
    const target = scrollEl;
    let rafId = 0;
    offsetMeasured = false;

    const scheduleScroll = () => {
      if (rafId !== 0) return;
      rafId = requestAnimationFrame(() => {
        rafId = 0;
        measureMetrics(target, false);
      });
    };

    const scheduleResize = () => {
      if (rafId !== 0) return;
      rafId = requestAnimationFrame(() => {
        rafId = 0;
        measureMetrics(target, true);
      });
    };

    measureMetrics(target, true);
    const eventTarget: EventTarget = target ?? window;
    eventTarget.addEventListener('scroll', scheduleScroll, { passive: true });
    window.addEventListener('resize', scheduleResize, { passive: true });

    return () => {
      if (rafId !== 0) cancelAnimationFrame(rafId);
      eventTarget.removeEventListener('scroll', scheduleScroll);
      window.removeEventListener('resize', scheduleResize);
    };
  });
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div
  class="vgrid-spacer {className}"
  bind:this={rootEl}
  style:height="{totalHeight}px"
  onkeydown={handleGridKeydown}
>
  <div
    class="vgrid-window"
    role="list"
    style:transform="translate3d(0, {offsetY}px, 0)"
    style:grid-template-columns="repeat({cols}, minmax(0, 1fr))"
    style:gap="{safeGap}px"
    style:grid-auto-rows="{effectiveItemHeight}px"
  >
    {#each visibleItems as item, idx (getKey(item))}
      <div
        class="vgrid-cell"
        role="listitem"
        aria-setsize={items.length}
        aria-posinset={startIdx + idx + 1}
      >
        {@render children(item, startIdx + idx)}
      </div>
    {/each}
  </div>
</div>

<style>
  .vgrid-spacer {
    position: relative;
    width: 100%;
    min-width: 0;
    contain: layout style;
  }
  .vgrid-window {
    position: absolute;
    top: 0;
    inset-inline: 0;
    display: grid;
    width: 100%;
    min-width: 0;
    will-change: transform;
  }
  .vgrid-cell {
    min-width: 0;
    min-height: 0;
    height: 100%;
    display: flex;
    flex-direction: column;
    contain: layout style paint;
  }
</style>
