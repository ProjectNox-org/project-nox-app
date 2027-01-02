<script lang="ts">
  import Icon from './Icon.svelte';
  import type { LibraryItem } from '../lib/types';
  import type { CanonicalDisplayMode } from '../lib/libraryViewModel';

  interface Props {
    item: LibraryItem;
    displayMode: CanonicalDisplayMode;
    coverSrc: string;
    isSelected?: boolean;
    selectionMode?: boolean;
    isUltraShort?: boolean;
    showUnreadBadge?: boolean;
    showDownloadBadge?: boolean;
    showLocalBadge?: boolean;
    showLanguageBadge?: boolean;
    showSourceIconBadge?: boolean;
    showContinueButton?: boolean;
    downloadCount?: number;
    isLocal?: boolean;
    sourceLang?: string;
    sourceIconSrc?: string;
    onOpen: (e: MouseEvent) => void;
    onContextMenu: (e: MouseEvent) => void;
    onToggleSelect: (e: MouseEvent) => void;
    onContinueReading?: (e: MouseEvent) => void;
    onCoverError: () => void;
  }

  let {
    item,
    displayMode,
    coverSrc,
    isSelected = false,
    selectionMode = false,
    isUltraShort = false,
    showUnreadBadge = true,
    showDownloadBadge = true,
    showLocalBadge = true,
    showLanguageBadge = false,
    showSourceIconBadge = true,
    showContinueButton = false,
    downloadCount = 0,
    isLocal = false,
    sourceLang = '',
    sourceIconSrc = '',
    onOpen,
    onContextMenu,
    onToggleSelect,
    onContinueReading,
    onCoverError,
  }: Props = $props();

  const unreadCount = $derived(Math.max(0, Number(item.chaptersTotal || 0) - Number(item.chaptersRead || 0)));
  const categoryLabel = $derived((item.category || 'Default') === 'Default' ? 'Padrão' : item.category);
  const flagEmoji = $derived.by(() => {
    const l = String(sourceLang || '').toLowerCase();
    if (l === 'pt-br' || l === 'pt') return '🇧🇷';
    if (l === 'en') return '🇺🇸';
    if (l === 'es' || l === 'es-es') return '🇪🇸';
    if (l === 'es-la') return '🇲🇽';
    if (l === 'ja') return '🇯🇵';
    if (l === 'ko') return '🇰🇷';
    if (l.startsWith('zh')) return '🇨🇳';
    if (l === 'fr') return '🇫🇷';
    if (l === 'de') return '🇩🇪';
    if (l === 'it') return '🇮🇹';
    if (l === 'ru') return '🇷🇺';
    if (l === 'id') return '🇮🇩';
    if (l === 'vi') return '🇻🇳';
    if (l === 'ar') return '🇸🇦';
    if (l === 'tr') return '🇹🇷';
    if (l === 'pl') return '🇵🇱';
    return '';
  });
</script>

