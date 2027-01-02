<script lang="ts">
  interface OptionItem {
    value: string | number;
    label: string;
    disabled?: boolean;
  }

  interface Props {
    value: string | number;
    options: OptionItem[];
    onchange?: (val: any) => void;
    placeholder?: string;
    ariaLabel?: string;
    compact?: boolean;
    disabled?: boolean;
    minWidth?: string;
  }

  let {
    value,
    options,
    onchange,
    placeholder = 'Selecionar...',
    ariaLabel = 'Seletor',
    compact = false,
    disabled = false,
    minWidth = '150px',
  }: Props = $props();

  let open = $state(false);
  let openUp = $state(false);
  let menuStyle = $state('');
  let focusIdx = $state(-1);
  let rootEl: HTMLDivElement | undefined = $state();
  let menuEl: HTMLDivElement | undefined = $state();

  const selectedLabel = $derived(
    options.find((o) => String(o.value) === String(value))?.label ?? placeholder
  );

  function portalToApp(node: HTMLElement) {
    const target = document.querySelector('.app') || document.body;
    target.appendChild(node);
    return {
      destroy() {
        node.remove();
      },
    };
  }

  function repositionMenu() {
    if (!rootEl || typeof window === 'undefined') return;
    const rawZoom = parseFloat(document.documentElement.style.zoom || '1');
    const z = Number.isFinite(rawZoom) && rawZoom > 0.25 && rawZoom < 4 ? rawZoom : 1;
    const rect = rootEl.getBoundingClientRect();
    const vw = window.innerWidth / z;
    const vh = window.innerHeight / z;
    const rLeft = rect.left / z;
    const rTop = rect.top / z;
    const rBottom = rect.bottom / z;
    const rWidth = rect.width / z;
    const estHeight = Math.min(280, options.length * 38 + 12);
    const spaceBelow = vh - rBottom - 12;
    const spaceAbove = rTop - 12;
    // Always prefer opening downward; open upward only when below lacks space and above has more.
    openUp = spaceBelow < estHeight && spaceAbove > spaceBelow;
    const maxHeight = Math.max(120, Math.min(280, openUp ? spaceAbove : spaceBelow));
    const width = Math.min(Math.max(rWidth, 160), Math.min(320, Math.max(160, vw - 16)));
    const left = Math.max(8, Math.min(rLeft, vw - width - 8));
    if (openUp) {
      const bottom = Math.max(8, vh - rTop + 4);
      menuStyle = `left:${left.toFixed(1)}px;bottom:${bottom.toFixed(1)}px;top:auto;width:${width.toFixed(1)}px;max-height:${maxHeight.toFixed(1)}px`;
    } else {
      const top = Math.max(8, Math.min(rBottom + 4, vh - 8 - Math.min(estHeight, maxHeight)));
      menuStyle = `left:${left.toFixed(1)}px;top:${top.toFixed(1)}px;bottom:auto;width:${width.toFixed(1)}px;max-height:${maxHeight.toFixed(1)}px`;
    }
  }

  function toggle() {
    if (disabled) return;
    open = !open;
    if (open) {
      repositionMenu();
      focusIdx = Math.max(0, options.findIndex((o) => String(o.value) === String(value)));
    }
  }

  function pick(opt: OptionItem) {
    if (opt.disabled) return;
    open = false;
    onchange?.(opt.value);
  }

  function onKey(e: KeyboardEvent) {
    if (!open) {
      if (e.key === 'Enter' || e.key === ' ' || e.key === 'ArrowDown') {
        e.preventDefault();
        toggle();
      }
      return;
    }
    if (e.key === 'Escape') {
      e.preventDefault();
      open = false;
    } else if (e.key === 'ArrowDown') {
      e.preventDefault();
      focusIdx = (focusIdx + 1) % Math.max(1, options.length);
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      focusIdx = (focusIdx - 1 + options.length) % Math.max(1, options.length);
    } else if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      const opt = options[focusIdx];
      if (opt) pick(opt);
    }
  }

  $effect(() => {
    if (!open) return;
    repositionMenu();
    const onDocClick = (ev: MouseEvent) => {
      const t = ev.target as Node;
      if (rootEl?.contains(t) || menuEl?.contains(t)) return;
      open = false;
    };
    const onReposition = () => repositionMenu();
    const onEscCapture = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') {
        ev.preventDefault();
        ev.stopPropagation();
        open = false;
        rootEl?.querySelector<HTMLButtonElement>('.nox-dd-trigger')?.focus();
      }
    };
    window.addEventListener('mousedown', onDocClick);
    window.addEventListener('resize', onReposition);
    window.addEventListener('scroll', onReposition, true);
    window.addEventListener('keydown', onEscCapture, true);
    return () => {
      window.removeEventListener('mousedown', onDocClick);
      window.removeEventListener('resize', onReposition);
      window.removeEventListener('scroll', onReposition, true);
      window.removeEventListener('keydown', onEscCapture, true);
    };
  });
