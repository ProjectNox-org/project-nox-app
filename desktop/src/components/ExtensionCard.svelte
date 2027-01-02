<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import type { RepoExtension } from '../lib/types';
  import { langBadge, langDisplayName } from '../lib/lang';
  import Icon from './Icon.svelte';

  const extIconMemCache = new Map<string, string>();
  const extIconFailedUrls = new Set<string>();
  const extIconInFlight = new Map<string, Promise<string>>();

  function fetchIconCached(key: string, cmd: string, args: Record<string, string>): Promise<string> {
    const hit = extIconMemCache.get(key);
    if (hit) return Promise.resolve(hit);
    const pending = extIconInFlight.get(key);
    if (pending) return pending;
    const p = invoke<string>(cmd, args)
      .then((dataUrl) => {
        if (dataUrl) extIconMemCache.set(key, dataUrl);
        return dataUrl || '';
      })
      .catch(() => '')
      .finally(() => {
        extIconInFlight.delete(key);
      });
    extIconInFlight.set(key, p);
    return p;
  }

  interface Props {
    ext: RepoExtension;
    isInstalled: boolean;
    installedIcon?: string;
    hasUpdate?: boolean;
    busy?: boolean;
    itemState?: 'idle' | 'installing' | 'updating' | 'removing' | 'error';
    itemError?: string;
    showRepoBadge?: boolean;
    developer?: string;
    mediaType?: string;
    originBadge?: string;
    installLabel: string;
    updateLabel: string;
    removeLabel: string;
    t?: Record<string, string>;
    onInstall: (ext: RepoExtension) => void;
    onRemove: (pkgName: string) => void;
    onSettings?: (ext: RepoExtension) => void;
    onCancel?: (pkgName: string) => void;
    onRetry?: (ext: RepoExtension) => void;
  }

  let {
    ext,
    isInstalled,
    installedIcon = '',
    hasUpdate = false,
    busy = false,
    itemState = 'idle',
    itemError = '',
    showRepoBadge = true,
    developer = '',
    mediaType = '',
    originBadge = '',
    installLabel,
    updateLabel,
    removeLabel,
    t = {},
    onInstall,
    onRemove,
    onSettings,
    onCancel,
    onRetry,
  }: Props = $props();

  let cardEl: HTMLDivElement | undefined = $state();
  let isNearViewport = $state(false);
  let iconSrc = $state('');
  let failedForUrl = $state('');

  $effect(() => {
    const el = cardEl;
    if (!el || typeof IntersectionObserver === 'undefined') {
      isNearViewport = true;
      return;
    }
    const io = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting)) {
          isNearViewport = true;
          io.disconnect();
        }
      },
      { rootMargin: '260px 0px' },
    );
    io.observe(el);
    return () => io.disconnect();
  });

  $effect(() => {
    const local = installedIcon;
    const url = ext.iconUrl || '';
    if (local) {
      iconSrc = local;
      return;
    }
    if (!isNearViewport) return;
    if (isInstalled && ext.pkgName) {
      const mem = extIconMemCache.get(`pkg:${ext.pkgName}`);
      if (mem) { iconSrc = mem; return; }
      let alive = true;
      fetchIconCached(`pkg:${ext.pkgName}`, 'get_installed_extension_icon', { pkgName: ext.pkgName })
        .then((dataUrl) => {
          if (alive && dataUrl) iconSrc = dataUrl;
          else if (alive && url && !extIconFailedUrls.has(url) && failedForUrl !== url) {
            fetchIconCached(`url:${url}`, 'fetch_extension_icon', { url }).then((du) => {
              if (alive && du) iconSrc = du;
              else if (alive && !du) { extIconFailedUrls.add(url); failedForUrl = url; }
            });
          }
        });
      return () => { alive = false; };
    }
    if (!url || extIconFailedUrls.has(url) || failedForUrl === url) {
      if (!url) iconSrc = '';
      return;
    }
    const mem = extIconMemCache.get(`url:${url}`);
    if (mem) { iconSrc = mem; return; }
    let alive = true;
    fetchIconCached(`url:${url}`, 'fetch_extension_icon', { url }).then((dataUrl) => {
      if (alive && dataUrl) iconSrc = dataUrl;
      else if (alive && !dataUrl) { extIconFailedUrls.add(url); failedForUrl = url; }
    });
    return () => {
      alive = false;
    };
  });

  const monogram = $derived((ext.name || '?').trim().slice(0, 1).toUpperCase());
  const isWorking = $derived(itemState === 'installing' || itemState === 'updating' || itemState === 'removing');
  const mediaLabel = $derived(
    mediaType === 'anime'
      ? (t.anime || 'Anime')
      : mediaType === 'novel'
        ? (t.novel || 'Novel')
        : mediaType === 'manga'
          ? (t.manga || 'Mangá')
          : ''
  );