{#if displayMode === 'list'}
  <div
    class="lib-list-row"
    class:is-selected={isSelected}
    role="button"
    tabindex="0"
    title={item.title}
    data-testid="lib-card-list"
    onclick={onOpen}
    oncontextmenu={onContextMenu}
    onkeydown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onOpen(e as any); } }}
  >
    <button
      type="button"
      class="lib-select-dot"
      class:visible={selectionMode || isSelected}
      class:checked={isSelected}
      aria-label={isSelected ? `Desmarcar ${item.title}` : `Selecionar ${item.title}`}
      aria-pressed={isSelected}
      onclick={(e) => { e.stopPropagation(); onToggleSelect(e); }}
    >
      {#if isSelected}<Icon name="check" size={12} />{/if}
    </button>
    <div class="lib-list-cover" class:selected-cover={isSelected}>
      {#if coverSrc}
        <img src={coverSrc} alt={item.title} decoding="async" onerror={onCoverError} />
      {:else}
        <div class="cover-fallback lib-list-fallback" aria-hidden="true">
          <Icon name="library" size={18} />
        </div>
      {/if}
    </div>
    <div class="lib-list-copy">
      <strong class="lib-list-title" dir="auto">{item.title}</strong>
      <div class="lib-list-sub" dir="auto">{categoryLabel}{item.author ? ` · ${item.author}` : ''}</div>
    </div>
    <div class="lib-badge-group-inline">
      {#if showDownloadBadge && downloadCount > 0}
        <span class="lib-badge lib-badge-dl" title={`${downloadCount} baixado(s)`}>{downloadCount}</span>
      {/if}
      {#if showUnreadBadge && unreadCount > 0}
        <span class="lib-badge lib-badge-unread" title={`${unreadCount} não lido(s)`}>{unreadCount}</span>
      {/if}
      {#if showLocalBadge && isLocal}
        <span class="lib-badge lib-badge-local" title="Fonte local">Local</span>
      {:else if (showSourceIconBadge && sourceIconSrc) || (showLanguageBadge && flagEmoji)}
        <span class="lib-badge lib-badge-lang">
          {#if showSourceIconBadge && sourceIconSrc}
            <img class="lib-src-icon" src={sourceIconSrc} alt="" aria-hidden="true" />
          {/if}
          {#if showLanguageBadge && flagEmoji}
            <span>{flagEmoji}</span>
          {/if}
        </span>
      {/if}
      {#if showContinueButton && unreadCount > 0 && onContinueReading}
        <button
          type="button"
          class="lib-continue-btn inline"
          aria-label={`Continuar ${item.title}`}
          title="Continuar"
          onclick={(e) => { e.stopPropagation(); onContinueReading(e); }}
        >
          <Icon name="play" size={14} />
        </button>
      {/if}
    </div>
  </div>
{:else}
  <div
    class="media-card lib-grid-card"
    class:comfortable-card={displayMode === 'comfortable_grid'}
    class:yokai-card={displayMode === 'yokai_grid'}
    class:cover-only-card={displayMode === 'cover_only_grid'}
    class:compact-row-card={isUltraShort}
    class:is-selected={isSelected}
    role="button"
    tabindex="0"
    title={item.title}
    data-testid={`lib-card-${displayMode}`}
    onclick={onOpen}
    oncontextmenu={onContextMenu}
    onkeydown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onOpen(e as any); } }}
  >
    <div class="cover-wrap" class:selected-cover={isSelected}>
      {#if coverSrc}
        <img src={coverSrc} alt={item.title} decoding="async" onerror={onCoverError} />
      {:else}
        <div class="cover-fallback lib-cover-fallback" aria-hidden="true">
          <Icon name="library" size={28} />
        </div>
      {/if}

      <button
        type="button"
        class="lib-select-dot overlay"
        class:visible={selectionMode || isSelected}
        class:checked={isSelected}
        aria-label={isSelected ? `Desmarcar ${item.title}` : `Selecionar ${item.title}`}
        aria-pressed={isSelected}
        onclick={(e) => { e.stopPropagation(); onToggleSelect(e); }}
      >
        {#if isSelected}<Icon name="check" size={12} />{/if}
      </button>

      {#if (showDownloadBadge && downloadCount > 0) || (showUnreadBadge && unreadCount > 0)}
        <div class="lib-badge-group top-start" class:shifted-for-check={selectionMode || isSelected}>
          {#if showDownloadBadge && downloadCount > 0}
            <span class="lib-badge lib-badge-dl" title={`${downloadCount} baixado(s)`}>{downloadCount}</span>
          {/if}
          {#if showUnreadBadge && unreadCount > 0}
            <span class="lib-badge lib-badge-unread" title={`${unreadCount} não lido(s)`}>{unreadCount}</span>
          {/if}
        </div>
      {/if}

      {#if (showLocalBadge && isLocal) || (!isLocal && ((showSourceIconBadge && sourceIconSrc) || (showLanguageBadge && flagEmoji)))}
        <div class="lib-badge-group top-end">
          {#if showLocalBadge && isLocal}
            <span class="lib-badge lib-badge-local" title="Fonte local">
              <Icon name="folder" size={11} />
            </span>
          {:else}
            <span class="lib-badge lib-badge-lang">
              {#if showSourceIconBadge && sourceIconSrc}
                <img class="lib-src-icon" src={sourceIconSrc} alt="" aria-hidden="true" />
              {/if}
              {#if showLanguageBadge && flagEmoji}
                <span class="lib-flag">{flagEmoji}</span>
              {/if}
            </span>
          {/if}
        </div>
      {/if}

      {#if displayMode === 'yokai_grid' && !isUltraShort}
        <div class="yokai-title-bar">
          <span class="yokai-title" dir="auto">{item.title}</span>
          {#if showContinueButton && unreadCount > 0 && onContinueReading}
            <button
              type="button"
              class="lib-continue-btn yokai"
              aria-label={`Continuar ${item.title}`}
              title="Continuar"
              onclick={(e) => { e.stopPropagation(); onContinueReading(e); }}
            >
              <Icon name="play" size={12} />
            </button>
          {/if}
        </div>
      {:else if !isUltraShort && displayMode === 'compact_grid'}
        <div class="cover-scrim lib-cover-scrim">
          <span class="cover-title lib-cover-title" dir="auto">{item.title}</span>
          {#if showContinueButton && unreadCount > 0 && onContinueReading}
            <button
              type="button"
              class="lib-continue-btn"
              aria-label={`Continuar ${item.title}`}
              title="Continuar"
              onclick={(e) => { e.stopPropagation(); onContinueReading(e); }}
            >
              <Icon name="play" size={13} />
            </button>
          {/if}
        </div>
      {:else if showContinueButton && unreadCount > 0 && onContinueReading && !isUltraShort}
        <button
          type="button"
          class="lib-continue-btn corner"
          aria-label={`Continuar ${item.title}`}
          title="Continuar"
          onclick={(e) => { e.stopPropagation(); onContinueReading(e); }}
        >
          <Icon name="play" size={14} />
        </button>
      {/if}
    </div>

    {#if displayMode === 'comfortable_grid' || isUltraShort}
      <div class="cover-title-below lib-title-below" dir="auto">{item.title}</div>
    {/if}
  </div>
{/if}

<style>
  .lib-grid-card {
    width: 100%;
    height: 100%;
    position: relative;
    outline: none;
  }
  .lib-grid-card.yokai-card {
    border-radius: 6px;
  }
  .lib-grid-card.is-selected,
  .lib-list-row.is-selected {
    border-color: var(--accent, #fbbf24) !important;
    box-shadow: 0 0 0 2px color-mix(in srgb, var(--accent, #fbbf24) 75%, transparent);
  }
  .lib-grid-card:focus-visible,
  .lib-list-row:focus-visible {
    outline: 2px solid var(--accent, #fbbf24);
    outline-offset: 2px;
  }
  .selected-cover {
    opacity: 0.76;
  }
  .lib-badge-group {
    position: absolute;
    display: inline-flex;
    align-items: center;
    gap: 2px;
    z-index: 3;
    pointer-events: none;
    max-width: calc(100% - 12px);
  }
  .lib-badge-group.top-start {
    top: 6px;
    inset-inline-start: 6px;
    transition: inset-inline-start 120ms ease;
  }
  .lib-badge-group.top-start.shifted-for-check {
    inset-inline-start: 30px;
  }
  .lib-badge-group.top-end {
    top: 6px;
    inset-inline-end: 6px;
  }
  .lib-badge-group-inline {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    flex-shrink: 0;
  }
  .lib-badge {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 3px;
    min-height: 19px;
    padding: 1px 6px;
    border-radius: 4px;
    font-size: 11px;
    font-weight: 700;
    line-height: 1.2;
    font-variant-numeric: tabular-nums;
  }
  .lib-badge-unread {
    background: var(--accent, #fbbf24);
    color: var(--on-accent, #140f00);
  }
  :global(.app.theme-light) .lib-badge-unread {
    background: #b45309;
    color: #ffffff;
  }
  .lib-badge-dl {
    background: var(--tertiary, #7c3aed);
    color: var(--on-tertiary, #fff);
  }
  :global(.app.theme-light) .lib-badge-dl {
    background: #a14a06;
    color: #ffffff;
  }
  .lib-badge-local {
    background: rgba(109, 40, 217, 0.94);
    color: #fff;
  }
  .lib-badge-lang {
    background: rgba(10, 8, 18, 0.86);
    color: #fff;
    padding: 1px 4px;
  }
  .lib-src-icon {
    width: 15px;
    height: 15px;
    border-radius: 3px;
    object-fit: cover;
    display: block;
  }
  .lib-flag {
    font-size: 12px;
    line-height: 1;
  }
  .lib-cover-scrim {
    display: flex;
    align-items: flex-end;
    gap: 6px;
  }
  .lib-cover-title {
    flex: 1 1 auto;
    min-width: 0;
    overflow-wrap: anywhere;
  }
  .lib-title-below {
    overflow-wrap: anywhere;
    min-height: calc(2 * 1.28em + 14px);
  }
  .lib-cover-fallback {
    flex-direction: column;
    gap: 6px;
    color: var(--text-dim);
  }
  .yokai-title-bar {
    position: absolute;
    inset: auto 0 0 0;
    display: flex;
    align-items: center;
    gap: 6px;
    padding: 4px 6px;
    background: rgba(8, 6, 14, 0.80);
    z-index: 2;
  }
  .yokai-title {
    flex: 1 1 auto;
    min-width: 0;
    font-size: 11px;
    font-weight: 600;
    line-height: 1.25;
    color: #fff;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .lib-continue-btn {
    pointer-events: auto;
    width: 26px;
    height: 26px;
    flex-shrink: 0;
    border-radius: 7px;
    border: 1px solid rgba(255, 255, 255, 0.22);
    background: color-mix(in srgb, var(--primary-container, #4c1d95) 90%, transparent);
    color: var(--on-primary-container, #fff);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    cursor: pointer;
    padding: 0;
  }
  .lib-continue-btn.yokai {
    width: 21px;
    height: 21px;
    border-radius: 5px;
  }
  .lib-continue-btn.corner {
    position: absolute;
    bottom: 6px;
    inset-inline-end: 6px;
    z-index: 3;
    width: 30px;
    height: 30px;
  }
  .lib-continue-btn.inline {
    width: 28px;
    height: 28px;
  }
  .lib-select-dot {
    width: 20px;
    height: 20px;
    border-radius: 6px;
    border: 1.5px solid rgba(255, 255, 255, 0.8);
    background: rgba(10, 8, 18, 0.72);
    color: var(--on-accent, #140f00);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    cursor: pointer;
    padding: 0;
    opacity: 0;
    transition: opacity 120ms ease, background 120ms ease;
    flex-shrink: 0;
  }
  .lib-select-dot.overlay {
    position: absolute;
    top: 6px;
    inset-inline-start: 6px;
    z-index: 4;
  }
  .lib-select-dot.visible,
  .lib-grid-card:hover .lib-select-dot,
  .lib-grid-card:focus-within .lib-select-dot,
  .lib-list-row:hover .lib-select-dot,
  .lib-list-row:focus-within .lib-select-dot {
    opacity: 1;
  }
  .lib-select-dot.checked {
    opacity: 1;
    background: var(--accent, #fbbf24);
    border-color: var(--accent, #fbbf24);
  }
  .lib-list-row {
    width: 100%;
    height: 100%;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 6px 12px;
    border-radius: 10px;
    background: var(--surface-container);
    border: 1px solid var(--outline-variant);
    cursor: pointer;
    box-sizing: border-box;
    text-align: start;
  }
  .lib-list-row:hover {
    border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.5);
  }
  .lib-list-cover {
    width: 38px;
    height: 50px;
    border-radius: 6px;
    overflow: hidden;
    flex-shrink: 0;
    background: var(--surface-high);
  }
  .lib-list-cover img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .lib-list-fallback {
    font-size: 16px;
  }
  .lib-list-copy {
    flex: 1 1 auto;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .lib-list-title {
    font-size: 13.5px;
    line-height: 1.25;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    overflow-wrap: anywhere;
  }
  .lib-list-sub {
    font-size: 11.5px;
    color: var(--text-dim);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
</style>
