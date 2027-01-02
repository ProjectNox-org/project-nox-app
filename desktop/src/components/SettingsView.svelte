<script lang="ts">
  import { tick } from 'svelte';
  import { invoke } from '@tauri-apps/api/core';
  import type {
    LayoutStyle,
    LocaleCode,
    NavPosition,
    SettingsCategory,
    StorageStatusDto,
    IndexedDownloadDto,
    ThemeMode,
    TrackerAccountDto,
    UiScaleMode,
  } from '../lib/types';
  import { normalizeSettingsQuery, searchSettingsIndex } from '../lib/settingsSearchIndex';
  import Icon from './Icon.svelte';
  import AboutPanel from './AboutPanel.svelte';
  import SettingsAppearance from './settings/SettingsAppearance.svelte';
  import SettingsPerformance from './settings/SettingsPerformance.svelte';
  import SettingsLibrary from './settings/SettingsLibrary.svelte';
  import SettingsReader from './settings/SettingsReader.svelte';
  import SettingsPlayer from './settings/SettingsPlayer.svelte';
  import SettingsDownloads from './settings/SettingsDownloads.svelte';
  import SettingsTelegram from './settings/SettingsTelegram.svelte';
  import SettingsDebrid from './settings/SettingsDebrid.svelte';
  import SettingsDiscord from './settings/SettingsDiscord.svelte';
  import SettingsTracking from './settings/SettingsTracking.svelte';
  import SettingsSecurity from './settings/SettingsSecurity.svelte';
  import SettingsNetworkAdvanced from './settings/SettingsNetworkAdvanced.svelte';
  import SettingsTranslation from './settings/SettingsTranslation.svelte';
  import SettingsBrowse from './settings/SettingsBrowse.svelte';
  import SettingsData from './settings/SettingsData.svelte';

  let diagExpanded = $state(false);
  let targetSubTab = $state<string | undefined>(undefined);
  let activeHighlightId = $state('');
  let smartCacheDiag = $state<any | null>(null);
  let resetConfirmOpen = $state(false);

  interface Props {
    t: Record<string, string>;
    category: SettingsCategory;
    searchQuery?: string;
    onSearchQueryChange?: (q: string) => void;
    onCategoryChange: (cat: SettingsCategory) => void;
    onRegisterBackHandler?: (fn: (() => boolean) | null) => void;
    onSettingsReset?: () => void;
    // Appearance
    theme: ThemeMode;
    onThemeChange: (v: ThemeMode) => void;
    navPosition: NavPosition;
    onNavPositionChange: (v: NavPosition) => void;
    navAutoHide: boolean;
    onNavAutoHideChange: (v: boolean) => void;
    uiScaleMode: UiScaleMode;
    effectiveUiScale: number;
    onUiScaleChange: (v: UiScaleMode) => void;
    layout: LayoutStyle;
    onLayoutChange: (v: LayoutStyle) => void;
    locale: LocaleCode;
    onLocaleChange: (v: LocaleCode) => void;
    moveHistoryToMore: boolean;
    onMoveHistoryChange: (v: boolean) => void;
    hideFeedTab: boolean;
    onHideFeedChange: (v: boolean) => void;
    showSavedSearches: boolean;
    onShowSavedSearchesChange: (v: boolean) => void;
    feedTimeoutSeconds?: number;
    onFeedTimeoutChange?: (v: number) => void;
    hideMangas: boolean;
    onHideMangasChange: (v: boolean) => void;
    hideAnimes: boolean;
    onHideAnimesChange: (v: boolean) => void;
    hideNovels: boolean;
    onHideNovelsChange: (v: boolean) => void;
    hideStreaming: boolean;
    onHideStreamingChange: (v: boolean) => void;
    // Library / Browse / Extensions
    skipDuplicates: boolean;
    onSkipDuplicatesChange: (v: boolean) => void;
    showNsfw: boolean;
    onShowNsfwChange: (v: boolean) => void;
    autoCheckExtUpdates: boolean;
    onAutoCheckExtUpdatesChange: (v: boolean) => void;
    onCheckExtUpdatesNow: () => void;
    discordShieldNsfw: boolean;
    onDiscordShieldChange: (v: boolean) => void;
    // Player / P2P
    playerOpenUrl: string;
    playerOpenTitle: string;
    // Storage
    storageStatus: StorageStatusDto | null;
    indexedDownloads: IndexedDownloadDto[];
    onRefreshStorage: () => void;
    onOpenOffline: (item: IndexedDownloadDto) => void;
    // Telegram
    telegramInfo: any | null;
    onRefreshTelegram: () => void;
    // Translation / OCR
    aiProviders: any[];
    onLoadAiProviders: () => void;
    // Diagnostics & About
    bridgeInfo: any | null;
    keiyoushiInfo: any | null;
    appInfo: any;
    onOpenSync: () => void;
    onOpenSupport: () => void;
    onOpenProfile?: () => void;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
  }

  let {
    t,
    category,
    searchQuery = '',
    onSearchQueryChange,
    onCategoryChange,
    onRegisterBackHandler,
    onSettingsReset,
    theme,
    onThemeChange,
    navPosition,
    onNavPositionChange,
    navAutoHide,
    onNavAutoHideChange,
    uiScaleMode,
    effectiveUiScale,
    onUiScaleChange,
    layout,
    onLayoutChange,
    locale,
    onLocaleChange,
    moveHistoryToMore,
    onMoveHistoryChange,
    hideFeedTab,
    onHideFeedChange,
    showSavedSearches,
    onShowSavedSearchesChange,
    feedTimeoutSeconds = 45,
    onFeedTimeoutChange = () => {},
    hideMangas,
    onHideMangasChange,
    hideAnimes,
    onHideAnimesChange,
    hideNovels,
    onHideNovelsChange,
    hideStreaming,
    onHideStreamingChange,
    skipDuplicates,
    onSkipDuplicatesChange,
    showNsfw,
    onShowNsfwChange,
    autoCheckExtUpdates,
    onAutoCheckExtUpdatesChange,
    onCheckExtUpdatesNow,
    discordShieldNsfw,
    onDiscordShieldChange,
    playerOpenUrl,
    playerOpenTitle,
    storageStatus,
    indexedDownloads,
    onRefreshStorage,
    onOpenOffline,
    telegramInfo,
    onRefreshTelegram,
    aiProviders,
    onLoadAiProviders,
    bridgeInfo,
    keiyoushiInfo,
    appInfo,
    onOpenSync,
    onOpenSupport,
    onOpenProfile,
    onNotify,
  }: Props = $props();

  let localSearchQuery = $state('');
  const effectiveSearch = $derived(onSearchQueryChange ? searchQuery : localSearchQuery);
  function setSearch(v: string) {
    if (onSearchQueryChange) onSearchQueryChange(v);
    else localSearchQuery = v;
  }

  // App Updates
  let updateChannel = $state<'stable' | 'preview'>('stable');
  let officialUpdate = $state<any | null>(null);
  let updateResult = $state<any | null>(null);
  let updateApplied = $state<any | null>(null);
  let updateBusy = $state(false);
  let updateManifestUrl = $state('');
  let updatePubkeyB64 = $state('');
  let skippedVersion = $state('');

  // Developer tools (.cs3 inspection)
  let cs3InspectPath = $state('');
  let cs3InspectResult = $state<any | null>(null);
  let cs3InspectBusy = $state(false);

  // Trackers
  const TRACKER_SERVICES = [
    { id: 'mal', name: 'MyAnimeList', desc: 'Mangá e Anime' },
    { id: 'anilist', name: 'AniList', desc: 'Mangá, Anime e Light Novel' },
    { id: 'kitsu', name: 'Kitsu', desc: 'Mangá e Anime' },
    { id: 'mangaupdates', name: 'MangaUpdates', desc: 'Mangá' },
    { id: 'shikimori', name: 'Shikimori', desc: 'Mangá e Anime' },
    { id: 'bangumi', name: 'Bangumi', desc: 'Mangá e Anime' },
    { id: 'ranobedb', name: 'RanobeDB', desc: 'Somente Light Novels' },
  ];
  let trackerAccounts = $state<TrackerAccountDto[]>([]);

  let childBackHandler: (() => boolean) | null = null;
  function registerChildBack(fn: (() => boolean) | null) {
    childBackHandler = fn;
  }

  $effect(() => {
    const handler = () => {
      if (resetConfirmOpen) { resetConfirmOpen = false; return true; }
      if (childBackHandler?.()) return true;
      return false;
    };
    onRegisterBackHandler?.(handler);
    return () => onRegisterBackHandler?.(null);
  });

  async function loadTrackers() {
    try {
      trackerAccounts = await invoke<TrackerAccountDto[]>('list_tracker_accounts').then((v) => Array.isArray(v) ? v : []);
    } catch {}
  }

  let lastLoadedCat = '';
  $effect(() => {
    const cat = category;
    if (cat === lastLoadedCat) return;
    lastLoadedCat = cat;
    if (cat === 'tracking') loadTrackers();
    if (cat === 'telegram') onRefreshTelegram();
    if (cat === 'translation') onLoadAiProviders();
    if (cat === 'advanced') {
      invoke<string | null>('get_app_setting', { key: 'update.skippedVersion' })
        .then((raw) => {
          if (raw) {
            try { skippedVersion = String(JSON.parse(raw) || ''); } catch { skippedVersion = raw; }
          }
        })
        .catch(() => {});
      invoke<any>('get_library_stats')
        .then((v) => { smartCacheDiag = v?.cache?.metrics?.byCategory ?? null; })
        .catch(() => {});
    }
  });

  // Exact Android SettingsMainScreen.kt 4 groups & 18 categories
  const GROUP_ORDER: Array<{ id: 'personalization' | 'content' | 'services' | 'system'; label: string }> = $derived([
    { id: 'personalization', label: t.setGrpPersonalization || 'Personalização' },
    { id: 'content', label: t.setGrpContent || 'Conteúdo' },
    { id: 'services', label: t.setGrpServices || 'Serviços' },
    { id: 'system', label: t.setGrpSystem || 'Sistema' },
  ]);
  const CATEGORIES: Array<{ id: SettingsCategory | 'profile' | 'sync'; group: 'personalization' | 'content' | 'services' | 'system'; icon: string; title: string; subtitle: string }> = $derived([
    { id: 'appearance', group: 'personalization', icon: 'palette', title: t.setCatAppearance || 'Aparência', subtitle: t.setCatAppearanceSub || 'Tema AMOLED, Liquid Glass, efeitos, layout e escala' },
    { id: 'performance', group: 'personalization', icon: 'speed', title: t.setCatPerformance || 'Desempenho', subtitle: t.setCatPerformanceSub || 'Perfis, animações, cache e diagnóstico' },
    { id: 'profile', group: 'personalization', icon: 'user', title: t.setCatProfile || 'Perfil', subtitle: t.setCatProfileSub || 'Personalize seu perfil, nível e conquistas' },
    { id: 'library', group: 'content', icon: 'books', title: t.setCatLibrary || 'Biblioteca', subtitle: t.setCatLibrarySub || 'Duplicatas, categorias e atualização' },
    { id: 'reader', group: 'content', icon: 'manga', title: t.setCatReader || 'Leitor', subtitle: t.setCatReaderSub || 'Modos de leitura, direção e ajuste de página' },
    { id: 'player', group: 'content', icon: 'play', title: t.setCatPlayer || 'Player', subtitle: t.setCatPlayerSub || 'Vídeo, legendas, áudio, gestos e atalhos' },
    { id: 'downloads', group: 'content', icon: 'download', title: t.setCatDownloads || 'Downloads', subtitle: t.setCatDownloadsSub || 'Formato CBZ, filas e organização de arquivos' },
    { id: 'browse', group: 'content', icon: 'browse', title: t.setCatBrowse || 'Navegar', subtitle: t.setCatBrowseSub || 'Fontes, extensões, filtro +18 e atualizações automáticas' },
    { id: 'telegram', group: 'services', icon: 'cloud', title: t.setCatTelegram || 'Telegram', subtitle: t.setCatTelegramSub || 'Backup em nuvem e fontes Telegram' },
    { id: 'translation', group: 'services', icon: 'translate', title: t.setCatTranslation || 'Traduções e OCR', subtitle: t.setCatTranslationSub || 'OCR local, provedores IA, glossário e idiomas' },
    { id: 'tracking', group: 'services', icon: 'sync', title: t.setCatTracking || 'Rastreamento', subtitle: t.setCatTrackingSub || 'AniList, MyAnimeList, Kitsu e outros serviços' },
    { id: 'discord', group: 'services', icon: 'shield', title: t.setCatDiscord || 'Discord', subtitle: t.setCatDiscordSub || 'Rich Presence e escudo de privacidade +18' },
    { id: 'debrid', group: 'services', icon: 'layers', title: t.setCatDebrid || 'Serviços Debrid', subtitle: t.setCatDebridSub || 'TorBox, Real-Debrid, AllDebrid, Premiumize e Debrid-Link' },
    { id: 'data', group: 'system', icon: 'storage', title: t.setCatData || 'Dados e armazenamento', subtitle: t.setCatDataSub || 'Pastas, cache, migração e backups' },
    { id: 'sync', group: 'system', icon: 'sync', title: t.setCatSync || 'Sincronização', subtitle: t.setCatSyncSub || 'Sincronize biblioteca, histórico e progresso na rede local' },
    { id: 'security', group: 'system', icon: 'lock', title: t.setCatSecurity || 'Segurança e privacidade', subtitle: t.setCatSecuritySub || 'Cofre local, modo anônimo e isolamento' },
    { id: 'advanced', group: 'system', icon: 'settings', title: t.setCatAdvanced || 'Avançado', subtitle: t.setCatAdvancedSub || 'Atualizações, atalhos, rede e restaurar padrões' },
    { id: 'about', group: 'system', icon: 'info', title: t.setCatAbout || 'Sobre', subtitle: `Project Nox Desktop v${appInfo?.version ?? '0.4.1'}-Preview` },
  ]);

  const normalizedQuery = $derived(normalizeSettingsQuery(effectiveSearch));
  const filteredCategories = $derived(
    normalizedQuery
      ? CATEGORIES.filter(
          (c) =>
            normalizeSettingsQuery(c.title).includes(normalizedQuery) ||
            normalizeSettingsQuery(c.subtitle).includes(normalizedQuery),
        )
      : CATEGORIES,
  );
  const deepSearchResults = $derived(
    normalizedQuery
      ? searchSettingsIndex(effectiveSearch, appInfo?.platform || 'linux', t)
      : [],
  );

  const groupedCategories = $derived(
    GROUP_ORDER.map((g) => ({
      ...g,
      items: filteredCategories.filter((c) => c.group === g.id),
    })).filter((g) => g.items.length > 0),
  );

  const activeCategoryMeta = $derived(CATEGORIES.find((c) => c.id === category));

  async function jumpToSearchResult(res: (typeof deepSearchResults)[number]) {
    if (res.category === 'profile') {
      onOpenProfile?.();
      return;
    }
    if (res.category === 'sync') {
      onOpenSync();
      return;
    }
    targetSubTab = res.subTab;
    if (res.expandAdvanced) diagExpanded = true;
    activeHighlightId = res.id;
    onCategoryChange(res.category);
    await tick();
    await new Promise((r) => setTimeout(r, 120));
    const el = document.querySelector<HTMLElement>(`[data-setting-id="${res.id}"]`);
    if (el) {
      el.scrollIntoView({ behavior: 'auto', block: 'center' });
      const scroller = el.closest<HTMLElement>('.content-scroll');
      if (scroller) {
        const sRect = scroller.getBoundingClientRect();
        const grp = el.closest<HTMLElement>('.settings-group, .more-group-card, .pref-card');
        const head = (grp?.previousElementSibling?.matches('.group-label, .settings-group-title, .section-head, .more-group-title')
          ? (grp.previousElementSibling as HTMLElement)
          : el.parentElement?.querySelector<HTMLElement>('.group-label, .settings-group-title, .section-head, .more-group-title'));
        if (head) {
          const hRect = head.getBoundingClientRect();
          if (hRect.top < sRect.top + 8 && hRect.bottom > sRect.top - 48) {
            scroller.scrollTop -= Math.ceil(sRect.top + 12 - hRect.top);
          }
        }
      }
      el.classList.remove('nox-setting-highlight');
      void el.offsetWidth;
      el.classList.add('nox-setting-highlight');
      setTimeout(() => {
        el.classList.remove('nox-setting-highlight');
        if (activeHighlightId === res.id) activeHighlightId = '';
      }, 2600);
    }
  }

  async function confirmResetAllSettings() {
    resetConfirmOpen = false;
    try {
      await invoke('reset_app_settings_to_defaults');
      onSettingsReset?.();
      onNotify('Configurações restauradas para os padrões (dados preservados).', 'ok');
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro restaurando configurações padrão.', 'err');
    }
  }