</script>

<div class="ext-card" class:has-error={itemState === 'error'} bind:this={cardEl}>
  <div class="ext-icon-box">
    {#if iconSrc}
      <img src={iconSrc} alt={ext.name} loading="lazy" onerror={() => { iconSrc = ''; if (ext.iconUrl) { extIconFailedUrls.add(ext.iconUrl); failedForUrl = ext.iconUrl; } }} />
    {:else}
      <span class="ext-monogram">{monogram}</span>
    {/if}
  </div>

  <div class="ext-meta">
    <div class="ext-title-row">
      <span class="ext-name" title={ext.name}>{ext.name}</span>
      {#if ext.isPrivate}
        <span class="mini-badge private" title={t.r22PrivateBadge || 'Privada'}>
          <Icon name="lock" size={11} />
          <span>{t.r22PrivateBadge || 'Privada'}</span>
        </span>
      {/if}
      {#if ext.isNsfw}
        <span class="mini-badge nsfw" dir="ltr">18+</span>
      {/if}
      {#if mediaLabel}
        <span class="mini-badge media-tag">{mediaLabel}</span>
      {/if}
    </div>
    <div class="ext-sub-row">
      <span class="lang-chip" title={langDisplayName(ext.lang)}>{langBadge(ext.lang)}</span>
      {#if originBadge}
        <span class="mini-badge origin-badge">{originBadge}</span>
      {/if}
      <span class="ext-ver" dir="ltr">v{ext.versionName}</span>
      {#if developer}
        <span class="ext-repo" title={developer}>{developer}</span>
      {/if}
      {#if showRepoBadge && ext.repoName}
        <span class="ext-repo" title={ext.repoName}>{ext.repoName}</span>
      {/if}
    </div>
    {#if isWorking}
      <div class="ext-state-line working">
        {itemState === 'updating'
          ? (t.r22UpdatingState || 'Atualizando...')
          : itemState === 'removing'
            ? (t.r22RemovingState || 'Removendo...')
            : (t.r22InstallingState || 'Instalando...')}
      </div>
    {:else if itemState === 'error' && itemError}
      <div class="ext-state-line err" role="alert" title={itemError}>{itemError}</div>
    {/if}
  </div>

  <div class="ext-actions">
    {#if isWorking && onCancel}
      <button class="icon-btn ext-settings-btn" title={t.cancel || 'Cancelar'} aria-label={t.cancel || 'Cancelar'} onclick={() => onCancel?.(ext.pkgName)}>
        <Icon name="close" size={16} />
      </button>
    {:else if itemState === 'error' && onRetry}
      <button class="btn btn-tonal btn-sm ext-cta" onclick={() => onRetry?.(ext)}>
        <Icon name="refresh" size={14} /> <span>{t.r25Retry || 'Tentar novamente'}</span>
      </button>
    {:else}
      {#if isInstalled && onSettings}
        <button class="icon-btn ext-settings-btn" title={t.r22ExtSettingsAria || 'Configurações da extensão'} aria-label={t.r22ExtSettingsAria || 'Configurações da extensão'} onclick={() => onSettings?.(ext)}>
          <Icon name="settings" size={18} />
        </button>
      {/if}
      {#if isInstalled && !hasUpdate}
        <button class="btn btn-tonal btn-sm ext-cta" onclick={() => onRemove(ext.pkgName)} disabled={busy || isWorking}>
          {removeLabel}
        </button>
      {:else if hasUpdate}
        <button class="btn btn-accent btn-sm ext-cta" onclick={() => onInstall(ext)} disabled={busy || isWorking}>
          {updateLabel}
        </button>
      {:else}
        <button class="btn btn-primary btn-sm ext-cta" onclick={() => onInstall(ext)} disabled={busy || isWorking}>
          {installLabel}
        </button>
      {/if}
    {/if}
  </div>
</div>

<style>
  .ext-card {
    display: flex;
    align-items: center;
    gap: 14px;
    padding: 14px 16px;
    min-height: 82px;
    min-width: 0;
    width: 100%;
    border-radius: 16px;
    background: var(--surface-glass);
    border: 1px solid var(--outline-variant);
    contain: layout style paint;
    transition: border-color var(--transition-fast), background-color var(--transition-fast);
  }
  .ext-card:hover {
    border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.48);
    background: var(--surface-high);
  }
  .ext-icon-box {
    width: 52px;
    height: 52px;
    border-radius: 13px;
    overflow: hidden;
    flex-shrink: 0;
    background: linear-gradient(145deg, rgba(var(--primary-rgb, 147, 51, 234), 0.35), rgba(46, 16, 101, 0.7));
    display: flex;
    align-items: center;
    justify-content: center;
  }
  .ext-icon-box img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .ext-monogram {
    font-size: 1.25rem;
    font-weight: 800;
    color: var(--on-primary);
  }
  .ext-meta {
    flex: 1 1 auto;
    min-width: 0;
    display: flex;
    flex-direction: column;
    justify-content: center;
    gap: 6px;
  }
  .ext-title-row {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;
  }
  .ext-name {
    font-size: 0.98rem;
    font-weight: 650;
    line-height: 1.25;
    color: var(--text);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    min-width: 0;
    flex: 0 1 auto;
  }
  .ext-sub-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 5px 7px;
    font-size: 0.82rem;
    line-height: 1.2;
    color: var(--text-dim);
    min-width: 0;
  }
  .lang-chip {
    display: inline-flex;
    align-items: center;
    padding: 2px 7px;
    border-radius: 6px;
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.24);
    color: var(--secondary);
    font-size: 0.72rem;
    font-weight: 700;
    letter-spacing: 0.02em;
    flex-shrink: 0;
    white-space: nowrap;
  }
  .ext-ver {
    font-weight: 550;
    flex-shrink: 0;
    white-space: nowrap;
    font-variant-numeric: tabular-nums;
    unicode-bidi: isolate;
  }
  .ext-repo {
    font-size: 0.74rem;
    color: var(--text-dim);
    opacity: 0.9;
    padding: 1px 6px;
    border-radius: 5px;
    background: rgba(255, 255, 255, 0.06);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    min-width: 0;
    flex: 0 1 auto;
    max-width: 100%;
  }
  .mini-badge {
    display: inline-flex;
    align-items: center;
    gap: 3px;
    padding: 2px 6px;
    border-radius: 6px;
    font-size: 0.68rem;
    font-weight: 800;
    line-height: 1.2;
    white-space: nowrap;
    flex-shrink: 0;
  }
  .mini-badge.nsfw {
    background: var(--error-container);
    color: var(--on-error-container);
    unicode-bidi: isolate;
  }
  .mini-badge.private {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .mini-badge.origin-badge {
    background: rgba(245, 158, 11, 0.18);
    color: var(--secondary, #f59e0b);
  }
  .mini-badge.media-tag {
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.16);
    color: var(--text-dim);
  }
  .ext-card.has-error {
    border-color: rgba(248, 113, 113, 0.55);
  }
  .ext-state-line {
    font-size: 0.74rem;
    line-height: 1.25;
  }
  .ext-state-line.working {
    color: var(--accent);
  }
  .ext-state-line.err {
    color: var(--danger, #fca5a5);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .ext-actions {
    flex-shrink: 0;
    display: flex;
    align-items: center;
    gap: 6px;
    margin-inline-start: 4px;
  }
  .ext-settings-btn {
    width: 34px;
    height: 34px;
    flex-shrink: 0;
  }
  .ext-cta {
    flex-shrink: 0;
    white-space: nowrap;
    min-width: max-content;
  }
</style>
