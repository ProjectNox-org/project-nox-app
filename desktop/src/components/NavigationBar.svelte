<script lang="ts">
  import type { LayoutStyle, NavPosition, NavTab } from '../lib/types';
  import Icon from './Icon.svelte';

  interface NavItem {
    id: NavTab;
    icon: string;
    label: string;
    badge?: number;
  }

  interface Props {
    items: NavItem[];
    active: NavTab;
    position: NavPosition;
    layoutStyle: LayoutStyle;
    hidden?: boolean;
    ariaLabel?: string;
    onSelect: (tab: NavTab) => void;
    onOpenSync?: () => void;
  }

  let {
    items,
    active,
    position = 'bottom_floating',
    layoutStyle = 'Nox',
    hidden = false,
    ariaLabel = 'Navegação principal',
    onSelect,
  }: Props = $props();

  const isHorizontal = $derived(position === 'bottom_floating' || position === 'top');
  const isTadami = $derived(layoutStyle === 'Tadami');
  const isFloating = $derived(position === 'bottom_floating' && (layoutStyle === 'Nox' || layoutStyle === 'Tadami'));
  const alwaysShowLabel = $derived(true);
  let scrollLight = $state(false);

  $effect(() => {
    const onScrollState = (e: Event) => {
      const next = Boolean((e as CustomEvent<boolean>).detail);
      if (next !== scrollLight) scrollLight = next;
    };
    window.addEventListener('nox-scroll-active', onScrollState);
    return () => window.removeEventListener('nox-scroll-active', onScrollState);
  });

  function handleNavKeydown(e: KeyboardEvent, tabId: NavTab) {
    if ((e.key === ' ' || e.key === 'Spacebar' || e.key === 'Enter') && active === tabId) {
      e.preventDefault();
    }
  }
</script>