</script>

<div class="settings-shell">
  {#if category === 'main'}
    <div class="settings-search-row">
      <div class="search-box" style="width:100%;max-width:640px">
        <Icon name="search" size={18} />
        <input
          type="text"
          data-testid="settings-search-input"
          placeholder={t.setSearchPlaceholder || 'Pesquisar nas configurações...'}
          value={effectiveSearch}
          oninput={(e) => setSearch((e.currentTarget as HTMLInputElement).value)}
        />
        {#if effectiveSearch}
          <button type="button" class="icon-btn" aria-label={t.close || 'Limpar busca'} style="width:28px;height:28px" onclick={() => setSearch('')}>
            <Icon name="close" size={14} />
          </button>
        {/if}
      </div>
    </div>

    {#if normalizedQuery}
      {#if deepSearchResults.length === 0 && groupedCategories.length === 0}
        <div class="more-group-card settings-list-card" style="padding:28px;text-align:center;color:var(--text-dim)" data-testid="settings-search-empty">
          {t.setNoResults || 'Nenhuma configuração encontrada.'}
        </div>
      {:else}
        {#if groupedCategories.length > 0}
          <div class="settings-group-heading" role="heading" aria-level="3">Categorias</div>
          <div class="more-group-card settings-list-card settings-grouped-card">
            {#each groupedCategories.flatMap((g) => g.items) as item (item.id)}
              <button type="button" class="pref-row" onclick={() => {
                if (item.id === 'profile') onOpenProfile?.();
                else if (item.id === 'sync') onOpenSync();
                else { targetSubTab = undefined; onCategoryChange(item.id); }
              }}>
                <span class="pref-icon pref-icon-medallion" data-group={item.group}><Icon name={item.icon as any} size={19} /></span>
                <span class="pref-copy">
                  <span class="pref-title">{item.title}</span>
                  <span class="pref-sub">{item.subtitle}</span>
                </span>
                <Icon name="forward" size={18} />
              </button>
            {/each}
          </div>
        {/if}

        {#if deepSearchResults.length > 0}
          <div class="settings-group-heading" role="heading" aria-level="3">Preferências encontradas ({deepSearchResults.length})</div>
          <div class="more-group-card settings-list-card settings-grouped-card" data-testid="settings-search-results">
            {#each deepSearchResults as res (`${res.category}:${res.id}`)}
              <button type="button" class="pref-row" onclick={() => jumpToSearchResult(res)}>
                <span class="pref-icon"><Icon name="search" size={18} /></span>
                <span class="pref-copy">
                  <span class="pref-title">{res.resolvedTitle}</span>
                  <span class="pref-sub">{res.groupLabel} · {res.resolvedSubtitle}</span>
                </span>
                <Icon name="forward" size={18} />
              </button>
            {/each}
          </div>
        {/if}
      {/if}
    {:else}
      <div class="settings-groups-grid" data-testid="settings-vertical-list">
        {#each groupedCategories as grp (grp.id)}
          <div class="settings-group-col">
            <div class="settings-group-heading" role="heading" aria-level="3">{grp.label}</div>
            <div class="more-group-card settings-list-card settings-grouped-card">
              {#each grp.items as item (item.id)}
                <button type="button" class="pref-row" onclick={() => {
                  if (item.id === 'profile') onOpenProfile?.();
                  else if (item.id === 'sync') onOpenSync();
                  else { targetSubTab = undefined; onCategoryChange(item.id); }
                }}>
                  <span class="pref-icon pref-icon-medallion" data-group={grp.id}><Icon name={item.icon as any} size={19} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{item.title}</span>
                    <span class="pref-sub">{item.subtitle}</span>
                  </span>
                  <Icon name="forward" size={18} />
                </button>
              {/each}
            </div>
          </div>
        {/each}
      </div>
    {/if}
  {:else}
    <div class="settings-sub-header">
      <span class="settings-breadcrumb">{t.settings || 'Configurações'} ›</span>
      <h2>{activeCategoryMeta?.title ?? (t.settings || 'Configurações')}</h2>
    </div>

    {#if category === 'appearance'}
      <SettingsAppearance
        {t}
        {theme} {onThemeChange}
        {layout} {onLayoutChange}
        {navPosition} {onNavPositionChange}
        {navAutoHide} {onNavAutoHideChange}
        {uiScaleMode} {effectiveUiScale} {onUiScaleChange}
        {locale} {onLocaleChange}
        {moveHistoryToMore} {onMoveHistoryChange}
        {hideFeedTab} {onHideFeedChange}
        {showSavedSearches} {onShowSavedSearchesChange}
        {feedTimeoutSeconds} {onFeedTimeoutChange}
        {hideMangas} {onHideMangasChange}
        {hideAnimes} {onHideAnimesChange}
        {hideNovels} {onHideNovelsChange}
        {hideStreaming} {onHideStreamingChange}
        onOpenPerformance={() => onCategoryChange('performance')}
        {onNotify}
      />

    {:else if category === 'performance'}
      <SettingsPerformance {uiScaleMode} {effectiveUiScale} {onUiScaleChange} {onNotify} />

    {:else if category === 'library'}
      <SettingsLibrary {skipDuplicates} {onSkipDuplicatesChange} {onNotify} />

    {:else if category === 'reader'}
      <SettingsReader {onNotify} />

    {:else if category === 'player'}
      <SettingsPlayer
        {playerOpenUrl}
        {playerOpenTitle}
        initialSubTab={targetSubTab as any}
        {onNotify}
      />

    {:else if category === 'downloads'}
      <SettingsDownloads {storageStatus} onOpenDataSettings={() => onCategoryChange('data')} {onNotify} />

    {:else if category === 'telegram'}
      <SettingsTelegram
        {telegramInfo}
        initialPage={targetSubTab as any}
        {onRefreshTelegram}
        onRegisterBackHandler={registerChildBack}
        {onNotify}
      />

    {:else if category === 'translation'}
      <SettingsTranslation {t} {aiProviders} {onNotify} />

    {:else if category === 'tracking'}
      <SettingsTracking
        {trackerAccounts}
        trackerServices={TRACKER_SERVICES}
        onReloadTrackers={loadTrackers}
        {onNotify}
      />

    {:else if category === 'discord'}
      <SettingsDiscord {t} {discordShieldNsfw} {onDiscordShieldChange} {onNotify} />

    {:else if category === 'debrid'}
      <SettingsDebrid {onNotify} />

    {:else if category === 'browse'}
      <SettingsBrowse
        {t}
        {showNsfw}
        {onShowNsfwChange}
        {autoCheckExtUpdates}
        {onAutoCheckExtUpdatesChange}
        {onCheckExtUpdatesNow}
        {onNotify}
      />

    {:else if category === 'data'}
      <SettingsData
        {t}
        {storageStatus}
        {indexedDownloads}
        {onRefreshStorage}
        {onOpenOffline}
        {onNotify}
      />

    {:else if category === 'security'}
      <SettingsSecurity {bridgeInfo} {onNotify} />

    {:else if category === 'advanced'}
      <div class="surface-card settings-section-card">
        <div data-setting-id="advanced.updates">
          <strong>Atualizações do aplicativo</strong>
          <div class="setting-sub" style="margin-top:2px">Versão instalada: Project Nox v{appInfo?.version ?? '0.4.1'}</div>
          <div style="display:flex;gap:10px;align-items:center;margin-top:10px;flex-wrap:wrap">
            <button type="button" class="chip" class:active={updateChannel === 'stable'} onclick={() => (updateChannel = 'stable')}>Estável</button>
            <button type="button" class="chip" class:active={updateChannel === 'preview'} onclick={() => (updateChannel = 'preview')}>Prévia</button>
            <button type="button" class="btn btn-primary btn-sm" disabled={updateBusy} onclick={async () => {
              updateBusy = true;
              try {
                officialUpdate = await invoke('check_official_updates', { channel: updateChannel });
                if (officialUpdate?.status) onNotify(officialUpdate.status, 'ok');
              } catch (e) {
                onNotify(typeof e === 'string' ? e : 'Erro verificando atualização.', 'err');
              } finally { updateBusy = false; }
            }}>{updateBusy ? 'Verificando...' : t.checkUpdates}</button>
          </div>
          {#if officialUpdate}
            <div class="surface-card" style="padding:12px;margin-top:10px;display:flex;flex-direction:column;gap:8px;border-color:{officialUpdate.updateAvailable ? 'var(--accent)' : 'var(--outline-variant)'}">
              <strong>{officialUpdate.status}</strong>
              {#if officialUpdate.notes}
                <p class="setting-sub" style="margin:0;white-space:pre-line;max-height:180px;overflow:auto">{officialUpdate.notes}</p>
              {/if}
              {#if officialUpdate.releaseUrl || officialUpdate.updateAvailable}
                <div style="display:flex;gap:8px;flex-wrap:wrap">
                  {#if officialUpdate.releaseUrl}
                    <button type="button" class="btn btn-accent btn-sm" onclick={() => invoke('open_external_url', { url: officialUpdate.releaseUrl }).catch(() => {})}>
                      {officialUpdate.updateAvailable ? 'Baixar na página oficial' : 'Ver versões publicadas'}
                    </button>
                  {/if}
                  {#if officialUpdate.updateAvailable && officialUpdate.latestVersion}
                    <button type="button" class="btn btn-ghost btn-sm" onclick={async () => {
                      const v = String(officialUpdate.latestVersion);
                      skippedVersion = v;
                      await invoke('set_app_setting', { key: 'update.skippedVersion', valueJson: JSON.stringify(v) }).catch(() => {});
                      onNotify(`Versão ${v} ignorada.`, 'ok');
                    }}>Ignorar esta versão</button>
                  {/if}
                </div>
              {/if}
            </div>
          {/if}
          {#if skippedVersion}
            <div style="display:flex;gap:8px;align-items:center;margin-top:8px;flex-wrap:wrap">
              <span class="setting-sub">Versão ignorada: {skippedVersion}</span>
              <button type="button" class="btn btn-ghost btn-sm" onclick={async () => {
                skippedVersion = '';
                await invoke('set_app_setting', { key: 'update.skippedVersion', valueJson: JSON.stringify('') }).catch(() => {});
                onNotify('Versão ignorada redefinida.', 'ok');
              }}>Redefinir</button>
            </div>
          {/if}
        </div>
        <div class="pref-divider"></div>
        <div data-setting-id="advanced.shortcuts">
          <strong>Atalhos de teclado e mouse</strong>
          <div class="setting-sub" style="margin-top:4px;line-height:1.6">
            ESC / Botão lateral Voltar / Alt+←: voltar contextual • Botão lateral Avançar / Alt+→: avançar<br />
            Ctrl+F: pesquisar • Ctrl+R / F5: atualizar • Ctrl++ / Ctrl+- / Ctrl+0: escala • F11: tela cheia
          </div>
        </div>
        <div class="pref-divider"></div>
        <div data-setting-id="advanced.resetDefaults" style="display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap">
          <div>
            <strong>Restaurar configurações padrão</strong>
            <div class="setting-sub" style="margin-top:2px">Redefine todas as preferências visuais e do app sem apagar biblioteca, histórico, downloads ou contas.</div>
          </div>
          <button type="button" class="btn btn-tonal btn-sm" data-testid="btn-reset-all-settings" onclick={() => (resetConfirmOpen = true)}>Restaurar padrões</button>
        </div>
        <div class="pref-divider"></div>
        <button
          type="button"
          class="pref-row"
          data-setting-id="advanced.diagnostics"
          aria-expanded={diagExpanded}
          onclick={() => (diagExpanded = !diagExpanded)}
          style="padding-left:4px;padding-right:4px"
        >
          <span class="pref-icon"><Icon name="info" size={20} /></span>
          <span class="pref-copy">
            <span class="pref-title">Diagnóstico avançado</span>
            <span class="pref-sub">Sandbox, Keiyoushi Runtime, cache interno, DNS/rede e atualização por manifesto</span>
          </span>
          <Icon name={diagExpanded ? 'arrowUp' : 'arrowDown'} size={20} />
        </button>
        {#if diagExpanded}
          <div style="display:flex;flex-direction:column;gap:12px;margin-top:8px">
            <div class="setting-sub">
              Isolamento de extensões: {bridgeInfo?.sandboxAvailable ? 'Ativo' : 'Indisponível'} •
              Processos ativos: {bridgeInfo?.activeWorkers?.length ?? 0} •
              Keiyoushi Runtime: {keiyoushiInfo?.versionName ?? '1.0.0-embedded-nox'} ({keiyoushiInfo?.module ?? 'webviewpatch'})
            </div>
            <div style="display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin-top:6px">
              <button type="button" class="btn btn-tonal btn-sm" onclick={async () => {
                try {
                  const diag = await invoke<any>('export_sanitized_diagnostics');
                  const text = JSON.stringify(diag, null, 2);
                  try { await navigator.clipboard.writeText(text); } catch {}
                  onNotify('Diagnóstico sanitizado copiado (zero tokens/credenciais).', 'ok');
                } catch (e) {
                  onNotify(typeof e === 'string' ? e : 'Erro gerando diagnóstico.', 'err');
                }
              }}>Exportar diagnóstico sanitizado</button>
            </div>
            {#if smartCacheDiag}
              <div style="display:flex;flex-direction:column;gap:6px;padding-top:6px;border-top:1px solid var(--outline-variant)">
                <strong style="font-size:0.86rem">Telemetria do cache inteligente (16 categorias)</strong>
                <div style="display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:6px">
                  {#each Object.entries(smartCacheDiag) as [catName, cs]}
                    <div style="padding:6px 9px;border-radius:8px;background:rgba(255,255,255,0.03);border:1px solid var(--outline-variant);font-size:11.5px">
                      <strong style="display:block">{catName}</strong>
                      <span style="color:var(--text-dim)">H:{(cs as any).hits} · M:{(cs as any).misses} · {(((cs as any).bytes || 0) / 1024).toFixed(1)} KB</span>
                    </div>
                  {/each}
                </div>
              </div>
            {/if}
            <div data-setting-id="advanced.network">
              <SettingsNetworkAdvanced {onNotify} />
            </div>
            <div style="display:flex;flex-direction:column;gap:8px;padding-top:4px;border-top:1px solid var(--outline-variant)">
              <strong style="font-size:0.86rem">Ferramentas de desenvolvedor — Inspecionar plugin local CloudStream (.cs3)</strong>
              <div style="display:flex;gap:8px;flex-wrap:wrap">
                <input class="nox-input" style="flex:1;min-width:220px" placeholder="/caminho/para/plugin.cs3" bind:value={cs3InspectPath} />
                <button type="button" class="btn btn-tonal btn-sm" disabled={cs3InspectBusy || !cs3InspectPath.trim()} onclick={async () => {
                  cs3InspectBusy = true;
                  cs3InspectResult = null;
                  try {
                    cs3InspectResult = await invoke<any>('inspect_cs3_file', { path: cs3InspectPath.trim() });
                    onNotify('Arquivo .cs3 validado localmente.', 'ok');
                  } catch (e) {
                    onNotify(typeof e === 'string' ? e : 'Plugin .cs3 inválido ou bloqueado.', 'err');
                  } finally { cs3InspectBusy = false; }
                }}>{cs3InspectBusy ? 'Validando...' : 'Validar .cs3'}</button>
              </div>
              {#if cs3InspectResult}
                <div class="setting-sub">
                  Classe: <code>{cs3InspectResult.plugin_class_name || cs3InspectResult.pluginClassName || '—'}</code> •
                  Versão: {cs3InspectResult.version ?? '—'} •
                  Libs nativas (.so): {(cs3InspectResult.has_native_libs || cs3InspectResult.hasNativeLibs) ? 'Sim (BLOQUEADO)' : 'Não'}
                </div>
              {/if}
            </div>
            <div style="display:flex;flex-direction:column;gap:8px">
              <strong style="font-size:0.86rem">Atualização via manifesto assinado (avançado)</strong>
              <div style="display:flex;gap:8px;flex-wrap:wrap">
                <input class="nox-input" style="flex:1;min-width:220px" placeholder="URL do manifesto (latest.json)" bind:value={updateManifestUrl} />
                <button type="button" class="btn btn-tonal btn-sm" onclick={async () => {
                  try {
                    updateResult = await invoke('check_for_updates', { manifestUrl: updateManifestUrl.trim(), allowPrerelease: updateChannel === 'preview' });
                  } catch (e) { onNotify(typeof e === 'string' ? e : 'Erro verificando manifesto.', 'err'); }
                }}>Validar</button>
              </div>
              {#if updateResult}
                <div class="setting-sub">{updateResult.status}</div>
                {#if updateResult.updateAvailable}
                  <input class="nox-input" placeholder="Chave pública Ed25519 (base64)" bind:value={updatePubkeyB64} />
                  <div style="display:flex;gap:8px;flex-wrap:wrap">
                    <button type="button" class="btn btn-accent btn-sm" disabled={updateBusy || !updatePubkeyB64.trim()} onclick={async () => {
                      updateBusy = true;
                      try {
                        updateApplied = await invoke('download_and_apply_update', {
                          manifestUrl: updateManifestUrl.trim(),
                          pubkeyB64: updatePubkeyB64.trim(),
                          allowPrerelease: updateChannel === 'preview',
                          targetOverride: null,
                        });
                        onNotify(`Atualização aplicada (${updateApplied.newVersion}). Reinicie para usar!`);
                      } catch (e) { onNotify(typeof e === 'string' ? e : 'Falha aplicando atualização.', 'err'); }
                      finally { updateBusy = false; }
                    }}>Aplicar atualização verificada</button>
                    {#if updateBusy}
                      <button type="button" class="btn btn-danger btn-sm" onclick={() => invoke('cancel_update_download').catch(() => {})}>Cancelar</button>
                    {/if}
                  </div>
                {/if}
              {/if}
              {#if updateApplied}
                <div style="display:flex;justify-content:space-between;align-items:center;gap:10px">
                  <strong>Instalada: v{updateApplied.newVersion}</strong>
                  <button type="button" class="btn btn-primary btn-sm" onclick={() => invoke('relaunch_after_update').catch(() => {})}>Reiniciar agora</button>
                </div>
              {/if}
            </div>
          </div>
        {/if}
      </div>

    {:else if category === 'about'}
      <div data-setting-id="about.info">
        <AboutPanel
          {t}
          {appInfo}
          supportLabel={t.support}
          onOpenSupport={onOpenSupport}
          onCheckUpdates={async () => {
            const res = await invoke<any>('check_official_updates', { channel: updateChannel });
            officialUpdate = res;
            onNotify(res?.status || 'Verificação concluída.', 'ok');
          }}
          onNotify={onNotify}
        />
      </div>
    {/if}
  {/if}
</div>

{#if resetConfirmOpen}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) resetConfirmOpen = false; }}>
    <div class="modal-card" style="max-width:440px;gap:12px">
      <div class="modal-head">
        <h3 style="margin:0">Restaurar configurações padrão?</h3>
        <button type="button" class="icon-btn" onclick={() => (resetConfirmOpen = false)}><Icon name="close" size={18} /></button>
      </div>
      <p style="margin:0;color:var(--text-muted);font-size:0.9rem;line-height:1.5">
        Todas as preferências de aparência, navegação, leitor, player e downloads voltarão ao padrão. Sua biblioteca, histórico, downloads, contas e cofre de segredos permanecerão intactos.
      </p>
      <div style="display:flex;justify-content:flex-end;gap:8px">
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => (resetConfirmOpen = false)}>Cancelar</button>
        <button type="button" class="btn btn-primary btn-sm" data-testid="btn-confirm-reset-all" onclick={confirmResetAllSettings}>Confirmar restauração</button>
      </div>
    </div>
  </div>
{/if}

<style>
  .settings-shell {
    width: 100%;
    max-width: min(var(--page-reading-max-w, 860px), 840px);
    margin: 0 auto;
    align-self: center;
    padding-inline: 0;
    box-sizing: border-box;
    display: flex;
    flex-direction: column;
    gap: 14px;
    padding-bottom: 36px;
  }
  .settings-groups-grid {
    display: flex;
    flex-direction: column;
    gap: 14px;
    width: 100%;
  }
  .settings-group-col {
    display: flex;
    flex-direction: column;
    gap: 6px;
    min-width: 0;
    width: 100%;
  }
  .settings-search-row {
    display: flex;
    justify-content: center;
    width: 100%;
    margin-bottom: 4px;
  }
  .settings-sub-header {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 0 2px 2px;
  }
  .settings-sub-header h2 {
    margin: 0;
    font-size: 1.15rem;
    font-weight: 800;
    color: var(--text);
  }
  .settings-breadcrumb {
    font-size: 0.86rem;
    color: var(--text-dim);
    font-weight: 600;
  }
  .settings-group-heading {
    font-size: 0.78rem;
    font-weight: 800;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: var(--accent);
    padding: 6px 6px 2px;
  }
  .settings-list-card {
    width: 100%;
    box-sizing: border-box;
    border-radius: 20px;
    overflow: hidden;
  }
  .settings-grouped-card {
    display: flex;
    flex-direction: column;
    gap: 0;
    padding: 4px 0;
  }
  .settings-grouped-card > :global(.pref-row) {
    border-radius: 0;
    padding: 12px 16px;
  }
  .settings-grouped-card > :global(.pref-row + .pref-row) {
    border-top: 1px solid color-mix(in srgb, var(--outline-variant) 42%, transparent);
  }
  .pref-icon-medallion {
    width: 36px;
    height: 36px;
    border-radius: 12px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.16);
    color: var(--primary);
  }
  .pref-icon-medallion[data-group="content"] {
    background: rgba(56, 189, 248, 0.16);
    color: #38bdf8;
  }
  .pref-icon-medallion[data-group="services"] {
    background: rgba(var(--accent-rgb, 251, 191, 36), 0.16);
    color: var(--accent);
  }
  .pref-icon-medallion[data-group="system"] {
    background: rgba(148, 163, 184, 0.16);
    color: #cbd5e1;
  }
  :global(.app.theme-light) .pref-icon-medallion[data-group="content"] {
    color: #0369a1;
  }
  :global(.app.theme-light) .pref-icon-medallion[data-group="system"] {
    color: #334155;
  }
  :global(.settings-section-card) {
    width: 100%;
    box-sizing: border-box;
    padding: 16px 18px;
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  :global(.setting-sub) {
    font-size: 0.82rem;
    color: var(--text-dim);
    line-height: 1.45;
  }
</style>