</script>

<div
  class="nox-dd"
  class:compact
  class:open
  bind:this={rootEl}
  style={`min-width:${minWidth}`}
>
  <button
    type="button"
    class="nox-dd-trigger"
    aria-haspopup="listbox"
    aria-expanded={open}
    aria-label={ariaLabel}
    {disabled}
    onclick={toggle}
    onkeydown={onKey}
  >
    <span class="nox-dd-label">{selectedLabel}</span>
    <svg class="nox-dd-chev" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
      <polyline points="6 9 12 15 18 9" />
    </svg>
  </button>

  {#if open}
    <div
      class="nox-dd-menu"
      class:open-up={openUp}
      role="listbox"
      aria-label={ariaLabel}
      style={menuStyle}
      bind:this={menuEl}
      use:portalToApp
    >
      {#each options as opt, i (String(opt.value))}
        <button
          type="button"
          role="option"
          class="nox-dd-opt"
          class:selected={String(opt.value) === String(value)}
          class:focused={i === focusIdx}
          disabled={opt.disabled}
          aria-selected={String(opt.value) === String(value)}
          onclick={() => pick(opt)}
          onmouseenter={() => (focusIdx = i)}
        >
          <span>{opt.label}</span>
          {#if String(opt.value) === String(value)}
            <span class="nox-dd-check">●</span>
          {/if}
        </button>
      {/each}
    </div>
  {/if}
</div>

<style>
  .nox-dd {
    position: relative;
    display: inline-block;
    max-width: 100%;
  }
  .nox-dd-trigger {
    width: 100%;
    display: inline-flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    padding: 8px 12px;
    border-radius: var(--radius-sm, 10px);
    background: var(--surface-high);
    border: 1px solid var(--outline-variant);
    color: var(--text);
    font-size: var(--type-body-md, 0.875rem);
    font-weight: 500;
    cursor: pointer;
    transition: border-color 140ms ease, background 140ms ease;
    text-align: start;
  }
  .nox-dd.compact .nox-dd-trigger {
    padding: 5px 10px;
    font-size: var(--type-label-md, 0.78rem);
    background: var(--surface-glass-strong);
    border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.42);
  }
  .nox-dd-trigger:hover:not(:disabled),
  .nox-dd.open .nox-dd-trigger {
    border-color: var(--active-color, var(--accent));
    background: var(--surface-highest);
  }
  .nox-dd-trigger:disabled {
    opacity: 0.45;
    cursor: not-allowed;
  }
  .nox-dd-label {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .nox-dd-chev {
    color: var(--text-dim);
    flex-shrink: 0;
    display: block;
    transition: transform 140ms ease, color 140ms ease;
  }
  .nox-dd.open .nox-dd-chev {
    transform: rotate(180deg);
    color: var(--active-color, var(--accent));
  }
  .nox-dd-menu {
    position: fixed;
    min-width: 160px;
    max-width: min(320px, 85vw);
    max-height: 280px;
    overflow-y: auto;
    z-index: 4500;
    background: var(--surface-high);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.44);
    border-radius: var(--radius-sm, 12px);
    box-shadow: var(--shadow-pop);
    padding: 4px;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .nox-dd-opt {
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 8px 10px;
    border: none;
    border-radius: 8px;
    background: transparent;
    color: var(--text);
    font-size: var(--type-body-md, 0.875rem);
    text-align: start;
    cursor: pointer;
    white-space: nowrap;
  }
  .nox-dd-opt:hover:not(:disabled),
  .nox-dd-opt.focused:not(:disabled) {
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.20);
  }
  .nox-dd-opt.selected {
    background: var(--primary-container);
    color: var(--active-color, var(--accent));
    font-weight: 600;
  }
  .nox-dd-check {
    font-size: 0.55rem;
    color: var(--active-color, var(--accent));
    flex-shrink: 0;
  }
</style>