{#if position === 'bottom_floating' && !hidden}
  <div class="nav-bottom-scrim" aria-hidden="true"></div>
{/if}

<nav
  class="nox-nav pos-{position}"
  class:horizontal={isHorizontal}
  class:vertical={!isHorizontal}
  class:floating={isFloating}
  class:tadami={isTadami}
  class:docked={!isFloating && position === 'bottom_floating'}
  class:nav-hidden={hidden}
  class:scroll-light={scrollLight}
  aria-label={ariaLabel}
>
  <span class="nav-glass-blur" aria-hidden="true"></span>
  <div class="nav-inner">
    {#each items as item (item.id)}
      <button
        type="button"
        class="nav-item"
        class:active={active === item.id}
        aria-current={active === item.id ? 'page' : undefined}
        aria-label={item.label}
        onclick={() => onSelect(item.id)}
        onkeydown={(e) => handleNavKeydown(e, item.id)}
      >
        <span class="nav-pill">
          <Icon name={item.icon} size={22} />
          {#if item.badge && item.badge > 0}
            <span class="nav-badge">{item.badge > 99 ? '99+' : item.badge}</span>
          {/if}
        </span>
        {#if alwaysShowLabel || active === item.id}
          <span class="nav-label">{item.label}</span>
        {/if}
      </button>
    {/each}
  </div>
</nav>

<style>
  .nox-nav {
    z-index: 40;
    isolation: isolate;
    transition: transform 220ms cubic-bezier(0.2, 0, 0, 1), opacity 180ms cubic-bezier(0.2, 0, 0, 1);
    will-change: transform, opacity;
  }

  .nav-glass-blur {
    position: absolute;
    inset: 0;
    border-radius: inherit;
    z-index: -1;
    pointer-events: none;
    backdrop-filter: blur(var(--glass-blur, 18px));
    -webkit-backdrop-filter: blur(var(--glass-blur, 18px));
  }

  .nox-nav.scroll-light .nav-glass-blur,
  :global(.app[data-glass-enabled="false"]) .nav-glass-blur {
    display: none;
  }

  .nox-nav.scroll-light {
    background: color-mix(in srgb, var(--surface-high, #150e24) 90%, transparent) !important;
  }

  .nav-bottom-scrim {
    position: fixed;
    left: 0;
    right: 0;
    bottom: 0;
    height: 96px;
    background: linear-gradient(to bottom, transparent 0%, rgba(var(--surface-rgb, 6, 3, 14), 0.84) 48%, rgba(var(--surface-rgb, 0, 0, 0), 0.98) 100%);
    pointer-events: none;
    z-index: 35;
  }
  :global(.theme-light) .nav-bottom-scrim {
    background: linear-gradient(to bottom, transparent 0%, rgba(var(--surface-rgb, 244, 240, 250), 0.86) 48%, rgba(var(--surface-rgb, 244, 240, 250), 0.99) 100%);
  }

  /* === 1. Bottom Floating (DEFAULT — matches Android Nox/Tadami pill with Liquid Glass) === */
  .nox-nav.pos-bottom_floating {
    position: fixed;
    left: 50%;
    bottom: 16px;
    transform: translateX(-50%) translateY(0);
    opacity: 1;
    width: min(580px, calc(100% - 24px));
    min-width: 0;
    max-width: calc(100% - 24px);
    border-radius: 34px;
    background: var(--nav-bg);
    background-image: var(--glass-sheen, none);
    border: 1px solid var(--glass-border, rgba(var(--primary-rgb, 147, 51, 234), 0.42));
    box-shadow: var(--shadow-pop), 0 0 0 1px rgba(var(--primary-rgb, 147, 51, 234), 0.16) inset;
    padding: 0 10px;
  }

  .nox-nav.pos-bottom_floating.tadami {
    border-radius: 26px;
    border: 1.5px solid color-mix(in srgb, var(--accent) 36%, transparent);
    box-shadow: var(--shadow-pop), 0 0 24px rgba(var(--primary-rgb, 147, 51, 234), 0.16);
  }

  .nox-nav.pos-bottom_floating.docked {
    left: 0;
    right: 0;
    bottom: 0;
    transform: translateY(0);
    width: 100%;
    min-width: 100%;
    max-width: 100%;
    border-radius: 0;
    border-left: none;
    border-right: none;
    border-bottom: none;
    border-top: 1px solid var(--outline-variant);
    padding: 0 24px;
  }

  .nox-nav.pos-bottom_floating.nav-hidden {
    transform: translateX(-50%) translateY(120%);
    opacity: 0;
    pointer-events: none;
  }
  .nox-nav.pos-bottom_floating.docked.nav-hidden {
    transform: translateY(110%);
    opacity: 0;
    pointer-events: none;
  }

  /* === 2. Top position === */
  .nox-nav.pos-top {
    position: fixed;
    left: 50%;
    top: 10px;
    transform: translateX(-50%) translateY(0);
    width: min(580px, calc(100% - 24px));
    min-width: 0;
    max-width: calc(100% - 24px);
    border-radius: 28px;
    background: var(--glass-bg, var(--nav-bg));
    background-image: var(--glass-sheen, none);
    border: 1px solid var(--glass-border, rgba(var(--primary-rgb, 147, 51, 234), 0.36));
    box-shadow: 0 10px 28px rgba(0, 0, 0, 0.50);
    padding: 0 10px;
  }
  .nox-nav.pos-top.nav-hidden {
    transform: translateX(-50%) translateY(-130%);
    opacity: 0;
    pointer-events: none;
  }

  /* === 3 & 4. Left / Right Rail === */
  .nox-nav.pos-left,
  .nox-nav.pos-right {
    position: fixed;
    top: 50%;
    transform: translateY(-50%);
    background: var(--glass-bg, var(--nav-bg));
    background-image: var(--glass-sheen, none);
    border: 1px solid var(--glass-border, rgba(var(--primary-rgb, 147, 51, 234), 0.32));
    border-radius: 28px;
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.50);
    padding: 12px 8px;
    width: 112px;
  }
  .nox-nav.pos-left { left: 14px; }
  .nox-nav.pos-right { right: 14px; }

  :global(.theme-amoled) .nox-nav.pos-bottom_floating,
  :global(.theme-amoled) .nox-nav.pos-top,
  :global(.theme-amoled) .nox-nav.pos-left,
  :global(.theme-amoled) .nox-nav.pos-right {
    background: var(--nav-bg);
    background-image: none;
    border-color: rgba(255, 255, 255, 0.14);
    box-shadow: var(--shadow-pop);
  }
  :global(.theme-amoled) .nox-nav.scroll-light {
    background: var(--nav-bg) !important;
    background-image: none;
  }

  /* Inner layout */
  .nav-inner {
    display: flex;
    align-items: center;
    justify-content: space-around;
    gap: 4px;
  }
  .nox-nav.horizontal .nav-inner {
    height: 74px;
  }
  .nox-nav.vertical .nav-inner {
    flex-direction: column;
    gap: 8px;
  }

  .nav-item {
    border: none;
    background: transparent;
    color: var(--text-muted);
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 4px;
    padding: 6px 8px;
    flex: 1 1 0;
    min-width: 0;
    border-radius: 20px;
    transition: color 160ms ease, transform 120ms ease;
    position: relative;
  }
  .nox-nav.vertical .nav-item {
    width: 100%;
    min-width: 0;
    padding: 8px 6px;
  }
  .nav-item:hover {
    color: var(--text);
  }
  .nav-item:active {
    transform: scale(0.95);
  }
  .nav-item:focus,
  .nav-item:focus-visible {
    outline: none !important;
    box-shadow: none;
  }

  .nav-pill {
    position: relative;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    width: 58px;
    height: 32px;
    border-radius: 16px;
    background: transparent;
    transition: background-color 220ms cubic-bezier(0.2, 0, 0, 1), color 180ms ease, transform 200ms cubic-bezier(0.2, 0, 0, 1), box-shadow 220ms ease;
  }
  .nav-item:hover .nav-pill {
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.14);
  }
  .nav-item.active .nav-pill {
    background: var(--primary-container);
    color: var(--on-primary-container);
    box-shadow: 0 0 0 1px rgba(255, 255, 255, 0.12) inset;
    transform: scale(1.04);
  }
  .nav-item:focus-visible .nav-pill {
    box-shadow: inset 0 0 0 1.5px rgba(var(--primary-rgb, 147, 51, 234), 0.72), 0 0 0 1px rgba(255, 255, 255, 0.12) inset;
  }
  .nav-item.active:focus-visible .nav-pill {
    box-shadow: inset 0 0 0 1.5px rgba(var(--primary-rgb, 147, 51, 234), 0.72), 0 0 0 1px rgba(255, 255, 255, 0.18) inset;
  }
  .nav-item.active {
    color: var(--primary);
  }

  .nav-label {
    font-size: 0.76rem;
    font-weight: 500;
    line-height: 1.15;
    white-space: nowrap;
    max-width: 100%;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .nav-item.active .nav-label {
    font-weight: 700;
  }

  @media (max-width: 700px) {
    .nox-nav.horizontal .nav-inner {
      height: 64px;
    }
    .nav-pill {
      width: 48px;
      height: 28px;
    }
    .nav-item {
      padding: 4px 4px;
      gap: 2px;
    }
    .nav-label {
      font-size: 0.68rem;
    }
  }

  /* High-scale / short logical viewport: dock bottom bar cleanly in flex column so content never hides behind it */
  :global(.app.short-viewport.navpos-bottom_floating.nav-visible) .nav-bottom-scrim,
  :global(.app.short-viewport) .nav-bottom-scrim {
    display: none;
  }
  :global(.app.short-viewport) .nox-nav.pos-bottom_floating {
    position: relative;
    left: auto;
    bottom: auto;
    transform: none;
    width: 100%;
    min-width: 0;
    max-width: 100%;
    flex-shrink: 0;
    order: 2;
    border-radius: 0;
    border-left: none;
    border-right: none;
    border-bottom: none;
    border-top: 1px solid var(--outline-variant);
    box-shadow: none;
    padding: 0 8px;
  }
  :global(.app.short-viewport) .nox-nav.pos-bottom_floating.nav-hidden {
    display: none;
  }
  :global(.app.short-viewport) .nox-nav.horizontal .nav-inner {
    height: 52px;
  }
  :global(.app.short-viewport) .nox-nav.horizontal .nav-pill {
    width: 44px;
    height: 24px;
  }
  :global(.app.short-viewport) .nox-nav.horizontal .nav-item {
    padding: 3px 4px;
    gap: 2px;
  }
  :global(.app.short-viewport) .nox-nav.horizontal .nav-label {
    font-size: 0.68rem;
  }

  .nav-badge {
    position: absolute;
    top: -4px;
    right: 6px;
    min-width: 18px;
    height: 18px;
    padding: 0 5px;
    border-radius: 999px;
    background: var(--accent);
    color: var(--on-accent);
    font-size: 0.65rem;
    font-weight: 800;
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }
</style>
