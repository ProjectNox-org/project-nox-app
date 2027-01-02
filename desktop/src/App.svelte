<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { listen } from '@tauri-apps/api/event';
  import { getCurrentWebview } from '@tauri-apps/api/webview';
  import { SvelteMap } from 'svelte/reactivity';
  import { onMount, tick } from 'svelte';
  import AboutPanel from './components/AboutPanel.svelte';
  import SyncPanel from './components/SyncPanel.svelte';
  import StreamingFeedView from './components/StreamingFeedView.svelte';
  import { LOCALES, LOCALE_LIST } from './lib/i18n';
  import { enqueuePendingTrackerPush, flushPendingTrackerQueue, parseProgressAndSeason } from './lib/trackerQueue';
  import { formatCount, selectPluralCategory } from './lib/pluralize';
  import {
    canonicalizeLang,
    defaultEnabledExtLangs,
    extMatchesEnabledLangs,
    formatSelectedLangsBadge,
    langBadge,
    langDisplayName,
  } from './lib/lang';
  import type {
    BrowseSubTab,
    DownloadTask,
    ExtensionRepoMeta,
    ExtensionUpdateDto,
    ExternalRepo,
    HistoryEntry,
    IndexedDownloadDto,
    InstalledExt,
    LayoutStyle,
    LibraryItem,
    LocalItem,
    LocaleCode,
    MediaTab,
    MoreSection,
    NavPosition,
    NavTab,
    ReaderFitMode,
    ReaderMode,
    RepoCatalog,
    RepoExtension,
    SettingsCategory,
    StorageStatusDto,
    SyncOverview,
    ThemeMode,
    UiScaleMode,
  } from './lib/types';
  import { toFriendlyError, type FriendlyError } from './lib/errors';
  import {
    clearSearchHistoryScope,
    dedupeByKey,
    matchesSourceSearch,
    recordSearchHistoryEntry,
    removeSearchHistoryEntry,
    type SearchHistoryMap,
  } from './lib/sourceSearch';
  import {
    cloneFilters,
    countActiveFilters,
    countAvailableInteractiveFilters,
    hasActiveFilterChanges,
    type SourceFilterItem,
  } from './lib/sourceFilters';
  import Icon from './components/Icon.svelte';
  import BuiltinSourceIcon from './components/BuiltinSourceIcon.svelte';
  import { applyFullThemeToDocument } from './lib/themes';
  import GlobalSearchModal from './components/GlobalSearchModal.svelte';
  import SourceFilterPanel from './components/SourceFilterPanel.svelte';
  import RepositoriesModal from './components/RepositoriesModal.svelte';
  import CosmicBackground from './components/CosmicBackground.svelte';
  import AmbientOverlay from './components/AmbientOverlay.svelte';
  import ExtensionCard from './components/ExtensionCard.svelte';
  import VideoPlayer from './components/VideoPlayer.svelte';
  import NavigationBar from './components/NavigationBar.svelte';
  import StatusState from './components/StatusState.svelte';
  import SourceSettingsModal from './components/SourceSettingsModal.svelte';
  import MangaReader from './components/MangaReader.svelte';
  import NovelReader from './components/NovelReader.svelte';
  import NoxSelect from './components/ui/NoxSelect.svelte';
  import StoragePanel from './components/StoragePanel.svelte';
  import SettingsView from './components/SettingsView.svelte';
  import TrackerModal from './components/TrackerModal.svelte';
  import WorkDetail from './components/WorkDetail.svelte';
  import ProfileShowcaseView from './components/ProfileShowcaseView.svelte';
  import FeedView from './components/FeedView.svelte';
  import MigrationView, { type MigrateTargetOption } from './components/MigrationView.svelte';
  import HistoryView from './components/HistoryView.svelte';
  import UpdatesView from './components/UpdatesView.svelte';
  import StatsView from './components/StatsView.svelte';
  import DownloadsQueueView from './components/DownloadsQueueView.svelte';
  import CategoriesView from './components/CategoriesView.svelte';
  import SupportPanel from './components/SupportPanel.svelte';
  import AppUpdateDialog from './components/AppUpdateDialog.svelte';
  import AddonsStoreView from './components/AddonsStoreView.svelte';
  import StreamingView from './components/StreamingView.svelte';
  import GlobalDownloadBar from './components/GlobalDownloadBar.svelte';
  import TranslationQueueView from './components/TranslationQueueView.svelte';
  import MediaCard from './components/MediaCard.svelte';
  import { downloadStore, exactSourceId } from './lib/downloadStore.svelte';
  import CategoryVisibilityPopup from './components/CategoryVisibilityPopup.svelte';
  import SettingsTelegram from './components/settings/SettingsTelegram.svelte';
  import {
    coerceMediaFilter,
    coerceMediaTab,
    getVisibleMediaTabs,
    isMediaVisible,
    normalizeContentType,
    toAndroidMediaKey,
  } from './lib/mediaVisibility';
  import { formatNoxDate, formatNoxTime } from './lib/dateFormat';
  import AchievementUnlockBanner from './components/AchievementUnlockBanner.svelte';
  import { applyAccentColorsToDocument } from './lib/colorContrast';
  import { applyAdaptivePerfAttrs, computeEffectiveLite, type PerfModePref } from './lib/perfAdaptive';
  import { fetchSmartCacheStatus } from './lib/smartCache';
  import { startGamepadNavigation } from './lib/gamepadNav';
  import { normalizeWorkDetailStyle, normalizeAmbientIntensity, type WorkDetailStyle, type NoxAmbientIntensity } from './lib/noxAmbient';
  import { DEFAULT_TELEMETRY, parseTelemetry } from './lib/readingTelemetry';
  import { computeFetchIntervalDays, normalizeChapterList } from './lib/workDetailChapters';
  import {
    classifySmartShelf,
    findRelatedFranchiseWorks,
    buildReleaseCalendar,
    computeAdvancedStats,
    type SmartShelfId,
    type SavedLibraryFilter,
  } from './lib/smartLibrary';
  import VirtualGrid from './components/VirtualGrid.svelte';
  import LibraryCard from './components/LibraryCard.svelte';
  import LibrarySelectionBar from './components/LibrarySelectionBar.svelte';
  import LibraryEmptyState from './components/LibraryEmptyState.svelte';
  import {
    computeEffectiveColumns,
    filterAndSortLibrary,
    hasActiveLibraryFilters,
    isLibraryItemLocal,
    normalizeDisplayMode,
    resolveEmptyStateKind,
  } from './lib/libraryViewModel';
  import {
    resolveNextCoverFallback,
    selectWorkDetailCoverSource,
    shouldUseFullResCover,
    stripCoverQuery,
    type CoverFallbackState,
  } from './lib/coverPipeline';
  import LibrarySettingsSheet, {
    type LibraryDisplayMode,
    type LibraryFilterState,
    type LibraryOverlayState,
    type LibrarySortKey,
    type TriState,
  } from './components/LibrarySettingsSheet.svelte';

  // Core UI state (clean-install defaults strictly match Android v0.4.0/0.4.1)
  let activeTab = $state<NavTab>('library');
  let browseTab = $state<BrowseSubTab>('sources');
  let mediaTab = $state<MediaTab>('manga');
  let moreSection = $state<MoreSection>('root');
  let layout = $state<LayoutStyle>('Nox');
  let theme = $state<ThemeMode>('amoled');
  let bgStyle = $state<string>('NOX_COSMIC');
  let pendingWebViewResume = $state<{ pkgName: string; sourceId: string; url: string; mode: 'catalog' | 'detail' | 'chapter' } | null>(null);
  let webviewResumeInFlight = false;
  let navPosition = $state<NavPosition>('bottom_floating');
  let navAutoHide = $state(true);
  let navHidden = $state(false);
  let uiScaleMode = $state<UiScaleMode>('auto');
  let autoScaleFactor = $state(1);
  let downloadedOnly = $state(false);
  let incognitoMode = $state(false);
  let scrollingNow = false;
  let scrollIdleTimer: number | null = null;
  let libHydrateTimer: number | null = null;
  let scrollRafPending = false;
  let discordNsfwOverrides = $state<Record<string, boolean>>({});
  const hydratedCovers = new Set<string>();
  const DEFAULT_DISCORD_APP_ID = '962990036020756480';
  let locale = $state<LocaleCode>('pt-BR');
  let moveHistoryToMore = $state(false);
  let hideFeedTab = $state(false);
  let showSavedSearches = $state(true);
  let feedTimeoutSeconds = $state(45);
  let hideMangas = $state(false);
  let hideAnimes = $state(false);
  let hideNovels = $state(false);
  let hideStreaming = $state(false);
  let categoryCustomizationPopupShown = $state(true);
  let showCategoryPopup = $state(false);
  let settingsLoadedForPopup = false;
  let initialStreamingAddonId = $state('');

  let settingsSearchQuery = $state('');
  let settingsBackHandler: (() => boolean) | null = null;
  let datePrefs = $state({ dateFormat: '', timeFormat: 'FOLLOW_LANGUAGE', relativeTime: true });
  const visFlags = $derived({ hideMangas, hideAnimes, hideNovels, hideStreaming });
  const visibleMediaList = $derived(getVisibleMediaTabs(visFlags));
  const showNavigationBar = $derived(
    !activeChapter && (!(playerModalOpen || playerOpenUrl) || playerMinimized) && !novelReaderOpen && !showShowcaseModal && !(activeTab === 'more' && moreSection !== 'root')
  );

  function visibleMediaOrder(): MediaTab[] {
    return getVisibleMediaTabs({ hideMangas, hideAnimes, hideNovels, hideStreaming });
  }

  function validBrowseTabsFor(media: MediaTab): BrowseSubTab[] {
    // AD03-09: Streaming exposes all 4 standardized tabs (Fontes, Extensões, Migrar, Feed) matching Mangá/Anime/Novel
    if (media === 'streaming') {
      return hideFeedTab
        ? ['sources', 'addons', 'migrate']
        : ['sources', 'addons', 'migrate', 'feed'];
    }
    return hideFeedTab
      ? ['sources', 'extensions', 'migrate']
      : ['sources', 'extensions', 'migrate', 'feed'];
  }

  const lastBrowseTabByMedia: Record<MediaTab, BrowseSubTab> = (() => {
    const defaults: Record<MediaTab, BrowseSubTab> = {
      manga: 'sources',
      anime: 'sources',
      novel: 'sources',
      streaming: 'sources',
    };
    try {
      const raw = typeof localStorage !== 'undefined' ? localStorage.getItem('nox.lastBrowseTabByMedia') : null;
      if (raw) {
        const parsed = JSON.parse(raw);
        for (const k of ['manga', 'anime', 'novel', 'streaming'] as MediaTab[]) {
          if (typeof parsed?.[k] === 'string') defaults[k] = parsed[k] as BrowseSubTab;
        }
      }
    } catch {}
    return defaults;
  })();

  function setBrowseTabForCurrent(next: BrowseSubTab) {
    const valid = validBrowseTabsFor(mediaTab);
    const coerced = valid.includes(next) ? next : valid[0];
    browseTab = coerced;
    lastBrowseTabByMedia[mediaTab] = coerced;
    try {
      if (typeof localStorage !== 'undefined') {
        localStorage.setItem('nox.lastBrowseTabByMedia', JSON.stringify(lastBrowseTabByMedia));
      }
    } catch {}
  }

  function coerceBrowseTabForMedia(media: MediaTab) {
    const valid = validBrowseTabsFor(media);
    if (!valid.includes(browseTab)) {
      const remembered = lastBrowseTabByMedia[media];
      browseTab = valid.includes(remembered) ? remembered : valid[0];
    }
    lastBrowseTabByMedia[media] = browseTab;
  }

  function selectMediaTab(nextMedia: MediaTab) {
    const safeNext = coerceMediaTab(nextMedia, { hideMangas, hideAnimes, hideNovels, hideStreaming });
    if (activeTab === 'browse') {
      lastBrowseTabByMedia[mediaTab] = browseTab;
    }
    if (activeTab === 'library') {
      lastLibCatByMedia[mediaTab] = selectedLibCat;
    }
    mediaTab = safeNext;
    const savedExtLangs = enabledExtLangsByMedia[safeNext];
    if (Array.isArray(savedExtLangs) && savedExtLangs.length > 0) {
      enabledExtLangs = savedExtLangs;
    } else {
      enabledExtLangs = defaultEnabledExtLangs('pt-BR');
    }
    extRepoFilter = '';
    extGroupByRepo = Boolean(extGroupByRepoByMedia[safeNext]);
    extVisibleLimit = 48;
    sourceContextMenu = null;
    if (activeTab === 'updates') updatesMediaFilter = safeNext;
    if (activeTab === 'library') {
      selectedLibCat = lastLibCatByMedia[safeNext] || 'ALL';
      clearLibSelection();
      void saveSetting('ui.lastUsedLibraryMedia', toAndroidMediaKey(safeNext));
      void saveSetting('library.lastLibCatByMedia.v1', lastLibCatByMedia);
    }
    if (activeTab === 'browse') void saveSetting('ui.lastUsedBrowseMedia', toAndroidMediaKey(safeNext));
    selectedWork = null;
    showWorkDetail = false;
    activeSourceId = '';
    const valid = validBrowseTabsFor(safeNext);
    const target = valid.includes(lastBrowseTabByMedia[safeNext]) ? lastBrowseTabByMedia[safeNext] : valid[0];
    browseTab = target;
    lastBrowseTabByMedia[safeNext] = target;
    try {
      if (typeof localStorage !== 'undefined') {
        localStorage.setItem('nox.lastBrowseTabByMedia', JSON.stringify(lastBrowseTabByMedia));
      }
    } catch {}
  }

  function ensureVisibleMediaTab() {
    const flags = { hideMangas, hideAnimes, hideNovels, hideStreaming };
    const vis = getVisibleMediaTabs(flags);
    if (!vis.includes(mediaTab)) {
      mediaTab = vis[0];
    }
    updatesMediaFilter = coerceMediaFilter(updatesMediaFilter, flags);
    if (vis.length <= 1) {
      historyAllMedia = false;
      libraryAllMedia = false;
    }
    coerceBrowseTabForMedia(mediaTab);
  }

  function maybeOpenCategoryPopup() {
    if (settingsLoadedForPopup && !categoryCustomizationPopupShown && !showStorageOnboarding && !appLocked) {
      showCategoryPopup = true;
    }
  }
  let showSyncHelp = $state(false);
  let showTrackerModal = $state(false);
  let workTrackerCount = $state(0);
  let workDetailCustomInterval = $state<{ url: string; days: number | null } | null>(null);
  let settingsCategory = $state<SettingsCategory>('main');
  let autoCheckExtUpdates = $state(true);
  let extUpdatesList = $state<ExtensionUpdateDto[]>([]);
  let keiyoushiInfo = $state<any | null>(null);
  interface NavSnapshot {
    activeTab: NavTab;
    mediaTab: MediaTab;
    browseTab: BrowseSubTab;
    moreSection: MoreSection;
    settingsCategory: SettingsCategory;
    activeSourceId: string;
    activeExtPkg: string;
    activeSourceName: string;
    selectedWork: any | null;
    showWorkDetail: boolean;
    workOriginTab: NavTab;
    selectedLibCat: string;
    libSearch: string;
    libFilters: LibraryFilterState;
    browseQuery: string;
    srcSearch: string;
    extSearch: string;
    historySearch: string;
    sourceMode: 'popular' | 'latest' | 'search';
    sourceFilters: any[];
    showSourceFilters: boolean;
    scrollTop: number;
    searchPage?: number;
    searchHasNextPage?: boolean;
    visibleSearchCount?: number;
  }
  let navHistory: NavSnapshot[] = [];
  let navForward: NavSnapshot[] = [];
  let showShowcaseModal = $state(false);
  let updateDialogOpen = $state(false);
  let updateDialogChecking = $state(false);
  let updateDialogHasUpdate = $state(false);
  let updateDialogLatest = $state('');
  let updateDialogChangelog = $state('');
  let updateDialogReleaseUrl = $state('https://github.com/ProjectNox-org/project-nox-app/releases');
  let updateDialogError = $state('');

  async function runOfficialUpdateCheck() {
    updateDialogOpen = true;
    updateDialogChecking = true;
    updateDialogError = '';
    try {
      const res = await invoke<any>('check_official_updates', { channel: 'stable' });
      const latest = String(res?.latestVersion || res?.tagName || '');
      updateDialogLatest = latest;
      updateDialogHasUpdate = Boolean(res?.updateAvailable || res?.hasUpdate);
      updateDialogChangelog = String(res?.notes || res?.changelog || res?.status || '');
      if (res?.releaseUrl) updateDialogReleaseUrl = String(res.releaseUrl);
    } catch (e) {
      updateDialogError = typeof e === 'string' ? e : 'Failed to check updates.';
    } finally {
      updateDialogChecking = false;
    }
  }
  let showWorkDetail = $state(false);
  let accentPrimaryHex = $state('');
  let accentSecondaryHex = $state('');
  let sourceHealthBusy = $state(false);
  let sourceHealthSummary = $state<{ ok: boolean; text: string; details?: string } | null>(null);
  let lastMouseNavAt = 0;
  const preResolvedAnimeVideos = new Map<string, { videos: any[]; ts: number }>();
  let retriedAnimeForceRefreshKey = '';
  let profileAvatarInitial = $state('N');
  let profileAvatarDataUrl = $state('');
  let profileLevel = $state(1);
  let workOriginTab = $state<NavTab>('browse');
  let libCategories = $state<string[]>([]);
  let libCategoriesCustomized = $state(false);
  let defaultLibCategory = $state('Default');
  let libRefreshing = $state(false);
  let libPullPx = $state(0);
  let showPickCatModal = $state(false);
  let pickCatTargetWork = $state<any | null>(null);
  let selectedLibCat = $state('ALL');
  let lastLibCatByMedia = $state<Record<string, string>>({ manga: 'ALL', anime: 'ALL', novel: 'ALL', streaming: 'ALL' });
  let libDisplayMode = $state<LibraryDisplayMode>('compact_grid');
  let sourceDisplayMode = $state<LibraryDisplayMode>('compact_grid');
  let libGridColumns = $state(0);
  let libGridColumnsCompact = $state(0);
  let libGridColumnsWide = $state(0);
  let libSortMode = $state<LibrarySortKey>('alpha');
  let libSortAsc = $state(true);
  let libRandomSeed = $state(1);
  let showLibSettings = $state(false);
  let libFilters = $state<LibraryFilterState>({
    downloaded: 'DISABLED',
    unread: 'DISABLED',
    started: 'DISABLED',
    bookmarked: 'DISABLED',
    completed: 'DISABLED',
    tracked: 'DISABLED',
    translated: 'DISABLED',
    translationState: 'ANY',
    translationLang: '',
  });
  let verifiedTrByWork = $state<Record<string, { status: string; languages: string[]; hasPending: boolean; hasFailed: boolean; fullCount: number; partialCount: number }>>({});
  let trFilterScanning = false;

  async function refreshVerifiedTranslations() {
    if (trFilterScanning) return;
    trFilterScanning = true;
    try {
      const works = libraryItems
        .filter((it) => it.contentType === 'manga')
        .map((it) => [it.title, Number(it.chaptersTotal || 0)]);
      const res = await invoke<any[]>('scan_verified_translations', { works });
      const next: Record<string, any> = {};
      for (const r of res || []) {
        next[String(r.workTitle || '').toLowerCase()] = r;
      }
      verifiedTrByWork = next;
    } catch {} finally {
      trFilterScanning = false;
    }
  }
  let libOverlays = $state<LibraryOverlayState>({
    downloadBadge: false,
    unreadBadge: true,
    localBadge: true,
    languageBadge: true,
    sourceIconBadge: true,
    continueButton: false,
  });
  let libSingleList = $state(false);
  let libHiddenCategories = $state<string[]>([]);
  let libSelectedIds = $state<Set<string>>(new Set());
  let libLastSelectedIdx = $state(-1);
  let libShowBatchMoveModal = $state(false);
  let libShowBatchRemoveModal = $state(false);
  let libShowCustomCoverModal = $state<LibraryItem | null>(null);
  let libCustomCoverPath = $state('');
  let libVisibleRange = {
    startIdx: 0,
    endIdx: 60,
    cols: 5,
    cellWidth: 180,
  };
  let libCellWidth = $state(180);
  const coverFallbackStates = new Map<string, CoverFallbackState>();
  let libShowCategoryTabs = $state(true);
  let libHideMissingChapters = $state(false);
  let browseHideInLibrary = $state(false);
  let browseSearchPinnedOnly = $state(false);
  let browseShowRepoBadges = $state(true);
  let libShowItemCount = $state(true);
  let libShowUnreadBadge = $state(true);
  let newCatName = $state('');
  let editingCatOld = $state('');
  let editingCatNew = $state('');
  let perfReduceMotion = $state(false);
  let perfMode = $state<PerfModePref>('auto');
  let perfPauseMinimized = $state(true);
  let perfPreloadPages = $state(4);
  let glassEnabled = $state(false);
  let appTheme = $state('NOX_OBSIDIAN_PURPLE');
  let pureAmoled = $state(true);
  let ambientEffect = $state(0);
  let ambientIntensity = $state(2);
  // ADENDO 01: WorkDetail style, Nox Ambient, Big Picture, Mini-Player, Smart Library, Telemetry
  let workDetailStyle = $state<WorkDetailStyle>('nox');
  let noxAmbientEnabled = $state(true);
  let noxAmbientIntensity = $state<NoxAmbientIntensity>('medium');
  let bigPictureMode = $state(false);
  let playerMinimized = $state(false);
  let smartShelf = $state<SmartShelfId>('all');
  let savedLibFilters = $state<SavedLibraryFilter[]>([]);
  let showReleaseCalendarModal = $state(false);
  let newSavedFilterName = $state('');
  let readingTelemetry = $state(DEFAULT_TELEMETRY);
  let profileEffects = $state(true);
  let downloadsAutoRemove = $state(true);
  let downloadsRecover = $state(true);
  let autoTrackSync = $state(true);
  let discordEnabled = $state(false);
  let discordAppId = $state('');
  let discordIdleText = $state('Navegando no Project Nox');
  let discordHideInIncognito = $state(true);
  let discordShowManga = $state(true);
  let discordShowAnime = $state(true);
  let discordShowNovel = $state(true);
  let discordShowStreaming = $state(true);
  let discordShowNav = $state(true);
  let discordUsername = $state('');
  let discordStatus = $state(1);
  let discordUseChapterTitles = $state(false);
  let discordShowTitle = $state(true);
  let discordNsfwMode = $state('HIDE_COMPLETELY');
  let discordPresenceStyle = $state('NOX_SIGNATURE');
  let discordCoverBackdropStyle = $state('AMBIENT_BLUR');
  let discordCustomMessage = $state('');
  let discordShowProgress = $state(true);
  let discordShowCover = $state(true);
  let discordShowTimestamp = $state(true);
  let discordShowButtons = $state(true);
  let discordShowSource = $state(false);
  let discordFreezeTimerOnPause = $state(true);
  let playerIsStreaming = $state(false);
  let discordSessionKey = '';
  let discordDetailKey = '';
  let discordSessionStartSec = 0;
  let lastDiscordMediaPushMs = 0;
  let discordTrailingTimer: number | null = null;
  let discordReconnectTimer: number | null = null;
  let discordIpcAlive = false;
  let lastDiscordPresenceArgs: {
    kind: 'nav' | 'manga' | 'anime' | 'novel' | 'streaming';
    title: string;
    detail: string;
    isNsfw: boolean;
    extra?: { coverUrl?: string; isPaused?: boolean; posSec?: number; durSec?: number; sourceName?: string; forceImmediate?: boolean };
  } = { kind: 'nav', title: '', detail: '', isNsfw: false };
  let displayProfile = $state('default');
  let feedRawSections = $state('[]');
  let updatesErrorsRaw = $state('');
  let onboardingDoneMirror = $state(false);
  let securityLockMins = $state(0);
  let appLocked = $state(false);
  let lastActivityAt = Date.now();
  let statsData = $state<any | null>(null);
  let backupBusy = $state(false);
  let backupPathInput = $state('');
  let backupPreview = $state<any | null>(null);
  let credPassphrase = $state('');
  let credKeysInput = $state('tr_openai_key,tr_gemini_key,tr_openrouter_key,tr_groq_key,tr_deepseek_key,tr_anthropic_key');
  let credBundleJson = $state('');
  let credBusy = $state(false);
  let lastBackupInfo = $state<any | null>(null);
  interface SavedSearchEntry {
    id: string;
    name?: string;
    query: string;
    sourceId?: string;
    sourceName: string;
    pkgName?: string;
    mediaType: string;
    filters?: any[] | null;
  }
  let savedSearches = $state<SavedSearchEntry[]>([]);
  let showSavedSearchesModal = $state(false);
  let ssNewName = $state('');
  let ssNewQuery = $state('');
  let ssEditingId = $state('');
  let ssEditName = $state('');
  let ssEditQuery = $state('');
  let showNsfw = $state(true);
  let extContentRating = $state<string>('all');
  let skipDuplicates = $state(true);
  let discordShieldNsfw = $state(true);
  let enabledExtLangs = $state<string[]>(defaultEnabledExtLangs('pt-BR'));
  let enabledExtLangsByMedia = $state<Record<string, string[]>>({});
  // Adendo 05 (AD5-01): Filtro independente de fontes instaladas por categoria (separado da loja de extensões!)
  let srcFilterLangsByMedia = $state<Record<string, string[]>>({
    manga: defaultEnabledExtLangs('pt-BR'),
    anime: defaultEnabledExtLangs('pt-BR'),
    novel: defaultEnabledExtLangs('pt-BR'),
    streaming: ['*'],
  });
  let srcHiddenByMedia = $state<Record<string, string[]>>({
    manga: [],
    anime: [],
    novel: [],
    streaming: [],
  });
  let srcSortByMedia = $state<Record<string, string>>({
    manga: 'name_asc',
    anime: 'name_asc',
    novel: 'name_asc',
    streaming: 'name_asc',
  });
  let srcStreamingFormats = $state<string[]>(['Stremio', 'CloudStream', 'Nuvio JS']);
  let showInstalledSourcesFilterModal = $state(false);
  let showGlobalSearchModal = $state(false);
  let browseGlobalSearchOnlyHasResults = $state(false);
  let srcGlobalSearchQuery = $state('');
  let extSelectMode = $state(false);
  let extSelectedPkgs = $state<Record<string, boolean>>({});
  let extRepoFilter = $state('');
  let extGroupByRepo = $state(false);
  let extGroupByRepoByMedia = $state<Record<string, boolean>>({});
  let collapsedExtGroups = $state<Record<string, boolean>>({});
  let extVisibleLimit = $state(48);
  let extBusyByPkg = $state<Record<string, 'installing' | 'updating' | 'removing'>>({});
  let extErrorByPkg = $state<Record<string, string>>({});
  let extPendingRemove = $state<RepoExtension | null>(null);
  let extListSentinelEl: HTMLDivElement | undefined = $state();
  let lastUsedSourceByMedia = $state<Record<string, string>>({});
  let sourceSearchHistoryMap = $state<SearchHistoryMap>({});
  let sourceSearchHistory = $state<string[]>([]);
  let sourceContextMenu = $state<{
    pkgName: string;
    sourceId: string;
    name: string;
    baseUrl: string;
    supportsLatest: boolean;
  } | null>(null);
  let pinnedSourcesByMedia = $state<Record<string, string[]>>({});
  let globalSearchConcurrency = $state(3);
  let motionPaused = $state(false);
  let showYokaiOverflow = $state(false);
  let scrollEl: HTMLElement | undefined = $state();
  let lastScrollTop = 0;
  let scrollDownAccum = 0;
  let scrollUpAccum = 0;

  // Source icons cache (persisted icons from installed extensions)
  let sourceIconCache = $state<Record<string, string>>({});
  const iconFetchAttempted = new Set<string>();
  let iconWorkerRunning = false;
  let settingsModalTarget = $state<{ pkgName: string; sourceId: string; name: string; baseUrl: string } | null>(null);

  // Loading & friendly error states (never show raw [BRIDGE_ERROR] or fake "0 chapters" on error!)
  let searchLoading = $state(false);
  let searchError = $state<FriendlyError | null>(null);
  let detailsLoading = $state(false);
  let chaptersError = $state<FriendlyError | null>(null);
  let chapterOpening = $state(false);
  let chapterError = $state<FriendlyError | null>(null);
  let chapterSortAsc = $state(false);
  let chapterFilter = $state('');

  // Feedback toasts
  let toastMsg = $state('');
  let toastKind = $state<'ok' | 'err'>('ok');
  let toastTimer: number | undefined;
  let busy = $state(false);

  // Library / History / Local
  let libraryItems = $state.raw<LibraryItem[]>([]);
  let libSearch = $state('');
  let historyItems = $state.raw<HistoryEntry[]>([]);
  let localItems = $state<LocalItem[]>([]);

  // Extensions & Repositories
  let savedRepos = $state<ExtensionRepoMeta[]>([]);
  let cachedCatalogs = $state.raw<RepoCatalog[]>([]);
  let installed = $state<InstalledExt[]>([]);
  let extSearch = $state('');
  let srcSearch = $state('');
  let showExtMenu = $state(false);
  let showRepoModal = $state(false);
  let extSubTab = $state<'available' | 'installed' | 'updates'>('available');
  let showImportLocalModal = $state(false);
  let importLocalPath = $state('');
  let signatureConflictMsg = $state('');
  let showBatchModal = $state(false);
  let showLangFilterModal = $state(false);
  let newRepoUrl = $state('');
  let batchSelectedLangs = $state<Record<string, boolean>>({});
  let batchRunning = $state(false);
  let batchCancelRequested = false;
  let batchProgress = $state<{ done: number; total: number; current: string; failed: number }>({
    done: 0,
    total: 0,
    current: '',
    failed: 0,
  });

  // Adendo 02: unified batch uninstall state & Streaming store bridge
  let addonsStoreRef = $state<{
    openStore: () => void;
    openFilter: () => void;
    triggerInstallAll: () => void;
    triggerUninstallAll: () => void;
    toggleSelectMode: () => void;
    triggerCheckUpdates: () => void;
  } | null>(null);
  let streamingStoreState = $state<{ installedCount: number; availableCount: number; batchBusy: boolean }>({
    installedCount: 0,
    availableCount: 0,
    batchBusy: false,
  });
  let showBatchUninstallModal = $state(false);
  let batchUninstallMode = $state<'all' | 'selected'>('all');
  let batchUninstallRunning = $state(false);
  let batchUninstallCancelRequested = false;
  let batchUninstallProgress = $state<{ done: number; total: number; current: string; failed: number } | null>(null);
  let batchUninstallSummary = $state<{ ok: number; failed: Array<{ name: string; error: string }> } | null>(null);

  // External audiovisual repos (strictly inside Anime -> Extensions!)
  let externalRepos = $state<ExternalRepo[]>([]);
  let externalUrl = $state('');

  // Manga Browse / Details / Reader
  let activeExtPkg = $state('');
  let activeSourceId = $state('');
  let activeSourceName = $state('');
  let browseQuery = $state('');
  let sourceMode = $state<'popular' | 'latest' | 'search'>('popular');
  let sourceSupportsLatest = $state(false);
  let sourceFilters = $state<SourceFilterItem[]>([]);
  let defaultSourceFilters = $state<SourceFilterItem[]>([]);
  let showSourceFilters = $state(false);
  let searchResults = $state.raw<any[]>([]);
  let searchPage = $state(1);
  let searchHasNextPage = $state(false);
  let loadingMoreSearch = $state(false);
  let loadMoreError = $state('');
  let searchSentinelEl: HTMLDivElement | undefined = $state();
  const catalogSnapshots = new Map<string, { results: any[]; page: number; hasNextPage: boolean; filters: any[]; scrollTop: number }>();
  let activeTorrentInfoHash = $state('');
  let batchTranslateStatus = $state<{ running: boolean; done: number; total: number; current: string } | null>(null);
  let trWorkerRunning = false;
  let globalTrActiveCount = $state(0);
  let globalTrPct = $state(0);
  let globalTrCurrent = $state('');
  let lastActiveMediaFlag = false;

  $effect(() => {
    const active = Boolean(activeChapter || novelReaderOpen || ((playerModalOpen || Boolean(playerOpenUrl)) && !playerMinimized));
    if (active !== lastActiveMediaFlag) {
      lastActiveMediaFlag = active;
      invoke('translation_set_active_media', { active }).catch(() => {});
    }
  });

  async function refreshGlobalTrBanner() {
    try {
      const q = await invoke<any[]>('translation_queue_list');
      if (!Array.isArray(q)) return;
      const active = q.filter((j) =>
        ['PENDING', 'PREPARING', 'EXTRACTING_OCR', 'TRANSLATING', 'RENDERING', 'WAITING_NETWORK', 'WAITING_MODELS'].includes(j.state)
      );
      globalTrActiveCount = active.length;
      if (active.length > 0) {
        const running = active.find((j) => ['PREPARING', 'EXTRACTING_OCR', 'TRANSLATING', 'RENDERING'].includes(j.state)) || active[0];
        globalTrPct = Math.round(Number(running.progressPct || 0));
        globalTrCurrent = `${running.workTitle} — ${running.chapterName}`;
      } else {
        globalTrPct = 0;
        globalTrCurrent = '';
      }
    } catch {}
  }

  $effect(() => {
    void refreshGlobalTrBanner();
    const timer = window.setInterval(() => {
      if (document.hidden || scrollingNow || Boolean(activeChapter) || novelReaderOpen) return;
      void refreshGlobalTrBanner();
    }, 3500);
    return () => window.clearInterval(timer);
  });
  let batchTranslateCancel = false;
  let coverCache = new SvelteMap<string, string>();
  let coverFailed = new SvelteMap<string, boolean>();
  const coverInFlight = new Set<string>();
  let searchGen = 0;
  let detailsGen = 0;
  let workDetailRef = $state<any>(null);
  let streamingViewRef = $state<any>(null);
  let favoriteBusy = $state(false);
  let streamingDetailMeta = $state<{
    provFormat: 'Stremio' | 'CloudStream' | 'Nuvio JS';
    provUrl: string;
    provId: string;
    origin?: string;
    providerName?: string;
    metaType: string;
    metaId: string;
    website?: string;
    tmdbId?: string;
    hasCatalog?: boolean;
  } | null>(null);
  let streamingStreamOptions = $state<any[]>([]);
  let streamingStreamOptionsLoading = $state(false);
  let streamingStreamOptionsForLabel = $state('');
  let streamingStreamOptionsVideoId = $state('');
  let streamingStreamsGen = 0;
  let openSessionGen = 0;
  let inFlightChapterKey = '';
  let playerModalOpen = $state(false);
  let playerResolving = $state(false);
  const scrollPosMap = new Map<string, number>();
  let visibleLibCount = $state(60);
  let visibleSearchCount = $state(60);
  let visibleHistCount = $state(60);
  let selectedWork = $state<any | null>(null);
  let workSynopsisExpanded = $state(false);
  let workChapters = $state.raw<any[]>([]);
  let activeChapter = $state<any | null>(null);
  let readerPages = $state<any[]>([]);
  let readerPageIdx = $state(0);
  let readerImgSrc = $state('');
  let readerMode = $state<ReaderMode>('webtoon');
  let readerFit = $state<ReaderFitMode>('auto');
  let readerWidthPct = $state(78);
  let readerBrightness = $state(100);
  let readerContrast = $state(100);

  // Video Player (Immersive full-window overlay state)
  let playerOpenUrl = $state('');
  let playerOpenTitle = $state('');
  let playerEpisodeName = $state('');
  let playerEpisodeUrl = $state('');
  let playerWorkUrl = $state('');
  let playerSourcePkg = $state('');
  let playerSourceId = $state('');
  let playerCoverUrl = $state('');
  let playerStartSec = $state(0);
  let playerHeaders = $state<Record<string, string>>({});
  let playerSubtitlePaths = $state<string[]>([]);
  let playerVideoOptions = $state<Array<{ url: string; quality?: string; headers?: Record<string, string> }>>([]);
  let playerEpisodes = $state<Array<{ url: string; name: string; episodeNumber?: number }>>([]);

  // Light Novel Reader state (Rhino 1.8.0 LNReader JS runtime)
  let novelReaderOpen = $state(false);
  let novelDocumentPath = $state('');
  let novelDocumentKind = $state('');
  let novelDocumentFilename = $state('');
  let novelChapterText = $state('');
  let novelChapterTitle = $state('');
  let novelChapterUrl = $state('');
  let novelScrollRatio = $state(0);
  let novelRuntimeLabel = $state('');
  let novelLoading = $state(false);
  let novelEbookPath = $state('');
  let novelToc = $state<Array<{ title: string; chapterIndex: number; level: number }>>([]);
  let novelChapterIndex = $state(0);
  let novelTotalChapters = $state(0);
  let novelParentChapterUrl = $state('');
  let novelPdfInitialPage = $state(0);
  let updatesRevision = $state(0);
  let dropOverlayActive = $state(false);

  // History UX state
  let historySearch = $state('');
  let historyCtxItem = $state<HistoryEntry | null>(null);
  let historyScrollTop = 0;
  let updatesMediaFilter = $state<'all' | MediaTab>('all');
  let libraryAllMedia = $state(false);
  let historyAllMedia = $state(false);

  // R4 Library Duplicates & Source Migration state
  let showDuplicatesModal = $state(false);
  let dupLoading = $state(false);
  let duplicateGroups = $state<Array<{ contentType: string; normalizedTitle: string; items: LibraryItem[] }>>([]);
  let libCtxItem = $state<LibraryItem | null>(null);

  let migrateSourceWork = $state<LibraryItem | null>(null);
  let migrateQuery = $state('');
  let migrateLoading = $state(false);
  let migrateResults = $state<Array<{ extPkg: string; sourceId: string; sourceName: string; mediaType: string; item: any }>>([]);
  let migrateTarget = $state<{ extPkg: string; sourceId: string; sourceName: string; mediaType: string; item: any } | null>(null);
  let migrateOpts = $state({
    progress: true,
    history: true,
    category: true,
    trackers: true,
    keepOldCopy: false,
  });

  function matchesSourceIdForMedia(a: number | string, b: number | string, contentType = 'manga'): boolean {
    const sa = String(a ?? '').trim();
    const sb = String(b ?? '').trim();
    if (!sa || !sb) return false;
    if (sa === sb) return true;
    if (contentType === 'anime' || contentType === 'novel') {
      try {
        const mask = 0x7fffffffffffffffn;
        return (BigInt(sa) & mask) === (BigInt(sb) & mask);
      } catch {
        return false;
      }
    }
    return false;
  }

  function resolveExtPkgForItem(item: LibraryItem): string {
    const mt = item.contentType || 'manga';
    const match = installed.find(
      (ex) => (ex.mediaType || 'manga') === mt && ex.sources.some((s) => matchesSourceIdForMedia(s.id, exactSourceId(item), mt))
    );
    return match?.pkgName || String(item.sourceId || 'local');
  }

  function resolveExtensionForLibraryItem(it: LibraryItem): InstalledExt | undefined {
    const mt = it.contentType || 'manga';
    const sid = String(it.sourceIdStr || it.sourceId || '').trim();
    if (!sid || sid === '0' || sid === 'local') return undefined;
    const bySource = installed.find(
      (ex) => (ex.mediaType || 'manga') === mt && ex.sources.some((s) => matchesSourceIdForMedia(s.id, sid, mt))
    );
    if (bySource) return bySource;
    if (it.pkgName) {
      return installed.find((ex) => ex.pkgName === it.pkgName && (ex.mediaType || 'manga') === mt);
    }
    return undefined;
  }

  async function syncChaptersForLibraryWork(
    libItem: LibraryItem,
    chapters: Array<{ url?: string; name?: string }>,
    seedOnly: boolean,
  ): Promise<{ newCount: number; totalChapters: number; insertedUpdates: number }> {
    const validChapters = (chapters || [])
      .filter((c) => c && c.url)
      .map((c) => ({ url: String(c.url), name: String(c.name || '') }));
    if (validChapters.length === 0) return { newCount: 0, totalChapters: 0, insertedUpdates: 0 };
    const rawSid = String(libItem.sourceIdStr || libItem.sourceId || '0').trim();
    const sidStr = /^-?\d+$/.test(rawSid) ? rawSid : '0';
    const ext = resolveExtensionForLibraryItem(libItem);
    const sourceName = resolveSourceName(rawSid, libItem.contentType || 'novel') || ext?.name || '';
    try {
      const res = await invoke<{ newCount: number; totalChapters: number; insertedUpdates: number }>(
        'sync_library_work_chapters',
        {
          stableId: libItem.stableId,
          contentType: libItem.contentType || 'novel',
          sourceId: sidStr,
          sourceName,
          workUrl: libItem.url,
          workTitle: libItem.title,
          coverUrl: libItem.coverUrl || null,
          chapters: validChapters,
          seedOnly,
        },
      );
      return res || { newCount: 0, totalChapters: validChapters.length, insertedUpdates: 0 };
    } catch {
      return { newCount: 0, totalChapters: validChapters.length, insertedUpdates: 0 };
    }
  }

  function resolveSourceName(sourceId: number | string, contentType = 'manga'): string {
    const sid = String(sourceId);
    const exactMatch = installed.find(
      (ex) => (ex.mediaType || 'manga') === contentType && ex.sources.some((s) => matchesSourceIdForMedia(s.id, sid, contentType))
    );
    if (exactMatch) {
      return exactMatch.sources.find((s) => matchesSourceIdForMedia(s.id, sid, contentType))?.name || exactMatch.name || `Fonte ${sid}`;
    }
    const fallbackMatch = installed.find((ex) =>
      ex.sources.some((s) => String(s.id) === sid)
    );
    return fallbackMatch?.sources.find((s) => String(s.id) === sid)?.name || fallbackMatch?.name || `Fonte ${sid}`;
  }

  function togglePinSource(sourceId: string) {
    const cur = pinnedSourcesByMedia[mediaTab] || [];
    const next = cur.includes(sourceId) ? cur.filter((x) => x !== sourceId) : [...cur, sourceId];
    pinnedSourcesByMedia = { ...pinnedSourcesByMedia, [mediaTab]: next };
    void invoke('set_app_setting', { key: `src.pinned.${mediaTab}`, valueJson: JSON.stringify(next) }).catch(() => {});
  }

  function toggleExtSelect(pkgName: string) {
    extSelectMode = true;
    extSelectedPkgs = { ...extSelectedPkgs, [pkgName]: !extSelectedPkgs[pkgName] };
  }

  function clearExtSelection() {
    extSelectMode = false;
    extSelectedPkgs = {};
  }

  function mediaCategoryLabel(m: string): string {
    if (m === 'anime') return 'Anime';
    if (m === 'novel') return 'Light Novel';
    if (m === 'streaming') return 'Streaming';
    return 'Mangá';
  }

  const installedCategoryUninstallTargets = $derived.by(() =>
    installedForMedia.filter((e) => e.pkgName && e.pkgName.toLowerCase() !== 'local' && !e.pkgName.toLowerCase().startsWith('local.')),
  );

  const activeCategoryInstalledCount = $derived(
    mediaTab === 'streaming' && browseTab === 'addons'
      ? streamingStoreState.installedCount
      : installedCategoryUninstallTargets.length,
  );

  function selectAllFilteredExts() {
    const next: Record<string, boolean> = {};
    for (const e of updatesExtensionsFiltered) next[e.pkgName] = true;
    for (const e of installedExtensionsFiltered) next[e.pkgName] = true;
    for (const g of availableExtensionsGrouped) {
      for (const e of g.items) next[e.pkgName] = true;
    }
    extSelectMode = true;
    extSelectedPkgs = next;
  }

  async function runBatchUninstall(targets: InstalledExt[]) {
    if (batchUninstallRunning || targets.length === 0) return;
    batchUninstallRunning = true;
    batchUninstallCancelRequested = false;
    batchUninstallSummary = null;
    const unique = Array.from(new Map(targets.map((e) => [e.pkgName, e])).values());
    let ok = 0;
    const failed: Array<{ name: string; error: string }> = [];
    batchUninstallProgress = { done: 0, total: unique.length, current: '', failed: 0 };
    try {
      for (let i = 0; i < unique.length; i++) {
        if (batchUninstallCancelRequested) break;
        const ext = unique[i];
        batchUninstallProgress = { done: i, total: unique.length, current: ext.name, failed: failed.length };
        try {
          await invoke('remove_extension', { pkgName: ext.pkgName });
          ok++;
        } catch (e) {
          failed.push({ name: ext.name, error: typeof e === 'string' ? e : 'Falha ao desinstalar' });
        }
        batchUninstallProgress = { done: i + 1, total: unique.length, current: ext.name, failed: failed.length };
      }
      installed = await invoke<InstalledExt[]>('list_installed_extensions');
      extUpdatesList = await invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: false }).catch(() => []);
      if (batchUninstallCancelRequested) {
        notify(`Desinstalação cancelada (${ok}/${unique.length} removidas).`);
      } else if (failed.length > 0) {
        batchUninstallSummary = { ok, failed };
        notify(`Desinstalação concluída: ${ok}/${unique.length} removidas, ${failed.length} falha(s).`, 'err');
      } else {
        notify(`Desinstalação concluída (${ok}/${unique.length}).`);
      }
    } finally {
      batchUninstallRunning = false;
      batchUninstallProgress = null;
      batchUninstallCancelRequested = false;
    }
  }

  async function installSelectedExts() {
    const pkgs = Object.entries(extSelectedPkgs).filter(([, v]) => v).map(([k]) => k);
    const queue = availableExtensionsGrouped.flatMap((g) => g.items).filter((e) => pkgs.includes(e.pkgName));
    if (queue.length === 0) return;
    clearExtSelection();
    batchRunning = true;
    batchCancelRequested = false;
    batchProgress = { done: 0, total: queue.length, current: '', failed: 0 };
    showBatchModal = true;
    for (const ext of queue) {
      if (batchCancelRequested) break;
      batchProgress = { ...batchProgress, current: ext.name };
      try {
        await invoke<InstalledExt>('install_extension', {
          repoUrl: ext.repoUrl || cachedCatalogs[0]?.repoUrl || '',
          entry: ext,
        });
      } catch {
        batchProgress = { ...batchProgress, failed: batchProgress.failed + 1 };
      }
      batchProgress = { ...batchProgress, done: batchProgress.done + 1 };
    }
    installed = await invoke<InstalledExt[]>('list_installed_extensions');
    batchRunning = false;
    showBatchModal = false;
    notify(`Instalação selecionada concluída (${batchProgress.done - batchProgress.failed}/${batchProgress.total}).`, batchProgress.failed > 0 ? 'err' : 'ok');
  }

  async function updateSelectedExts() {
    const pkgs = Object.entries(extSelectedPkgs).filter(([, v]) => v).map(([k]) => k);
    if (pkgs.length === 0) return;
    clearExtSelection();
    busy = true;
    try {
      const res = await invoke<{ updated: string[]; failed: [string, string][] }>('update_selected_extensions', { pkgNames: pkgs });
      installed = await invoke<InstalledExt[]>('list_installed_extensions');
      extUpdatesList = await invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: false }).catch(() => []);
      notify(`Atualização selecionada: ${res.updated.length} atualizada(s), ${res.failed.length} falha(s).`, res.failed.length > 0 ? 'err' : 'ok');
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Erro na atualização selecionada.', 'err');
    } finally {
      busy = false;
    }
  }

  async function openDuplicatesScan() {
    showDuplicatesModal = true;
    dupLoading = true;
    try {
      duplicateGroups = await invoke('find_library_duplicates', { contentType: null });
    } catch (e) {
      duplicateGroups = [];
      notify(typeof e === 'string' ? e : 'Erro ao buscar duplicados.', 'err');
    } finally {
      dupLoading = false;
    }
  }

  function startMigrateForWork(item: LibraryItem) {
    migrateSourceWork = item;
    migrateQuery = item.title;
    migrateResults = [];
    migrateTarget = null;
    activeSourceId = '';
    activeTab = 'browse';
    browseTab = 'migrate';
    runMigrateSearch();
  }

  async function runMigrateSearch() {
    if (!migrateSourceWork || !migrateQuery.trim()) return;
    const mt = migrateSourceWork.contentType || 'manga';
    const q = migrateQuery.trim();
    migrateLoading = true;
    migrateResults = [];
    const found: typeof migrateResults = [];
    try {
      // AD04-04 / R15 §17: Full cross-provider Streaming migration search (Stremio + CloudStream + Nuvio JS)
      if (mt === 'streaming') {
        const activeRepos = externalRepos.filter((r) => r.enabled && r.format === 'Stremio');
        for (const repo of activeRepos) {
          if (String(repo.id) === String(migrateSourceWork.sourceId)) continue;
          try {
            const m = await invoke<any>('stremio_manifest', { manifestUrl: repo.url });
            const rawCats: any[] = Array.isArray(m?.catalogs) ? m.catalogs : [];
            const targetCat = rawCats.find((c) => Array.isArray(c?.extra_supported) && c.extra_supported.includes('search')) || rawCats[0];
            if (targetCat) {
              const items = await invoke<any[]>('stremio_catalog', {
                manifestUrl: repo.url,
                contentType: targetCat.type,
                catalogId: targetCat.id,
                searchQuery: q,
                skip: null,
              });
              for (const it of (Array.isArray(items) ? items : []).slice(0, 6)) {
                found.push({
                  extPkg: repo.id,
                  sourceId: repo.id,
                  sourceName: `${repo.name} (Stremio)`,
                  mediaType: 'streaming',
                  item: { url: `stremio://${repo.id}/${it.type || targetCat.type}/${encodeURIComponent(it.id)}`, title: it.name || it.id, thumbnailUrl: it.poster || '' },
                });
              }
            }
          } catch {}
        }
        const extPlugins = await invoke<any[]>('list_installed_external_plugins').catch(() => []);
        for (const pl of (Array.isArray(extPlugins) ? extPlugins : []).filter((x) => x.enabled)) {
          if (String(pl.id) === String(migrateSourceWork.sourceId)) continue;
          try {
            if (pl.format === 'CloudStream' && pl.pluginClass) {
              const origin = `cs3:${pl.pluginClass}`;
              const providerName = pl.providerNames?.[0] || pl.name;
              const res = await invoke<any>('cs3_search', { origin, provider: providerName, query: q }).catch(() => null);
              const items = Array.isArray(res?.items) ? res.items : (Array.isArray(res) ? res : []);
              for (const it of items.slice(0, 5)) {
                found.push({
                  extPkg: pl.id,
                  sourceId: pl.id,
                  sourceName: `${pl.name} (CloudStream)`,
                  mediaType: 'streaming',
                  item: {
                    url: `cs3://${pl.id}/${it.type || 'series'}/${encodeURIComponent(String(it.url || it.id || ''))}`,
                    title: it.name || it.title || it.id,
                    thumbnailUrl: it.posterUrl || it.poster || '',
                  },
                });
              }
            } else if (pl.format === 'Nuvio JS' && !pl.isResolverOnly) {
              const res = await invoke<any>('nuvio_search', {
                pluginId: pl.id,
                query: q,
                page: 1,
              }).catch(() => null);
              const items = Array.isArray(res) ? res : (Array.isArray(res?.items) ? res.items : (Array.isArray(res?.results) ? res.results : []));
              for (const it of items.slice(0, 5)) {
                found.push({
                  extPkg: pl.id,
                  sourceId: pl.id,
                  sourceName: `${pl.name} (Nuvio JS)`,
                  mediaType: 'streaming',
                  item: {
                    url: `nuvio://${pl.id}/${it.type || 'movie'}/${encodeURIComponent(String(it.url || it.id || ''))}`,
                    title: it.title || it.name || String(it.id || q),
                    thumbnailUrl: it.poster || it.posterUrl || it.cover || '',
                  },
                });
              }
            }
          } catch {}
        }
        migrateResults = found;
        return;
      }
      const candidates = installed.filter((ex) => (ex.mediaType || 'manga') === mt);
      for (const ext of candidates) {
        const src = ext.sources[0];
        if (!src) continue;
        if (String(src.id) === exactSourceId(migrateSourceWork)) continue;
        try {
          if (mt === 'novel' || ext.extClass === 'novel-js') {
            const res: any = await invoke('novel_search', { pluginUrl: ext.repoUrl || '', jsPath: ext.jarPath || '', pkgName: ext.pkgName || '', site: src.baseUrl || '', query: q, page: 1 });
            for (const it of (res?.novels ?? []).slice(0, 6)) {
              found.push({ extPkg: ext.pkgName, sourceId: String(src.id), sourceName: src.name || ext.name, mediaType: mt, item: it });
            }
          } else if (mt === 'anime') {
            const res: any = await invoke('anime_search', { pkgName: ext.pkgName, sourceId: String(src.id), query: q, page: 1 });
            for (const it of (res?.animes ?? []).slice(0, 6)) {
              found.push({ extPkg: ext.pkgName, sourceId: String(src.id), sourceName: src.name || ext.name, mediaType: mt, item: it });
            }
          } else {
            const res: any = await invoke('search_manga', { pkgName: ext.pkgName, sourceId: String(src.id), query: q, page: 1 });
            for (const it of (res?.mangas ?? []).slice(0, 6)) {
              found.push({ extPkg: ext.pkgName, sourceId: String(src.id), sourceName: src.name || ext.name, mediaType: mt, item: it });
            }
          }
        } catch {}
      }
      migrateResults = found;
    } finally {
      migrateLoading = false;
    }
  }

  async function confirmMigrateWork() {
    if (!migrateSourceWork || !migrateTarget) return;
    const oldItem = migrateSourceWork;
    const tgt = migrateTarget;
    const mt = oldItem.contentType || 'manga';
    const newItem: LibraryItem = {
      stableId: `${mt}:${tgt.sourceId}:${tgt.item.url}`,
      contentType: mt,
      sourceId: String(tgt.sourceId),
      sourceIdStr: String(tgt.sourceId),
      url: tgt.item.url,
      title: tgt.item.title || oldItem.title,
      author: tgt.item.author || oldItem.author || null,
      coverUrl: tgt.item.thumbnailUrl || tgt.item.cover || oldItem.coverUrl || null,
      category: oldItem.category || 'Default',
      favorite: true,
      chaptersRead: oldItem.chaptersRead,
      chaptersTotal: oldItem.chaptersTotal,
      updatedAt: new Date().toISOString(),
    };
    try {
      await invoke('migrate_library_work', {
        oldStableId: oldItem.stableId,
        oldSourcePkg: resolveExtPkgForItem(oldItem),
        oldUrl: oldItem.url,
        newItem,
        newSourcePkg: tgt.extPkg,
        migrateProgress: migrateOpts.progress,
        migrateHistory: migrateOpts.history,
        migrateCategory: migrateOpts.category,
        migrateTrackers: migrateOpts.trackers,
        keepOldCopy: migrateOpts.keepOldCopy,
      });
      libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null });
      historyItems = await invoke<HistoryEntry[]>('list_reading_history', { contentType: null }).catch(() => historyItems);
      notify(`"${oldItem.title}" migrado para ${tgt.sourceName}!`, 'ok');
      migrateTarget = null;
      migrateSourceWork = null;
      migrateResults = [];
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Erro ao migrar obra.', 'err');
    }
  }

  function activeNovelPluginUrl(): string {
    const ext = installed.find((e) => e.pkgName === activeExtPkg)
      || installed.find((e) => (e.mediaType || 'manga') === 'novel' && e.sources.some((s) => s.id === activeSourceId));
    return ext?.repoUrl || ext?.jarPath || '';
  }

  // Downloads queue (chapters/episodes ONLY — ext installs stay in extInstallTasks!)
  let downloads = $state<DownloadTask[]>([]);
  let downloadsPaused = $state(false);
  let downloadPumpActive = false;
  const canceledDownloadIds = new Set<string>();
  let bulkDownloadBusy = $state(false);
  let extInstallTasks = $state<DownloadTask[]>([]);

  // Adendo 6: Storage & Downloads Management
  let storageStatus = $state<StorageStatusDto | null>(null);
  let indexedDownloads = $state<IndexedDownloadDto[]>([]);
  let showStorageOnboarding = $state(false);
  let onboardDir = $state('');
  let onboardCbz = $state(false);
  let onboardBusy = $state(false);
  let onboardErr = $state('');

  // Nox Sync (loaded lazily when Sync opens)
  let syncInfo = $state<SyncOverview | null>(null);
  let lanPeers = $state<any[]>([]);
  let pairHost = $state('');
  let pairPort = $state('49210');
  let pairInputCode = $state('');
  let syncSnapshots = $state<Array<{ snapshotId: string; fileName: string; sizeBytes: number }>>([]);
  let syncModalOpen = $state(false);
  let syncLocalChoice = $state<'local' | 'remote' | 'merge'>('merge');
  let syncRemoteChoice = $state<'local' | 'remote' | 'merge'>('merge');
  let syncDecisionMsg = $state('');
  let updateProgressPct = $state(0);

  // OCR & Translation (loaded lazily)
  let sampleLangText = $state('Bom dia! Você está pronto para ler este capítulo agora?');
  let targetLangCode = $state('pt-BR');
  let sampleForceTranslate = $state(false);
  let langVerdict = $state<any | null>(null);
  let aiProviders = $state<any[]>([]);
  let ocrProbe = $state<any | null>(null);
  let trApiProvider = $state('openai');
  let trApiKeyInput = $state('');
  let trGlossaryJson = $state('{"Shadow Monarch": "Monarca das Sombras"}');

  // BitTorrent Opt-In P2P Policy (STRICTLY OFF by default)
  let p2pEnabled = $state(false);
  let p2pAck = $state(false);
  let p2pMsg = $state('');

  // Telegram / Updates / Diagnostics (lazy)
  let telegramInfo = $state<any | null>(null);
  let tgApiId = $state('');
  let tgApiHash = $state('');
  let tgPhone = $state('');
  let tgCode = $state('');
  let tgPassword = $state('');
  let tgUploadMode = $state<'original' | 'translated' | 'both' | 'translatedWhenAuto'>('both');
  let tgStatusMsg = $state('');
  let bridgeInfo = $state<any | null>(null);
  let appInfo = $state<any>({ version: '0.4.1', supportUrl: 'https://livepix.gg/projectnox' });
  let updateManifestUrl = $state('');
  let updatePubkeyB64 = $state('');
  let updateResult = $state<any | null>(null);
  let updateApplied = $state<any | null>(null);
  let settingsOpenTab = $state<'appearance' | 'library' | 'reader' | 'telegram' | 'translation' | 'data' | 'updates' | 'advanced'>('appearance');

  const t = $derived(LOCALES[locale]);
  const isRtl = $derived(t.dir === 'rtl');

  $effect(() => {
    document.documentElement.dir = isRtl ? 'rtl' : 'ltr';
    document.documentElement.lang = locale;
  });

  function computeAutoScale(): number {
    // Consider viewport size AND OS devicePixelRatio (never double-scale when OS DPR is already > 1!).
    const w = window.innerWidth || 1280;
    const h = window.innerHeight || 720;
    const dpr = window.devicePixelRatio || 1;
    if (dpr >= 1.4) return 1.0;
    const raw =
      (w >= 3400 && h >= 1800) || h >= 1950 ? 1.5 :
      w >= 2500 || h >= 1400 ? 1.25 :
      1.0;
    return Number((raw / Math.max(1, dpr)).toFixed(2));
  }

  let viewportW = $state(typeof window !== 'undefined' ? window.innerWidth : 1280);
  let viewportH = $state(typeof window !== 'undefined' ? window.innerHeight : 720);
  let externalZoomFactor = $state(1);
  const effectiveUiScale = $derived(
    uiScaleMode === 'auto' ? autoScaleFactor : Number(uiScaleMode) / 100
  );
  const layoutUiScale = $derived(Math.max(effectiveUiScale, externalZoomFactor));
  const isCompactViewport = $derived((viewportW / Math.max(0.5, layoutUiScale)) <= 980);
  const logicalViewportH = $derived(viewportH / Math.max(0.5, layoutUiScale));
  const isShortViewport = $derived(logicalViewportH <= 540);
  const isUltraShortViewport = $derived(logicalViewportH <= 400);
  const effectiveLibDisplayMode = $derived(normalizeDisplayMode(libDisplayMode));
  const libEffectiveCols = $derived(
    computeEffectiveColumns(
      effectiveLibDisplayMode,
      libGridColumnsCompact,
      libGridColumnsWide,
      viewportW,
      effectiveUiScale,
    )
  );
  const libVirtualMinWidth = $derived.by(() => {
    const base =
      effectiveLibDisplayMode === 'comfortable_grid'
        ? 188
        : effectiveLibDisplayMode === 'yokai_grid'
          ? 128
          : effectiveLibDisplayMode === 'cover_only_grid'
            ? 156
            : 164;
    if (!isShortViewport) return base;
    return isUltraShortViewport ? 210 : 168;
  });
  const libVirtualAspectRatio = $derived(
    effectiveLibDisplayMode === 'list' || isUltraShortViewport ? 0 : 2 / 3
  );
  const libVirtualExtraRowHeight = $derived(
    effectiveLibDisplayMode === 'list' || isUltraShortViewport
      ? 0
      : effectiveLibDisplayMode === 'comfortable_grid'
        ? 48
        : 0
  );
  const libVirtualItemHeight = $derived.by(() => {
    if (effectiveLibDisplayMode === 'list') return 64;
    const base =
      effectiveLibDisplayMode === 'cover_only_grid'
        ? 248
        : effectiveLibDisplayMode === 'comfortable_grid'
          ? 328
          : effectiveLibDisplayMode === 'yokai_grid'
            ? 212
            : 268;
    if (!isShortViewport) return base;
    if (isUltraShortViewport) return 86;
    return Math.max(176, Math.min(232, Math.floor(logicalViewportH - 244)));
  });

  $effect(() => {
    document.documentElement.style.setProperty('--ui-scale', String(effectiveUiScale));
    if (effectiveUiScale === 1) {
      (document.documentElement.style as any).zoom = '';
    } else {
      (document.documentElement.style as any).zoom = String(effectiveUiScale);
    }
  });

  $effect(() => {
    const upd = () => {
      viewportW = window.innerWidth || 1280;
      viewportH = window.innerHeight || 720;
      autoScaleFactor = computeAutoScale();
      const rawZoom = parseFloat((document.documentElement.style as any).zoom || getComputedStyle(document.documentElement).zoom || '1');
      externalZoomFactor = Number.isFinite(rawZoom) && rawZoom > 0.25 ? rawZoom : 1;
    };
    upd();
    window.addEventListener('resize', upd);
    const mo = new MutationObserver(upd);
    mo.observe(document.documentElement, { attributes: true, attributeFilter: ['style'] });
    return () => {
      window.removeEventListener('resize', upd);
      mo.disconnect();
    };
  });

  function scheduleLibraryCoverHydration() {
    if (searchLoading || scrollingNow) return;
    if (libHydrateTimer !== null) clearTimeout(libHydrateTimer);
    libHydrateTimer = window.setTimeout(() => {
      libHydrateTimer = null;
      if (searchLoading || scrollingNow) return;
      const start = Math.max(0, libVisibleRange.startIdx - 12);
      const end = Math.min(filteredLibrary.length, Math.max(start + 60, libVisibleRange.endIdx + 12));
      const wantFull = libPreferFullCovers;
      const modeTag = wantFull ? 'f' : 't';
      const libBatch = filteredLibrary
        .slice(start, end)
        .filter((x) => x.coverUrl && /^(?:https?:\/\/|noxcover:\/\/|noxthumb:\/\/|data:image\/|\/|[A-Za-z]:[\\/])/i.test(x.coverUrl) && !hydratedCovers.has(`${modeTag}:${x.coverUrl}`));
      for (const it of libBatch.slice(0, 60)) {
        if (!it.coverUrl) continue;
        hydratedCovers.add(`${modeTag}:${it.coverUrl}`);
        const sid = it.sourceIdStr || String(it.sourceId || 'local');
        const meta = sourceMetaById.get(sid);
        fetchCoverLazy(it.coverUrl, meta?.pkgName || findPkgForSourceId(sid), sid, !wantFull);
      }
      const histBatch = historyItems
        .slice(0, visibleHistCount)
        .filter((h) => h.coverUrl && /^(?:https?:\/\/|noxcover:\/\/|noxthumb:\/\/|\/|[A-Za-z]:[\\/])/i.test(h.coverUrl) && !hydratedCovers.has(`t:${h.coverUrl}`));
      for (const h of histBatch.slice(0, 24)) {
        if (!h.coverUrl) continue;
        hydratedCovers.add(`t:${h.coverUrl}`);
        fetchCoverLazy(h.coverUrl, h.sourcePkg || findPkgForSourceId(h.sourceId), h.sourceId, true);
      }
    }, 120);
  }

  function handleContentScroll() {
    if (!scrollEl) return;
    if (!scrollingNow) {
      scrollingNow = true;
      window.dispatchEvent(new CustomEvent('nox-scroll-active', { detail: true }));
    }
    if (scrollIdleTimer !== null) clearTimeout(scrollIdleTimer);
    scrollIdleTimer = window.setTimeout(() => {
      scrollingNow = false;
      scrollIdleTimer = null;
      window.dispatchEvent(new CustomEvent('nox-scroll-active', { detail: false }));
      scheduleLibraryCoverHydration();
    }, 180);
    if (scrollRafPending) return;
    scrollRafPending = true;
    requestAnimationFrame(() => {
      scrollRafPending = false;
      if (!scrollEl) return;
      const st = scrollEl.scrollTop;
      const viewKey = `${activeTab}:${moreSection}:${settingsCategory}:${browseTab}:${mediaTab}:${activeSourceId}:${selectedWork?.url || ''}`;
      scrollPosMap.set(viewKey, st);
      // Progressive windowing expansion when nearing bottom of long lists (zero 1000-node DOM stalls!)
      const nearBottom = st + scrollEl.clientHeight >= scrollEl.scrollHeight - 420;
      if (nearBottom) {
        if (activeTab === 'library' && visibleLibCount < filteredLibrary.length) visibleLibCount += 48;
        if (activeTab === 'browse' && activeSourceId && !selectedWork && searchHasNextPage && !loadingMoreSearch && !searchLoading) {
          void loadNextSourcePage();
        }
        if (activeTab === 'history' && visibleHistCount < historyItems.length) visibleHistCount += 48;
      }
      if (!navAutoHide || (navPosition !== 'bottom_floating' && navPosition !== 'top')) {
        navHidden = false;
        return;
      }
      const delta = st - lastScrollTop;
      lastScrollTop = st;
      if (st <= 6) {
        navHidden = false;
        scrollDownAccum = 0;
        scrollUpAccum = 0;
        return;
      }
      if (Math.abs(delta) < 0.5) return;
      if (delta > 0) {
        scrollDownAccum += delta;
        scrollUpAccum = 0;
        if (scrollDownAccum >= 24) navHidden = true;
      } else {
        scrollUpAccum += -delta;
        scrollDownAccum = 0;
        if (scrollUpAccum >= 16) navHidden = false;
      }
    });
  }

  function notify(msg: string, kind: 'ok' | 'err' = 'ok') {
    if (kind === 'err' && toastKind === 'err' && toastMsg === msg) {
      return;
    }
    toastMsg = msg;
    toastKind = kind;
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = window.setTimeout(() => {
      toastMsg = '';
    }, kind === 'err' ? 5000 : 3200);
  }

  // Visible tabs depend on layout style & user preference
  const visibleTabs = $derived.by(() => {
    if (layout === 'Yōkai') {
      return [
        { id: 'library' as NavTab, label: t.library, icon: 'library' as const },
        { id: 'updates' as NavTab, label: t.recents, icon: 'updates' as const },
        { id: 'browse' as NavTab, label: t.browse, icon: 'browse' as const },
      ];
    }
    const base: { id: NavTab; label: string; icon: 'library' | 'updates' | 'history' | 'browse' | 'more' }[] = [
      { id: 'library', label: t.library, icon: 'library' },
      { id: 'updates', label: t.updates, icon: 'updates' },
    ];
    if (!moveHistoryToMore) {
      base.push({ id: 'history', label: t.history, icon: 'history' });
    }
    base.push({ id: 'browse', label: t.browse, icon: 'browse' });
    base.push({ id: 'more', label: t.more, icon: 'more' });
    return base;
  });

  const LEGACY_PRESET_CATS = new Set(['Default', 'Padrão', 'Lendo', 'Planejados', 'Concluídos']);
  const titleCollator = $derived(new Intl.Collator(locale || 'pt-BR', { sensitivity: 'base', numeric: true }));

  // Issue 6.1: hide system 'Default'/'Padrão' and uncustomized legacy defaults (only show real custom categories or categories holding items)
  const visibleLibCategories = $derived.by(() => {
    const out: string[] = [];
    const seen = new Set<string>();
    const usedCats = new Set<string>();
    if (!libCategoriesCustomized) {
      for (const it of libraryItems) {
        if (it.category) usedCats.add(it.category);
      }
    }
    for (const raw of libCategories) {
      const cat = String(raw || '').trim();
      if (!cat || cat === 'Default' || cat === 'Padrão' || seen.has(cat)) continue;
      if (!libCategoriesCustomized && LEGACY_PRESET_CATS.has(cat) && !usedCats.has(cat)) continue;
      seen.add(cat);
      out.push(cat);
    }
    return out;
  });

  $effect(() => {
    if (selectedLibCat !== 'ALL' && !visibleLibCategories.includes(selectedLibCat)) {
      selectedLibCat = 'ALL';
    }
  });

  const libItemKey = (contentType: string, sourceId: number | string, url: string) =>
    `${contentType}::${String(sourceId)}::${url}`;

  // O(1) membership lookup keyed by (contentType, sourceIdStr || sourceId, url)
  const libraryLookupSet = $derived.by(() => {
    const set = new Set<string>();
    for (const it of libraryItems) {
      const sid = it.sourceIdStr || String(it.sourceId);
      set.add(libItemKey(it.contentType, sid, it.url));
      if (it.contentType === 'streaming' && it.url) {
        set.add(`streaming::canonical::${it.url}`);
      }
    }
    return set;
  });

  const sourceMetaById = $derived.by(() => {
    const map = new Map<string, { pkgName: string; lang: string; iconSrc: string }>();
    for (const ex of installed) {
      const iconSrc = sourceIconCache[ex.pkgName] || '';
      for (const s of ex.sources || []) {
        map.set(String(s.id), { pkgName: ex.pkgName, lang: s.lang || '', iconSrc });
      }
    }
    return map;
  });

  const libCategoryCounts = $derived.by(() => {
    const counts = new Map<string, number>();
    let total = 0;
    const hiddenSet = new Set(libHiddenCategories);
    for (const it of libraryItems) {
      if (!libraryAllMedia && it.contentType !== mediaTab) continue;
      const cat = it.category || 'Default';
      if (!hiddenSet.has(cat)) total++;
      counts.set(cat, (counts.get(cat) ?? 0) + 1);
    }
    counts.set('ALL', total);
    return counts;
  });

  // Single-pass R21 ViewModel filter + full 10-mode sort (1:1 Android parity)
  const filteredLibrary = $derived.by(() =>
    filterAndSortLibrary(libraryItems, {
      mediaTab,
      libraryAllMedia,
      singleList: libSingleList,
      hiddenCategories: libHiddenCategories,
      selectedCategory: selectedLibCat,
      searchQuery: libSearch,
      downloadedOnly,
      filters: libFilters,
      smartShelf,
      sortMode: libSortMode,
      sortAsc: libSortAsc,
      randomSeed: libRandomSeed,
      locale: locale || 'pt-BR',
      historyItems,
      verifiedTrByWork,
    })
  );

  const libHasActiveFilters = $derived(hasActiveLibraryFilters(libFilters, smartShelf, downloadedOnly));
  const libEmptyKind = $derived(
    resolveEmptyStateKind({
      totalInMedia: libCategoryCounts.get('ALL') ?? 0,
      searchQuery: libSearch,
      hasActiveFilters: libHasActiveFilters,
      selectedCategory: selectedLibCat,
    })
  );
  let lastLibPreferFull = false;
  const libPreferFullCovers = $derived.by(() => {
    const estH = Math.round(libCellWidth * (libDisplayMode === 'yokai_grid' ? 1.5 : 1.45));
    const dpr = typeof window !== 'undefined' ? window.devicePixelRatio || 1 : 1;
    const next = shouldUseFullResCover(libCellWidth, dpr, effectiveUiScale, estH, lastLibPreferFull);
    lastLibPreferFull = next;
    return next;
  });
  const catalogPreferFullCovers = $derived(
    shouldUseFullResCover(220, typeof window !== 'undefined' ? window.devicePixelRatio || 1 : 1, effectiveUiScale)
  );

  function toggleLibSelectItem(item: LibraryItem, idx: number, shiftKey = false) {
    const next = new Set(libSelectedIds);
    if (shiftKey && libLastSelectedIdx >= 0 && libLastSelectedIdx < filteredLibrary.length) {
      const a = Math.min(libLastSelectedIdx, idx);
      const b = Math.max(libLastSelectedIdx, idx);
      for (let i = a; i <= b; i++) next.add(filteredLibrary[i].stableId);
    } else if (next.has(item.stableId)) {
      next.delete(item.stableId);
    } else {
      next.add(item.stableId);
    }
    libSelectedIds = next;
    libLastSelectedIdx = idx;
  }

  function clearLibSelection() {
    libSelectedIds = new Set();
    libLastSelectedIdx = -1;
  }

  function selectAllFilteredLib() {
    libSelectedIds = new Set(filteredLibrary.map((it) => it.stableId));
  }

  function invertFilteredLibSelection() {
    const next = new Set<string>();
    for (const it of filteredLibrary) {
      if (!libSelectedIds.has(it.stableId)) next.add(it.stableId);
    }
    libSelectedIds = next;
  }

  async function batchMoveLibCategory(targetCategory: string) {
    const ids = Array.from(libSelectedIds);
    libShowBatchMoveModal = false;
    for (const id of ids) {
      const it = libraryItems.find((x) => x.stableId === id);
      if (!it) continue;
      await invoke<LibraryItem>('edit_library_item_metadata', {
        stableId: it.stableId,
        title: it.title,
        author: it.author || null,
        category: targetCategory,
      }).then((updated) => {
        libraryItems = libraryItems.map((x) => (x.stableId === updated.stableId ? updated : x));
      }).catch(() => {});
    }
    clearLibSelection();
    notify(`${ids.length} obra(s) movida(s) para ${targetCategory === 'Default' ? 'Padrão' : targetCategory}.`, 'ok');
  }

  async function batchMarkLibReadState(markRead: boolean) {
    const ids = Array.from(libSelectedIds);
    for (const id of ids) {
      const it = libraryItems.find((x) => x.stableId === id);
      if (!it) continue;
      const nextRead = markRead ? Math.max(it.chaptersTotal, it.chaptersRead) : 0;
      await invoke('upsert_library_item', {
        item: { ...it, chaptersRead: nextRead, updatedAt: new Date().toISOString() },
      }).catch(() => {});
      libraryItems = libraryItems.map((x) => (x.stableId === id ? { ...x, chaptersRead: nextRead } : x));
    }
    clearLibSelection();
    notify(markRead ? `${ids.length} obra(s) marcada(s) como lida(s).` : `${ids.length} obra(s) marcada(s) como não lida(s).`, 'ok');
  }

  async function batchRemoveLibSelected() {
    const ids = Array.from(libSelectedIds);
    libShowBatchRemoveModal = false;
    for (const id of ids) {
      await invoke('remove_library_item', { stableId: id }).catch(() => {});
    }
    libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null });
    clearLibSelection();
    notify(`${ids.length} obra(s) removida(s) da biblioteca.`, 'ok');
  }

  async function pickAndSetCustomCover(item: LibraryItem) {
    libCustomCoverPath = '';
    libShowCustomCoverModal = item;
  }

  async function applyCustomCoverPath() {
    const item = libShowCustomCoverModal;
    const chosen = libCustomCoverPath.trim();
    if (!item || !chosen) return;
    try {
      const updated = await invoke<LibraryItem>('set_library_custom_cover', { stableId: item.stableId, filePath: chosen });
      libraryItems = libraryItems.map((x) => (x.stableId === updated.stableId ? updated : x));
      if (selectedWork && selectedWork.url === updated.url && (selectedWork.contentType || mediaTab) === updated.contentType) {
        selectedWork = { ...selectedWork, coverUrl: updated.coverUrl, thumbnailUrl: updated.coverUrl, originalCoverUrl: updated.originalCoverUrl, hasCustomCover: true };
      }
      libShowCustomCoverModal = null;
      libCustomCoverPath = '';
      notify('Capa personalizada aplicada!', 'ok');
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Erro ao aplicar capa personalizada.', 'err');
    }
  }

  async function resetCustomCoverFor(item: LibraryItem) {
    try {
      const updated = await invoke<LibraryItem>('reset_library_custom_cover', { stableId: item.stableId });
      libraryItems = libraryItems.map((x) => (x.stableId === updated.stableId ? updated : x));
      if (selectedWork && selectedWork.url === updated.url && (selectedWork.contentType || mediaTab) === updated.contentType) {
        selectedWork = { ...selectedWork, coverUrl: updated.coverUrl, thumbnailUrl: updated.coverUrl, originalCoverUrl: updated.originalCoverUrl, hasCustomCover: false };
      }
      notify('Capa original restaurada!', 'ok');
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Esta obra não possui capa original para restaurar.', 'err');
    }
  }

  function resetLibraryDisplayDefaults() {
    libDisplayMode = 'compact_grid';
    libGridColumns = 0;
    libGridColumnsCompact = 0;
    libGridColumnsWide = 0;
    libOverlays = {
      downloadBadge: false,
      unreadBadge: true,
      localBadge: true,
      languageBadge: true,
      sourceIconBadge: true,
      continueButton: false,
    };
    libShowUnreadBadge = true;
    libShowCategoryTabs = true;
    libShowItemCount = true;
    saveSetting('library.displayMode', 'compact_grid');
    saveSetting('library.gridColumns', 0);
    saveSetting('library.gridColumns.compact', 0);
    saveSetting('library.gridColumns.wide', 0);
    saveSetting('library.overlays', libOverlays);
    saveSetting('library.showUnreadBadge', true);
    saveSetting('library.showCategoryTabs', true);
    saveSetting('library.showItemCount', true);
    notify('Padrões de visualização restaurados.', 'ok');
  }

  const libraryUrlsSet = $derived(new Set(libraryItems.map((it) => it.url)));
  const visibleSavedSearches = $derived(savedSearches.filter((ss) => isMediaVisible(ss.mediaType, visFlags)));
  const releaseCalendarBuckets = $derived(
    buildReleaseCalendar(
      libraryItems.filter((it) => isMediaVisible(it.contentType, visFlags)),
      historyItems.filter((h) => isMediaVisible(h.contentType, visFlags)),
    )
  );
  const advancedStats = $derived(computeAdvancedStats(libraryItems, historyItems, readingTelemetry));
  const relatedFranchiseWorks = $derived(selectedWork ? findRelatedFranchiseWorks(selectedWork, libraryItems) : []);
  const activeMangaNextChapter = $derived.by(() => {
    if (!activeChapter || workChapters.length < 2) return null;
    const idx = workChapters.findIndex((c: any) => c.url === activeChapter.url);
    return idx > 0 ? workChapters[idx - 1] : null;
  });

  function saveCurrentLibraryFilter(customName = '') {
    const name = customName.trim() || newSavedFilterName.trim() || `${smartShelf} · ${mediaTab}`;
    const entry: SavedLibraryFilter = {
      id: `sf_${Date.now()}`,
      name,
      mediaTab,
      category: selectedLibCat,
      shelf: smartShelf,
      filters: { ...libFilters },
    };
    const next = [...savedLibFilters.filter((x) => x.name !== name), entry].slice(-20);
    savedLibFilters = next;
    newSavedFilterName = '';
    saveSetting('library.savedFilters.v1', next);
    notify(`Filtro "${name}" salvo.`);
  }

  function applySavedLibraryFilter(sf: SavedLibraryFilter) {
    if (sf.mediaTab === 'manga' || sf.mediaTab === 'anime' || sf.mediaTab === 'novel' || sf.mediaTab === 'streaming') {
      mediaTab = sf.mediaTab;
    }
    selectedLibCat = sf.category || 'ALL';
    smartShelf = sf.shelf || 'all';
    if (sf.filters) libFilters = { ...libFilters, ...(sf.filters as any) };
  }

  function removeSavedLibraryFilter(id: string) {
    const next = savedLibFilters.filter((x) => x.id !== id);
    savedLibFilters = next;
    saveSetting('library.savedFilters.v1', next);
  }

  interface SourceErrorState {
    consecutiveErrors: number;
    cooldownUntil: number;
    lastError: string;
  }
  const SOURCE_ERROR_SKIP_THRESHOLD = 2;
  const SOURCE_ERROR_COOLDOWN_MS = 15 * 60 * 1000;
  const sourceConsecutiveErrors = new Map<string, number>();
  const sourceErrorStates = new Map<string, SourceErrorState>();
  let libRefreshAbort: AbortController | null = null;
  let lastSkippedSourcesCount = $state(0);

  function recordSourceOutcome(sourceKey: string, ok: boolean, errMsg = '', cancelled = false) {
    if (!sourceKey || cancelled) return;
    if (ok) {
      sourceConsecutiveErrors.delete(sourceKey);
      sourceErrorStates.delete(sourceKey);
      return;
    }
    const prev = sourceConsecutiveErrors.get(sourceKey) ?? 0;
    const next = prev + 1;
    sourceConsecutiveErrors.set(sourceKey, next);
    sourceErrorStates.set(sourceKey, {
      consecutiveErrors: next,
      cooldownUntil: next >= SOURCE_ERROR_SKIP_THRESHOLD ? Date.now() + SOURCE_ERROR_COOLDOWN_MS : 0,
      lastError: errMsg,
    });
  }

  function isSourceInCooldown(sourceKey: string): boolean {
    const st = sourceErrorStates.get(sourceKey);
    if (!st || st.consecutiveErrors < SOURCE_ERROR_SKIP_THRESHOLD) return false;
    if (Date.now() >= st.cooldownUntil) {
      // Auto-recovery after temporary cooldown expires.
      sourceConsecutiveErrors.delete(sourceKey);
      sourceErrorStates.delete(sourceKey);
      return false;
    }
    return true;
  }

  function cancelLibraryRefresh() {
    if (libRefreshAbort) {
      libRefreshAbort.abort();
      libRefreshAbort = null;
    }
  }

  async function retrySkippedSources() {
    for (const [k, st] of Array.from(sourceErrorStates.entries())) {
      if (st.consecutiveErrors >= SOURCE_ERROR_SKIP_THRESHOLD) {
        sourceErrorStates.delete(k);
        sourceConsecutiveErrors.delete(k);
      }
    }
    lastSkippedSourcesCount = 0;
    await refreshLibrary(false, { forceAll: true });
  }

  async function refreshLibrary(silent = false, opts: { forceAll?: boolean } = {}) {
    if (libRefreshing) return;
    libRefreshing = true;
    const ctrl = new AbortController();
    libRefreshAbort = ctrl;
    try {
      const allSettings = await invoke<Record<string, string>>('get_all_app_settings').catch(() => ({} as Record<string, string>));
      let skipUnavailable = false;
      try {
        if (allSettings['library.skipUnavailableSources'] !== undefined) {
          skipUnavailable = Boolean(JSON.parse(allSettings['library.skipUnavailableSources']));
        }
      } catch {}
      const next = await invoke<LibraryItem[]>('list_library', { contentType: null });
      libraryItems = next;
      // Group library entries by source so consecutive errors track per source and multi-work
      // sources skip cleanly when `library.skipUnavailableSources` is enabled.
      const bySource = new Map<string, { ext: InstalledExt; rawSid: string; items: LibraryItem[] }>();
      for (const it of next) {
        const rawSid = String(it.sourceIdStr || it.sourceId || '').trim();
        if (!rawSid || rawSid === '0' || rawSid === 'local') continue;
        const ext = resolveExtensionForLibraryItem(it);
        if (!ext) continue;
        const sKey = `${ext.pkgName}:${rawSid}`;
        const bucket = bySource.get(sKey) ?? { ext, rawSid, items: [] };
        bucket.items.push(it);
        bySource.set(sKey, bucket);
      }
      let skippedSources = 0;
      let checkedSources = 0;
      let failedSources = 0;
      let totalNewChapters = 0;
      for (const [sKey, { ext, rawSid, items }] of bySource.entries()) {
        if (ctrl.signal.aborted) break;
        if (!opts.forceAll && skipUnavailable && isSourceInCooldown(sKey)) {
          skippedSources++;
          continue;
        }
        checkedSources++;
        let sourceFailed = false;
        let lastErrMsg = '';
        for (const it of items) {
          if (ctrl.signal.aborted) {
            recordSourceOutcome(sKey, false, '', true);
            break;
          }
          try {
            if (it.contentType === 'novel') {
              const det: any = await invoke('novel_details', {
                pluginUrl: ext.repoUrl || '',
                jsPath: ext.jarPath || '',
                pkgName: ext.pkgName,
                url: it.url,
                path: null,
                forceRefresh: true,
              });
              const chs = Array.isArray(det?.chapters) ? det.chapters : [];
              if (chs.length > 0) {
                const syncRes = await syncChaptersForLibraryWork(it, chs, false);
                totalNewChapters += Number(syncRes?.newCount || 0);
              }
            } else if (it.contentType === 'anime') {
              await invoke('anime_details', {
                pkgName: ext.pkgName,
                sourceId: rawSid,
                url: it.url,
                forceRefresh: true,
              });
            } else {
              await invoke('get_manga_details', {
                pkgName: ext.pkgName,
                sourceId: rawSid,
                mangaUrl: it.url,
                title: it.title,
                memoJson: null,
                forceRefresh: true,
              });
            }
          } catch (err) {
            const msg = String(err ?? '');
            const isCancelled = ctrl.signal.aborted || /abort|cancel/i.test(msg);
            if (!isCancelled) {
              sourceFailed = true;
              lastErrMsg = msg;
            }
          }
        }
        if (!ctrl.signal.aborted) {
          if (sourceFailed) {
            recordSourceOutcome(sKey, false, lastErrMsg, false);
            failedSources++;
          } else {
            recordSourceOutcome(sKey, true);
          }
        }
      }
      libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null });
      updatesRevision++;
      lastSkippedSourcesCount = skippedSources;
      if (!silent) {
        if (ctrl.signal.aborted) {
          notify('Atualização da biblioteca cancelada.');
        } else if (skippedSources > 0) {
          notify(`Biblioteca atualizada: ${totalNewChapters} novo(s) capítulo(s) (${skippedSources} fonte(s) ignorada(s); ${checkedSources} verificada(s)).`);
        } else if (failedSources > 0) {
          notify(`Biblioteca atualizada: ${totalNewChapters} novo(s) capítulo(s) (${failedSources} fonte(s) com falha temporária).`, totalNewChapters > 0 ? 'ok' : 'err');
        } else if (totalNewChapters > 0) {
          notify(`Biblioteca atualizada: ${totalNewChapters} novo(s) capítulo(s).`);
        } else {
          notify('Biblioteca atualizada.');
        }
      }
    } catch (e) {
      if (!silent) notify(typeof e === 'string' ? e : 'Erro ao atualizar biblioteca.', 'err');
    } finally {
      if (libRefreshAbort === ctrl) libRefreshAbort = null;
      libRefreshing = false;
      libPullPx = 0;
    }
  }

  // Issue 6.12: Pull-to-refresh on Library (mouse drag down, touch drag down, touchpad/wheel-up burst at scrollTop <= 0)
  $effect(() => {
    const el = scrollEl;
    if (!el || activeTab !== 'library') { libPullPx = 0; return; }
    let pullActive = false;
    let pullStartY = 0;
    let wheelAccum = 0;
    let wheelTimer: number | undefined;
    const PULL_THRESHOLD = 72;
    const WHEEL_THRESHOLD = 220;

    const isInteractive = (target: EventTarget | null) =>
      Boolean((target as HTMLElement | null)?.closest('button, input, select, textarea, a'));

    const onPointerDown = (e: PointerEvent) => {
      if (e.button !== 0 || isInteractive(e.target) || el.scrollTop > 0) return;
      pullActive = true;
      pullStartY = e.clientY;
    };
    const onPointerMove = (e: PointerEvent) => {
      if (!pullActive) return;
      if (el.scrollTop > 0) { pullActive = false; libPullPx = 0; return; }
      const dy = e.clientY - pullStartY;
      libPullPx = dy > 0 ? Math.min(96, dy * 0.65) : 0;
    };
    const onPointerEnd = () => {
      if (!pullActive) return;
      pullActive = false;
      if (libPullPx >= PULL_THRESHOLD) {
        void refreshLibrary(false);
      } else {
        libPullPx = 0;
      }
    };
    const onTouchStart = (e: TouchEvent) => {
      if (e.touches.length !== 1 || isInteractive(e.target) || el.scrollTop > 0) return;
      pullActive = true;
      pullStartY = e.touches[0].clientY;
    };
    const onTouchMove = (e: TouchEvent) => {
      if (!pullActive || e.touches.length !== 1) return;
      if (el.scrollTop > 0) { pullActive = false; libPullPx = 0; return; }
      const dy = e.touches[0].clientY - pullStartY;
      libPullPx = dy > 0 ? Math.min(96, dy * 0.65) : 0;
    };
    const onWheel = (e: WheelEvent) => {
      if (el.scrollTop > 0 || e.deltaY >= 0) {
        wheelAccum = 0;
        if (libPullPx > 0 && !pullActive) libPullPx = 0;
        return;
      }
      wheelAccum += -e.deltaY;
      libPullPx = Math.min(96, wheelAccum * 0.35);
      if (wheelTimer) clearTimeout(wheelTimer);
      if (wheelAccum >= WHEEL_THRESHOLD) {
        wheelAccum = 0;
        void refreshLibrary(false);
        return;
      }
      wheelTimer = window.setTimeout(() => {
        wheelAccum = 0;
        if (!pullActive) libPullPx = 0;
      }, 280);
    };

    el.addEventListener('pointerdown', onPointerDown, { passive: true });
    window.addEventListener('pointermove', onPointerMove, { passive: true });
    window.addEventListener('pointerup', onPointerEnd, { passive: true });
    window.addEventListener('pointercancel', onPointerEnd, { passive: true });
    el.addEventListener('touchstart', onTouchStart, { passive: true });
    el.addEventListener('touchmove', onTouchMove, { passive: true });
    el.addEventListener('touchend', onPointerEnd, { passive: true });
    el.addEventListener('wheel', onWheel, { passive: true });
    return () => {
      if (wheelTimer) clearTimeout(wheelTimer);
      el.removeEventListener('pointerdown', onPointerDown);
      window.removeEventListener('pointermove', onPointerMove);
      window.removeEventListener('pointerup', onPointerEnd);
      window.removeEventListener('pointercancel', onPointerEnd);
      el.removeEventListener('touchstart', onTouchStart);
      el.removeEventListener('touchmove', onTouchMove);
      el.removeEventListener('touchend', onPointerEnd);
      el.removeEventListener('wheel', onWheel);
    };
  });

  const hiddenNsfwCount = $derived.by(() => {
    if (showNsfw) return 0;
    return allExtensionsForMedia.filter((e) => e.isNsfw && extMatchesEnabledLangs(e.lang, enabledExtLangs)).length;
  });
  const hiddenNsfwOtherLangsCount = $derived.by(() => {
    if (!showNsfw) return 0;
    return allExtensionsForMedia.filter((e) => e.isNsfw && !extMatchesEnabledLangs(e.lang, enabledExtLangs)).length;
  });

  // Merge all cached catalogs for current mediaType cleanly
  const allExtensionsForMedia = $derived.by(() => {
    const out: RepoExtension[] = [];
    const seen = new Set<string>();
    for (const cat of cachedCatalogs ?? []) {
      if ((cat.mediaType || 'manga') !== mediaTab) continue;
      for (const e of cat.extensions ?? []) {
        const key = `${cat.repoUrl}::${e.pkgName}`;
        if (!seen.has(key)) {
          seen.add(key);
          out.push({ ...e, repoName: e.repoName || cat.name, repoUrl: e.repoUrl || cat.repoUrl });
        }
      }
    }
    return out;
  });

  const installedByPkg = $derived.by(() => {
    const map = new Map<string, InstalledExt>();
    for (const ex of installed) map.set(ex.pkgName, ex);
    return map;
  });

  const repoSigningKeyByUrl = $derived.by(() => {
    const map = new Map<string, string>();
    for (const cat of cachedCatalogs ?? []) {
      if (cat.repoUrl) map.set(cat.repoUrl, (cat.signingKey || '').trim().toLowerCase());
    }
    return map;
  });

  function isExtInstalledCompatible(ext: RepoExtension, inst: InstalledExt | undefined): boolean {
    if (!inst) return false;
    if (inst.isDebuggable) return false;
    const instSig = (inst.signatureSha256 || '').trim().toLowerCase();
    const repoSig = (repoSigningKeyByUrl.get(ext.repoUrl) || '').trim().toLowerCase();
    if (repoSig && instSig) return instSig === repoSig;
    if (inst.installOrigin === 'manual_local') return false;
    if (ext.repoUrl && inst.repoUrl) return inst.repoUrl === ext.repoUrl;
    return false;
  }

  function installedOriginBadge(inst: InstalledExt | undefined): string {
    if (!inst) return '';
    if (inst.isDebuggable) return 'DEV';
    if (inst.installOrigin === 'manual_local') return 'MANUAL';
    const instSig = (inst.signatureSha256 || '').trim().toLowerCase();
    const repoSig = (repoSigningKeyByUrl.get(inst.repoUrl) || '').trim().toLowerCase();
    if (repoSig && instSig && instSig !== repoSig) return 'ASSINATURA DIFERENTE';
    return '';
  }

  const availableExtLangs = $derived.by(() => {
    const counts = new Map<string, number>();
    for (const e of allExtensionsForMedia) {
      if (!showNsfw && e.isNsfw) continue;
      const code = canonicalizeLang(e.lang);
      counts.set(code, (counts.get(code) ?? 0) + 1);
    }
    return Array.from(counts.entries())
      .map(([code, count]) => ({ code, count, label: langDisplayName(code) }))
      .sort((a, b) => {
        if (a.code === 'pt-BR') return -1;
        if (b.code === 'pt-BR') return 1;
        if (a.code === 'all') return -1;
        if (b.code === 'all') return 1;
        return b.count - a.count;
      });
  });

  const availableReposForMedia = $derived.by(() => {
    const map = new Map<string, { repoUrl: string; repoName: string; count: number }>();
    for (const e of allExtensionsForMedia) {
      if (!e.repoUrl) continue;
      const cur = map.get(e.repoUrl);
      if (cur) cur.count += 1;
      else map.set(e.repoUrl, { repoUrl: e.repoUrl, repoName: e.repoName || e.repoUrl, count: 1 });
    }
    return Array.from(map.values()).sort((a, b) => a.repoName.localeCompare(b.repoName));
  });

  // FIXED CRITICAL BUG: uses `e.isNsfw` (boolean) instead of nonexistent `e.nsfw === 0`!
  const filteredExtensions = $derived.by(() => {
    const q = extSearch.trim();
    const activeLangs = enabledExtLangsByMedia[mediaTab] || enabledExtLangs;
    return allExtensionsForMedia.filter((e) => {
      if ((!showNsfw || extContentRating === 'safe') && e.isNsfw) return false;
      if (extRepoFilter && e.repoUrl !== extRepoFilter) return false;
      if (!extMatchesEnabledLangs(e.lang, activeLangs)) return false;
      if (q && !matchesSourceSearch(q, e.name, e.pkgName, e.lang, langDisplayName(e.lang), e.repoName || '')) return false;
      return true;
    });
  });

  // R22: Keep ALL installed extensions visible regardless of language filter changes!
  const installedExtensionsFiltered = $derived.by(() => {
    const q = extSearch.trim();
    const repoMatches = allExtensionsForMedia.filter((e) => {
      if ((!showNsfw || extContentRating === 'safe') && e.isNsfw) return false;
      if (extRepoFilter && e.repoUrl !== extRepoFilter) return false;
      if (q && !matchesSourceSearch(q, e.name, e.pkgName, e.lang, langDisplayName(e.lang), e.repoName || '')) return false;
      return true;
    });
    const compatItems = repoMatches.filter((e) => isExtInstalledCompatible(e, installedByPkg.get(e.pkgName)));
    const coveredPkgs = new Set(compatItems.map((e) => e.pkgName));
    const localOrDivergent = installedForMedia
      .filter((inst) => !coveredPkgs.has(inst.pkgName))
      .filter((inst) => {
        if ((!showNsfw || extContentRating === 'safe') && inst.isNsfw) return false;
        if (extRepoFilter && inst.repoUrl !== extRepoFilter) return false;
        const langCode = inst.sources?.[0]?.lang || 'all';
        if (q && !matchesSourceSearch(q, inst.name, inst.pkgName, langCode, langDisplayName(langCode), inst.repoUrl || '')) return false;
        return true;
      })
      .map((inst): RepoExtension => ({
        name: inst.name,
        pkgName: inst.pkgName,
        apkUrl: '',
        iconUrl: inst.iconUrl || '',
        versionName: inst.versionName,
        versionCode: inst.versionCode,
        lang: inst.sources?.[0]?.lang || 'all',
        isNsfw: !!inst.isNsfw,
        isPrivate: false,
        repoUrl: inst.repoUrl,
        repoName: inst.isDebuggable ? 'Build de desenvolvimento' : (inst.installOrigin === 'manual_local' ? 'Instalada manualmente' : 'Instalada'),
        mediaType: inst.mediaType || mediaTab,
        sources: inst.sources || [],
      }));
    return [...localOrDivergent, ...compatItems];
  });

  function parseSemverParts(raw: string): number[] | null {
    const clean = (raw || '').trim().replace(/^[vV]/, '').split(/[-+]/)[0];
    if (!clean) return null;
    const parts = clean.split('.').map((p) => (/^\d+$/.test(p.trim()) ? Number(p.trim()) : NaN));
    return parts.length > 0 && parts.every((n) => Number.isFinite(n) && n >= 0) ? parts : null;
  }

  function isNewerExtensionVersion(instVc: number, instVn: string, availVc: number, availVn: string): boolean {
    const iv = (instVn || '').trim();
    const av = (availVn || '').trim();
    if (iv && av) {
      if (iv === av) return false;
      const ip = parseSemverParts(iv);
      const ap = parseSemverParts(av);
      if (ip && ap) {
        const maxLen = Math.max(ip.length, ap.length);
        for (let i = 0; i < maxLen; i++) {
          const aVal = ap[i] ?? 0;
          const iVal = ip[i] ?? 0;
          if (aVal !== iVal) return aVal > iVal;
        }
        return false;
      }
    }
    if (availVc >= 100000 && instVc < 100000 && availVc % 100000 === instVc) return false;
    return availVc > instVc;
  }

  const updatesExtensionsFiltered = $derived.by(() => {
    const q = extSearch.trim();
    return allExtensionsForMedia.filter((e) => {
      if ((!showNsfw || extContentRating === 'safe') && e.isNsfw) return false;
      if (extRepoFilter && e.repoUrl !== extRepoFilter) return false;
      if (q && !matchesSourceSearch(q, e.name, e.pkgName, e.lang, langDisplayName(e.lang), e.repoName || '')) return false;
      const inst = installedByPkg.get(e.pkgName);
      if (!isExtInstalledCompatible(e, inst) || !inst) return false;
      return isNewerExtensionVersion(inst.versionCode, inst.versionName, e.versionCode, e.versionName);
    });
  });

  // FIXED CRITICAL BUG (Sec. 8): NEVER slice before grouping by language!
  // ALL eligible extensions are grouped with TRUE total counts and remain reachable via normal scrolling.
  // Adendo 11: keep official catalog entry visible when only a debug/different-signature local build is installed!
  const availableExtensionsGrouped = $derived.by(() => {
    const avail = filteredExtensions.filter((e) => !isExtInstalledCompatible(e, installedByPkg.get(e.pkgName)));
    const groups = new Map<string, { label: string; items: RepoExtension[] }>();
    for (const e of avail) {
      if (extGroupByRepo) {
        const k = e.repoUrl || 'unknown';
        const label = e.repoName || e.repoUrl || 'Repositório';
        const cur = groups.get(k);
        if (cur) cur.items.push(e);
        else groups.set(k, { label, items: [e] });
      } else {
        const k = canonicalizeLang(e.lang);
        const cur = groups.get(k);
        if (cur) cur.items.push(e);
        else groups.set(k, { label: langDisplayName(k), items: [e] });
      }
    }
    const list = Array.from(groups.entries()).map(([key, val]) => ({
      lang: key,
      label: val.label,
      items: val.items,
    }));
    if (extGroupByRepo) {
      return list.sort((a, b) => a.label.localeCompare(b.label));
    }
    return list.sort((a, b) => {
      if (a.lang === 'pt-BR') return -1;
      if (b.lang === 'pt-BR') return 1;
      if (a.lang === 'pt' || a.lang === 'pt-PT') return -1;
      if (b.lang === 'pt' || b.lang === 'pt-PT') return 1;
      if (a.lang === 'all') return -1;
      if (b.lang === 'all') return 1;
      return b.items.length - a.items.length;
    });
  });

  function extGroupCollapseKey(groupKey: string): string {
    return `${mediaTab}:${extGroupByRepo ? 'repo' : 'lang'}:${groupKey}`;
  }

  function isExtGroupCollapsed(groupKey: string): boolean {
    return Boolean(collapsedExtGroups[extGroupCollapseKey(groupKey)]);
  }

  function toggleExtGroupCollapsed(groupKey: string) {
    const k = extGroupCollapseKey(groupKey);
    collapsedExtGroups = { ...collapsedExtGroups, [k]: !collapsedExtGroups[k] };
    void saveSetting('ext.collapsedGroups', collapsedExtGroups);
  }

  function setAllExtGroupsCollapsed(collapse: boolean) {
    const next = { ...collapsedExtGroups };
    for (const g of availableExtensionsGrouped) {
      next[extGroupCollapseKey(g.lang)] = collapse;
    }
    collapsedExtGroups = next;
    void saveSetting('ext.collapsedGroups', collapsedExtGroups);
  }

  // Window rendered available items without imposing any artificial cap; section headers show true totals.
  const windowedAvailableGroups = $derived.by(() => {
    let remaining = extVisibleLimit;
    const out: Array<{ lang: string; label: string; total: number; collapsed: boolean; items: RepoExtension[] }> = [];
    for (const g of availableExtensionsGrouped) {
      const collapsed = isExtGroupCollapsed(g.lang);
      if (collapsed) {
        out.push({ lang: g.lang, label: g.label, total: g.items.length, collapsed: true, items: [] });
        continue;
      }
      if (remaining <= 0) break;
      const slice = g.items.slice(0, remaining);
      remaining -= slice.length;
      out.push({ lang: g.lang, label: g.label, total: g.items.length, collapsed: false, items: slice });
    }
    return out;
  });

  const renderedAvailableCount = $derived(
    windowedAvailableGroups.reduce((acc, g) => acc + g.items.length, 0)
  );

  const visibleUncollapsedTotal = $derived(
    availableExtensionsGrouped.reduce((acc, g) => acc + (isExtGroupCollapsed(g.lang) ? 0 : g.items.length), 0)
  );

  const totalAvailableUninstalled = $derived(
    filteredExtensions.filter((e) => !isExtInstalledCompatible(e, installedByPkg.get(e.pkgName))).length
  );

  // Batch install dynamic counts (not yet installed, matching current media & NSFW setting)
  const batchLangOptions = $derived.by(() => {
    const counts = new Map<string, number>();
    for (const e of allExtensionsForMedia) {
      if (!showNsfw && e.isNsfw) continue;
      if (isExtInstalledCompatible(e, installedByPkg.get(e.pkgName))) continue;
      const code = canonicalizeLang(e.lang);
      counts.set(code, (counts.get(code) ?? 0) + 1);
    }
    return Array.from(counts.entries())
      .map(([code, count]) => ({ code, count, label: langDisplayName(code) }))
      .sort((a, b) => {
        if (a.code === 'pt-BR') return -1;
        if (b.code === 'pt-BR') return 1;
        return b.count - a.count;
      });
  });

  const batchSelectedCount = $derived.by(() => {
    let sum = 0;
    for (const opt of batchLangOptions) {
      if (batchSelectedLangs[opt.code]) sum += opt.count;
    }
    return sum;
  });

  // STRICT mediaTab separation (Section 13): NEVER show Manga extensions inside Anime -> Fontes or Novel -> Fontes!
  const installedForMedia = $derived.by(() =>
    installed.filter((ex) => {
      const mt = ex.mediaType
        || (ex.pkgName.toLowerCase().includes('animeextension') || (ex.repoUrl || '').toLowerCase().includes('anime-extensoes') ? 'anime'
        : (ex.repoUrl || '').toLowerCase().includes('novel-extensoes') || ex.extClass === 'novel-js' ? 'novel'
        : 'manga');
      return mt === mediaTab;
    })
  );

  function srcMatchesLangFilter(rawLang: string, selectedLangs: string[]): boolean {
    if (!selectedLangs || selectedLangs.includes('*')) return true;
    const eff = selectedLangs.filter((x) => x !== '__multi_off__');
    if (eff.length === 0) return false;
    const multiOff = selectedLangs.includes('__multi_off__');
    const c = canonicalizeLang(rawLang || 'all');
    const effCanon = eff.map((x) => canonicalizeLang(x));
    if (effCanon.includes(c)) {
      if (c === 'all' && multiOff) return false;
      return true;
    }
    return false;
  }

  function toggleSrcFilterLang(code: string) {
    const mt = mediaTab;
    const availCodes = srcFilterAvailableLangs.map((x) => x.code);
    const cur = srcFilterLangsByMedia[mt] || (mt === 'streaming' ? ['*'] : defaultEnabledExtLangs('pt-BR'));
    const canon = canonicalizeLang(code);
    const expanded = cur.includes('*') ? [...availCodes] : [...cur];
    const wasOn = expanded.map((x) => (x === '__multi_off__' ? x : canonicalizeLang(x))).includes(canon) && !(canon === 'all' && expanded.includes('__multi_off__'));
    const next = expanded.filter((x) => x !== '*' && (x === '__multi_off__' || canonicalizeLang(x) !== canon));
    if (wasOn) {
      if (canon === 'all') next.push('__multi_off__');
    } else {
      next.push(canon);
      const idxOff = next.indexOf('__multi_off__');
      if (canon === 'all' && idxOff >= 0) next.splice(idxOff, 1);
    }
    srcFilterLangsByMedia = { ...srcFilterLangsByMedia, [mt]: next };
    saveSetting(`src.filter.langs.${mt}`, next);
  }

  function toggleSrcHidden(sourceId: string) {
    const mt = mediaTab;
    const cur = srcHiddenByMedia[mt] || [];
    const next = cur.includes(sourceId) ? cur.filter((x) => x !== sourceId) : [...cur, sourceId];
    srcHiddenByMedia = { ...srcHiddenByMedia, [mt]: next };
    saveSetting(`src.filter.hidden.${mt}`, next);
  }

  function setSrcSortMode(mode: string) {
    const mt = mediaTab;
    srcSortByMedia = { ...srcSortByMedia, [mt]: mode };
    saveSetting(`src.filter.sort.${mt}`, mode);
  }

  function resetSrcFilterForMedia(mt: string = mediaTab) {
    const defLangs = mt === 'streaming' ? ['*'] : defaultEnabledExtLangs('pt-BR');
    srcFilterLangsByMedia = { ...srcFilterLangsByMedia, [mt]: defLangs };
    srcHiddenByMedia = { ...srcHiddenByMedia, [mt]: [] };
    srcSortByMedia = { ...srcSortByMedia, [mt]: 'name_asc' };
    saveSetting(`src.filter.langs.${mt}`, defLangs);
    saveSetting(`src.filter.hidden.${mt}`, []);
    saveSetting(`src.filter.sort.${mt}`, 'name_asc');
    if (mt === 'streaming') {
      srcStreamingFormats = ['Stremio', 'CloudStream', 'Nuvio JS'];
      saveSetting('src.filter.formats.streaming', srcStreamingFormats);
    }
  }

  const allowNsfwContent = $derived(showNsfw && extContentRating !== 'safe');

  const installedSourcesAllForMedia = $derived.by(() => {
    const rows: { pkgName: string; sourceId: string; name: string; lang: string; baseUrl: string; iconUrl: string; mediaType: string; isNsfw: boolean; supportsLatest: boolean }[] = [];
    for (const ex of installedForMedia) {
      for (const s of ex.sources) {
        rows.push({
          pkgName: ex.pkgName,
          sourceId: s.id,
          name: s.name,
          lang: s.lang,
          baseUrl: s.baseUrl,
          iconUrl: ex.iconUrl || '',
          mediaType: ex.mediaType || mediaTab,
          isNsfw: Boolean(ex.isNsfw),
          supportsLatest: (s as any).supportsLatest !== false,
        });
      }
    }
    return rows;
  });

  const installedSourcesAllowedForMedia = $derived(
    installedSourcesAllForMedia.filter((s) => allowNsfwContent || !s.isNsfw)
  );

  const srcFilterAvailableLangs = $derived.by(() => {
    const counts = new Map<string, number>();
    if (mediaTab === 'streaming') {
      for (const c of ['pt-BR', 'pt', 'en', 'es', 'all']) counts.set(c, 0);
    } else {
      for (const s of installedSourcesAllowedForMedia) {
        const c = canonicalizeLang(s.lang || 'all');
        counts.set(c, (counts.get(c) ?? 0) + 1);
      }
    }
    return Array.from(counts.entries())
      .map(([code, count]) => ({ code, count, label: langDisplayName(code) }))
      .sort((a, b) => {
        if (a.code === 'pt-BR') return -1;
        if (b.code === 'pt-BR') return 1;
        if (a.code === 'all') return -1;
        if (b.code === 'all') return 1;
        return b.count - a.count || a.label.localeCompare(b.label);
      });
  });

  type SourceListRow = {
    pkgName: string;
    sourceId: string;
    name: string;
    lang: string;
    baseUrl: string;
    iconUrl: string;
    mediaType: string;
    isNsfw: boolean;
    supportsLatest: boolean;
    isBuiltin?: boolean;
    builtinKind?: 'local' | 'telegram';
  };

  const builtinSourcesForMedia = $derived.by<SourceListRow[]>(() => {
    const localId = mediaTab === 'anime' ? '9876543211' : '0';
    return [
      {
        pkgName: '__builtin_local__',
        sourceId: localId,
        name: t.localSource || 'Fonte local',
        lang: 'other',
        baseUrl: '',
        iconUrl: '',
        mediaType: mediaTab,
        isNsfw: false,
        supportsLatest: false,
        isBuiltin: true,
        builtinKind: 'local',
      },
      {
        pkgName: '__builtin_telegram__',
        sourceId: '9876543210',
        name: 'Telegram',
        lang: 'other',
        baseUrl: '',
        iconUrl: '',
        mediaType: mediaTab,
        isNsfw: false,
        supportsLatest: false,
        isBuiltin: true,
        builtinKind: 'telegram',
      },
    ];
  });

  const installedSourcesList = $derived.by<SourceListRow[]>(() => {
    const q = srcSearch.trim();
    const langs = srcFilterLangsByMedia[mediaTab] || defaultEnabledExtLangs('pt-BR');
    const hidden = new Set(srcHiddenByMedia[mediaTab] || []);
    const sortMode = srcSortByMedia[mediaTab] || 'name_asc';
    const onlineRows: SourceListRow[] = installedSourcesAllowedForMedia.filter((s) => {
      if (hidden.has(s.sourceId)) return false;
      if (!srcMatchesLangFilter(s.lang, langs)) return false;
      if (q && !matchesSourceSearch(q, s.name, s.pkgName, s.lang, langDisplayName(s.lang))) return false;
      return true;
    });
    const builtinRows = builtinSourcesForMedia.filter((b) => {
      if (hidden.has(b.sourceId)) return false;
      if (q && !matchesSourceSearch(q, b.name, b.builtinKind || '', b.lang, langDisplayName(b.lang))) return false;
      return true;
    });
    const rows = [...onlineRows, ...builtinRows];
    if (sortMode === 'name_desc') return [...rows].sort((a, b) => b.name.localeCompare(a.name));
    if (sortMode === 'lang_asc') return [...rows].sort((a, b) => canonicalizeLang(a.lang).localeCompare(canonicalizeLang(b.lang)) || a.name.localeCompare(b.name));
    return [...rows].sort((a, b) => a.name.localeCompare(b.name));
  });

  // R22: Grouped view sections (Última usada, Fixadas, remaining by language or flat)
  const sourcesDisplaySections = $derived.by(() => {
    const rows = installedSourcesList;
    if (rows.length === 0) return [];
    const lastId = lastUsedSourceByMedia[mediaTab] || '';
    const pinnedSet = new Set(pinnedSourcesByMedia[mediaTab] || []);
    const sortMode = srcSortByMedia[mediaTab] || 'name_asc';
    const sections: Array<{ key: string; label: string; items: typeof rows }> = [];
    const lastItem = lastId ? rows.find((r) => r.sourceId === lastId) : undefined;
    if (lastItem) {
      sections.push({ key: 'last', label: 'Última usada', items: [lastItem] });
    }
    const pinnedItems = rows.filter((r) => pinnedSet.has(r.sourceId) && r.sourceId !== lastItem?.sourceId);
    if (pinnedItems.length > 0) {
      sections.push({ key: 'pinned', label: 'Fixadas', items: pinnedItems });
    }
    const rest = rows.filter((r) => !pinnedSet.has(r.sourceId) && r.sourceId !== lastItem?.sourceId);
    if (rest.length > 0) {
      if (sortMode === 'name_desc') {
        sections.push({ key: 'all', label: 'Fontes', items: rest });
      } else {
        const byLang = new Map<string, typeof rows>();
        for (const r of rest) {
          const code = r.lang === 'other' ? 'other' : canonicalizeLang(r.lang || 'all');
          const arr = byLang.get(code) ?? [];
          arr.push(r);
          byLang.set(code, arr);
        }
        const sortedLangs = Array.from(byLang.entries()).sort(([a], [b]) => {
          if (a === 'pt-BR') return -1;
          if (b === 'pt-BR') return 1;
          if (a === 'pt' || a === 'pt-PT') return -1;
          if (b === 'pt' || b === 'pt-PT') return 1;
          if (a === 'all') return -1;
          if (b === 'all') return 1;
          if (a === 'other') return 1;
          if (b === 'other') return -1;
          return langDisplayName(a).localeCompare(langDisplayName(b));
        });
        for (const [code, items] of sortedLangs) {
          sections.push({
            key: `lang:${code}`,
            label: code === 'other' ? (t.otherLang || 'Outras') : langDisplayName(code),
            items,
          });
        }
      }
    }
    return sections;
  });

  const hiddenSourcesByRatingCount = $derived.by(() => {
    if (mediaTab === 'streaming' || allowNsfwContent) return 0;
    return installedSourcesAllForMedia.filter((s) => s.isNsfw).length;
  });

  const hiddenSourcesManualCount = $derived.by(() => {
    if (mediaTab === 'streaming') return 0;
    const hidden = new Set(srcHiddenByMedia[mediaTab] || []);
    return installedSourcesAllowedForMedia.filter((s) => hidden.has(s.sourceId)).length;
  });

  const hiddenSourcesByLangCount = $derived.by(() => {
    if (mediaTab === 'streaming') return 0;
    const langs = srcFilterLangsByMedia[mediaTab] || defaultEnabledExtLangs('pt-BR');
    const hidden = new Set(srcHiddenByMedia[mediaTab] || []);
    return installedSourcesAllowedForMedia.filter((s) => !hidden.has(s.sourceId) && !srcMatchesLangFilter(s.lang, langs)).length;
  });

  const totalHiddenSourcesCount = $derived(
    hiddenSourcesByRatingCount + hiddenSourcesManualCount + hiddenSourcesByLangCount
  );

  const srcFilterActiveCount = $derived.by(() => {
    const hiddenN = hiddenSourcesManualCount;
    const sortMode = srcSortByMedia[mediaTab] || 'name_asc';
    const fmtChanged = mediaTab === 'streaming' && srcStreamingFormats.length < 3 ? 1 : 0;
    const langs = srcFilterLangsByMedia[mediaTab];
    const langChanged = mediaTab === 'streaming' ? Boolean(langs && !langs.includes('*')) : Boolean(langs && langs.length > 0 && (langs.includes('__multi_off__') || hiddenSourcesByLangCount > 0));
    return hiddenN + (sortMode !== 'name_asc' ? 1 : 0) + fmtChanged + (langChanged ? 1 : 0);
  });

  // R22: O(N) batched icon loader with concurrency 6 (avoids O(N²) effect storm on 50-100+ extensions!)
  $effect(() => {
    const pending = installed
      .map((ex) => ex.pkgName)
      .filter((pkg) => pkg && !iconFetchAttempted.has(pkg) && !sourceIconCache[pkg]);
    if (pending.length === 0 || iconWorkerRunning) return;
    iconWorkerRunning = true;
    const queue = [...pending];
    for (const pkg of queue) iconFetchAttempted.add(pkg);
    const batch: Record<string, string> = {};
    let cursor = 0;
    const flushBatch = () => {
      const keys = Object.keys(batch);
      if (keys.length === 0) return;
      sourceIconCache = { ...sourceIconCache, ...batch };
      for (const k of keys) delete batch[k];
    };
    const worker = async () => {
      while (cursor < queue.length) {
        const pkgName = queue[cursor++];
        if (!pkgName) continue;
        try {
          const dataUrl = await invoke<string>('get_installed_extension_icon', { pkgName });
          if (dataUrl) batch[pkgName] = dataUrl;
        } catch {}
        if (Object.keys(batch).length >= 8) flushBatch();
      }
    };
    void Promise.all(Array.from({ length: Math.min(6, queue.length) }, () => worker())).finally(() => {
      flushBatch();
      iconWorkerRunning = false;
    });
  });

  // Visibility & reduced-motion guard
  $effect(() => {
    const onVis = () => {
      motionPaused = document.hidden;
    };
    document.addEventListener('visibilitychange', onVis);
    const mq = window.matchMedia?.('(prefers-reduced-motion: reduce)');
    if (mq?.matches) motionPaused = true;
    const onMq = (ev: MediaQueryListEvent) => (motionPaused = ev.matches);
    mq?.addEventListener?.('change', onMq);
    return () => {
      document.removeEventListener('visibilitychange', onVis);
      mq?.removeEventListener?.('change', onMq);
    };
  });

  // Keyboard shortcuts + Mouse4/Mouse5 navigation history (Adendo 03 #1)
  function snapshotNav(): NavSnapshot {
    return {
      activeTab,
      mediaTab,
      browseTab,
      moreSection,
      settingsCategory,
      activeSourceId,
      activeExtPkg,
      activeSourceName,
      selectedWork,
      showWorkDetail,
      workOriginTab,
      selectedLibCat,
      libSearch,
      libFilters: { ...libFilters },
      browseQuery,
      srcSearch,
      extSearch,
      historySearch,
      sourceMode,
      sourceFilters: sourceFilters.length > 0 ? JSON.parse(JSON.stringify(sourceFilters)) : [],
      showSourceFilters,
      scrollTop: scrollEl?.scrollTop ?? 0,
      searchPage,
      searchHasNextPage,
      visibleSearchCount,
    };
  }

  function navSnapshotsEqual(a: NavSnapshot, b: NavSnapshot): boolean {
    return (
      a.activeTab === b.activeTab &&
      a.mediaTab === b.mediaTab &&
      a.browseTab === b.browseTab &&
      a.moreSection === b.moreSection &&
      a.settingsCategory === b.settingsCategory &&
      a.activeSourceId === b.activeSourceId &&
      a.activeExtPkg === b.activeExtPkg &&
      (a.selectedWork?.url ?? '') === (b.selectedWork?.url ?? '') &&
      a.showWorkDetail === b.showWorkDetail &&
      a.selectedLibCat === b.selectedLibCat &&
      a.libSearch === b.libSearch &&
      a.browseQuery === b.browseQuery &&
      a.sourceMode === b.sourceMode &&
      a.libFilters.downloaded === b.libFilters.downloaded &&
      a.libFilters.unread === b.libFilters.unread &&
      a.libFilters.started === b.libFilters.started &&
      a.libFilters.bookmarked === b.libFilters.bookmarked &&
      a.libFilters.completed === b.libFilters.completed &&
      a.libFilters.tracked === b.libFilters.tracked
    );
  }

  function applyNavSnap(s: NavSnapshot) {
    activeTab = s.activeTab;
    mediaTab = s.mediaTab;
    browseTab = s.browseTab;
    moreSection = s.moreSection;
    settingsCategory = s.settingsCategory;
    activeSourceId = s.activeSourceId;
    activeExtPkg = s.activeExtPkg;
    activeSourceName = s.activeSourceName;
    selectedWork = s.selectedWork;
    showWorkDetail = s.showWorkDetail;
    workOriginTab = s.workOriginTab;
    selectedLibCat = s.selectedLibCat;
    libSearch = s.libSearch;
    libFilters = { ...s.libFilters };
    browseQuery = s.browseQuery;
    srcSearch = s.srcSearch;
    extSearch = s.extSearch;
    historySearch = s.historySearch;
    sourceMode = s.sourceMode;
    sourceFilters = s.sourceFilters.length > 0 ? JSON.parse(JSON.stringify(s.sourceFilters)) : [];
    showSourceFilters = s.showSourceFilters;
    if (s.activeSourceId && !s.showWorkDetail) {
      const snapFilterSig = hasActiveFilterChanges(sourceFilters, defaultSourceFilters) ? JSON.stringify(sourceFilters) : '';
      const snapKey = `${s.mediaTab}::${s.activeExtPkg}::${s.activeSourceId}::${s.sourceMode}::${s.browseQuery}::${snapFilterSig}`;
      const catSnap = catalogSnapshots.get(snapKey);
      if (catSnap && catSnap.results.length > 0) {
        searchResults = catSnap.results;
        searchPage = catSnap.page;
        searchHasNextPage = catSnap.hasNextPage;
        visibleSearchCount = Math.max(s.visibleSearchCount ?? 60, catSnap.results.length);
      }
    }
    const targetScroll = s.scrollTop;
    if (s.showWorkDetail && s.selectedWork) {
      const sw = s.selectedWork;
      if ((sw.contentType || s.mediaTab) === 'streaming') {
        void openStreamingLibraryWork(sw as LibraryItem);
      } else {
        void openWorkDetails(sw, false, true);
      }
    }
    tick().then(() => requestAnimationFrame(() => {
      if (scrollEl) scrollEl.scrollTop = targetScroll;
      requestAnimationFrame(() => {
        if (scrollEl && Math.abs(scrollEl.scrollTop - targetScroll) > 4) {
          scrollEl.scrollTop = targetScroll;
        }
      });
    }));
  }

  function pushNavHistory() {
    const snap = snapshotNav();
    const top = navHistory[navHistory.length - 1];
    if (top && navSnapshotsEqual(top, snap)) {
      top.scrollTop = snap.scrollTop;
      return;
    }
    navHistory.push(snap);
    if (navHistory.length > 50) navHistory.shift();
    navForward = [];
  }

  // AD03-08: Unified global overlay dismissal stack (capture-phase Esc consumes strictly ONE top layer per press!)
  function dismissTopOverlay(): boolean {
    if (typeof document !== 'undefined') {
      const openSelect = document.querySelector<HTMLElement>('.nox-dd.open');
      if (openSelect) {
        openSelect.querySelector<HTMLButtonElement>('.nox-dd-trigger')?.click();
        return true;
      }
      if (document.fullscreenElement) {
        document.exitFullscreen?.().catch(() => {});
        return true;
      }
    }
    if (showWorkDetail && workDetailRef?.dismissOverlay?.()) {
      return true;
    }
    if (!showWorkDetail && activeTab === 'browse' && browseTab === 'sources' && mediaTab === 'streaming' && streamingViewRef?.handleEscape?.()) {
      return true;
    }
    // Priority 1: popovers / dropdown menus / context menus / child dialogs
    if (showExtMenu) { showExtMenu = false; return true; }
    if (showYokaiOverflow) { showYokaiOverflow = false; return true; }
    if (sourceContextMenu) { sourceContextMenu = null; return true; }
    if (extPendingRemove) { extPendingRemove = null; return true; }
    if (showSourceFilters) { showSourceFilters = false; return true; }
    if (historyCtxItem) { historyCtxItem = null; return true; }
    if (libShowBatchMoveModal) { libShowBatchMoveModal = false; return true; }
    if (libShowCustomCoverModal) { libShowCustomCoverModal = null; return true; }
    if (libShowBatchRemoveModal) { libShowBatchRemoveModal = false; return true; }
    if (libCtxItem) { libCtxItem = null; return true; }
    if (migrateTarget) { migrateTarget = null; return true; }
    if (activeTab === 'more' && moreSection === 'settings' && settingsBackHandler?.()) {
      return true;
    }
    // Priority 2: confirmation / pick / settings dialogs & modals (topmost first)
    if (showShowcaseModal) { showShowcaseModal = false; return true; }
    if (showCategoryPopup) { showCategoryPopup = false; return true; }
    if (showBatchUninstallModal) { showBatchUninstallModal = false; return true; }
    if (showBatchModal) { showBatchModal = false; return true; }
    if (showPickCatModal) { showPickCatModal = false; return true; }
    if (showSavedSearchesModal) { showSavedSearchesModal = false; return true; }
    if (showReleaseCalendarModal) { showReleaseCalendarModal = false; return true; }
    if (showDuplicatesModal) { showDuplicatesModal = false; return true; }
    if (showImportLocalModal) { showImportLocalModal = false; return true; }
    if (showRepoModal) { showRepoModal = false; return true; }
    if (showLangFilterModal) { showLangFilterModal = false; return true; }
    if (showInstalledSourcesFilterModal) { showInstalledSourcesFilterModal = false; return true; }
    if (showGlobalSearchModal) { showGlobalSearchModal = false; return true; }
    if (showLibSettings) { showLibSettings = false; return true; }
    if (showSyncHelp) { showSyncHelp = false; return true; }
    if (showTrackerModal) { showTrackerModal = false; return true; }
    if (showStorageOnboarding) { showStorageOnboarding = false; return true; }
    if (syncModalOpen) { syncModalOpen = false; return true; }
    if (settingsModalTarget) {
      // SourceSettingsModal listens for Esc to flush pending drafts before closing
      return true;
    }
    // Priority 3: readers / player
    if (novelReaderOpen) {
      cancelActiveChapterOpen('novel_chapter_content');
      novelReaderOpen = false;
      syncDiscordPresence('nav');
      return true;
    }
    if (activeChapter) {
      cancelActiveChapterOpen('page_list');
      activeChapter = null;
      readerPages = [];
      readerImgSrc = '';
      syncDiscordPresence('nav');
      return true;
    }
    if (playerModalOpen || playerOpenUrl) {
      cancelActiveChapterOpen('anime_videos');
      retriedAnimeForceRefreshKey = '';
      playerModalOpen = false;
      playerResolving = false;
      playerOpenUrl = '';
      playerOpenTitle = '';
      playerEpisodeName = '';
      playerEpisodeUrl = '';
      syncDiscordPresence('nav');
      return true;
    }
    return false;
  }

  function navigateBackContextual() {
    // Priority 1: Close topmost overlay / dialog / menu / child modal
    if (dismissTopOverlay()) return;
    // Priority 2: Exit active selection mode or clear active search query on current screen
    if (extSelectMode) {
      extSelectMode = false;
      extSelectedPkgs = [];
      return;
    }
    if (activeTab === 'more' && moreSection === 'settings' && settingsCategory === 'main' && settingsSearchQuery.trim()) {
      settingsSearchQuery = '';
      return;
    }
    if (activeTab === 'library' && libSelectedIds.size > 0) { clearLibSelection(); return; }
    if (activeTab === 'library' && libSearch.trim()) { libSearch = ''; return; }
    if (activeTab === 'history' && historySearch.trim()) { historySearch = ''; return; }
    if (activeTab === 'browse' && !activeSourceId && browseTab === 'sources' && srcSearch.trim()) { srcSearch = ''; return; }
    if (activeTab === 'browse' && !activeSourceId && (browseTab === 'extensions' || browseTab === 'addons') && extSearch.trim()) { extSearch = ''; return; }
    // Priority 3: Close work details
    if (showWorkDetail || selectedWork) {
      navForward.push(snapshotNav());
      const prev = navHistory.pop();
      if (prev && !(prev.showWorkDetail && (prev.selectedWork?.url ?? '') === (selectedWork?.url ?? ''))) {
        applyNavSnap(prev);
      } else {
        selectedWork = null;
        showWorkDetail = false;
      }
      return;
    }
    // Priority 4: Settings sub-category steps back to Settings main (preserving settingsSearchQuery!)
    if (activeTab === 'more' && moreSection === 'settings' && settingsCategory !== 'main') {
      settingsCategory = 'main';
      return;
    }
    // Priority 5: Pop navigation history stack to true origin screen
    if (navHistory.length > 0) {
      const prev = navHistory.pop()!;
      navForward.push(snapshotNav());
      applyNavSnap(prev);
      return;
    }
    if (activeSourceId) {
      activeSourceId = '';
      return;
    }
    if (activeTab === 'more' && moreSection !== 'root') {
      moreSection = 'root';
      return;
    }
  }

  function navigateForwardContextual() {
    const nxt = navForward.pop();
    if (nxt) {
      navHistory.push(snapshotNav());
      applyNavSnap(nxt);
    }
  }

  // Real Android FetchInterval.kt median calculation shared with WorkDetail.svelte
  const computedUpdateIntervalLabel = $derived.by(() => {
    const ct = (selectedWork?.contentType || mediaTab || 'manga') as 'manga' | 'anime' | 'novel' | 'streaming';
    if (ct === 'streaming' && /movie|filme/i.test(String(selectedWork?.type || ''))) return 'N/A';
    const curUrl = String(selectedWork?.url || '');
    if (workDetailCustomInterval && workDetailCustomInterval.url === curUrl && workDetailCustomInterval.days !== null && workDetailCustomInterval.days > 0) {
      return formatCount(workDetailCustomInterval.days, 'dia', 'dias', locale);
    }
    const normalized = normalizeChapterList(workChapters || [], String(selectedWork?.title || ''), ct);
    const autoDays = computeFetchIntervalDays(normalized);
    return autoDays === null ? 'N/A' : formatCount(autoDays, 'dia', 'dias', locale);
  });

  $effect(() => {
    const onKey = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement | null)?.tagName;
      const inInput = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT';
      if (e.key === 'Escape') {
        if (dismissTopOverlay()) {
          e.preventDefault();
          e.stopPropagation();
        } else {
          navigateBackContextual();
        }
        return;
      }
      if (e.altKey && e.key === 'ArrowLeft') { e.preventDefault(); navigateBackContextual(); return; }
      if (e.altKey && e.key === 'ArrowRight') { e.preventDefault(); navigateForwardContextual(); return; }
      if (e.key === 'F11') {
        e.preventDefault();
        if (document.fullscreenElement) document.exitFullscreen?.().catch(() => {});
        else document.documentElement.requestFullscreen?.().catch(() => {});
        return;
      }
      if (e.ctrlKey && e.key.toLowerCase() === 'f') {
        const inp = (showWorkDetail
          ? document.querySelector<HTMLInputElement>('[data-testid="wd-chapter-search"]')
          : null) ?? document.querySelector<HTMLInputElement>('.search-box input');
        if (inp) { e.preventDefault(); inp.focus(); inp.select(); }
        return;
      }
      if ((e.ctrlKey && e.key.toLowerCase() === 'r') || e.key === 'F5') {
        if (showWorkDetail && selectedWork) { e.preventDefault(); openWorkDetails(selectedWork, true); }
        return;
      }
      if (e.ctrlKey && (e.key === '+' || e.key === '=')) {
        e.preventDefault();
        const order: UiScaleMode[] = ['100', '110', '125', '150', '175', '200'];
        const cur = uiScaleMode === 'auto' ? '100' : uiScaleMode;
        const idx = Math.min(order.length - 1, order.indexOf(cur) + 1);
        uiScaleMode = order[idx]; saveSetting('ui.scaleMode', uiScaleMode);
        return;
      }
      if (e.ctrlKey && e.key === '-') {
        e.preventDefault();
        const order: UiScaleMode[] = ['100', '110', '125', '150', '175', '200'];
        const cur = uiScaleMode === 'auto' ? '100' : uiScaleMode;
        const idx = Math.max(0, order.indexOf(cur) - 1);
        uiScaleMode = order[idx]; saveSetting('ui.scaleMode', uiScaleMode);
        return;
      }
      if (e.ctrlKey && e.key === '0') {
        e.preventDefault();
        uiScaleMode = 'auto'; saveSetting('ui.scaleMode', 'auto');
        return;
      }
      if (!inInput && (e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'a' && activeTab === 'library' && !showWorkDetail && !showLibSettings) {
        e.preventDefault();
        selectAllFilteredLib();
        return;
      }
      if (!inInput && activeChapter && readerPages.length > 0 && readerMode !== 'webtoon' && readerMode !== 'vertical_paged') {
        if (e.key === 'ArrowRight' || e.key === ' ') {
          e.preventDefault();
          nextReaderPage();
        }
        if (e.key === 'ArrowLeft') {
          e.preventDefault();
          prevReaderPage();
        }
      }
    };
    const onMouseBtn = (e: MouseEvent) => {
      if (e.button !== 3 && e.button !== 4) return;
      const now = performance.now();
      if (now - lastMouseNavAt < 120) {
        e.preventDefault();
        e.stopPropagation();
        return;
      }
      lastMouseNavAt = now;
      e.preventDefault();
      e.stopPropagation();
      if (e.button === 3) navigateBackContextual();
      else navigateForwardContextual();
    };
    window.addEventListener('keydown', onKey, true);
    window.addEventListener('mousedown', onMouseBtn, true);
    return () => {
      window.removeEventListener('keydown', onKey, true);
      window.removeEventListener('mousedown', onMouseBtn, true);
    };
  });

  $effect(() => {
    void theme;
    if (accentPrimaryHex || accentSecondaryHex) {
      applyAccentColorsToDocument(accentPrimaryHex || undefined, accentSecondaryHex || undefined);
    }
  });

  // Close transient repo modal if user switches tab/route or opens a reader.
  $effect(() => {
    if (activeTab !== 'browse' || browseTab !== 'extensions' || Boolean(activeChapter) || novelReaderOpen || playerModalOpen) {
      if (showRepoModal) showRepoModal = false;
    }
  });

  // Minimal lazy startup (ONE batched bootstrap_app_state IPC with fallback; onMount avoids re-run when autoCheckExtUpdates resolves!)
  onMount(() => {
    void downloadStore.init();
    const applySettings = (all: Record<string, string>) => {
      const get = (k: string): any => {
        const raw = all[k];
        if (raw === undefined || raw === null) return undefined;
        try { return JSON.parse(raw); } catch { return undefined; }
      };
      const vTheme = get('ui.theme');
      if (vTheme === 'obsidian' || vTheme === 'amoled' || vTheme === 'light') theme = vTheme;
      const vAppTheme = get('ui.appTheme') || get('ui.themePreset');
      if (typeof vAppTheme === 'string' && vAppTheme.trim()) appTheme = vAppTheme.trim();
      const vPureAmoled = get('ui.pureAmoled');
      if (typeof vPureAmoled === 'boolean') pureAmoled = vPureAmoled;
      const vLayout = get('ui.layout');
      if (['Nox', 'Yōkai', 'Tadami', 'Komikku', 'Mihon'].includes(vLayout)) layout = vLayout;
      const vNavPos = get('ui.navPosition');
      if (['bottom_floating', 'top', 'left', 'right'].includes(vNavPos)) navPosition = vNavPos;
      const vNavAutoHide = get('ui.navAutoHide');
      if (typeof vNavAutoHide === 'boolean') navAutoHide = vNavAutoHide;
      const vScale = get('ui.scaleMode');
      if (['auto', '100', '110', '125', '150', '175', '200'].includes(String(vScale))) uiScaleMode = String(vScale) as UiScaleMode;
      const vLocale = get('ui.locale');
      if (vLocale && LOCALES[vLocale as LocaleCode]) locale = vLocale;
      const vMoveHist = get('ui.moveHistoryToMore');
      if (typeof vMoveHist === 'boolean') moveHistoryToMore = vMoveHist;
      const vHideFeed = get('ui.hideFeedTab');
      if (typeof vHideFeed === 'boolean') { hideFeedTab = vHideFeed; if (vHideFeed && browseTab === 'feed') browseTab = 'sources'; }
      const vShowSS = get('feed.showSavedSearches');
      if (typeof vShowSS === 'boolean') showSavedSearches = vShowSS;
      const vFeedTimeout = Number(get('feed.timeoutSeconds'));
      if (Number.isFinite(vFeedTimeout) && vFeedTimeout >= 15 && vFeedTimeout <= 120) {
        feedTimeoutSeconds = Math.round(vFeedTimeout);
      }
      const vSaved = get('feed.savedSearches');
      if (Array.isArray(vSaved)) savedSearches = vSaved;
      const vDateFmt = get('ui.dateFormat');
      if (typeof vDateFmt === 'string') datePrefs.dateFormat = vDateFmt;
      const vTimeFmt = get('ui.timeFormat');
      if (typeof vTimeFmt === 'string') datePrefs.timeFormat = vTimeFmt;
      const vRelTime = get('ui.relativeTime');
      if (typeof vRelTime === 'boolean') datePrefs.relativeTime = vRelTime;
      const vHideMangas = get('ui.hideMangas');
      if (typeof vHideMangas === 'boolean') hideMangas = vHideMangas;
      const vHideAnimes = get('ui.hideAnimes');
      if (typeof vHideAnimes === 'boolean') hideAnimes = vHideAnimes;
      const vHideNovels = get('ui.hideNovels');
      if (typeof vHideNovels === 'boolean') hideNovels = vHideNovels;
      const vHideStreaming = get('ui.hideStreaming');
      if (typeof vHideStreaming === 'boolean') hideStreaming = vHideStreaming;
      if (hideMangas && hideAnimes && hideNovels && hideStreaming) hideMangas = false;
      const mapPrefMedia = (v: unknown): MediaTab | null => {
        const s = String(v || '').trim().toLowerCase();
        if (s === 'manga' || s === 'mangá') return 'manga';
        if (s === 'anime') return 'anime';
        if (s === 'novel' || s === 'light novel') return 'novel';
        if (s === 'streaming') return 'streaming';
        return null;
      };
      const initLibMedia = mapPrefMedia(get('ui.lastUsedLibraryMedia'));
      const initBrowseMedia = mapPrefMedia(get('ui.lastUsedBrowseMedia'));
      if (activeTab === 'browse' && initBrowseMedia) mediaTab = initBrowseMedia;
      else if (initLibMedia) mediaTab = initLibMedia;
      ensureVisibleMediaTab();
      const vCatPopup = get('ui.categoryCustomizationPopupShown');
      categoryCustomizationPopupShown = vCatPopup === true;
      settingsLoadedForPopup = true;
      maybeOpenCategoryPopup();
      const vDlOnly = get('ui.downloadedOnly');
      if (typeof vDlOnly === 'boolean') downloadedOnly = vDlOnly;
      // Match Android MainActivity.kt:247 — always reset incognito on cold boot.
      incognitoMode = false;
      if (get('ui.incognitoMode') === true) {
        void saveSetting('ui.incognitoMode', false);
      }
      const vRMode = get('reader.mode');
      if (['webtoon', 'rtl', 'ltr', 'vertical_paged', 'double_page'].includes(vRMode)) readerMode = vRMode;
      const vRFit = get('reader.fit');
      if (['auto', 'width', 'height', 'page', 'original'].includes(vRFit)) readerFit = vRFit;
      const vRWidth = get('reader.widthPct');
      if (typeof vRWidth === 'number' && vRWidth >= 35 && vRWidth <= 100) readerWidthPct = vRWidth;
      const vLangs = get('ext.enabledLangs');
      if (Array.isArray(vLangs) && vLangs.length > 0) enabledExtLangs = vLangs;
      for (const mt of ['manga', 'anime', 'novel']) {
        const mv = get(`ext.enabledLangs.${mt}`);
        if (Array.isArray(mv) && mv.length > 0) enabledExtLangsByMedia = { ...enabledExtLangsByMedia, [mt]: mv };
        const gr = get(`ext.groupByRepo.${mt}`);
        if (typeof gr === 'boolean') extGroupByRepoByMedia = { ...extGroupByRepoByMedia, [mt]: gr };
      }
      const cg = get('ext.collapsedGroups');
      if (cg && typeof cg === 'object' && !Array.isArray(cg)) {
        collapsedExtGroups = cg as Record<string, boolean>;
      }
      extGroupByRepo = Boolean(extGroupByRepoByMedia[mediaTab]);
      if (Array.isArray(enabledExtLangsByMedia[mediaTab]) && enabledExtLangsByMedia[mediaTab].length > 0) {
        enabledExtLangs = enabledExtLangsByMedia[mediaTab];
      } else if (mediaTab !== 'streaming') {
        enabledExtLangsByMedia = { ...enabledExtLangsByMedia, [mediaTab]: enabledExtLangs };
      }
      for (const mt of ['manga', 'anime', 'novel', 'streaming']) {
        const fl = get(`src.filter.langs.${mt}`);
        if (Array.isArray(fl)) srcFilterLangsByMedia = { ...srcFilterLangsByMedia, [mt]: fl };
        const hd = get(`src.filter.hidden.${mt}`);
        if (Array.isArray(hd)) srcHiddenByMedia = { ...srcHiddenByMedia, [mt]: hd };
        const sm = get(`src.filter.sort.${mt}`);
        if (typeof sm === 'string' && sm) srcSortByMedia = { ...srcSortByMedia, [mt]: sm };
        const pn = get(`src.pinned.${mt}`);
        if (Array.isArray(pn)) pinnedSourcesByMedia = { ...pinnedSourcesByMedia, [mt]: pn.map(String) };
        const ls = get(`browse.lastUsedSource.${mt}`);
        if (typeof ls === 'string' && ls) lastUsedSourceByMedia = { ...lastUsedSourceByMedia, [mt]: ls };
      }
      const vGsState = get('browse.globalSearchFilterState');
      if (vGsState && typeof vGsState === 'object' && typeof (vGsState as any).onlyHasResults === 'boolean') {
        browseGlobalSearchOnlyHasResults = Boolean((vGsState as any).onlyHasResults);
      }
      try {
        if (typeof localStorage !== 'undefined') {
          const rawHist = localStorage.getItem('nox.sourceSearchHistory.v1');
          if (rawHist) {
            const parsed = JSON.parse(rawHist);
            if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) sourceSearchHistoryMap = parsed;
          }
        }
      } catch {}
      const vGsc = get('browse.globalSearchConcurrency');
      if (typeof vGsc === 'number' && vGsc >= 1 && vGsc <= 6) globalSearchConcurrency = vGsc;
      const stFmts = get('src.filter.formats.streaming');
      if (Array.isArray(stFmts)) srcStreamingFormats = stFmts;
      const vRating = get('ext.contentRating');
      if (typeof vRating === 'string' && vRating) extContentRating = vRating;
      const vNsfw = get('ext.showNsfw');
      if (typeof vNsfw === 'boolean') showNsfw = vNsfw;
      const vAutoUpd = get('ext.autoCheckUpdates');
      if (typeof vAutoUpd === 'boolean') autoCheckExtUpdates = vAutoUpd;
      const vSkipDup = get('lib.skipDuplicates');
      if (typeof vSkipDup === 'boolean') skipDuplicates = vSkipDup;
      const vCatsCust = get('library.categoriesCustomized');
      if (typeof vCatsCust === 'boolean') libCategoriesCustomized = vCatsCust;
      const vDefaultCat = get('library.defaultCategory');
      if (typeof vDefaultCat === 'string' && vDefaultCat.trim()) defaultLibCategory = vDefaultCat;
      const vCats = get('library.categories');
      if (Array.isArray(vCats)) {
        const cleaned = vCats.filter((c): c is string => typeof c === 'string' && Boolean(c.trim()) && c !== 'Default' && c !== 'Padrão');
        libCategories = cleaned;
      }
      const vLastCatMap = get('library.lastLibCatByMedia.v1');
      if (vLastCatMap && typeof vLastCatMap === 'object') {
        lastLibCatByMedia = { manga: 'ALL', anime: 'ALL', novel: 'ALL', streaming: 'ALL', ...(vLastCatMap as Record<string, string>) };
        selectedLibCat = lastLibCatByMedia[mediaTab] || 'ALL';
      }
      const vDisp = get('library.displayMode');
      if (typeof vDisp === 'string') libDisplayMode = vDisp as LibraryDisplayMode;
      const vSrcDisp = get('browse.sourceDisplayMode');
      if (typeof vSrcDisp === 'string') sourceDisplayMode = vSrcDisp as LibraryDisplayMode;
      const vCols = get('library.gridColumns');
      if (typeof vCols === 'number') libGridColumns = vCols;
      const vColsC = get('library.gridColumns.compact');
      if (typeof vColsC === 'number') libGridColumnsCompact = vColsC;
      const vColsW = get('library.gridColumns.wide');
      if (typeof vColsW === 'number') libGridColumnsWide = vColsW;
      if (window.innerWidth < 900 && libGridColumnsCompact > 0) libGridColumns = libGridColumnsCompact;
      else if (window.innerWidth >= 900 && libGridColumnsWide > 0) libGridColumns = libGridColumnsWide;
      const vSort = get('library.sortMode');
      if (typeof vSort === 'string') libSortMode = vSort as LibrarySortKey;
      const vSortAsc = get('library.sortAsc');
      if (typeof vSortAsc === 'boolean') libSortAsc = vSortAsc;
      const vFilters = get('library.filters');
      if (vFilters && typeof vFilters === 'object') libFilters = { ...libFilters, ...vFilters };
      for (const fk of ['downloaded', 'unread', 'started', 'bookmarked', 'completed', 'tracked'] as const) {
        const fv = get(`library.filter.${fk}`);
        if (fv === 'DISABLED' || fv === 'INCLUDE' || fv === 'EXCLUDE') {
          libFilters = { ...libFilters, [fk]: fv };
        }
      }
      const vFiltComp = get('library.filterCompleted');
      if (vFiltComp === 'DISABLED' || vFiltComp === 'INCLUDE' || vFiltComp === 'EXCLUDE') {
        libFilters = { ...libFilters, completed: vFiltComp };
      }
      const vHideMissing = get('library.hideMissingChapters');
      if (typeof vHideMissing === 'boolean') libHideMissingChapters = vHideMissing;
      const vBrowseHideLib = get('browse.hideInLibrary');
      if (typeof vBrowseHideLib === 'boolean') browseHideInLibrary = vBrowseHideLib;
      const vBrowsePinOnly = get('browse.searchPinnedOnly');
      if (typeof vBrowsePinOnly === 'boolean') browseSearchPinnedOnly = vBrowsePinOnly;
      const vBrowseBadges = get('browse.showRepoBadges');
      if (typeof vBrowseBadges === 'boolean') browseShowRepoBadges = vBrowseBadges;
      const vOverlays = get('library.overlays');
      if (vOverlays && typeof vOverlays === 'object') { libOverlays = { ...libOverlays, ...vOverlays }; libShowUnreadBadge = libOverlays.unreadBadge; }
      const vSingle = get('library.singleList');
      if (typeof vSingle === 'boolean') libSingleList = vSingle;
      const vHiddenCats = get('library.hiddenCategories');
      if (Array.isArray(vHiddenCats)) libHiddenCategories = vHiddenCats.map(String);
      const vShowTabs = get('library.showCategoryTabs');
      if (typeof vShowTabs === 'boolean') libShowCategoryTabs = vShowTabs;
      const vShowCount = get('library.showItemCount');
      if (typeof vShowCount === 'boolean') libShowItemCount = vShowCount;
      const vShowUnread = get('library.showUnreadBadge');
      if (typeof vShowUnread === 'boolean') libShowUnreadBadge = vShowUnread;
      const vRedMot = get('perf.reduceMotion');
      if (typeof vRedMot === 'boolean') perfReduceMotion = vRedMot;
      const vPerfMode = get('perf.visualMode');
      if (vPerfMode === 'auto' || vPerfMode === 'standard' || vPerfMode === 'lite') perfMode = vPerfMode;
      const vWdStyle = get('ui.workDetailStyle');
      if (vWdStyle !== undefined) workDetailStyle = normalizeWorkDetailStyle(String(vWdStyle));
      const vNoxAmb = get('ui.noxAmbientEnabled');
      if (typeof vNoxAmb === 'boolean') noxAmbientEnabled = vNoxAmb;
      const vNoxAmbInt = get('ui.noxAmbientIntensity');
      if (vNoxAmbInt !== undefined) noxAmbientIntensity = normalizeAmbientIntensity(String(vNoxAmbInt));
      const vBigPic = get('ui.bigPictureMode');
      if (typeof vBigPic === 'boolean') bigPictureMode = vBigPic;
      const vSavedLib = get('library.savedFilters.v1');
      if (Array.isArray(vSavedLib)) savedLibFilters = vSavedLib;
      const vTel = get('reader.telemetry.v1');
      if (vTel !== undefined) readingTelemetry = parseTelemetry(typeof vTel === 'string' ? vTel : JSON.stringify(vTel));
      void fetchSmartCacheStatus();
      {
        const snap = computeEffectiveLite(perfMode, 16.6);
        applyAdaptivePerfAttrs(snap.liteActive, snap.reason);
      }
      const vGlass = get('ui.glassEnabled');
      if (typeof vGlass === 'boolean') glassEnabled = vGlass;
      const vBgStyle = get('ui.backgroundStyle');
      if (typeof vBgStyle === 'string' && vBgStyle.trim()) bgStyle = vBgStyle.trim();
      const vAmbEff = get('ui.ambientEffect');
      if (typeof vAmbEff === 'number') ambientEffect = Math.max(0, Math.min(8, Math.round(vAmbEff)));
      const vAmbInt = get('ui.ambientIntensity');
      if (typeof vAmbInt === 'number') ambientIntensity = Math.max(1, Math.min(3, Math.round(vAmbInt)));
      const vProfFx = get('ui.profileEffects');
      if (typeof vProfFx === 'boolean') profileEffects = vProfFx;
      const vAccentPri = get('ui.accentPrimaryHex');
      if (typeof vAccentPri === 'string') accentPrimaryHex = vAccentPri;
      const vAccentSec = get('ui.accentSecondaryHex');
      if (typeof vAccentSec === 'string') accentSecondaryHex = vAccentSec;
      else {
        const vCustomAcc = get('ui.customAccentHex');
        if (typeof vCustomAcc === 'string') accentSecondaryHex = vCustomAcc;
      }
      applyFullThemeToDocument(
        appTheme,
        theme,
        pureAmoled,
        accentPrimaryHex || undefined,
        accentSecondaryHex || undefined,
        bgStyle,
      );
      const vPauseMin = get('perf.pauseMinimized');
      if (typeof vPauseMin === 'boolean') perfPauseMinimized = vPauseMin;
      const vPreload = get('perf.preloadPages');
      if (typeof vPreload === 'number') perfPreloadPages = vPreload;
      const vAutoRm = get('downloads.autoRemoveCompleted');
      if (typeof vAutoRm === 'boolean') downloadsAutoRemove = vAutoRm;
      const vRecover = get('downloads.recoverOnRestart');
      if (typeof vRecover === 'boolean') downloadsRecover = vRecover;
      if (vRecover) {
        const q = get('downloads.pendingQueue');
        if (Array.isArray(q) && q.length > 0 && downloads.length === 0) downloads = q;
      }
      const vDiscEn = get('discord.enabled');
      if (typeof vDiscEn === 'boolean') discordEnabled = vDiscEn;
      const vDiscId = get('discord.applicationId');
      if (typeof vDiscId === 'string') discordAppId = vDiscId;
      const vDiscIdle = get('discord.idleText');
      if (typeof vDiscIdle === 'string') discordIdleText = vDiscIdle;
      const vDiscIncog = get('discord.hideInIncognito');
      if (typeof vDiscIncog === 'boolean') discordHideInIncognito = vDiscIncog;
      const vDiscM = get('discord.showManga');
      if (typeof vDiscM === 'boolean') discordShowManga = vDiscM;
      const vDiscA = get('discord.showAnime');
      if (typeof vDiscA === 'boolean') discordShowAnime = vDiscA;
      const vDiscN = get('discord.showNovel');
      if (typeof vDiscN === 'boolean') discordShowNovel = vDiscN;
      const vDiscSt = get('discord.showStreaming');
      if (typeof vDiscSt === 'boolean') discordShowStreaming = vDiscSt;
      const vDiscNav = get('discord.showAppNavigation');
      if (typeof vDiscNav === 'boolean') discordShowNav = vDiscNav;
      const vDiscNsfw = get('discord.hideNsfw');
      if (typeof vDiscNsfw === 'boolean') discordShieldNsfw = vDiscNsfw;
      const vDiscUser = get('discord.username');
      if (typeof vDiscUser === 'string') discordUsername = vDiscUser;
      const vDiscStatus = get('discord.status');
      if (vDiscStatus !== undefined && Number.isFinite(Number(vDiscStatus))) discordStatus = Number(vDiscStatus);
      const vDiscChTitles = get('discord.useChapterTitles');
      if (typeof vDiscChTitles === 'boolean') discordUseChapterTitles = vDiscChTitles;
      const vDiscShowTitle = get('discord.showTitle');
      if (typeof vDiscShowTitle === 'boolean') discordShowTitle = vDiscShowTitle;
      const vDiscNsfwMode = get('discord.nsfwProtectionMode');
      if (typeof vDiscNsfwMode === 'string' && vDiscNsfwMode.trim()) discordNsfwMode = vDiscNsfwMode;
      const vDiscOverrides = get('discord.nsfwWorkOverridesJson');
      if (vDiscOverrides) {
        try {
          const parsed = typeof vDiscOverrides === 'string' ? JSON.parse(vDiscOverrides) : vDiscOverrides;
          if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) discordNsfwOverrides = parsed;
        } catch {}
      }
      const vDiscStyle = get('discord.presenceStyle');
      if (typeof vDiscStyle === 'string' && vDiscStyle.trim()) discordPresenceStyle = vDiscStyle;
      const vDiscBackdrop = get('discord.coverBackdropStyle');
      if (typeof vDiscBackdrop === 'string' && vDiscBackdrop.trim()) discordCoverBackdropStyle = vDiscBackdrop;
      const vDiscCustom = get('discord.customMessage');
      if (typeof vDiscCustom === 'string') discordCustomMessage = vDiscCustom;
      const vDiscProg = get('discord.showProgress');
      if (typeof vDiscProg === 'boolean') discordShowProgress = vDiscProg;
      const vDiscCover = get('discord.showCover');
      if (typeof vDiscCover === 'boolean') discordShowCover = vDiscCover;
      const vDiscTs = get('discord.showTimestamp');
      if (typeof vDiscTs === 'boolean') discordShowTimestamp = vDiscTs;
      const vDiscBtn = get('discord.showButtons');
      if (typeof vDiscBtn === 'boolean') discordShowButtons = vDiscBtn;
      const vDiscSrc = get('discord.showSource');
      if (typeof vDiscSrc === 'boolean') discordShowSource = vDiscSrc;
      const vDiscFreeze = get('discord.freezeTimerOnPause');
      if (typeof vDiscFreeze === 'boolean') discordFreezeTimerOnPause = vDiscFreeze;
      if (discordEnabled && discordShowNav) {
        syncDiscordPresence('nav');
      }
      const vDispProf = get('ui.displayProfile');
      if (typeof vDispProf === 'string' && vDispProf.trim()) {
        displayProfile = vDispProf;
        if (typeof document !== 'undefined') document.documentElement.dataset.displayProfile = displayProfile;
      }
      const vFeedRaw = get('feed.rawSections');
      if (typeof vFeedRaw === 'string') feedRawSections = vFeedRaw;
      else if (Array.isArray(vFeedRaw)) feedRawSections = JSON.stringify(vFeedRaw);
      const vUpdErr = get('updates.errorsRaw');
      if (typeof vUpdErr === 'string') updatesErrorsRaw = vUpdErr;
      const vOnbDone = get('storage.onboardingDone');
      if (typeof vOnbDone === 'boolean') onboardingDoneMirror = vOnbDone;
      const vLock = get('security.lockAppAfterMinutes');
      if (typeof vLock === 'number') securityLockMins = vLock;
      const vTrack = get('track.autoUpdateMangaSync');
      if (typeof vTrack === 'boolean') autoTrackSync = vTrack;
      // R7: Ensure internal installation & migration/prompt flags are genuinely hydrated and persisted
      const existingInstallId = get('app.installationId');
      if (typeof existingInstallId !== 'string' || !existingInstallId.trim()) {
        const genId = typeof crypto !== 'undefined' && crypto.randomUUID ? crypto.randomUUID() : `nox-${Date.now()}`;
        saveSetting('app.installationId', genId);
      }
      for (const flagKey of [
        'app.donationCampaignShown',
        'tr.onlineConsentPrompted',
        'tr.localModelsPrompted',
      ]) {
        if (typeof get(flagKey) !== 'boolean') saveSetting(flagKey, false);
      }
      for (const migKey of [
        'tr.novelPrefsMigrated',
        'tr.rodada034DefaultsMigrated',
        'tr.rodada050DefaultsMigrated',
      ]) {
        if (get(migKey) !== true) saveSetting(migKey, true);
      }
    };
    const w = window as any;
    if (!w.__noxStartupTimings) w.__noxStartupTimings = { domMountMs: Math.round(performance.now()) };
    const bootT0 = performance.now();
    const bootstrapPromise = invoke<{
      settings?: Record<string, string>;
      library?: LibraryItem[];
      extensions?: InstalledExt[];
      repos?: ExtensionRepoMeta[];
    }>('bootstrap_app_state')
      .then((boot) => {
        w.__noxStartupTimings.bootstrapIpcMs = Math.round(performance.now() - bootT0);
        if (boot?.settings) applySettings(boot.settings);
        if (Array.isArray(boot?.library)) libraryItems = boot.library;
        if (Array.isArray(boot?.extensions)) installed = boot.extensions;
        if (Array.isArray(boot?.repos)) savedRepos = boot.repos;
        requestAnimationFrame(() => {
          if (w.__noxStartupTimings.firstLibraryPaintMs === undefined) {
            w.__noxStartupTimings.firstLibraryPaintMs = Math.round(performance.now());
          }
        });
      })
      .catch(async () => {
        await invoke<Record<string, string>>('get_all_app_settings').then(applySettings).catch(() => {});
        await invoke<LibraryItem[]>('list_library', { contentType: null }).then((v) => (libraryItems = v)).catch(() => {});
        await invoke<InstalledExt[]>('list_installed_extensions').then((v) => (installed = v)).catch(() => {});
      });
    invoke<any>('get_keiyoushi_status').then((v) => (keiyoushiInfo = v)).catch(() => {});
    const refreshProfileSummary = () => {
      invoke<any>('showcase_get_snapshot')
        .then(async (s) => {
          const name = s?.profile?.displayName || s?.profile?.nickname || '';
          if (name) profileAvatarInitial = String(name).trim().slice(0, 1).toUpperCase() || 'N';
          if (s?.level) profileLevel = Number(s.level) || 1;
          const ap = String(s?.profile?.avatarPath || '').trim();
          if (ap) {
            const url = await invoke<string>('load_local_image_data_url', { path: ap }).catch(() => '');
            profileAvatarDataUrl = url || '';
          } else {
            profileAvatarDataUrl = '';
          }
        })
        .catch(() => {});
    };
    refreshProfileSummary();
    window.addEventListener('nox-profile-updated', refreshProfileSummary);
    window.addEventListener('nox-sync-applied', refreshProfileSummary);

    const onLibPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'library.categories' && Array.isArray(value)) {
        libCategories = value.filter((c: any) => typeof c === 'string' && c.trim() && c !== 'Default' && c !== 'Padrão');
      } else if (key === 'library.categoriesCustomized') libCategoriesCustomized = Boolean(value);
      else if (key === 'library.defaultCategory') defaultLibCategory = String(value || 'Default');
      else if (key === 'library.displayMode') libDisplayMode = String(value) as LibraryDisplayMode;
      else if (key === 'library.gridColumns') libGridColumns = Number(value);
      else if (key === 'library.gridColumns.compact') { libGridColumnsCompact = Number(value); if (window.innerWidth < 900) libGridColumns = libGridColumnsCompact; }
      else if (key === 'library.gridColumns.wide') { libGridColumnsWide = Number(value); if (window.innerWidth >= 900) libGridColumns = libGridColumnsWide; }
      else if (typeof key === 'string' && key.startsWith('library.filter.')) {
        const fk = key.slice('library.filter.'.length) as keyof LibraryFilterState;
        if (fk in libFilters && (value === 'DISABLED' || value === 'INCLUDE' || value === 'EXCLUDE')) {
          libFilters = { ...libFilters, [fk]: value };
        }
      }
      else if (key === 'library.filterCompleted' && (value === 'DISABLED' || value === 'INCLUDE' || value === 'EXCLUDE')) {
        libFilters = { ...libFilters, completed: value };
      }
      else if (key === 'library.hideMissingChapters') libHideMissingChapters = Boolean(value);
      else if (key === 'library.sortMode') libSortMode = String(value) as LibrarySortKey;
      else if (key === 'library.showCategoryTabs') libShowCategoryTabs = Boolean(value);
      else if (key === 'library.showItemCount') libShowItemCount = Boolean(value);
      else if (key === 'library.showUnreadBadge') { libShowUnreadBadge = Boolean(value); libOverlays = { ...libOverlays, unreadBadge: Boolean(value) }; }
      else if (key === 'library.overlays' && value && typeof value === 'object') { libOverlays = { ...libOverlays, ...value }; libShowUnreadBadge = Boolean(libOverlays.unreadBadge); }
      else if (key === 'library.singleList') libSingleList = Boolean(value);
      else if (key === 'library.hiddenCategories' && Array.isArray(value)) libHiddenCategories = value.map(String);
      else if (key === 'library.randomSortSeed') libRandomSeed = Number(value) || 0;
    };
    const onPerfPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'perf.reduceMotion') perfReduceMotion = Boolean(value);
      else if (key === 'perf.visualMode') {
        if (value === 'auto' || value === 'standard' || value === 'lite') perfMode = value;
        const snap = computeEffectiveLite(perfMode, 16.6);
        applyAdaptivePerfAttrs(snap.liteActive, snap.reason);
      }
      else if (key === 'perf.pauseMinimized') perfPauseMinimized = Boolean(value);
      else if (key === 'perf.preloadPages') perfPreloadPages = Number(value);
    };
    const onDlPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'downloads.autoRemoveCompleted') downloadsAutoRemove = Boolean(value);
      else if (key === 'downloads.recoverOnRestart') downloadsRecover = Boolean(value);
    };
    const onTrackPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'track.autoUpdateMangaSync') autoTrackSync = Boolean(value);
    };
    const markActivity = () => { lastActivityAt = Date.now(); };
    const lockTimer = window.setInterval(() => {
      if (securityLockMins > 0 && !appLocked && Date.now() - lastActivityAt > securityLockMins * 60000) {
        appLocked = true;
      }
    }, 15000);
    const onOpenDuplicates = () => { openDuplicatesScan(); };
    const onBgChanged = (e: Event) => {
      const d = (e as CustomEvent).detail || {};
      if (typeof d.bgStyle === 'string' && d.bgStyle.trim()) {
        bgStyle = d.bgStyle.trim();
        applyFullThemeToDocument(appTheme, theme, pureAmoled, accentPrimaryHex || undefined, accentSecondaryHex || undefined, bgStyle);
      }
    };
    let unlistenSessionReady: (() => void) | null = null;
    listen<{ sourceId: string; url: string; cookies?: any[]; userAgent?: string; trigger?: string }>('nox-source-session-ready', (ev) => {
      const p = ev.payload;
      if (!p || !p.sourceId) return;
      const pending = pendingWebViewResume;
      const matchesPending = Boolean(pending && String(pending.sourceId) === String(p.sourceId));
      const pkg = (matchesPending && pending?.pkgName)
        || (String(activeSourceId) === String(p.sourceId) ? activeExtPkg : '')
        || findPkgForSourceId(String(p.sourceId));
      if (!pkg) return;
      const cookieNames = Array.isArray(p.cookies) ? p.cookies.map((c: any) => String(c?.name || '')) : [];
      const hasCookies = cookieNames.length > 0;
      const hasCfClearance = cookieNames.includes('cf_clearance');
      if (!hasCookies) {
        if (p.trigger === 'window_close' && matchesPending) pendingWebViewResume = null;
        return;
      }
      const targetUrl = p.url || (matchesPending ? pending?.url : '') || '';
      if (!targetUrl) return;
      invoke<{ ok: boolean; stored: number }>('sync_webview_cookies', {
        pkgName: pkg,
        sourceId: p.sourceId,
        url: targetUrl,
      })
        .then((r) => {
          const shouldResume = matchesPending && !webviewResumeInFlight && (
            (p.trigger === 'page_load' && (hasCfClearance || (r?.stored ?? 0) > 0))
            || (p.trigger === 'window_close' && (r?.stored ?? 0) > 0)
          );
          if (String(activeSourceId) === String(p.sourceId)) {
            for (const k of Array.from(catalogSnapshots.keys())) {
              if (k.includes(`::${activeSourceId}::`)) catalogSnapshots.delete(k);
            }
            for (const m of searchResults) {
              if (m?.thumbnailUrl) {
                coverFailed.delete(`t:${m.thumbnailUrl}`);
                coverFailed.delete(`f:${m.thumbnailUrl}`);
                coverFallbackStates.delete(m.thumbnailUrl);
              }
            }
            if (selectedWork?.thumbnailUrl) {
              coverFailed.delete(`t:${selectedWork.thumbnailUrl}`);
              coverFailed.delete(`f:${selectedWork.thumbnailUrl}`);
              coverFallbackStates.delete(selectedWork.thumbnailUrl);
            }
            if (searchResults.length > 0 && !shouldResume) {
              hydrateCatalogCovers(searchResults, pkg, String(p.sourceId), searchGen, { clearFailed: true });
            }
          }
          if (shouldResume && pending) {
            webviewResumeInFlight = true;
            pendingWebViewResume = null;
            if (p.trigger === 'page_load') {
              invoke('source_webview_action', { sourceId: p.sourceId, action: 'close', url: null }).catch(() => {});
            }
            notify('Verificação concluída — retomando carregamento...', 'ok');
            const done = () => { webviewResumeInFlight = false; };
            if (pending.mode === 'chapter' && activeChapter) {
              void openChapter(activeChapter).finally(done);
            } else if (pending.mode === 'detail' && selectedWork) {
              void openWorkDetails(selectedWork, true, true).finally(done);
            } else {
              void runSourceSearch(sourceMode, { forceRefresh: true }).finally(done);
            }
          }
        })
        .catch(() => {
          if (p.trigger === 'window_close' && matchesPending) pendingWebViewResume = null;
        });
    })
      .then((u) => { unlistenSessionReady = u; })
      .catch(() => {});
    const onExtPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'ext.showNsfw') showNsfw = Boolean(value);
      else if (key === 'ext.contentRating') extContentRating = String(value || 'all');
      else if (key === 'ext.enabledLangs' && Array.isArray(value)) {
        if (mediaTab === 'manga') enabledExtLangs = value;
        if (!enabledExtLangsByMedia.manga) enabledExtLangsByMedia = { ...enabledExtLangsByMedia, manga: value };
      }
      else if ((key === 'ext.enabledLangs.manga' || key === 'ext.enabledLangs.anime' || key === 'ext.enabledLangs.novel') && Array.isArray(value)) {
        const mt = key.slice('ext.enabledLangs.'.length);
        enabledExtLangsByMedia = { ...enabledExtLangsByMedia, [mt]: value };
        if (mt === mediaTab) enabledExtLangs = value;
      }
      else if (key === 'ext.autoCheckUpdates') autoCheckExtUpdates = Boolean(value);
    };
    const onDiscordPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'discord.enabled') discordEnabled = Boolean(value);
      else if (key === 'discord.applicationId') discordAppId = String(value || '');
      else if (key === 'discord.idleText') discordIdleText = String(value || 'Navegando no Project Nox');
      else if (key === 'discord.hideInIncognito') discordHideInIncognito = Boolean(value);
      else if (key === 'discord.showManga') discordShowManga = Boolean(value);
      else if (key === 'discord.showAnime') discordShowAnime = Boolean(value);
      else if (key === 'discord.showNovel') discordShowNovel = Boolean(value);
      else if (key === 'discord.showStreaming') discordShowStreaming = Boolean(value);
      else if (key === 'discord.showAppNavigation') discordShowNav = Boolean(value);
      else if (key === 'discord.hideNsfw') discordShieldNsfw = Boolean(value);
      else if (key === 'discord.username') discordUsername = String(value || '');
      else if (key === 'discord.status') discordStatus = Number(value ?? 1);
      else if (key === 'discord.useChapterTitles') discordUseChapterTitles = Boolean(value);
      else if (key === 'discord.showTitle') discordShowTitle = Boolean(value);
      else if (key === 'discord.nsfwProtectionMode') discordNsfwMode = String(value || 'HIDE_COMPLETELY');
      else if (key === 'discord.presenceStyle') discordPresenceStyle = String(value || 'NOX_SIGNATURE');
      else if (key === 'discord.coverBackdropStyle') discordCoverBackdropStyle = String(value || 'AMBIENT_BLUR');
      else if (key === 'discord.customMessage') discordCustomMessage = String(value || '');
      else if (key === 'discord.showProgress') discordShowProgress = Boolean(value);
      else if (key === 'discord.showCover') discordShowCover = Boolean(value);
      else if (key === 'discord.showTimestamp') discordShowTimestamp = Boolean(value);
      else if (key === 'discord.showButtons') discordShowButtons = Boolean(value);
      else if (key === 'discord.showSource') discordShowSource = Boolean(value);
      else if (key === 'discord.freezeTimerOnPause') discordFreezeTimerOnPause = Boolean(value);
      else if (key === 'discord.nsfwWorkOverridesJson') {
        try {
          const parsed = typeof value === 'string' ? JSON.parse(value || '{}') : value;
          discordNsfwOverrides = parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {};
        } catch {
          discordNsfwOverrides = {};
        }
      }
      if (key === 'discord.enabled' && !Boolean(value)) {
        if (discordTrailingTimer !== null) {
          clearTimeout(discordTrailingTimer);
          discordTrailingTimer = null;
        }
        if (discordReconnectTimer !== null) {
          clearTimeout(discordReconnectTimer);
          discordReconnectTimer = null;
        }
        discordIpcAlive = false;
        window.dispatchEvent(new CustomEvent('nox-discord-status', { detail: { connected: false, ack: false, reconnecting: false } }));
        invoke('discord_clear_presence').catch(() => {});
      } else if (String(key || '').startsWith('discord.') && discordEnabled) {
        syncDiscordPresence(
          lastDiscordPresenceArgs.kind,
          lastDiscordPresenceArgs.title,
          lastDiscordPresenceArgs.detail,
          lastDiscordPresenceArgs.isNsfw,
          { ...(lastDiscordPresenceArgs.extra || {}), forceImmediate: true },
        );
      }
    };
    const onAppearancePref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'ui.displayProfile') {
        displayProfile = String(value || 'default');
        if (typeof document !== 'undefined') document.documentElement.dataset.displayProfile = displayProfile;
      } else if (key === 'ui.glassEnabled') {
        glassEnabled = Boolean(value);
      } else if (key === 'ui.ambientEffect') {
        ambientEffect = Math.max(0, Math.min(8, Math.round(Number(value) || 0)));
      } else if (key === 'ui.ambientIntensity') {
        ambientIntensity = Math.max(1, Math.min(3, Math.round(Number(value) || 2)));
      } else if (key === 'ui.profileEffects') {
        profileEffects = Boolean(value);
      } else if (key === 'ui.accentPrimaryHex') {
        accentPrimaryHex = String(value || '');
        applyFullThemeToDocument(appTheme, theme, pureAmoled, accentPrimaryHex || undefined, accentSecondaryHex || undefined, bgStyle);
      } else if (key === 'ui.accentSecondaryHex' || key === 'ui.customAccentHex') {
        accentSecondaryHex = String(value || '');
        applyFullThemeToDocument(appTheme, theme, pureAmoled, accentPrimaryHex || undefined, accentSecondaryHex || undefined, bgStyle);
      } else if (key === 'ui.appTheme') {
        appTheme = String(value || 'NOX_OBSIDIAN_PURPLE');
        applyFullThemeToDocument(appTheme, theme, pureAmoled, accentPrimaryHex || undefined, accentSecondaryHex || undefined, bgStyle);
      } else if (key === 'ui.pureAmoled') {
        pureAmoled = Boolean(value);
        applyFullThemeToDocument(appTheme, theme, pureAmoled, accentPrimaryHex || undefined, accentSecondaryHex || undefined, bgStyle);
      } else if (key === 'ui.workDetailStyle') {
        workDetailStyle = normalizeWorkDetailStyle(String(value));
      } else if (key === 'ui.noxAmbientEnabled') {
        noxAmbientEnabled = Boolean(value);
      } else if (key === 'ui.noxAmbientIntensity') {
        noxAmbientIntensity = normalizeAmbientIntensity(String(value));
      } else if (key === 'ui.bigPictureMode') {
        bigPictureMode = Boolean(value);
      } else if (key === 'ui.theme') {
        const tv = String(value || 'amoled');
        theme = tv === 'light' || tv === 'obsidian' ? tv : 'amoled';
        applyFullThemeToDocument(appTheme, theme, pureAmoled, accentPrimaryHex || undefined, accentSecondaryHex || undefined, bgStyle);
      } else if (key === 'ui.scaleMode') {
        const sv = String(value || 'auto');
        if (['auto', '100', '110', '125', '150', '175', '200'].includes(sv)) {
          uiScaleMode = sv as UiScaleMode;
        }
      }
    };
    const onBrowsePref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'browse.hideInLibrary') browseHideInLibrary = Boolean(value);
      else if (key === 'browse.searchPinnedOnly') browseSearchPinnedOnly = Boolean(value);
      else if (key === 'browse.showRepoBadges') browseShowRepoBadges = Boolean(value);
      else if (key === 'browse.sourceDisplayMode') sourceDisplayMode = String(value || 'compact_grid') as LibraryDisplayMode;
      else if (key === 'browse.globalSearchConcurrency') {
        const n = Number(value);
        if (Number.isFinite(n) && n >= 1 && n <= 6) globalSearchConcurrency = Math.round(n);
      } else if (key === 'browse.pinnedSources' && value && typeof value === 'object') {
        pinnedSourcesByMedia = { ...pinnedSourcesByMedia, ...(value as Record<string, string[]>) };
      } else if (key === 'browse.disabledSources' && value && typeof value === 'object') {
        srcHiddenByMedia = { ...srcHiddenByMedia, ...(value as Record<string, string[]>) };
      } else if (typeof key === 'string' && key.startsWith('browse.lastUsedSource.') && typeof value === 'string') {
        const mt = key.slice('browse.lastUsedSource.'.length);
        lastUsedSourceByMedia = { ...lastUsedSourceByMedia, [mt]: value };
      } else if (key === 'browse.globalSearchFilterState' && value && typeof value === 'object') {
        if (typeof (value as any).onlyHasResults === 'boolean') {
          browseGlobalSearchOnlyHasResults = Boolean((value as any).onlyHasResults);
        }
      }
    };
    window.addEventListener('nox-library-pref-changed', onLibPref);
    window.addEventListener('nox-ext-prefs-changed', onExtPref);
    window.addEventListener('nox-browse-pref-changed', onBrowsePref);
    window.addEventListener('nox-perf-changed', onPerfPref);
    window.addEventListener('nox-downloads-pref-changed', onDlPref);
    window.addEventListener('nox-tracking-pref-changed', onTrackPref);
    window.addEventListener('nox-discord-pref-changed', onDiscordPref);
    window.addEventListener('nox-appearance-pref-changed', onAppearancePref);
    window.addEventListener('nox-bg-changed', onBgChanged);
    window.addEventListener('nox-open-duplicates', onOpenDuplicates);
    const onBigPicKey = (e: KeyboardEvent) => {
      if (e.shiftKey && e.key === 'F11') {
        e.preventDefault();
        bigPictureMode = !bigPictureMode;
        saveSetting('ui.bigPictureMode', bigPictureMode);
        notify(bigPictureMode ? 'Modo Big Picture ativado (Shift+F11)' : 'Modo Big Picture desativado');
      }
    };
    const stopGamepad = startGamepadNavigation({
      onBack: () => navigateBackContextual(),
      onToggleBigPicture: () => {
        bigPictureMode = !bigPictureMode;
        saveSetting('ui.bigPictureMode', bigPictureMode);
      },
      onSwitchTab: (delta) => {
        const ids = visibleTabs.map((v) => v.id);
        const cur = Math.max(0, ids.indexOf(activeTab));
        activeTab = ids[(cur + delta + ids.length) % ids.length];
      },
      isPlayerOpen: () => Boolean(playerOpenUrl),
    });
    window.addEventListener('keydown', onBigPicKey);
    window.addEventListener('pointerdown', markActivity, { passive: true });
    window.addEventListener('keydown', markActivity, { passive: true });

    bootstrapPromise.finally(() => {
      invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: autoCheckExtUpdates }).then(async (v) => {
        extUpdatesList = v;
        if (autoCheckExtUpdates) {
          cachedCatalogs = await invoke<RepoCatalog[]>('get_cached_repo_catalogs', { mediaType: null }).then((v) => Array.isArray(v) ? v : cachedCatalogs).catch(() => cachedCatalogs);
          savedRepos = await invoke<ExtensionRepoMeta[]>('list_extension_repos', { mediaType: null }).then((v) => Array.isArray(v) ? v : savedRepos).catch(() => savedRepos);
        }
      }).catch(() => {});
    });
    invoke<any>('get_app_info').then((v) => (appInfo = v)).catch(() => {});
    refreshStorage(true);

    // AD7-01: open ebook files passed via OS command-line ("Abrir com" / .desktop %F / Windows HKCU association)
    invoke<string[]>('take_pending_open_files')
      .then((files) => {
        if (Array.isArray(files) && files.length > 0 && files[0]) {
          void openLocalEbook(files[0], 0, 0);
        }
      })
      .catch(() => {});

    let unlistenDrop: (() => void) | null = null;
    getCurrentWebview()
      .onDragDropEvent(async (event) => {
        const p: any = event?.payload;
        if (!p) return;
        if (p.type === 'enter' || p.type === 'over') {
          dropOverlayActive = true;
        } else if (p.type === 'leave' || p.type === 'cancel') {
          dropOverlayActive = false;
        } else if (p.type === 'drop') {
          dropOverlayActive = false;
          const paths: string[] = Array.isArray(p.paths) ? p.paths : [];
          const supported = paths.filter((fp) => /\.(mobi|azw|azw3|prc|epub|txt|html|htm)$/i.test(fp));
          if (supported.length === 0) return;
          let firstImported: string | null = null;
          for (const fp of supported) {
            try {
              const res: any = await invoke('import_local_book', { sourcePath: fp, addToLibrary: true });
              if (!firstImported && res?.path) firstImported = String(res.path);
              notify(`Livro importado: ${res?.title || fp.split(/[\\/]/).pop()}`);
            } catch (e) {
              notify(typeof e === 'string' ? e : 'Não foi possível abrir o livro.', 'err');
            }
          }
          if (firstImported) {
            libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null }).catch(() => libraryItems);
            localItems = await invoke<LocalItem[]>('scan_local_folder', { customPath: null }).catch(() => localItems);
            await openLocalEbook(firstImported, 0, 0);
          }
        }
      })
      .then((fn) => { unlistenDrop = fn; })
      .catch(() => {});

    return () => {
      unlistenDrop?.();
      clearInterval(lockTimer);
      window.removeEventListener('nox-library-pref-changed', onLibPref);
      window.removeEventListener('nox-ext-prefs-changed', onExtPref);
      window.removeEventListener('nox-browse-pref-changed', onBrowsePref);
      window.removeEventListener('nox-perf-changed', onPerfPref);
      window.removeEventListener('nox-downloads-pref-changed', onDlPref);
      window.removeEventListener('nox-tracking-pref-changed', onTrackPref);
      window.removeEventListener('nox-discord-pref-changed', onDiscordPref);
      if (discordTrailingTimer !== null) {
        clearTimeout(discordTrailingTimer);
        discordTrailingTimer = null;
      }
      if (discordReconnectTimer !== null) {
        clearTimeout(discordReconnectTimer);
        discordReconnectTimer = null;
      }
      window.removeEventListener('nox-appearance-pref-changed', onAppearancePref);
      window.removeEventListener('nox-bg-changed', onBgChanged);
      window.removeEventListener('nox-open-duplicates', onOpenDuplicates);
      unlistenSessionReady?.();
      stopGamepad();
      window.removeEventListener('keydown', onBigPicKey);
      window.removeEventListener('pointerdown', markActivity);
      window.removeEventListener('keydown', markActivity);
    };
  });

  async function refreshStorage(checkOnboarding = false) {
    try {
      const st = await invoke<StorageStatusDto>('storage_get_status');
      storageStatus = st;
      if (checkOnboarding && !st.config.onboardingDone && !onboardingDoneMirror) {
        onboardDir = st.config.baseDir || st.recommendedDefaultDir;
        onboardCbz = st.config.saveAsCbz;
        showStorageOnboarding = true;
      } else {
        maybeOpenCategoryPopup();
      }
      const idx = await invoke<IndexedDownloadDto[]>('storage_index_downloads');
      indexedDownloads = Array.isArray(idx) ? idx : [];
    } catch {}
  }

  async function completeStorageOnboarding() {
    onboardBusy = true;
    onboardErr = '';
    try {
      const st = await invoke<StorageStatusDto>('storage_complete_onboarding', {
        baseDir: onboardDir.trim(),
        saveAsCbz: onboardCbz,
      });
      storageStatus = st;
      showStorageOnboarding = false;
      notify('Pasta de armazenamento configurada com sucesso!');
      maybeOpenCategoryPopup();
      await refreshStorage(false);
    } catch (e) {
      onboardErr = typeof e === 'string' ? e : 'Diretório inválido ou sem permissão de escrita.';
    } finally {
      onboardBusy = false;
    }
  }

  async function openLocalEbook(
    rawPath: string,
    chapterIndex = 0,
    resumePos = 0,
    contextOverride?: {
      work: any;
      sourcePkg: string;
      sourceId: string;
      sourceName: string;
      parentChapterUrl: string;
      parentChapterName?: string;
      documentKind: string;
      documentFilename?: string;
    },
  ) {
    const cleanPath = String(rawPath || '').split('#ch=')[0];
    if (!cleanPath) return;
    novelLoading = true;
    novelReaderOpen = true;
    activeChapter = null;
    novelDocumentPath = contextOverride ? cleanPath : '';
    novelDocumentKind = contextOverride ? contextOverride.documentKind : '';
    novelDocumentFilename = contextOverride ? (contextOverride.documentFilename || '') : '';
    novelParentChapterUrl = contextOverride ? contextOverride.parentChapterUrl : '';
    novelPdfInitialPage = 0;
    novelChapterText = '';
    novelScrollRatio = resumePos;
    try {
      const needInspect = novelEbookPath !== cleanPath || novelToc.length === 0 || novelTotalChapters <= 0;
      let metaTitle = contextOverride?.work?.title || selectedWork?.title || cleanPath.split(/[\\/]/).pop()?.replace(/\.[^.]+$/, '') || 'Livro';
      let metaAuthor = contextOverride?.work?.author || '';
      if (needInspect) {
        const meta: any = await invoke('inspect_local_ebook', { path: cleanPath });
        novelEbookPath = cleanPath;
        novelToc = Array.isArray(meta?.toc) ? meta.toc : [];
        novelTotalChapters = Number(meta?.chapterCount) || Math.max(1, novelToc.length);
        metaTitle = contextOverride ? (contextOverride.work?.title || meta?.title || metaTitle) : (meta?.title || metaTitle);
        metaAuthor = contextOverride ? (contextOverride.work?.author || meta?.author || metaAuthor) : (meta?.author || metaAuthor);
        const fmtLabel = String(meta?.format || '').toUpperCase();
        novelRuntimeLabel = meta?.isKf8 ? `${fmtLabel} · KF8` : (fmtLabel || (contextOverride ? 'EPUB integrado' : 'Local Offline'));
        if (contextOverride) {
          selectedWork = contextOverride.work;
        } else {
          selectedWork = {
            ...(selectedWork?.url === cleanPath ? selectedWork : {}),
            title: metaTitle,
            author: metaAuthor,
            url: cleanPath,
            sourceId: 0,
            contentType: 'novel',
            thumbnailUrl: meta?.coverPath || selectedWork?.thumbnailUrl || '',
            coverUrl: meta?.coverPath || selectedWork?.coverUrl || '',
          };
        }
      }
      const safeIdx = Math.max(0, Math.min(Math.max(0, novelTotalChapters - 1), chapterIndex));
      let ch: any = await invoke('read_ebook_chapter', { path: cleanPath, chapterIndex: safeIdx });
      const totalProbe = Number(ch?.chapterCount ?? novelTotalChapters) || 1;
      if (safeIdx === 0 && resumePos === 0 && !(ch?.text || '').trim() && totalProbe > 1) {
        const maxProbe = Math.min(totalProbe - 1, 5);
        for (let probeIdx = 1; probeIdx <= maxProbe; probeIdx++) {
          const probe: any = await invoke('read_ebook_chapter', { path: cleanPath, chapterIndex: probeIdx }).catch(() => null);
          if ((probe?.text || '').trim().length >= 30) {
            ch = probe;
            break;
          }
        }
      }
      novelChapterIndex = Number(ch?.index ?? safeIdx);
      novelTotalChapters = Number(ch?.chapterCount ?? novelTotalChapters) || 1;
      novelChapterTitle = ch?.title || novelToc[novelChapterIndex]?.title || contextOverride?.parentChapterName || `Capítulo ${novelChapterIndex + 1}`;
      novelChapterUrl = contextOverride?.parentChapterUrl || `${cleanPath}#ch=${novelChapterIndex}`;
      novelChapterText = ch?.text || '';
      const savePkg = contextOverride ? contextOverride.sourcePkg : 'local.novel';
      const saveSid = contextOverride ? contextOverride.sourceId : '0';
      const saveSrcName = contextOverride ? contextOverride.sourceName : 'Livro local';
      const saveWorkUrl = contextOverride?.work?.url || cleanPath;
      const saveWorkTitle = contextOverride?.work?.title || selectedWork?.title || metaTitle;
      if (contextOverride) {
        activeExtPkg = savePkg;
        activeSourceId = saveSid;
        activeSourceName = saveSrcName;
      } else {
        activeExtPkg = 'local.novel';
        activeSourceId = '0';
      }
      syncDiscordPresence('novel', saveWorkTitle, novelChapterTitle, false, {
        coverUrl: pickPublicDiscordCover(contextOverride?.work || selectedWork) || '',
        sourceName: saveSrcName,
        forceImmediate: true,
      });
      if (!incognitoMode) {
        invoke('record_reading_history', {
          item: {
            contentType: 'novel',
            mangaTitle: saveWorkTitle,
            mangaUrl: saveWorkUrl,
            chapterName: novelChapterTitle,
            chapterUrl: novelChapterUrl,
            sourcePkg: savePkg,
            sourceId: saveSid,
            coverUrl: coverRefForDb(selectedWork?.coverUrl || selectedWork?.thumbnailUrl) || null,
            pageIndex: novelChapterIndex,
            positionSec: resumePos,
            durationSec: 1,
            readAt: new Date().toISOString(),
          },
        }).catch(() => {});
      }
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Falha ao abrir livro local.', 'err');
      novelReaderOpen = false;
      novelEbookPath = '';
      novelParentChapterUrl = '';
      novelToc = [];
      novelTotalChapters = 0;
    } finally {
      novelLoading = false;
    }
  }

  async function openOfflineItem(item: IndexedDownloadDto, resumePage = 0, resumePos = 0) {
    const rawPath = item.path || '';
    const chMatch = rawPath.match(/#ch=(\d+)$/);
    const cleanPath = chMatch ? rawPath.slice(0, chMatch.index) : rawPath;
    const chIdx = chMatch ? Number(chMatch[1]) : Math.max(0, resumePage || 0);
    const lowPath = cleanPath.toLowerCase();
    const isEbook = /\.(mobi|azw|azw3|prc|epub)$/i.test(lowPath);
    const isNovel = item.mediaType === 'novel' || /\.(txt|epub|mobi|azw|azw3|prc|html|htm)$/i.test(lowPath);
    const isAnime = item.mediaType === 'anime' || /\.(mp4|mkv|webm)$/i.test(lowPath);

    if (isEbook) {
      selectedWork = { title: item.workTitle, url: cleanPath, sourceId: 0, contentType: 'novel' };
      await openLocalEbook(cleanPath, chIdx, resumePos);
      return;
    }

    if (isNovel) {
      novelEbookPath = '';
      novelToc = [];
      novelTotalChapters = 0;
      novelChapterIndex = 0;
      novelLoading = true;
      novelReaderOpen = true;
      activeChapter = null;
      selectedWork = { title: item.workTitle, url: cleanPath };
      activeExtPkg = 'local.novel';
      activeSourceId = '0';
      novelChapterTitle = item.chapterName;
      novelChapterUrl = cleanPath;
      novelScrollRatio = resumePos;
      novelRuntimeLabel = 'Local Offline';
      novelChapterText = '';
      try {
        const text = await invoke<string>('read_offline_novel_text', { path: cleanPath });
        novelChapterText = text || '';
        if (!incognitoMode) {
          invoke('record_reading_history', {
            item: {
              contentType: 'novel',
              mangaTitle: item.workTitle,
              mangaUrl: cleanPath,
              chapterName: item.chapterName,
              chapterUrl: cleanPath,
              sourcePkg: 'local.novel',
              sourceId: '0',
              coverUrl: null,
              pageIndex: 0,
              positionSec: resumePos,
              durationSec: 1,
              readAt: new Date().toISOString(),
            },
          }).catch(() => {});
        }
      } catch (e) {
        notify(typeof e === 'string' ? e : 'Falha ao abrir arquivo de novel offline.', 'err');
        novelReaderOpen = false;
      } finally {
        novelLoading = false;
      }
      return;
    }

    if (isAnime) {
      activeChapter = null;
      playerModalOpen = false;
      playerResolving = false;
      playerOpenUrl = item.path;
      playerOpenTitle = item.workTitle;
      playerEpisodeName = item.chapterName;
      playerEpisodeUrl = item.path;
      playerWorkUrl = item.path;
      playerSourcePkg = 'local.anime';
      playerSourceId = '0';
      playerCoverUrl = '';
      playerStartSec = resumePos;
      playerHeaders = {};
      playerVideoOptions = [{ url: item.path, quality: 'Local' }];
      playerEpisodes = [{ url: item.path, name: item.chapterName }];
      return;
    }

    chapterOpening = true;
    chapterError = null;
    activeChapter = { name: item.chapterName, url: item.path };
    selectedWork = { title: item.workTitle, url: item.path };
    readerPageIdx = resumePage;
    readerPages = [];
    try {
      let mapped: any[] = [];
      try {
        const refs = await invoke<Array<{ index: number; name: string; url: string; width?: number; height?: number; slices?: Array<{ url: string; width: number; height: number }> }>>(
          'open_offline_chapter_refs',
          { path: item.path, maxSliceHeight: 8192 }
        );
        mapped = refs.map((r) => ({
          index: r.index,
          url: r.name,
          dataUrl: r.url,
          width: r.width,
          height: r.height,
          slices: r.slices,
        }));
      } catch {
        const pages = await invoke<Array<{ index: number; name: string; mime: string; dataBase64: string }>>(
          'read_offline_chapter',
          { path: item.path }
        );
        mapped = pages.map((p) => ({
          index: p.index,
          url: p.name,
          dataUrl: `data:${p.mime};base64,${p.dataBase64}`,
        }));
      }
      readerPages = mapped;
      readerPageIdx = Math.max(0, Math.min(resumePage, Math.max(0, readerPages.length - 1)));
      syncDiscordPresence(
        'manga',
        item.workTitle,
        readerPages.length > 0 ? `${item.chapterName || 'Capítulo'} · Pág. ${readerPageIdx + 1}/${readerPages.length}` : (item.chapterName || ''),
        false,
        {
          coverUrl: pickPublicDiscordCover(selectedWork) || '',
          sourceName: activeSourceName || 'Offline',
          forceImmediate: true,
        },
      );
    } catch (e) {
      chapterError = toFriendlyError(e);
    } finally {
      chapterOpening = false;
    }
  }

  function persistPendingQueue() {
    if (downloadsRecover) {
      saveSetting(
        'downloads.pendingQueue',
        downloads.filter((d) => d.status !== 'done' && d.status !== 'canceled')
      );
    }
  }

  function enqueueDownloadTasks(items: DownloadTask[]) {
    if (items.length === 0) return;
    const incomingIds = new Set<string>();
    const toAdd: DownloadTask[] = [];
    for (const item of items) {
      if (!item.id || incomingIds.has(item.id)) continue;
      if (downloads.some((d) => d.id === item.id && d.status === 'running')) continue;
      canceledDownloadIds.delete(item.id);
      incomingIds.add(item.id);
      toAdd.push({
        ...item,
        progress: 0,
        status: downloadsPaused ? 'paused' : 'pending',
        error: undefined,
      });
    }
    if (toAdd.length === 0) return;
    downloads = [...toAdd, ...downloads.filter((d) => !incomingIds.has(d.id))];
    persistPendingQueue();
    if (!downloadsPaused) {
      void pumpDownloadQueue();
    }
  }

  async function pumpDownloadQueue() {
    if (downloadPumpActive || downloadsPaused) return;
    downloadPumpActive = true;
    try {
      while (!downloadsPaused) {
        const next = downloads.find((d) => d.status === 'pending');
        if (!next) break;
        const taskId = next.id;
        if (!next.pkgName || !next.sourceId || !next.chapterUrl) {
          downloads = downloads.map((d) =>
            d.id === taskId ? { ...d, progress: 0, status: 'error', error: 'Dados do capítulo incompletos para download.' } : d
          );
          persistPendingQueue();
          continue;
        }
        canceledDownloadIds.delete(taskId);
        downloads = downloads.map((d) =>
          d.id === taskId ? { ...d, progress: 15, status: 'running', error: undefined } : d
        );
        persistPendingQueue();
        try {
          const res = await invoke<{ savedPath: string; pagesCount: number; isCbz: boolean }>('download_chapter_offline', {
            pkgName: next.pkgName,
            sourceId: next.sourceId,
            sourceName: next.sourceName || 'Fonte',
            mediaType: next.mediaType || 'manga',
            workTitle: next.workTitle || 'Obra',
            chapterName: next.chapterName || 'Capítulo',
            chapterUrl: next.chapterUrl,
            saveAsCbz: null,
          });
          if (canceledDownloadIds.has(taskId)) {
            canceledDownloadIds.delete(taskId);
            downloads = downloads.map((d) =>
              d.id === taskId ? { ...d, progress: 0, status: 'canceled', error: 'Cancelado pelo usuário.' } : d
            );
            persistPendingQueue();
            continue;
          }
          downloads = downloads.map((d) =>
            d.id === taskId
              ? { ...d, progress: 100, status: 'done', subtitle: `${res.pagesCount} pág(s) • ${res.savedPath}`, error: undefined }
              : d
          );
          if (downloadsAutoRemove) {
            setTimeout(() => {
              downloads = downloads.filter((d) => !(d.id === taskId && d.status === 'done'));
              persistPendingQueue();
            }, 1800);
          }
          persistPendingQueue();
          notify(`Capítulo salvo (${res.pagesCount} pág(s))!`);
          // Best-effort Telegram Cloud auto-upload if enabled for this media type.
          try {
            const allSettings = await invoke<Record<string, string>>('get_all_app_settings');
            const gp = (k: string) => { try { return allSettings[k] !== undefined ? JSON.parse(allSettings[k]) : undefined; } catch { return undefined; } };
            const mtUpper = (next.mediaType || 'manga').toUpperCase();
            const mediaEnabled = mtUpper === 'ANIME' ? Boolean(gp('tg.enableAnime') ?? true) : mtUpper === 'NOVEL' ? Boolean(gp('tg.enableNovel') ?? true) : Boolean(gp('tg.enableManga') ?? true);
            if (Boolean(gp('tg.cloudEnabled')) && mediaEnabled && res.savedPath) {
              const mode = mtUpper === 'NOVEL' ? String(gp('tg.novelUploadMode') || 'ORIGINAL') : mtUpper === 'MANGA' ? String(gp('tg.uploadMode') || 'ORIGINAL') : 'ORIGINAL';
              const deleteSafe = Boolean(gp('tg.deleteLocalSafe'));
              const autoTrEnabled = mtUpper === 'NOVEL' ? Boolean(gp('tr.autoTranslateNovels') ?? false) : Boolean(gp('tr.autoTranslateAfterDownload') ?? false);
              if (mode === 'TRANSLATED') {
                // Adendo 08 §4: never auto-translate during Telegram Cloud upload; inform clearly and preserve original.
                notify('Telegram Cloud: tradução ausente para este capítulo. Traduza manualmente antes de enviar no modo Somente traduzido. Original mantido.', 'err');
              } else if (mode === 'ORIGINAL' || mode === 'BOTH' || mode === 'TRANSLATED_WHEN_AUTO') {
                const keepOriginal = mode !== 'ORIGINAL' || (mode === 'BOTH' && !autoTrEnabled);
                if (mode === 'BOTH' && !autoTrEnabled) {
                  notify('Telegram Cloud: tradução automática desativada; enviando apenas o original e mantendo arquivo local.', 'info');
                }
                invoke('telegram_cloud_enqueue_upload', {
                  mediaType: mtUpper,
                  workTitle: next.workTitle || 'Obra',
                  itemName: next.chapterName || 'Capítulo',
                  variant: 'ORIGINAL',
                  localPath: res.savedPath,
                  deleteLocalAfterVerify: keepOriginal ? false : deleteSafe,
                  translationPending: false,
                }).catch((err) => notify(`Telegram Cloud: ${String(err)}`, 'err'));
              }
            }
          } catch {}
          await refreshStorage(false);
        } catch (e) {
          if (canceledDownloadIds.has(taskId)) {
            canceledDownloadIds.delete(taskId);
            downloads = downloads.map((d) =>
              d.id === taskId ? { ...d, progress: 0, status: 'canceled', error: 'Cancelado pelo usuário.' } : d
            );
            persistPendingQueue();
            continue;
          }
          const msg = typeof e === 'string' ? e : 'Erro no download.';
          downloads = downloads.map((d) =>
            d.id === taskId ? { ...d, progress: 0, status: 'error', error: msg } : d
          );
          persistPendingQueue();
          notify(msg, 'err');
        }
      }
    } finally {
      downloadPumpActive = false;
      if (!downloadsPaused && downloads.some((d) => d.status === 'pending')) {
        void pumpDownloadQueue();
      }
    }
  }

  function pauseDownloadQueue() {
    downloadsPaused = true;
    downloads = downloads.map((d) => (d.status === 'pending' ? { ...d, status: 'paused' } : d));
    persistPendingQueue();
    notify('Fila de downloads pausada.');
  }

  function resumeDownloadQueue() {
    downloadsPaused = false;
    downloads = downloads.map((d) => (d.status === 'paused' ? { ...d, status: 'pending' } : d));
    persistPendingQueue();
    notify('Fila de downloads retomada.');
    void pumpDownloadQueue();
  }

  function cancelDownloadTask(taskId: string) {
    const target = downloads.find((d) => d.id === taskId);
    if (!target) return;
    if (target.status === 'running') {
      canceledDownloadIds.add(taskId);
      downloads = downloads.map((d) =>
        d.id === taskId ? { ...d, progress: 0, status: 'canceled', error: 'Cancelado pelo usuário.' } : d
      );
    } else if (target.status === 'pending' || target.status === 'paused') {
      downloads = downloads.map((d) =>
        d.id === taskId ? { ...d, progress: 0, status: 'canceled', error: 'Cancelado pelo usuário.' } : d
      );
    } else {
      downloads = downloads.filter((d) => d.id !== taskId);
    }
    persistPendingQueue();
  }

  function retryDownloadTask(taskId: string) {
    const target = downloads.find((d) => d.id === taskId);
    if (!target) return;
    canceledDownloadIds.delete(taskId);
    downloadsPaused = false;
    downloads = downloads.map((d) =>
      d.id === taskId
        ? { ...d, progress: 0, status: 'pending', error: undefined }
        : d.status === 'paused'
          ? { ...d, status: 'pending' }
          : d
    );
    persistPendingQueue();
    void pumpDownloadQueue();
  }

  function clearDoneDownloads() {
    downloads = downloads.filter((d) => d.status !== 'done' && d.status !== 'canceled');
    persistPendingQueue();
  }

  async function downloadChapterNow(ch: any) {
    const sid = exactSourceId({ sourceIdStr: activeSourceId, sourceId: selectedWork?.sourceId }) || activeSourceId;
    const workTitle = selectedWork?.title || 'Obra';
    const srcName = activeSourceName || 'Fonte';
    try {
      await downloadStore.enqueue({
        mediaType: mediaTab,
        pkgName: activeExtPkg,
        sourceId: sid,
        sourceName: srcName,
        workTitle,
        itemName: ch?.name || 'Capítulo',
        itemUrl: ch?.url || '',
        saveAsCbz: null,
      });
      notify(`Na fila: ${ch?.name || 'Capítulo'}`);
    } catch (e) {
      const msg = typeof e === 'string' ? e : 'Falha ao iniciar download.';
      notify(msg, 'err');
    }
  }

  function nextChaptersToDownload(limit: number): any[] {
    if (workChapters.length === 0) return [];
    const chrono = [...workChapters].reverse();
    const lastUrl = historyItems.find((h) => h.mangaUrl === selectedWork?.url)?.chapterUrl || '';
    let startIdx = 0;
    if (lastUrl) {
      const foundIdx = chrono.findIndex((c) => c.url === lastUrl);
      if (foundIdx >= 0) {
        startIdx = foundIdx + 1 < chrono.length ? foundIdx + 1 : foundIdx;
      }
    }
    return chrono.slice(startIdx, startIdx + limit);
  }

  async function downloadChaptersBulk(chapters: any[]) {
    if (bulkDownloadBusy || !selectedWork) return;
    const sid = exactSourceId({ sourceIdStr: activeSourceId, sourceId: selectedWork?.sourceId }) || activeSourceId;
    const unique: any[] = [];
    const seen = new Set<string>();
    for (const ch of chapters) {
      if (!ch?.url || seen.has(ch.url)) continue;
      seen.add(ch.url);
      unique.push(ch);
    }
    if (unique.length === 0) {
      notify('Nenhum capítulo selecionado para download.');
      return;
    }
    bulkDownloadBusy = true;
    const workTitle = selectedWork?.title || 'Obra';
    const srcName = activeSourceName || 'Fonte';
    try {
      await downloadStore.enqueueBatch(
        unique.map((ch) => ({
          mediaType: mediaTab,
          pkgName: activeExtPkg,
          sourceId: sid,
          sourceName: srcName,
          workTitle,
          itemName: ch.name || 'Capítulo',
          itemUrl: ch.url,
          saveAsCbz: null,
        }))
      );
      notify(`${unique.length} item(ns) adicionado(s) à fila de downloads.`);
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Erro ao enfileirar downloads em lote.', 'err');
    } finally {
      bulkDownloadBusy = false;
    }
  }

  function isRtlLangCode(code: string): boolean {
    return /^(ar|fa|he|ur|ps|yi)\b/i.test(String(code || '').trim());
  }

  function needsArabicFont(code: string): boolean {
    return /^(ar|fa|ur|ps)\b/i.test(String(code || '').trim());
  }

  async function runDesktopTranslationWorker() {
    if (trWorkerRunning) return;
    trWorkerRunning = true;
    try {
      while (!batchTranslateCancel) {
        const q = await invoke<any[]>('translation_queue_list').catch(() => []);
        const next = (q || []).find((j) => j.state === 'PENDING' || j.state === 'PARTIALLY_COMPLETED');
        if (!next) break;
        const jobId = String(next.id);
        const donePages = new Set<number>(Array.isArray(next.completedPages) ? next.completedPages.map(Number) : []);
        const workTitle = String(next.workTitle || 'Obra');
        const chName = String(next.chapterName || 'Capítulo');
        const chUrl = String(next.chapterUrl || '');
        const sourceLang = String(next.sourceLang || 'auto');
        const targetLang = String(next.targetLang || targetLangCode || 'pt-BR');
        const pageIsRtl = isRtlLangCode(sourceLang) || isRtlLangCode(targetLang) || /^(ja|jp)\b/i.test(sourceLang);
        const useArabic = needsArabicFont(targetLang);
        try {
          await invoke('translation_queue_set_state', { id: jobId, nextState: 'PREPARING', errorMsg: '' });
          let offlinePath = String(next.inputPath || '');
          if (!offlinePath) {
            const offline = await invoke<{ path: string } | null>('resolve_offline_media', {
              mediaType: 'manga',
              sourceName: activeSourceName || 'Fonte',
              workTitle,
              itemName: chName,
              itemUrl: chUrl,
            });
            offlinePath = offline?.path || '';
          }
          if (!offlinePath) {
            await invoke('translation_queue_set_state', { id: jobId, nextState: 'FAILED', errorMsg: 'Capítulo ainda não está disponível localmente.' });
            continue;
          }
          const pages = await invoke<Array<{ index: number; name: string; mime: string; dataBase64: string }>>('read_offline_chapter', { path: offlinePath });
          if (!pages.length) {
            await invoke('translation_queue_set_state', { id: jobId, nextState: 'FAILED', errorMsg: 'Nenhuma página legível encontrada no arquivo.' });
            continue;
          }
          const renderedPages: Array<[string, string]> = [];
          let interruptedState: string | null = null;
          for (const pg of pages) {
            const pageIdx = Number(pg.index);
            if (batchTranslateCancel) {
              interruptedState = 'CANCELLED';
              break;
            }
            const curQ = await invoke<any[]>('translation_queue_list').catch(() => []);
            const curJob = (curQ || []).find((x) => x.id === jobId);
            if (curJob && (curJob.state === 'PAUSED' || curJob.state === 'CANCELLED')) {
              interruptedState = curJob.state;
              break;
            }
            if (donePages.has(pageIdx)) {
              const cached = await invoke<{ ext?: string; dataBase64?: string } | null>('translation_stage_read_page', {
                jobId,
                pageIndex: pageIdx,
              }).catch(() => null);
              if (cached?.dataBase64) {
                const cachedExt = cached.ext === 'jpg' || cached.ext === 'jpeg' || cached.ext === 'webp' ? cached.ext : 'png';
                renderedPages.push([`${String(pageIdx + 1).padStart(3, '0')}.${cachedExt}`, cached.dataBase64]);
                continue;
              }
              // Se o cache da página renderizada não existir no disco, reprocessa a página em vez de usar o original sem tradução.
            }
            await invoke('translation_queue_set_state', { id: jobId, nextState: 'EXTRACTING_OCR', errorMsg: '' });
            const regs = await invoke<any[]>('ocr_recognize_page', {
              imageBase64: `data:${pg.mime};base64,${pg.dataBase64}`,
              isRtl: pageIsRtl,
            });
            if (!Array.isArray(regs)) {
              throw new Error(`Falha ao reconhecer texto na página ${pageIdx + 1}.`);
            }
            let outB64 = pg.dataBase64;
            let ext = 'jpg';
            if (regs.length > 0) {
              await invoke('translation_queue_set_state', { id: jobId, nextState: 'TRANSLATING', errorMsg: '' });
              const trRes = await invoke<any>('ocr_translate_batch', {
                request: {
                  texts: regs.map((r) => r.originalText || r.text || ''),
                  sourceLang: sourceLang === 'auto' ? undefined : sourceLang,
                  targetLang,
                },
              });
              if (!Array.isArray(trRes?.translations) || trRes.translations.length !== regs.length) {
                throw new Error(`Falha ao traduzir balões da página ${pageIdx + 1}.`);
              }
              regs.forEach((r, i) => {
                r.translatedText = trRes.translations[i];
              });
              await invoke('translation_queue_set_state', { id: jobId, nextState: 'RENDERING', errorMsg: '' });
              outB64 = await invoke<string>('ocr_render_page', {
                imageBase64: `data:${pg.mime};base64,${pg.dataBase64}`,
                regions: regs,
                useArabicFont: useArabic,
              });
              if (!outB64 || !outB64.length) {
                throw new Error(`Falha ao renderizar tradução na página ${pageIdx + 1}.`);
              }
              ext = 'png';
            }
            await invoke('translation_stage_write_page', {
              jobId,
              pageIndex: pageIdx,
              ext,
              dataBase64: outB64,
            });
            renderedPages.push([`${String(pageIdx + 1).padStart(3, '0')}.${ext}`, outB64]);
            donePages.add(pageIdx);
            await invoke('translation_queue_mark_page', { id: jobId, pageIndex: pageIdx, totalPages: pages.length });
          }
          if (interruptedState) {
            if (interruptedState === 'CANCELLED') {
              await invoke('translation_queue_set_state', { id: jobId, nextState: 'CANCELLED', errorMsg: '' });
              await invoke('translation_stage_clear', { jobId }).catch(() => {});
            } else {
              await invoke('translation_queue_set_state', { id: jobId, nextState: 'PAUSED', errorMsg: '' });
            }
            break;
          }
          const safeName = `${workTitle}_${chName}_traduzido_[${targetLang}].cbz`;
          await invoke('ocr_export_cbz_managed', { pages: renderedPages, fileName: safeName });
          await invoke('translation_queue_set_state', { id: jobId, nextState: 'COMPLETED', errorMsg: '' });
          await invoke('translation_stage_clear', { jobId }).catch(() => {});
          await refreshVerifiedTranslations();
        } catch (err) {
          await invoke('translation_queue_set_state', { id: jobId, nextState: 'FAILED', errorMsg: String(err || 'Erro na tradução.') });
        }
        await refreshGlobalTrBanner();
      }
    } finally {
      trWorkerRunning = false;
      batchTranslateStatus = null;
      await refreshGlobalTrBanner();
    }
  }

  async function runBatchTranslateChapters(chapters: any[]) {
    if (!selectedWork || mediaTab === 'anime' || chapters.length === 0) return;
    if (batchTranslateStatus?.running) return;
    batchTranslateCancel = false;
    const workTitle = selectedWork.title || 'Obra';
    const configuredSourceLang = String(gp('tr.sourceLang') || 'auto');
    const configuredTargetLang = String(gp('tr.targetLang') || targetLangCode || 'pt-BR');
    const configuredEngine = String(gp('tr.engine') || 'offline');
    const alreadyRows = await invoke<Array<{ chapter: string }>>('list_work_translated_chapters', {
      workTitle,
      chapters: chapters.map((c) => String(c.name || '')).filter(Boolean),
    }).catch(() => []);
    const alreadySet = new Set((alreadyRows || []).map((r) => r.chapter));
    const pending = chapters.filter((c) => !alreadySet.has(String(c.name || '')));
    if (pending.length === 0) {
      notify('Todos os capítulos selecionados já estão traduzidos.');
      return;
    }
    batchTranslateStatus = { running: true, done: 0, total: pending.length, current: '' };
    let queuedCount = 0;
    let failedCount = 0;
    for (const ch of pending) {
      if (batchTranslateCancel) break;
      const chName = String(ch.name || 'Capítulo');
      batchTranslateStatus = { running: true, done: queuedCount + failedCount, total: pending.length, current: chName };
      try {
        const offline = await invoke<{ path: string } | null>('resolve_offline_media', {
          mediaType: mediaTab,
          sourceName: activeSourceName || 'Fonte',
          workTitle,
          itemName: chName,
          itemUrl: ch.url || '',
        }).catch(() => null);
        if (!offline?.path) {
          await downloadStore.enqueue({
            mediaType: mediaTab,
            pkgName: activeExtPkg,
            sourceId: exactSourceId({ sourceIdStr: activeSourceId }),
            sourceName: activeSourceName || 'Fonte',
            workTitle,
            itemName: chName,
            itemUrl: ch.url || '',
          });
        }
        await invoke('translation_queue_enqueue', {
          req: {
            workTitle,
            workUrl: selectedWork.url || null,
            chapterName: chName,
            chapterUrl: ch.url || null,
            sourceId: activeSourceId || null,
            sourceLang: configuredSourceLang,
            targetLang: configuredTargetLang,
            engine: configuredEngine,
            origin: 'BATCH_WORK',
            inputPath: offline?.path || null,
            totalPages: 0,
            priority: 0,
          },
        });
        queuedCount++;
      } catch {
        failedCount++;
      }
    }
    notify(`${queuedCount} capítulo(s) adicionado(s) à fila de traduções${failedCount > 0 ? `, ${failedCount} erro(s)` : ''}.`);
    await refreshGlobalTrBanner();
    void runDesktopTranslationWorker();
  }

  function loadSetting(key: string, apply: (val: any) => void) {
    invoke<string | null>('get_app_setting', { key })
      .then((raw) => {
        if (raw) {
          try {
            apply(JSON.parse(raw));
          } catch {}
        }
      })
      .catch(() => {});
  }

  function saveSetting(key: string, val: any) {
    invoke('set_app_setting', { key, valueJson: JSON.stringify(val) }).catch(() => {});
  }

  // Lazy load per tab/section
  $effect(() => {
    const _tab = activeTab;
    const _sec = moreSection;
    if (discordEnabled && discordShowNav && !activeChapter && !novelReaderOpen && !playerModalOpen && !playerOpenUrl) {
      syncDiscordPresence('nav');
    }
  });
  $effect(() => {
    if (activeTab === 'browse') {
      invoke<ExtensionRepoMeta[]>('list_extension_repos', { mediaType: null })
        .then((v) => { if (Array.isArray(v)) savedRepos = v; })
        .catch(() => {});
      invoke<RepoCatalog[]>('get_cached_repo_catalogs', { mediaType: null })
        .then((v) => { if (Array.isArray(v)) cachedCatalogs = v; })
        .catch(() => {});
      if (mediaTab === 'anime' || mediaTab === 'streaming' || browseTab === 'addons') {
        invoke<ExternalRepo[]>('list_external_repos')
          .then((v) => (externalRepos = v))
          .catch(() => {});
      }
    } else if (activeTab === 'history' || (activeTab === 'updates' && layout === 'Yōkai')) {
      const targetType = activeTab === 'history' && !historyAllMedia ? mediaTab : null;
      invoke<HistoryEntry[]>('list_reading_history', { contentType: targetType })
        .then((v) => {
          historyItems = v;
          if (activeTab === 'history' && scrollEl && historyScrollTop > 0) {
            requestAnimationFrame(() => { if (scrollEl) scrollEl.scrollTop = historyScrollTop; });
          }
        })
        .catch(() => {});
    }
  });

  function openMoreSection(sec: MoreSection, skipPush = false) {
    if (!skipPush && (activeTab !== 'more' || moreSection !== sec)) {
      pushNavHistory();
    }
    activeTab = 'more';
    moreSection = sec;
    if (sec === 'sync') {
      invoke<SyncOverview>('nox_sync_overview').then((v) => (syncInfo = v)).catch(() => {});
    } else if (sec === 'local') {
      invoke<LocalItem[]>('scan_local_folder', { customPath: null }).then((v) => { if (Array.isArray(v)) localItems = v; }).catch(() => {});
      refreshStorage(false);
    } else if (sec === 'translation' && aiProviders.length === 0) {
      invoke<any[]>('list_ai_providers').then((v) => (aiProviders = v)).catch(() => {});
    } else if (sec === 'telegram') {
      invoke<any>('telegram_status').then((v) => (telegramInfo = v)).catch(() => {});
    } else if (sec === 'stats') {
      invoke<any>('get_library_stats').then((v) => (statsData = v)).catch(() => {});
    } else if (sec === 'settings') {
      settingsCategory = 'main';
      invoke<any>('get_bridge_status').then((v) => (bridgeInfo = v)).catch(() => {});
      refreshStorage(false);
    }
  }

  async function addRepository() {
    const url = newRepoUrl.trim();
    if (!url) return;
    busy = true;
    try {
      const cat = await invoke<RepoCatalog>('add_or_fetch_repo', { url, mediaType: mediaTab });
      savedRepos = await invoke<ExtensionRepoMeta[]>('list_extension_repos', { mediaType: null }).then((v) => Array.isArray(v) ? v : savedRepos);
      cachedCatalogs = await invoke<RepoCatalog[]>('get_cached_repo_catalogs', { mediaType: null }).then((v) => Array.isArray(v) ? v : cachedCatalogs);
      newRepoUrl = '';
      showRepoModal = false;
      browseTab = 'extensions';
      notify(`${cat.name} (${cat.extensionCount} ${t.extensionsCount})`);
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Erro ao adicionar repositório.', 'err');
    } finally {
      busy = false;
    }
  }

  async function removeRepository(url: string) {
    await invoke('remove_extension_repo', { url });
    savedRepos = await invoke<ExtensionRepoMeta[]>('list_extension_repos', { mediaType: null }).then((v) => Array.isArray(v) ? v : savedRepos);
    cachedCatalogs = await invoke<RepoCatalog[]>('get_cached_repo_catalogs', { mediaType: null }).then((v) => Array.isArray(v) ? v : cachedCatalogs);
    notify('Repositório removido.');
  }

  async function refreshAllRepos() {
    if (savedRepos.length === 0) return;
    busy = true;
    let okCount = 0;
    let failCount = 0;
    try {
      for (const r of savedRepos) {
        try {
          await invoke('add_or_fetch_repo', { url: r.url, mediaType: r.mediaType || 'manga' });
          okCount += 1;
        } catch {
          failCount += 1;
        }
      }
      cachedCatalogs = await invoke<RepoCatalog[]>('get_cached_repo_catalogs', { mediaType: null }).then((v) => Array.isArray(v) ? v : cachedCatalogs);
      savedRepos = await invoke<ExtensionRepoMeta[]>('list_extension_repos', { mediaType: null }).then((v) => Array.isArray(v) ? v : savedRepos);
      extUpdatesList = await invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: false }).catch(() => extUpdatesList);
      notify(
        failCount > 0
          ? `Repositórios atualizados (${okCount} ok, ${failCount} falha(s)).`
          : `Repositórios atualizados (${okCount}).`,
        failCount > 0 ? 'err' : 'ok',
      );
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Falha ao atualizar.', 'err');
    } finally {
      busy = false;
    }
  }

  async function checkExtUpdatesNow(refreshRepos = true) {
    busy = true;
    try {
      const found = await invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos });
      extUpdatesList = found;
      if (refreshRepos) {
        cachedCatalogs = await invoke<RepoCatalog[]>('get_cached_repo_catalogs', { mediaType: null }).then((v) => Array.isArray(v) ? v : cachedCatalogs);
        savedRepos = await invoke<ExtensionRepoMeta[]>('list_extension_repos', { mediaType: null }).then((v) => Array.isArray(v) ? v : savedRepos);
      }
      notify(found.length > 0 ? `${found.length} atualização(ões) de extensão disponível(is)!` : 'Todas as extensões estão atualizadas.');
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Erro verificando atualizações de extensões.', 'err');
    } finally {
      busy = false;
    }
  }

  async function refreshReposAndCatalogs() {
    const [repos, cats] = await Promise.all([
      invoke<ExtensionRepoMeta[]>('list_extension_repos', { mediaType: null }).catch(() => savedRepos),
      invoke<RepoCatalog[]>('get_cached_repo_catalogs', { mediaType: null }).catch(() => cachedCatalogs),
    ]);
    if (Array.isArray(repos)) savedRepos = repos;
    if (Array.isArray(cats)) cachedCatalogs = cats;
    extUpdatesList = await invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: false }).catch(() => extUpdatesList);
  }

  async function addExternalRepoFromUrl(rawUrl: string) {
    const url = rawUrl.trim();
    if (!url) return;
    try {
      const added = await invoke<ExternalRepo>('add_external_repo', {
        url,
        forcedFormat: null,
      });
      externalRepos = await invoke<ExternalRepo[]>('list_external_repos');
      notify(`${added.format}: ${added.name}`);
    } catch (e) {
      notify(toFriendlyError(e).message, 'err');
    }
  }

  function clearExtOpState(pkgName: string) {
    if (pkgName in extBusyByPkg) {
      const next = { ...extBusyByPkg };
      delete next[pkgName];
      extBusyByPkg = next;
    }
  }

  function clearExtError(pkgName: string) {
    if (pkgName in extErrorByPkg) {
      const next = { ...extErrorByPkg };
      delete next[pkgName];
      extErrorByPkg = next;
    }
  }

  function cancelExtensionOp(pkgName: string) {
    clearExtOpState(pkgName);
    extInstallTasks = extInstallTasks.filter((d) => d.id !== `ext:${pkgName}` && d.id !== `ext-upd:${pkgName}`);
    void invoke('cancel_bridge_request', { method: null, tag: 'ext' }).catch(() => {});
  }

  async function updateSingleExtensionSafe(ext: RepoExtension) {
    extBusyByPkg = { ...extBusyByPkg, [ext.pkgName]: 'updating' };
    clearExtError(ext.pkgName);
    const taskId = `ext-upd:${ext.pkgName}`;
    extInstallTasks = [
      { id: taskId, title: `Atualizar ${ext.name}`, subtitle: `v${ext.versionName}`, progress: 30, status: 'running' },
      ...extInstallTasks.filter((d) => d.id !== taskId),
    ];
    try {
      await invoke<InstalledExt>('update_extension', {
        repoUrl: ext.repoUrl || cachedCatalogs[0]?.repoUrl || '',
        entry: ext,
      });
      installed = await invoke<InstalledExt[]>('list_installed_extensions');
      extUpdatesList = await invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: false }).catch(() => []);
      extInstallTasks = extInstallTasks.filter((d) => d.id !== taskId);
      notify(`${ext.name} atualizada para v${ext.versionName} (preferências preservadas)!`);
    } catch (e) {
      const msg = toFriendlyError(e).message;
      extErrorByPkg = { ...extErrorByPkg, [ext.pkgName]: msg };
      extInstallTasks = extInstallTasks.map((d) => (d.id === taskId ? { ...d, status: 'error', error: msg } : d));
      notify(msg, 'err');
    } finally {
      clearExtOpState(ext.pkgName);
    }
  }

  async function updateAllExtensionsSafe() {
    busy = true;
    try {
      const res = await invoke<{ updated: string[]; failed: [string, string][] }>('update_all_extensions', { mediaType: mediaTab, refreshRepos: true });
      installed = await invoke<InstalledExt[]>('list_installed_extensions');
      extUpdatesList = await invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: false }).catch(() => []);
      notify(`Atualização em lote: ${res.updated.length} atualizada(s), ${res.failed.length} falha(s).`, res.failed.length > 0 ? 'err' : 'ok');
    } catch (e) {
      notify(toFriendlyError(e).message, 'err');
    } finally {
      busy = false;
    }
  }

  async function installSingleExtension(ext: RepoExtension) {
    extBusyByPkg = { ...extBusyByPkg, [ext.pkgName]: 'installing' };
    clearExtError(ext.pkgName);
    const taskId = `ext:${ext.pkgName}`;
    extInstallTasks = [
      { id: taskId, title: ext.name, subtitle: `v${ext.versionName}`, progress: 30, status: 'running' },
      ...extInstallTasks.filter((d) => d.id !== taskId),
    ];
    try {
      await invoke<InstalledExt>('install_extension', {
        repoUrl: ext.repoUrl || cachedCatalogs[0]?.repoUrl || '',
        entry: ext,
      });
      installed = await invoke<InstalledExt[]>('list_installed_extensions');
      extInstallTasks = extInstallTasks.filter((d) => d.id !== taskId);
      notify(`${ext.name} instalada.`);
    } catch (e) {
      const raw = typeof e === 'string' ? e : '';
      if (raw.startsWith('SIGNATURE_CONFLICT::')) {
        signatureConflictMsg = raw.replace('SIGNATURE_CONFLICT::', '');
        extInstallTasks = extInstallTasks.filter((d) => d.id !== taskId);
      } else {
        const msg = toFriendlyError(e).message;
        extErrorByPkg = { ...extErrorByPkg, [ext.pkgName]: msg };
        extInstallTasks = extInstallTasks.map((d) => (d.id === taskId ? { ...d, status: 'error', error: msg } : d));
        notify(msg, 'err');
      }
    } finally {
      clearExtOpState(ext.pkgName);
    }
  }

  async function importLocalExtFile() {
    const path = importLocalPath.trim();
    if (!path) return;
    busy = true;
    try {
      await invoke<InstalledExt>('import_local_extension', { filePath: path, mediaType: mediaTab });
      installed = await invoke<InstalledExt[]>('list_installed_extensions');
      importLocalPath = '';
      showImportLocalModal = false;
      notify('Extensão local importada com sucesso.');
    } catch (e) {
      const msg = typeof e === 'string' ? e : 'Falha ao importar extensão local.';
      if (msg.startsWith('SIGNATURE_CONFLICT::')) {
        signatureConflictMsg = msg.replace('SIGNATURE_CONFLICT::', '');
      } else {
        notify(msg, 'err');
      }
    } finally {
      busy = false;
    }
  }

  async function removeSingleExtension(pkgName: string) {
    extBusyByPkg = { ...extBusyByPkg, [pkgName]: 'removing' };
    clearExtError(pkgName);
    try {
      await invoke('remove_extension', { pkgName });
      installed = await invoke<InstalledExt[]>('list_installed_extensions');
      extUpdatesList = await invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: false }).catch(() => extUpdatesList);
      iconFetchAttempted.delete(pkgName);
      notify('Extensão removida.');
    } catch (e) {
      const msg = toFriendlyError(e).message;
      extErrorByPkg = { ...extErrorByPkg, [pkgName]: msg };
      notify(msg, 'err');
    } finally {
      clearExtOpState(pkgName);
    }
  }

  async function runBatchInstall() {
    const queue = allExtensionsForMedia.filter((e) => {
      if (!showNsfw && e.isNsfw) return false;
      if (installedByPkg.has(e.pkgName)) return false;
      return !!batchSelectedLangs[canonicalizeLang(e.lang)];
    });
    if (queue.length === 0) return;
    batchRunning = true;
    batchCancelRequested = false;
    batchProgress = { done: 0, total: queue.length, current: '', failed: 0 };
    for (const ext of queue) {
      if (batchCancelRequested) break;
      batchProgress = { ...batchProgress, current: ext.name };
      try {
        await invoke<InstalledExt>('install_extension', {
          repoUrl: ext.repoUrl || cachedCatalogs[0]?.repoUrl || '',
          entry: ext,
        });
      } catch {
        batchProgress = { ...batchProgress, failed: batchProgress.failed + 1 };
      }
      batchProgress = { ...batchProgress, done: batchProgress.done + 1 };
    }
    installed = await invoke<InstalledExt[]>('list_installed_extensions');
    batchRunning = false;
    showBatchModal = false;
    notify(`Instalação em massa concluída (${batchProgress.done - batchProgress.failed}/${batchProgress.total}).`);
  }

  async function addExternalRepo() {
    if (!externalUrl.trim()) return;
    busy = true;
    try {
      const added = await invoke<ExternalRepo>('add_external_repo', {
        url: externalUrl.trim(),
        forcedFormat: null,
      });
      externalRepos = await invoke<ExternalRepo[]>('list_external_repos');
      externalUrl = '';
      notify(`${added.format}: ${added.name}`);
    } catch (e) {
      notify(typeof e === 'string' ? e : 'URL de repositório inválida.', 'err');
    } finally {
      busy = false;
    }
  }

  function toggleEnabledLang(code: string) {
    let next: string[];
    if (code === '*') {
      next = enabledExtLangs.includes('*') ? defaultEnabledExtLangs('pt-BR') : ['*'];
    } else if (enabledExtLangs.includes('*')) {
      next = [code];
    } else if (enabledExtLangs.includes(code)) {
      if (enabledExtLangs.length === 1) return;
      next = enabledExtLangs.filter((l) => l !== code);
    } else {
      next = [...enabledExtLangs, code];
    }
    enabledExtLangs = next;
    enabledExtLangsByMedia = { ...enabledExtLangsByMedia, [mediaTab]: next };
    extVisibleLimit = 48;
    saveSetting(`ext.enabledLangs.${mediaTab}`, next);
    if (mediaTab === 'manga') saveSetting('ext.enabledLangs', next);
  }

  function persistSearchHistoryMap(map: SearchHistoryMap) {
    sourceSearchHistoryMap = map;
    try {
      if (typeof localStorage !== 'undefined') {
        localStorage.setItem('nox.sourceSearchHistory.v1', JSON.stringify(map));
      }
    } catch {}
  }

  async function openSource(pkgName: string, sourceId: string, name: string, initialMode: 'popular' | 'latest' = 'popular') {
    pushNavHistory();
    activeExtPkg = pkgName;
    activeSourceId = sourceId;
    activeSourceName = name;
    lastUsedSourceByMedia = { ...lastUsedSourceByMedia, [mediaTab]: sourceId };
    saveSetting(`browse.lastUsedSource.${mediaTab}`, sourceId);
    selectedWork = null;
    showWorkDetail = false;
    workChapters = [];
    searchResults = [];
    searchError = null;
    loadMoreError = '';
    loadingMoreSearch = false;
    browseQuery = '';
    sourceMode = initialMode;
    sourceFilters = [];
    defaultSourceFilters = [];
    showSourceFilters = false;
    sourceSearchHistory = sourceSearchHistoryMap[`${mediaTab}:${sourceId}`] || [];
    const extObj = installed.find((e) => e.pkgName === pkgName);
    const srcMeta = extObj?.sources?.find((s) => String(s.id) === String(sourceId)) as any;
    sourceSupportsLatest = Boolean(srcMeta?.supportsLatest ?? true);
    const isNovel = mediaTab === 'novel' || extObj?.extClass === 'novel-js';
    const loadFiltersDeferred = () => {
      if (isNovel) {
        const pluginUrl = extObj?.repoUrl || '';
        const jsPath = extObj?.jarPath || '';
        const baseSite = extObj?.sources?.[0]?.baseUrl || '';
        invoke<any>('novel_filters', { pluginUrl, jsPath, pkgName, site: baseSite })
          .then((res) => {
            if (activeSourceId !== sourceId) return;
            if (typeof res?.supportsLatest === 'boolean') sourceSupportsLatest = res.supportsLatest;
            if (Array.isArray(res?.filters)) {
              defaultSourceFilters = cloneFilters(res.filters);
              sourceFilters = cloneFilters(res.filters);
            }
          })
          .catch(() => {});
      } else {
        invoke<any>('get_source_filters', { pkgName, sourceId, mediaType: mediaTab })
          .then((res) => {
            if (activeSourceId !== sourceId) return;
            if (typeof res?.supportsLatest === 'boolean') sourceSupportsLatest = res.supportsLatest;
            if (Array.isArray(res?.filters)) {
              defaultSourceFilters = cloneFilters(res.filters);
              sourceFilters = cloneFilters(res.filters);
            }
          })
          .catch(() => {});
      }
    };
    const snapKey = `${mediaTab}::${pkgName}::${sourceId}::${initialMode}::::`;
    const cachedSnap = catalogSnapshots.get(snapKey);
    if (cachedSnap && cachedSnap.results.length > 0) {
      searchResults = cachedSnap.results;
      searchPage = cachedSnap.page;
      searchHasNextPage = cachedSnap.hasNextPage;
      if (Array.isArray(cachedSnap.filters) && cachedSnap.filters.length > 0) {
        sourceFilters = cloneFilters(cachedSnap.filters);
      } else {
        loadFiltersDeferred();
      }
      hydrateCatalogCovers(cachedSnap.results, pkgName, sourceId, searchGen);
      requestAnimationFrame(() => {
        if (scrollEl && cachedSnap.scrollTop > 0) scrollEl.scrollTop = cachedSnap.scrollTop;
      });
      return;
    }
    await runSourceSearch(initialMode);
    if (activeSourceId === sourceId && !searchError) {
      loadFiltersDeferred();
    }
  }

  function resolveSourceWebViewUrl(rawUrl: string | undefined, webUrl: string | undefined, baseUrl: string | undefined): string {
    const cleanWeb = String(webUrl || '').trim();
    if (/^https?:\/\//i.test(cleanWeb)) return cleanWeb;
    const cleanRaw = String(rawUrl || '').trim();
    if (/^https?:\/\//i.test(cleanRaw)) return cleanRaw;
    const cleanBase = String(baseUrl || '').trim();
    if (cleanRaw.startsWith('/') && /^https?:\/\//i.test(cleanBase)) {
      return cleanBase.replace(/\/$/, '') + cleanRaw;
    }
    // Never fabricate "<baseUrl>/339" from bare numeric/opaque source IDs (e.g. Amuy).
    return /^https?:\/\//i.test(cleanBase) ? cleanBase : '';
  }

  function openDirectSourceWebView(
    pkgName: string,
    sourceId: string,
    name: string,
    targetUrl?: string,
    resumeMode: 'catalog' | 'detail' | 'chapter' = 'catalog',
    webUrlHint?: string,
  ) {
    const s = installedSourcesList.find((x) => x.sourceId === sourceId);
    const url = resolveSourceWebViewUrl(targetUrl, webUrlHint, s?.baseUrl);
    if (!url) {
      settingsModalTarget = { pkgName, sourceId, name, baseUrl: s?.baseUrl || '' };
      return;
    }
    pendingWebViewResume = { pkgName, sourceId, url, mode: resumeMode };
    invoke('open_source_webview', {
      sourceId,
      url,
      title: `Verificação — ${name}`,
      userAgent: null,
    })
      .then(() => {
        notify('WebView integrada aberta — conclua a verificação para retomar automaticamente.', 'info');
      })
      .catch((e) => {
        pendingWebViewResume = null;
        notify(typeof e === 'string' ? e : 'Não foi possível abrir a WebView integrada.', 'err');
      });
  }

  function hydrateCatalogCovers(
    items: any[],
    pkgName: string,
    sourceId: string,
    gen: number,
    opts?: { clearFailed?: boolean },
  ) {
    if (!Array.isArray(items) || items.length === 0) return;
    if (opts?.clearFailed) {
      for (const m of items) {
        const u = m?.thumbnailUrl;
        if (!u) continue;
        coverFailed.delete(`t:${u}`);
        coverFailed.delete(`f:${u}`);
        coverFallbackStates.delete(u);
      }
    }
    const rawUrls = items
      .map((m) => m?.thumbnailUrl)
      .filter((u): u is string => Boolean(u) && !coverCache.has(`t:${u}`) && (opts?.clearFailed || !coverFailed.get(`t:${u}`)));
    const uniqueUrls = Array.from(new Set<string>(rawUrls));
    if (uniqueUrls.length === 0) return;
    const CONCURRENCY = Math.min(4, uniqueUrls.length);
    let cursor = 0;
    const worker = async () => {
      while (cursor < uniqueUrls.length) {
        if (gen !== searchGen) return;
        const nextUrl = uniqueUrls[cursor++];
        if (!nextUrl) continue;
        await fetchCoverLazy(nextUrl, pkgName, sourceId, true);
      }
    };
    void Promise.all(Array.from({ length: CONCURRENCY }, () => worker()));
  }

  function rewriteThumbToCover(url: string): string {
    return url
      .replace('noxthumb://localhost/', 'noxcover://localhost/')
      .replace('noxthumb.localhost/', 'noxcover.localhost/')
      .replace(/^noxthumb:\/\//i, 'noxcover://');
  }

  function isPlatformCoverUrl(url: string): boolean {
    return url.startsWith('noxcover://localhost/') || url.includes('noxcover.localhost/');
  }

  function isPlatformThumbUrl(url: string): boolean {
    return url.startsWith('noxthumb://localhost/') || url.includes('noxthumb.localhost/');
  }

  function isLocalFilePath(u: string): boolean {
    return u.startsWith('/') || /^[A-Za-z]:[\\/]/.test(u);
  }

  async function fetchCoverLazy(
    url: string | undefined,
    pkgOverride?: string,
    srcOverride?: string,
    thumb = true,
    upgradeIfBetter = false
  ) {
    const pkg = pkgOverride || activeExtPkg;
    const sid = srcOverride || activeSourceId;
    if (!url) return;
    const cacheId = thumb ? `t:${url}` : `f:${url}`;
    const flightKey = upgradeIfBetter ? `u:${cacheId}` : cacheId;
    if (!upgradeIfBetter && (coverCache.has(cacheId) || coverFailed.get(cacheId))) return;
    if (coverInFlight.has(flightKey)) return;
    if (url.startsWith('data:image/')) {
      coverCache.set(`t:${url}`, url);
      coverCache.set(`f:${url}`, url);
      return;
    }
    if (isLocalFilePath(url)) {
      coverInFlight.add(flightKey);
      try {
        const dataUrl = await invoke<string>('load_local_image_data_url', { path: url });
        if (dataUrl && dataUrl.startsWith('data:image/')) {
          coverCache.set(`t:${url}`, dataUrl);
          coverCache.set(`f:${url}`, dataUrl);
        } else {
          coverFailed.set(cacheId, true);
        }
      } catch {
        coverFailed.set(cacheId, true);
      } finally {
        coverInFlight.delete(flightKey);
      }
      return;
    }
    // Issue 6.2: STRICT namespacing — NEVER store a noxthumb:// URL under f: or bare url!
    if (isPlatformCoverUrl(url)) {
      coverCache.set(`f:${url}`, url);
      if (thumb) coverCache.set(`t:${url}`, url);
      return;
    }
    if (isPlatformThumbUrl(url)) {
      coverCache.set(`t:${url}`, url);
      if (!thumb) {
        coverCache.set(`f:${url}`, rewriteThumbToCover(url));
      }
      return;
    }
    if (!sid && !url.startsWith('noxcover://') && !url.startsWith('http')) return;
    coverInFlight.add(flightKey);
    try {
      let protoUrl = '';
      let lastErr: unknown = null;
      const attempts = upgradeIfBetter ? 1 : 2;
      for (let i = 0; i < attempts; i++) {
        try {
          protoUrl = await invoke<string>('resolve_cover_url', {
            pkgName: pkg || '',
            sourceId: sid || 'local',
            url,
            thumb,
            upgradeIfBetter,
          });
          if (protoUrl) break;
        } catch (err) {
          lastErr = err;
        }
        if (i + 1 < attempts) {
          await new Promise((r) => setTimeout(r, 600));
        }
      }
      if (protoUrl) {
        if (!thumb && isPlatformThumbUrl(protoUrl)) {
          coverCache.set(cacheId, rewriteThumbToCover(protoUrl));
        } else {
          coverCache.set(cacheId, protoUrl);
        }
      } else if (!upgradeIfBetter) {
        coverFailed.set(cacheId, true);
        void lastErr;
      }
    } catch {
      if (!upgradeIfBetter) coverFailed.set(cacheId, true);
    } finally {
      coverInFlight.delete(flightKey);
    }
  }

  function coverDisplaySrc(rawUrl: string | undefined, thumb = true): string {
    if (!rawUrl) return '';
    if (rawUrl.startsWith('data:image/')) return rawUrl;
    if (!thumb) {
      const fullHit = coverCache.get(`f:${rawUrl}`);
      if (fullHit) return isPlatformThumbUrl(fullHit) ? rewriteThumbToCover(fullHit) : fullHit;
      if (isPlatformCoverUrl(rawUrl)) return rawUrl;
      if (isPlatformThumbUrl(rawUrl)) return rewriteThumbToCover(rawUrl);
      const thumbHit = coverCache.get(`t:${rawUrl}`);
      if (thumbHit) return isPlatformThumbUrl(thumbHit) ? rewriteThumbToCover(thumbHit) : thumbHit;
      return '';
    }
    const hit = coverCache.get(`t:${rawUrl}`) || coverCache.get(`f:${rawUrl}`);
    if (hit) return hit;
    if (isPlatformCoverUrl(rawUrl) || isPlatformThumbUrl(rawUrl)) {
      return rawUrl;
    }
    return '';
  }

  function handleCoverError(
    rawUrl: string | undefined,
    pkgOverride?: string,
    srcOverride?: string,
    thumb = true,
    originalCoverUrl?: string | null,
  ) {
    if (!rawUrl) return;
    const prev = coverFallbackStates.get(rawUrl) ?? { triedThumb: false, triedFull: false, triedOriginal: false };
    const { step, nextState, targetUrl } = resolveNextCoverFallback(prev, rawUrl, originalCoverUrl, thumb);
    coverFallbackStates.set(rawUrl, nextState);
    const cacheId = thumb ? `t:${rawUrl}` : `f:${rawUrl}`;
    if (step === 'try_full') {
      coverCache.delete(cacheId);
      if (rawUrl.includes('noxthumb')) {
        coverCache.set(cacheId, targetUrl);
      } else {
        fetchCoverLazy(rawUrl, pkgOverride, srcOverride, false);
      }
      return;
    }
    if (step === 'try_original') {
      coverCache.delete(cacheId);
      invoke<string>('resolve_cover_url', {
        pkgName: pkgOverride || '',
        sourceId: srcOverride || 'local',
        url: targetUrl,
        thumb: false,
        upgradeIfBetter: false,
      })
        .then((protoUrl) => {
          if (protoUrl) {
            coverCache.set(`t:${rawUrl}`, protoUrl);
            coverCache.set(`f:${rawUrl}`, protoUrl);
            coverCache.set(`f:${targetUrl}`, protoUrl);
          } else {
            coverFailed.set(cacheId, true);
          }
        })
        .catch(() => {
          coverFailed.set(cacheId, true);
        });
      return;
    }
    coverFailed.set(cacheId, true);
  }

  async function runSourceSearch(modeOverride?: 'popular' | 'latest' | 'search', opts?: { forceRefresh?: boolean }) {
    if (!activeExtPkg || !activeSourceId) return;
    const mode = modeOverride ?? (browseQuery.trim() ? 'search' : sourceMode);
    sourceMode = mode;
    const gen = ++searchGen;
    void invoke('cancel_bridge_request', { method: null, tag: 'browse' }).catch(() => {});
    if (browseQuery.trim() && !incognitoMode) {
      const scope = `${mediaTab}:${activeSourceId}`;
      const nextMap = recordSearchHistoryEntry(sourceSearchHistoryMap, scope, browseQuery);
      persistSearchHistoryMap(nextMap);
      sourceSearchHistory = nextMap[scope] || [];
    }
    busy = true;
    searchLoading = true;
    loadingMoreSearch = false;
    searchError = null;
    visibleSearchCount = 60;
    try {
      const extObj = installed.find((e) => e.pkgName === activeExtPkg);
      const isNovel = mediaTab === 'novel' || extObj?.extClass === 'novel-js';
      const activeFilters = hasActiveFilterChanges(sourceFilters, defaultSourceFilters) ? sourceFilters : null;
      const filterSig = activeFilters ? JSON.stringify(activeFilters) : '';
      let nextResults: any[] = [];
      let nextHasMore = false;
      let nextRt = '';
      if (isNovel) {
        const pluginUrl = extObj?.repoUrl || '';
        const jsPath = extObj?.jarPath || '';
        const pkgName = extObj?.pkgName || '';
        const baseSite = extObj?.sources?.[0]?.baseUrl || '';
        const res: any = mode === 'latest'
          ? await invoke('novel_latest', { pluginUrl, jsPath, pkgName, site: baseSite, page: 1, filters: activeFilters })
          : mode === 'search' && browseQuery.trim()
            ? await invoke('novel_search', { pluginUrl, jsPath, pkgName, site: baseSite, query: browseQuery, page: 1, filters: activeFilters })
            : await invoke('novel_popular', { pluginUrl, jsPath, pkgName, site: baseSite, page: 1, filters: activeFilters });
        if (typeof res?.supportsLatest === 'boolean') sourceSupportsLatest = res.supportsLatest;
        nextResults = res?.novels ?? [];
        nextHasMore = Boolean(res?.hasNextPage ?? nextResults.length >= 12);
        nextRt = res?.runtime || '';
      } else if (mediaTab === 'anime') {
        const res: any = mode === 'latest'
          ? await invoke('anime_latest', { pkgName: activeExtPkg, sourceId: activeSourceId, page: 1 })
          : mode === 'popular' && !browseQuery.trim() && !activeFilters
            ? await invoke('anime_popular', { pkgName: activeExtPkg, sourceId: activeSourceId, page: 1 })
            : await invoke('anime_search', { pkgName: activeExtPkg, sourceId: activeSourceId, query: browseQuery, page: 1, filters: activeFilters });
        nextResults = res?.animes ?? [];
        nextHasMore = Boolean(res?.hasNextPage);
      } else {
        const res: any = mode === 'latest'
          ? await invoke('manga_latest', { pkgName: activeExtPkg, sourceId: activeSourceId, page: 1 })
          : mode === 'popular' && !browseQuery.trim() && !activeFilters
            ? await invoke('manga_popular', { pkgName: activeExtPkg, sourceId: activeSourceId, page: 1 })
            : await invoke('search_manga', { pkgName: activeExtPkg, sourceId: activeSourceId, query: browseQuery, page: 1, filters: activeFilters });
        nextResults = res?.mangas ?? [];
        nextHasMore = Boolean(res?.hasNextPage);
      }
      if (gen !== searchGen) return; // drop stale response!
      const deduped = dedupeByKey(nextResults, (x) => String(x?.url || ''));
      searchResults = deduped;
      searchPage = 1;
      searchHasNextPage = nextHasMore && deduped.length > 0;
      loadMoreError = '';
      if (opts?.forceRefresh || scrollEl) {
        if (opts?.forceRefresh && scrollEl) scrollEl.scrollTop = 0;
      }
      catalogSnapshots.set(`${mediaTab}::${activeExtPkg}::${activeSourceId}::${mode}::${browseQuery}::${filterSig}`, {
        results: deduped,
        page: 1,
        hasNextPage: searchHasNextPage,
        filters: cloneFilters(sourceFilters),
        scrollTop: 0,
      });
      if (nextRt) novelRuntimeLabel = nextRt;
      // Gentle sliding worker pool (concurrency 4, clears failed on explicit forceRefresh)
      hydrateCatalogCovers(deduped, activeExtPkg, activeSourceId, gen, { clearFailed: Boolean(opts?.forceRefresh) });
    } catch (e) {
      if (gen === searchGen) {
        const fe = toFriendlyError(e);
        if (fe.kind === 'unsupported_latest' || mode === 'latest' && String(e || '').includes('LATEST_NOT_SUPPORTED')) {
          sourceSupportsLatest = false;
        }
        searchError = fe;
      }
    } finally {
      if (gen === searchGen) {
        searchLoading = false;
        busy = false;
      }
    }
  }

  async function loadNextSourcePage() {
    if (!activeExtPkg || !activeSourceId || loadingMoreSearch || !searchHasNextPage || searchLoading) return;
    const gen = searchGen;
    const nextPage = searchPage + 1;
    loadingMoreSearch = true;
    loadMoreError = '';
    try {
      const extObj = installed.find((e) => e.pkgName === activeExtPkg);
      const isNovel = mediaTab === 'novel' || extObj?.extClass === 'novel-js';
      const activeFilters = hasActiveFilterChanges(sourceFilters, defaultSourceFilters) ? sourceFilters : null;
      let batch: any[] = [];
      let more = false;
      if (isNovel) {
        const pluginUrl = extObj?.repoUrl || '';
        const jsPath = extObj?.jarPath || '';
        const pkgName = extObj?.pkgName || '';
        const baseSite = extObj?.sources?.[0]?.baseUrl || '';
        const res: any = sourceMode === 'latest'
          ? await invoke('novel_latest', { pluginUrl, jsPath, pkgName, site: baseSite, page: nextPage, filters: activeFilters })
          : sourceMode === 'search' && browseQuery.trim()
            ? await invoke('novel_search', { pluginUrl, jsPath, pkgName, site: baseSite, query: browseQuery, page: nextPage, filters: activeFilters })
            : await invoke('novel_popular', { pluginUrl, jsPath, pkgName, site: baseSite, page: nextPage, filters: activeFilters });
        batch = res?.novels ?? [];
        more = Boolean(res?.hasNextPage ?? batch.length >= 12);
      } else if (mediaTab === 'anime') {
        const res: any = sourceMode === 'latest'
          ? await invoke('anime_latest', { pkgName: activeExtPkg, sourceId: activeSourceId, page: nextPage })
          : sourceMode === 'popular' && !browseQuery.trim() && !activeFilters
            ? await invoke('anime_popular', { pkgName: activeExtPkg, sourceId: activeSourceId, page: nextPage })
            : await invoke('anime_search', { pkgName: activeExtPkg, sourceId: activeSourceId, query: browseQuery, page: nextPage, filters: activeFilters });
        batch = res?.animes ?? [];
        more = Boolean(res?.hasNextPage);
      } else {
        const res: any = sourceMode === 'latest'
          ? await invoke('manga_latest', { pkgName: activeExtPkg, sourceId: activeSourceId, page: nextPage })
          : sourceMode === 'popular' && !browseQuery.trim() && !activeFilters
            ? await invoke('manga_popular', { pkgName: activeExtPkg, sourceId: activeSourceId, page: nextPage })
            : await invoke('search_manga', { pkgName: activeExtPkg, sourceId: activeSourceId, query: browseQuery, page: nextPage, filters: activeFilters });
        batch = res?.mangas ?? [];
        more = Boolean(res?.hasNextPage);
      }
      if (gen !== searchGen) return;
      const merged = dedupeByKey([...searchResults, ...batch], (x) => String(x?.url || ''));
      const addedCount = merged.length - searchResults.length;
      if (addedCount <= 0) {
        searchHasNextPage = false;
        return;
      }
      const added = merged.slice(searchResults.length);
      searchResults = merged;
      searchPage = nextPage;
      searchHasNextPage = more;
      const loadMoreFilterSig = activeFilters ? JSON.stringify(activeFilters) : '';
      catalogSnapshots.set(`${mediaTab}::${activeExtPkg}::${activeSourceId}::${sourceMode}::${browseQuery}::${loadMoreFilterSig}`, {
        results: searchResults,
        page: searchPage,
        hasNextPage: searchHasNextPage,
        filters: cloneFilters(sourceFilters),
        scrollTop: scrollEl?.scrollTop ?? 0,
      });
      hydrateCatalogCovers(searchResults, activeExtPkg, activeSourceId, gen);
    } catch (e) {
      if (gen === searchGen) {
        const fe = toFriendlyError(e);
        if (fe.kind === 'unsupported_latest') sourceSupportsLatest = false;
        loadMoreError = fe.message;
      }
    } finally {
      if (gen === searchGen) loadingMoreSearch = false;
    }
  }

  $effect(() => {
    const sentinel = extListSentinelEl;
    const root = scrollEl;
    if (!sentinel || !root || activeTab !== 'browse' || browseTab !== 'extensions' || activeSourceId) return;
    const io = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting) && renderedAvailableCount < totalAvailableUninstalled) {
          extVisibleLimit += 48;
        }
      },
      { root, rootMargin: '500px 0px' }
    );
    io.observe(sentinel);
    return () => io.disconnect();
  });

  $effect(() => {
    const sentinel = searchSentinelEl;
    const root = scrollEl;
    if (!sentinel || !root || !activeSourceId || showWorkDetail || activeTab !== 'browse') return;
    const io = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting)) {
          void loadNextSourcePage();
        }
      },
      { root, rootMargin: '600px 0px' }
    );
    io.observe(sentinel);
    return () => io.disconnect();
  });

  async function saveSavedSearchesList(next: SavedSearchEntry[]) {
    savedSearches = next;
    try {
      await invoke('set_saved_searches', { items: next });
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Erro ao salvar pesquisas.', 'err');
    }
  }

  async function addSavedSearchEntry(nameRaw: string, queryRaw: string, includeFilters = true) {
    const query = queryRaw.trim();
    if (!query && !(includeFilters && sourceFilters.length > 0)) {
      notify('Digite um termo de busca para salvar.', 'err');
      return;
    }
    const name = nameRaw.trim() || query || `Filtros (${activeSourceName})`;
    const id = `${mediaTab}:${activeSourceId || 'global'}:${Date.now()}`;
    const entry: SavedSearchEntry = {
      id,
      name,
      query,
      sourceId: activeSourceId || '',
      sourceName: activeSourceName || 'Global',
      pkgName: activeExtPkg || '',
      mediaType: mediaTab,
      filters: includeFilters && sourceFilters.length > 0 ? JSON.parse(JSON.stringify(sourceFilters)) : null,
    };
    await saveSavedSearchesList([entry, ...savedSearches]);
    ssNewName = '';
    ssNewQuery = '';
    notify(`Pesquisa "${name}" salva.`);
  }

  async function renameSavedSearchEntry(id: string, nameRaw: string, queryRaw: string) {
    const name = nameRaw.trim();
    const query = queryRaw.trim();
    if (!name && !query) return;
    const next = savedSearches.map((s) =>
      s.id === id ? { ...s, name: name || query, query } : s
    );
    await saveSavedSearchesList(next);
    ssEditingId = '';
    notify('Pesquisa atualizada.');
  }

  async function deleteSavedSearchEntry(id: string) {
    const next = savedSearches.filter((s) => s.id !== id);
    await saveSavedSearchesList(next);
    notify('Pesquisa removida.');
  }

  async function applySavedSearchEntry(ss: SavedSearchEntry) {
    showSavedSearchesModal = false;
    const targetMedia = normalizeContentType(ss.mediaType);
    if (!isMediaVisible(targetMedia, visFlags)) {
      notify('Esta categoria está oculta nas configurações de Aparência.', 'err');
      return;
    }
    const switchedSource = ss.sourceId && ss.sourceId !== activeSourceId;
    if (switchedSource) {
      const extMatch = installed.find((ex) =>
        (ss.pkgName && ex.pkgName === ss.pkgName) ||
        ((ex.mediaType || 'manga') === targetMedia && ex.sources.some((s) => String(s.id) === exactSourceId(ss)))
      );
      if (extMatch) {
        const src = extMatch.sources.find((s) => String(s.id) === exactSourceId(ss)) || extMatch.sources[0];
        if (src) {
          mediaTab = targetMedia;
          activeTab = 'browse';
          activeExtPkg = extMatch.pkgName;
          activeSourceId = String(src.id);
          activeSourceName = src.name || ss.sourceName || extMatch.name;
          selectedWork = null;
          showWorkDetail = false;
          sourceFilters = [];
          defaultSourceFilters = [];
          const isNovel = targetMedia === 'novel' || extMatch.extClass === 'novel-js';
          try {
            const fRes: any = isNovel
              ? await invoke('novel_filters', { pluginUrl: extMatch.repoUrl || '', jsPath: extMatch.jarPath || '', pkgName: extMatch.pkgName, site: extMatch.sources?.[0]?.baseUrl || '' })
              : await invoke('get_source_filters', { pkgName: extMatch.pkgName, sourceId: String(src.id), mediaType: targetMedia });
            if (typeof fRes?.supportsLatest === 'boolean') sourceSupportsLatest = fRes.supportsLatest;
            if (Array.isArray(fRes?.filters)) defaultSourceFilters = cloneFilters(fRes.filters);
          } catch {}
        }
      }
    }
    browseQuery = ss.query || '';
    if (Array.isArray(ss.filters) && ss.filters.length > 0) {
      sourceFilters = cloneFilters(ss.filters);
    } else {
      sourceFilters = cloneFilters(defaultSourceFilters);
    }
    if (activeSourceId && activeExtPkg) {
      await runSourceSearch(browseQuery.trim() || (ss.filters?.length ?? 0) > 0 ? 'search' : 'popular', { forceRefresh: true });
    } else {
      notify(`Pesquisa "${ss.name || ss.query}" selecionada.`);
    }
  }

  function localChaptersForWork(title: string | undefined | null, contentType: string | undefined | null): any[] {
    const clean = String(title || '').trim().toLowerCase();
    if (!clean || indexedDownloads.length === 0) return [];
    const targetMedia = String(contentType || mediaTab || 'manga').toLowerCase();
    const out: any[] = [];
    for (let i = 0; i < indexedDownloads.length; i++) {
      const d = indexedDownloads[i];
      if ((d.mediaType || 'manga').toLowerCase() !== targetMedia) continue;
      if ((d.workTitle || '').trim().toLowerCase() !== clean) continue;
      out.push({
        url: d.path,
        name: d.chapterName,
        scanlator: d.sourceName || 'Local',
        dateUpload: 0,
        isLocal: true,
        localPath: d.path,
      });
    }
    out.sort((a, b) => titleCollator.compare(a.name, b.name));
    return out;
  }

  function canonicalStreamingUrl(fmt: string, provId: string, metaType: string, metaId: string): string {
    const scheme = fmt === 'Stremio' ? 'stremio' : fmt === 'Nuvio JS' ? 'nuvio' : 'cs3';
    return `${scheme}://${provId}/${metaType || 'series'}/${encodeURIComponent(String(metaId))}`;
  }

  function buildStreamingPlayerEpisodes(): Array<{ url: string; name: string; episodeNumber?: number }> {
    return (workChapters || []).map((c: any) => ({
      url: String(c?.url || ''),
      name: String(c?.name || ''),
      episodeNumber: Number.isFinite(Number(c?.episodeNumber)) && Number(c.episodeNumber) >= 0 ? Number(c.episodeNumber) : undefined,
    }));
  }

  async function openStreamingLibraryWork(item: any) {
    const gen = ++detailsGen;
    ++streamingStreamsGen;
    const rawUrl = String(item?.url || '');
    mediaTab = 'streaming';
    showWorkDetail = true;
    chaptersError = null;
    detailsLoading = true;
    workChapters = [];
    workTrackerCount = 0;
    streamingDetailMeta = null;
    streamingStreamOptions = [];
    streamingStreamOptionsLoading = false;
    streamingStreamOptionsForLabel = '';
    streamingStreamOptionsVideoId = '';
    selectedWork = { ...item, contentType: 'streaming' };
    activeExtPkg = '';
    activeSourceId = 'streaming';
    activeSourceName = item?.author || 'Streaming';
    const m = rawUrl.match(/^(stremio|cs3|nuvio|streaming):\/\/([^/]+)\/([^/]+)(?:\/(.+))?$/i);
    if (!m) {
      workChapters = localChaptersForWork(item?.title || '', 'streaming');
      detailsLoading = false;
      return;
    }
    const scheme = m[1].toLowerCase();
    const provId = m[2];
    const metaType = m[4] ? m[3] : 'series';
    const metaId = decodeURIComponent(m[4] ? m[4] : m[3]);
    activeSourceId = provId;
    activeExtPkg = `streaming.${provId}`;
    try {
      if (scheme === 'stremio') {
        let repo = externalRepos.find((r) => r.id === provId && r.format === 'Stremio');
        if (!repo?.url) {
          try {
            externalRepos = await invoke<ExternalRepo[]>('list_external_repos');
            repo = externalRepos.find((r) => r.id === provId && r.format === 'Stremio');
          } catch {}
        }
        if (!repo?.url) {
          throw new Error('Addon Stremio não encontrado ou desativado.');
        }
        activeSourceName = repo.name;
        const meta = await invoke<any>('stremio_meta', {
          manifestUrl: repo.url,
          contentType: metaType,
          itemId: metaId,
        });
        if (gen !== detailsGen) return;
        const tmdbIdMatch = String(meta?.id || metaId).match(/^tmdb:(\d+)/i);
        const legWeb = /^https?:\/\//i.test(String(meta?.website || '')) ? String(meta.website) : '';
        streamingDetailMeta = {
          provFormat: 'Stremio',
          provUrl: repo.url,
          provId,
          metaType: meta?.type || metaType,
          metaId: meta?.id || metaId,
          website: legWeb,
          tmdbId: tmdbIdMatch ? tmdbIdMatch[1] : undefined,
          hasCatalog: true,
        };
        const stremioSid = provId.startsWith('stremio:') ? provId : `stremio:${provId}`;
        selectedWork = {
          ...selectedWork,
          url: canonicalStreamingUrl('Stremio', provId, meta?.type || metaType, meta?.id || metaId),
          sourceId: stremioSid,
          sourceIdStr: stremioSid,
          title: meta?.name || selectedWork.title,
          description: meta?.description || selectedWork.description || '',
          coverUrl: meta?.poster || selectedWork.coverUrl || '',
          originalCoverUrl: meta?.poster || selectedWork.originalCoverUrl || '',
          thumbnailUrl: meta?.poster || selectedWork.thumbnailUrl || '',
          background: meta?.background || '',
          genres: Array.isArray(meta?.genres) ? meta.genres : [],
          releaseInfo: meta?.release_info || '',
          imdbRating: meta?.imdb_rating || '',
          runtime: meta?.runtime || '',
          cast: Array.isArray(meta?.cast) ? meta.cast : [],
          director: Array.isArray(meta?.director) ? meta.director : [],
          country: meta?.country || '',
          showStatus: meta?.status || '',
          type: meta?.type || metaType,
          website: legWeb,
        };
        workChapters = Array.isArray(meta?.videos)
          ? meta.videos.map((v: any) => ({
              url: v.id,
              name: v.title || (v.episode != null ? `Episódio ${v.episode}` : 'Episódio'),
              season: v.season ?? null,
              episode: v.episode ?? null,
              episodeNumber: v.episode ?? -1,
              overview: v.overview || '',
              previewUrl: v.thumbnail || '',
              released: v.released || '',
            }))
          : [];
        void refreshWorkTrackerCount(selectedWork, provId);
        if (workChapters.length === 0) {
          void loadStreamingOptionsForChapter({ url: meta?.id || metaId, name: meta?.name || selectedWork.title });
        }
      } else if (scheme === 'nuvio') {
        const plugins = await invoke<any[]>('list_installed_external_plugins').catch(() => []);
        const pl = (Array.isArray(plugins) ? plugins : []).find((p) => p.id === provId && p.format === 'Nuvio JS');
        if (!pl) throw new Error('Plugin Nuvio JS não encontrado ou desativado.');
        activeSourceName = pl.name;
        const det = await invoke<any>('nuvio_meta', { pluginId: pl.id, itemId: metaId, mediaType: metaType }).catch(() => null);
        if (gen !== detailsGen) return;
        const legWeb = /^https?:\/\//i.test(String(det?.website || det?.webUrl || '')) ? String(det.website || det.webUrl) : '';
        streamingDetailMeta = {
          provFormat: 'Nuvio JS',
          provUrl: '',
          provId,
          providerName: pl.name,
          metaType: det?.type || metaType,
          metaId,
          website: legWeb,
          tmdbId: String(det?.tmdbId || det?.id || metaId).replace(/^tmdb:/i, ''),
          hasCatalog: !pl.isResolverOnly,
        };
        const nuvioSid = provId.startsWith('nuvio:') ? provId : `nuvio:${provId}`;
        selectedWork = {
          ...selectedWork,
          url: canonicalStreamingUrl('Nuvio JS', provId, det?.type || metaType, metaId),
          sourceId: nuvioSid,
          sourceIdStr: nuvioSid,
          title: det?.name || det?.title || selectedWork.title,
          description: det?.description || det?.plot || selectedWork.description || '',
          coverUrl: det?.poster || det?.posterUrl || selectedWork.coverUrl || '',
          originalCoverUrl: det?.poster || det?.posterUrl || selectedWork.originalCoverUrl || '',
          thumbnailUrl: det?.poster || det?.posterUrl || selectedWork.thumbnailUrl || '',
          genres: Array.isArray(det?.genres) ? det.genres : [],
          type: det?.type || metaType,
          website: legWeb,
        };
        const rawEps = Array.isArray(det?.videos) ? det.videos : (Array.isArray(det?.episodes) ? det.episodes : []);
        workChapters = rawEps.map((ep: any) => ({
          url: ep.id || ep.data || ep.url,
          name: ep.title || ep.name || (ep.episode != null ? `Episódio ${ep.episode}` : 'Episódio'),
          season: ep.season ?? null,
          episode: ep.episode ?? null,
          episodeNumber: ep.episode ?? -1,
        }));
        void refreshWorkTrackerCount(selectedWork, provId);
        if (workChapters.length === 0) {
          void loadStreamingOptionsForChapter({ url: metaId, name: selectedWork.title });
        }
      } else {
        const plugins = await invoke<any[]>('list_installed_external_plugins').catch(() => []);
        const pl = (Array.isArray(plugins) ? plugins : []).find((p) => p.id === provId);
        if (!pl) {
          throw new Error('Fonte de Streaming não encontrada ou desativada.');
        }
        const origin = `cs3:${pl.pluginClass}`;
        const providerName = pl.providerNames?.[0] || pl.name;
        activeSourceName = pl.name;
        const det = await invoke<any>('cs3_load_details', {
          origin,
          provider: providerName,
          url: metaId,
        });
        if (gen !== detailsGen) return;
        const legWeb = /^https?:\/\//i.test(String(det?.url || metaId)) ? String(det?.url || metaId) : '';
        streamingDetailMeta = {
          provFormat: 'CloudStream',
          provUrl: '',
          provId,
          origin,
          providerName,
          metaType: det?.type || metaType,
          metaId,
          website: legWeb,
          hasCatalog: true,
        };
        const isMovie = /movie|filme/i.test(String(det?.type || metaType));
        const cs3Sid = provId.startsWith('cs3:') ? provId : `cs3:${provId}`;
        selectedWork = {
          ...selectedWork,
          url: canonicalStreamingUrl('CloudStream', provId, det?.type || metaType, metaId),
          sourceId: cs3Sid,
          sourceIdStr: cs3Sid,
          title: det?.name || selectedWork.title,
          description: det?.plot || selectedWork.description || '',
          coverUrl: det?.posterUrl || selectedWork.coverUrl || '',
          originalCoverUrl: det?.posterUrl || selectedWork.originalCoverUrl || '',
          thumbnailUrl: det?.posterUrl || selectedWork.thumbnailUrl || '',
          background: det?.backgroundPosterUrl || '',
          genres: Array.isArray(det?.tags) ? det.tags : [],
          year: det?.year || null,
          duration: det?.duration || null,
          score: det?.score || null,
          showStatus: det?.showStatus || '',
          type: det?.type || metaType,
          website: legWeb,
        };
        const eps = Array.isArray(det?.episodes) ? det.episodes : [];
        workChapters = isMovie && eps.length <= 1
          ? []
          : eps.map((ep: any) => ({
              url: ep.data,
              name: ep.name || (ep.episode != null ? `Episódio ${ep.episode}` : 'Episódio'),
              season: ep.season ?? null,
              episode: ep.episode ?? null,
              episodeNumber: ep.episode ?? -1,
              dubStatus: ep.dubStatus || '',
              previewUrl: ep.posterUrl || '',
            }));
        void refreshWorkTrackerCount(selectedWork, provId);
        if (workChapters.length === 0) {
          const mvData = String(det?.dataUrl || eps[0]?.data || metaId);
          void loadStreamingOptionsForChapter({ url: mvData, name: selectedWork.title });
        }
      }
    } catch (e) {
      if (gen !== detailsGen) return;
      workChapters = localChaptersForWork(item?.title || '', 'streaming');
      if (workChapters.length === 0) chaptersError = toFriendlyError(e);
    } finally {
      if (gen === detailsGen) detailsLoading = false;
    }
  }

  async function loadStreamingOptionsForChapter(ch: any) {
    const info = streamingDetailMeta;
    if (!info) return;
    const gen = ++streamingStreamsGen;
    const videoId = String(ch?.url || info.metaId);
    const label = String(ch?.name || selectedWork?.title || 'Streaming');
    streamingStreamOptionsVideoId = videoId;
    streamingStreamOptionsForLabel = label;
    streamingStreamOptionsLoading = true;
    streamingStreamOptions = [];
    try {
      let primary: any[] = [];
      let aggStreams: any[] = [];
      let aggSubs: any[] = [];
      let nuvioStreams: any[] = [];
      if (info.provFormat === 'Stremio') {
        const [pRes, aRes, sRes, nRes] = await Promise.all([
          invoke<any[]>('stremio_streams', {
            manifestUrl: info.provUrl,
            contentType: info.metaType,
            videoId,
          }).catch(() => []),
          invoke<any[]>('stremio_aggregate_streams', {
            contentType: info.metaType,
            videoId,
            excludeManifestUrl: info.provUrl,
          }).catch(() => []),
          invoke<any[]>('stremio_aggregate_subtitles', {
            contentType: info.metaType,
            videoId,
          }).catch(() => []),
          info.tmdbId
            ? invoke<any[]>('nuvio_aggregate_streams', {
                tmdbId: info.tmdbId,
                mediaType: info.metaType,
                season: ch?.season ?? null,
                episode: ch?.episode ?? null,
              }).catch(() => [])
            : Promise.resolve([]),
        ]);
        primary = (Array.isArray(pRes) ? pRes : []).map((s) => ({
          ...s,
          addonName: s.addonName || activeSourceName,
          addonId: s.addonId || info.provId,
          ecosystem: 'Stremio',
        }));
        aggStreams = Array.isArray(aRes) ? aRes : [];
        aggSubs = Array.isArray(sRes) ? sRes : [];
        nuvioStreams = Array.isArray(nRes) ? nRes : [];
      } else if (info.provFormat === 'Nuvio JS') {
        const nRes = await invoke<any>('nuvio_execute_plugin', {
          pluginId: info.provId,
          tmdbId: info.tmdbId || videoId,
          mediaType: info.metaType,
          season: ch?.season ?? null,
          episode: ch?.episode ?? null,
          settingsJson: null,
        }).catch(() => []);
        primary = (Array.isArray(nRes) ? nRes : []).map((s: any) => ({
          name: s.name || activeSourceName,
          title: s.title || s.quality || 'Stream',
          url: s.url || '',
          headers: s.headers || {},
          subtitles: Array.isArray(s.subtitles) ? s.subtitles : [],
          addonName: activeSourceName,
          addonId: info.provId,
          ecosystem: 'Nuvio JS',
        }));
      } else {
        const res = await invoke<any>('cs3_extract_links', {
          origin: info.origin,
          provider: info.providerName,
          data: videoId,
        });
        const subs = Array.isArray(res?.subtitles) ? res.subtitles : [];
        primary = (Array.isArray(res?.links) ? res.links : []).map((l: any) => ({
          name: l.source || info.providerName || activeSourceName,
          title: l.name || (l.quality ? `${l.quality}p` : 'Stream'),
          url: l.url,
          headers: l.headers && Object.keys(l.headers).length ? l.headers : (l.referer ? { Referer: l.referer } : {}),
          subtitles: subs,
          addonName: activeSourceName,
          addonId: info.provId,
          ecosystem: 'CloudStream',
        }));
      }
      if (gen !== streamingStreamsGen) return;
      const merged = [...primary, ...aggStreams, ...nuvioStreams].map((s) => ({
        ...s,
        subtitles: [...(Array.isArray(s?.subtitles) ? s.subtitles : []), ...aggSubs],
      }));
      streamingStreamOptions = merged;
      if (merged.length === 0) {
        notify('Nenhuma opção de reprodução encontrada para este item.', 'err');
      }
    } catch (e) {
      if (gen !== streamingStreamsGen) return;
      notify(typeof e === 'string' ? e : 'Erro ao buscar links de reprodução.', 'err');
    } finally {
      if (gen === streamingStreamsGen) streamingStreamOptionsLoading = false;
    }
  }

  async function playStreamingOption(s: any) {
    const info = streamingDetailMeta;
    if (!info) return;
    const videoId = streamingStreamOptionsVideoId || info.metaId;
    const epLabel = streamingStreamOptionsForLabel || String(selectedWork?.title || 'Streaming');
    const title =
      selectedWork?.title && epLabel.toLowerCase() !== String(selectedWork.title).toLowerCase()
        ? `${selectedWork.title} — ${epLabel}`
        : epLabel;
    const subs = Array.isArray(s?.subtitles)
      ? s.subtitles.map((x: any) => String(x?.url || '').trim()).filter(Boolean)
      : [];
    const reqHeaders: Record<string, string> = s?.headers || {};
    let playUrl = String(s?.url || '');
    if (!playUrl && (s?.info_hash || s?.is_torrent_info_hash)) {
      const configured = (await invoke<any[]>('debrid_list_providers').catch(() => [])).find((d: any) => d?.configured);
      if (configured && s?.info_hash) {
        try {
          const resolved = await invoke<{ url?: string }>('debrid_resolve_magnet', {
            providerId: configured.id,
            magnet: `magnet:?xt=urn:btih:${s.info_hash}`,
            season: null,
            episode: null,
          });
          if (resolved?.url) playUrl = resolved.url;
        } catch (e) {
          notify(typeof e === 'string' ? e : 'Falha ao resolver mídia via Debrid.', 'err');
          return;
        }
      } else {
        notify('Esta fonte requer um serviço Debrid configurado ou P2P ativado nas configurações.', 'err');
        return;
      }
    }
    if (!playUrl) {
      notify(s?.unsupported_reason || 'Nenhum link direto disponível para reprodução imediata.', 'err');
      return;
    }
    const httpOpts = streamingStreamOptions
      .filter((x) => x?.url && !x.is_torrent_info_hash && !x.info_hash)
      .map((x) => ({ url: x.url, quality: x.title || x.name || undefined, headers: x.headers || {} }));
    playerEpisodes = buildStreamingPlayerEpisodes();
    playerIsStreaming = true;
    playerCoverUrl = pickPublicDiscordCover(selectedWork) || '';
    playerWorkUrl = String(selectedWork?.url || '');
    playerEpisodeUrl = videoId;
    playerEpisodeName =
      selectedWork?.title && epLabel.toLowerCase() === String(selectedWork.title).toLowerCase()
        ? 'Filme'
        : epLabel;
    playerSourcePkg = `streaming.${info.provId}`;
    playerSourceId = info.provId;
    let startSec = 0;
    try {
      const saved = await invoke<any>('get_chapter_progress', {
        contentType: 'streaming',
        sourcePkg: playerSourcePkg,
        mangaUrl: playerWorkUrl,
        chapterUrl: videoId,
      });
      if (saved && Number(saved.positionSec) > 5 && !saved.completed) {
        startSec = Number(saved.positionSec);
      }
    } catch {}
    playerStartSec = startSec;
    playerOpenUrl = playUrl;
    playerOpenTitle = title;
    playerVideoOptions = httpOpts;
    playerSubtitlePaths = subs;
    playerHeaders = reqHeaders;
    playerModalOpen = true;
  }

  async function openStreamingChapter(ch: any) {
    const info = streamingDetailMeta;
    if (!info) {
      notify('Abra a fonte de Streaming para reproduzir este item.', 'err');
      return;
    }
    await loadStreamingOptionsForChapter(ch);
    const playable = streamingStreamOptions.find((s) => s?.url && !s.is_torrent_info_hash && !s.info_hash);
    if (streamingStreamOptions.length === 1 && playable) {
      await playStreamingOption(playable);
    } else if (playable) {
      notify(`${streamingStreamOptions.length} opção(ões) disponível(is) — selecione abaixo.`, 'ok');
    }
  }

  function openLibraryWork(item: LibraryItem) {
    pushNavHistory();
    const itemMedia = (item.contentType || mediaTab || 'manga') as MediaTab;
    mediaTab = itemMedia;
    workOriginTab = 'library';
    const u = item.url || '';
    if (itemMedia === 'streaming' || u.startsWith('stremio://') || u.startsWith('cs3://') || u.startsWith('nuvio://') || u.startsWith('streaming://')) {
      void openStreamingLibraryWork(item);
      return;
    }
    const itemSid = exactSourceId(item);
    const matchExt = installed.find(
      (ex) => (ex.mediaType || 'manga') === itemMedia && ex.sources.some((s) => String(s.id) === itemSid)
    );
    if (matchExt) {
      activeExtPkg = matchExt.pkgName;
      activeSourceId = itemSid;
      activeSourceName = matchExt.sources.find((s) => String(s.id) === itemSid)?.name || matchExt.name;
      openWorkDetails(item, false, true);
    } else if (
      itemMedia === 'novel' &&
      (itemSid === '0' || /\.(mobi|azw|azw3|prc|epub|html|htm|txt)$/i.test(item.url || ''))
    ) {
      activeExtPkg = '';
      activeSourceId = '0';
      activeSourceName = 'Fonte local';
      openWorkDetails(item, false, true);
    } else {
      ++detailsGen;
      void invoke('cancel_bridge_request', { method: null }).catch(() => {});
      activeExtPkg = '';
      activeSourceId = itemSid || 'local';
      activeSourceName = resolveSourceName(itemSid, itemMedia);
      selectedWork = item;
      showWorkDetail = true;
      workChapters = localChaptersForWork(item.title, itemMedia);
      chaptersError = null;
      detailsLoading = false;
      workTrackerCount = 0;
      void refreshWorkTrackerCount(item, activeSourceId);
    }
  }

  async function checkSourcesHealth() {
    if (sourceHealthBusy) return;
    sourceHealthBusy = true;
    sourceHealthSummary = null;
    try {
      const [bridgeRes, diagRes, updRes, extRes] = await Promise.allSettled([
        invoke<any>('get_bridge_status'),
        invoke<string[]>('get_bridge_diagnostics'),
        invoke<ExtensionUpdateDto[]>('check_extension_updates', { refreshRepos: false }),
        invoke<InstalledExt[]>('list_installed_extensions'),
      ]);
      const bridge = bridgeRes.status === 'fulfilled' ? bridgeRes.value : null;
      if (bridge) bridgeInfo = bridge;
      const diags = diagRes.status === 'fulfilled' && Array.isArray(diagRes.value) ? diagRes.value : [];
      const upds = updRes.status === 'fulfilled' && Array.isArray(updRes.value) ? updRes.value : [];
      if (updRes.status === 'fulfilled') extUpdatesList = upds;
      const exts = extRes.status === 'fulfilled' && Array.isArray(extRes.value) ? extRes.value : installed;
      if (extRes.status === 'fulfilled') installed = exts;

      const sandboxOk = Boolean(bridge?.sandboxAvailable ?? bridge?.sandbox_available ?? false);
      const rawWorkers = bridge?.activeWorkers ?? bridge?.active_workers;
      const workers = Array.isArray(rawWorkers)
        ? rawWorkers.length
        : (typeof rawWorkers === 'number' && Number.isFinite(rawWorkers) ? rawWorkers : 0);
      const errLines = diags.filter((d) => /err|fail|timeout|denied|refused|exception/i.test(d)).length;
      const ok = sandboxOk && errLines === 0;
      const text = `Bridge: ${sandboxOk ? 'OK' : 'indisponível'} · Workers: ${workers} · Extensões: ${exts.length} · Atualizações: ${upds.length}${errLines > 0 ? ` · Alertas: ${errLines}` : ''}`;
      sourceHealthSummary = {
        ok,
        text,
        details: diags.slice(-3).join(' | ') || (bridge?.sandboxDetail || bridge?.sandbox_detail || ''),
      };
      notify(
        ok ? 'Saúde das fontes verificada: operacional.' : `Saúde das fontes verificada com alertas (${errLines}).`,
        ok ? 'ok' : 'err'
      );
    } catch (e) {
      const msg = typeof e === 'string' ? e : 'Falha ao verificar saúde das fontes.';
      sourceHealthSummary = { ok: false, text: msg };
      notify(msg, 'err');
    } finally {
      sourceHealthBusy = false;
    }
  }

  function preResolveNextAnimeEpisode() {
    if (!playerEpisodeUrl || playerEpisodes.length < 2) return;
    const idx = playerEpisodes.findIndex((e) => e.url === playerEpisodeUrl);
    if (idx <= 0) return;
    const nextEp = playerEpisodes[idx - 1];
    if (!nextEp?.url) return;
    const pkgSnap = playerSourcePkg || activeExtPkg;
    const sidSnap = playerSourceId || activeSourceId;
    const key = `${pkgSnap}::${sidSnap}::${nextEp.url}`;
    const existing = preResolvedAnimeVideos.get(key);
    if (existing && Date.now() - existing.ts < 60_000) return;
    invoke<any>('anime_videos', {
      pkgName: pkgSnap,
      sourceId: sidSnap,
      url: nextEp.url,
      allHosters: false,
      forceRefresh: false,
    })
      .then((res) => {
        const vids = (res?.videos ?? []).filter((v: any) => v?.url);
        if (vids.length > 0) {
          preResolvedAnimeVideos.set(key, { videos: vids, ts: Date.now() });
        }
      })
      .catch(() => {});
  }

  function refreshWorkTrackerCount(work: any, sourceIdSnap?: string) {
    if (!work) {
      workTrackerCount = 0;
      return Promise.resolve();
    }
    const wk = `${(sourceIdSnap ?? activeSourceId) || 'local'}:${work.url || work.title}`;
    const targetUrl = work.url || '';
    const targetTitle = work.title || '';
    return invoke<any[]>('list_work_trackers', { workKey: wk })
      .then((rows) => {
        if (selectedWork && (selectedWork.url || '') === targetUrl && (selectedWork.title || '') === targetTitle) {
          workTrackerCount = Array.isArray(rows) ? rows.length : 0;
        }
      })
      .catch(() => {});
  }

  async function openWorkDetails(work: any, forceRefresh = false, skipPushNav = false) {
    const gen = ++detailsGen;
    const nextMedia = (work?.contentType || mediaTab) as MediaTab;
    const nextSid = String(work?.sourceIdStr || work?.sourceId || activeSourceId || '');
    const sameWork = Boolean(
      showWorkDetail &&
        selectedWork &&
        selectedWork.url === work.url &&
        (selectedWork.contentType || mediaTab) === nextMedia &&
        String(selectedWork.sourceIdStr || selectedWork.sourceId || activeSourceId || '') === nextSid
    );
    if (!sameWork) {
      void invoke('cancel_bridge_request', { method: 'chapter_list' }).catch(() => {});
      void invoke('cancel_bridge_request', { method: 'manga_details' }).catch(() => {});
      void invoke('cancel_bridge_request', { method: 'anime_details' }).catch(() => {});
      void invoke('cancel_bridge_request', { method: 'anime_episodes' }).catch(() => {});
      streamingDetailMeta = null;
    }
    if (!skipPushNav && !sameWork) pushNavHistory();
    selectedWork = sameWork ? { ...selectedWork, ...work } : work;
    if (!sameWork) workTrackerCount = 0;
    showWorkDetail = true;
    workSynopsisExpanded = false;
    const localPrefetch = localChaptersForWork(work.title, work.contentType || mediaTab);
    if (!forceRefresh || !sameWork) {
      workChapters = localPrefetch;
    }
    chaptersError = null;
    detailsLoading = workChapters.length === 0;
    busy = true;
    const pkgSnap = activeExtPkg;
    const sidSnap = activeSourceId;
    void refreshWorkTrackerCount(work, sidSnap);
    const extObj = installed.find((e) => e.pkgName === pkgSnap);
    const isNovel = mediaTab === 'novel' || extObj?.extClass === 'novel-js' || (work.contentType === 'novel');
    const isLocalEbook = isNovel && (
      Number(work.sourceId) === 0 ||
      String(work.sourceIdStr || '') === '0' ||
      /\.(mobi|azw|azw3|prc|epub|html|htm|txt)$/i.test(String(work.url || ''))
    );
    const isAnime = !isNovel && (work.contentType || mediaTab) === 'anime';
    if (isAnime) {
      invoke('mpv_prewarm').catch(() => {});
    }
    const coverCandidate = selectWorkDetailCoverSource(work);
    if (coverCandidate && !isLocalEbook) {
      void fetchCoverLazy(coverCandidate, pkgSnap, sidSnap, false, Boolean(forceRefresh));
    }
    try {
      if (isLocalEbook) {
        const meta: any = await invoke('inspect_local_ebook', { path: work.url });
        if (gen !== detailsGen) return;
        const toc = Array.isArray(meta?.toc) ? meta.toc : [];
        selectedWork = {
          ...selectedWork,
          title: meta?.title || selectedWork?.title || work.title,
          author: meta?.author || selectedWork?.author || '',
          description: meta?.description || selectedWork?.description || '',
          thumbnailUrl: meta?.coverPath || selectedWork?.thumbnailUrl || '',
          coverUrl: meta?.coverPath || selectedWork?.coverUrl || '',
          contentType: 'novel',
          sourceId: 0,
        };
        workChapters = toc.length > 0
          ? toc.map((entry: any) => ({
              url: `${work.url}#ch=${entry.chapterIndex}`,
              name: entry.title || `Capítulo ${(entry.chapterIndex ?? 0) + 1}`,
              chapterNumber: (entry.chapterIndex ?? 0) + 1,
            }))
          : [{ url: `${work.url}#ch=0`, name: meta?.title || work.title || 'Capítulo 1', chapterNumber: 1 }];
        novelRuntimeLabel = meta?.isKf8 ? `${String(meta?.format || '').toUpperCase()} · KF8` : String(meta?.format || 'Local').toUpperCase();
        if (meta?.coverPath) void fetchCoverLazy(meta.coverPath, '', '0', false);
        return;
      }
      if (isNovel) {
        const det: any = await invoke('novel_details', {
          pluginUrl: extObj?.repoUrl || '',
          jsPath: extObj?.jarPath || '',
          pkgName: extObj?.pkgName || '',
          url: work.url,
          path: work.path || null,
          forceRefresh: Boolean(forceRefresh),
        });
        if (gen !== detailsGen) return;
        if (det) {
          selectedWork = { ...selectedWork, ...det, thumbnailUrl: det.thumbnailUrl || selectedWork?.thumbnailUrl || work.thumbnailUrl };
          const nextChs = Array.isArray(det.chapters) ? det.chapters : workChapters;
          workChapters = nextChs;
          novelRuntimeLabel = det.runtime || '';
          const matchLibForSync = libraryItems.find(
            (it) =>
              it.contentType === (selectedWork?.contentType || 'novel') &&
              matchesSourceIdForMedia(it.sourceIdStr || String(it.sourceId), sidSnap, it.contentType || 'novel') &&
              it.url === work.url
          );
          if (forceRefresh && matchLibForSync && nextChs.length > 0) {
            void syncChaptersForLibraryWork(matchLibForSync, nextChs, false).then((syncRes) => {
              if (syncRes.totalChapters > 0) {
                libraryItems = libraryItems.map((it) =>
                  it.stableId === matchLibForSync.stableId
                    ? { ...it, chaptersTotal: syncRes.totalChapters }
                    : it
                );
              }
              updatesRevision++;
              if (syncRes.newCount > 0) {
                notify(`${syncRes.newCount} novo(s) capítulo(s) encontrado(s).`);
              }
            });
          }
          const detCover = selectWorkDetailCoverSource({ ...selectedWork, thumbnailUrl: det.thumbnailUrl || selectedWork?.thumbnailUrl });
          if (detCover && !selectedWork?.hasCustomCover) {
            const matchLib = libraryItems.find(
              (it) => it.contentType === (selectedWork?.contentType || 'novel') && (it.sourceIdStr || String(it.sourceId)) === sidSnap && it.url === work.url
            );
            invoke<any>('upgrade_work_cover_if_better', {
              stableId: matchLib?.stableId || null,
              pkgName: pkgSnap,
              sourceId: sidSnap,
              currentCoverUrl: coverCandidate || null,
              candidateCoverUrl: detCover,
              referer: null,
            })
              .then((res) => {
                if (gen !== detailsGen || !res?.coverUrl) return;
                if (res.upgraded) {
                  coverCache.set(`f:${detCover}`, res.coverUrl);
                  selectedWork = { ...selectedWork, thumbnailUrl: detCover, coverUrl: res.coverUrl };
                  if (res.updatedItem?.stableId) {
                    libraryItems = libraryItems.map((it) => (it.stableId === res.updatedItem.stableId ? res.updatedItem : it));
                  }
                }
              })
              .catch(() => { void fetchCoverLazy(detCover, pkgSnap, sidSnap, false, true); });
          }
        }
        return;
      }
      const detailsPromise = isAnime
        ? invoke<any>('anime_details', {
            pkgName: pkgSnap,
            sourceId: sidSnap,
            url: work.url,
            forceRefresh: Boolean(forceRefresh),
          })
        : invoke<any>('get_manga_details', {
            pkgName: pkgSnap,
            sourceId: sidSnap,
            mangaUrl: work.url,
            title: work.title || '',
            memoJson: work.memoJson || null,
            forceRefresh: Boolean(forceRefresh),
          });
      const chaptersPromise = isAnime
        ? invoke<any>('anime_episodes', {
            pkgName: pkgSnap,
            sourceId: sidSnap,
            url: work.url,
            forceRefresh: Boolean(forceRefresh),
          })
        : invoke<any>('get_chapter_list', {
            pkgName: pkgSnap,
            sourceId: sidSnap,
            mangaUrl: work.url,
            title: work.title || '',
            memoJson: work.memoJson || (selectedWork?.memoJson ?? null),
            forceRefresh: Boolean(forceRefresh),
          });
      let detDone = false;
      let chDone = false;
      const maybeFinish = () => {
        if (detDone && chDone && gen === detailsGen) {
          busy = false;
        }
      };
      await new Promise<void>((resolve) => {
        const checkDone = () => {
          maybeFinish();
          if (detDone && chDone) resolve();
        };
        detailsPromise
          .then((det) => {
            if (gen !== detailsGen || !det) return;
            const merged: any = { ...selectedWork };
            for (const [k, v] of Object.entries(det)) {
              if (v !== '' && v !== null && v !== undefined && !(k === 'status' && v === 0 && work.status)) {
                merged[k] = v;
              }
            }
            selectedWork = merged;
            const detCover = selectWorkDetailCoverSource(merged);
            const matchLib = libraryItems.find(
              (it) => it.contentType === (merged.contentType || mediaTab) && (it.sourceIdStr || String(it.sourceId)) === sidSnap && it.url === work.url
            );
            const isCustom = Boolean(matchLib?.hasCustomCover || merged.hasCustomCover);
            if (detCover && detCover !== coverCandidate && !isCustom) {
              invoke<any>('upgrade_work_cover_if_better', {
                stableId: matchLib?.stableId || null,
                pkgName: pkgSnap,
                sourceId: sidSnap,
                currentCoverUrl: coverCandidate || null,
                candidateCoverUrl: detCover,
                referer: null,
              })
                .then((res) => {
                  if (gen !== detailsGen || !res?.coverUrl) return;
                  if (res.upgraded) {
                    coverCache.set(`f:${detCover}`, res.coverUrl);
                    selectedWork = { ...selectedWork, thumbnailUrl: detCover, coverUrl: res.coverUrl };
                    if (res.updatedItem?.stableId) {
                      libraryItems = libraryItems.map((it) => (it.stableId === res.updatedItem.stableId ? res.updatedItem : it));
                    }
                  }
                })
                .catch(() => { void fetchCoverLazy(detCover, pkgSnap, sidSnap, false, true); });
            }
          })
          .catch((err) => {
            if (gen !== detailsGen) return;
            const fe = toFriendlyError(err);
            if ((fe.kind === 'challenge' || fe.kind === 'auth') && !chaptersError) {
              chaptersError = fe;
            }
          })
          .finally(() => {
            detDone = true;
            checkDone();
          });
        chaptersPromise
          .then((chs) => {
            if (gen !== detailsGen) return;
            const nextChs = isAnime
              ? (Array.isArray(chs?.episodes) ? chs.episodes : null)
              : (Array.isArray(chs) ? chs : Array.isArray(chs?.chapters) ? chs.chapters : null);
            if (nextChs) {
              workChapters = nextChs;
              // Speculative pre-resolve of at most 1 episode (first unwatched / Ep 1) on anime detail open.
              if (isAnime && nextChs.length > 0) {
                const desc = Number(nextChs[0]?.episodeNumber ?? 0) > Number(nextChs[nextChs.length - 1]?.episodeNumber ?? 0);
                const ordered = desc ? [...nextChs].reverse() : nextChs;
                const cand = ordered.find((ep: any) => !ep?.read && ep?.url) || ordered[0];
                if (cand?.url) {
                  const key = `${pkgSnap}::${sidSnap}::${cand.url}`;
                  const existing = preResolvedAnimeVideos.get(key);
                  if (!existing || Date.now() - existing.ts >= 60_000) {
                    invoke<any>('anime_videos', {
                      pkgName: pkgSnap,
                      sourceId: sidSnap,
                      url: cand.url,
                      allHosters: false,
                      forceRefresh: false,
                    })
                      .then((res) => {
                        const vids = (res?.videos ?? []).filter((v: any) => v?.url);
                        if (vids.length > 0) {
                          preResolvedAnimeVideos.set(key, { videos: vids, ts: Date.now() });
                        }
                      })
                      .catch(() => {});
                  }
                }
              }
            }
          })
          .catch((err) => {
            if (gen !== detailsGen) return;
            if (workChapters.length === 0) {
              chaptersError = toFriendlyError(err);
            } else {
              notify('Sem conexão com a fonte; exibindo capítulos locais disponíveis.', 'err');
            }
          })
          .finally(() => {
            chDone = true;
            if (gen === detailsGen) detailsLoading = false;
            checkDone();
          });
      });
    } catch (e) {
      if (gen === detailsGen) {
        if (!forceRefresh || workChapters.length === 0) {
          chaptersError = toFriendlyError(e);
        } else {
          notify('Falha ao atualizar; mantendo dados em cache.', 'err');
        }
      }
    } finally {
      if (gen === detailsGen) {
        detailsLoading = false;
        busy = false;
      }
    }
  }

  const displayedChapters = $derived.by(() => {
    const q = chapterFilter.trim().toLowerCase();
    const list = q ? workChapters.filter((c) => (c.name || '').toLowerCase().includes(q) || (c.scanlator || '').toLowerCase().includes(q)) : [...workChapters];
    return chapterSortAsc ? list.reverse() : list;
  });

  const novelOnlineChapters = $derived.by(() => {
    if (novelEbookPath || novelDocumentKind === 'pdf') return [];
    const list = workChapters.filter((c) => Boolean(c?.url));
    if (list.length < 2) return list;
    const firstNum = Number(list[0]?.chapterNumber ?? NaN);
    const lastNum = Number(list[list.length - 1]?.chapterNumber ?? NaN);
    if (Number.isFinite(firstNum) && Number.isFinite(lastNum) && firstNum > lastNum) {
      return [...list].reverse();
    }
    return list;
  });

  const novelOnlineIdx = $derived(
    novelOnlineChapters.findIndex((c) => c.url === (novelParentChapterUrl || novelChapterUrl))
  );

  function isInLibrary(workOrUrl: any): boolean {
    if (!workOrUrl) return false;
    if (typeof workOrUrl === 'string') {
      return libraryLookupSet.has(libItemKey(mediaTab, activeSourceId, workOrUrl)) || (mediaTab === 'streaming' && libraryLookupSet.has(`streaming::canonical::${workOrUrl}`));
    }
    const ct = workOrUrl.contentType || mediaTab;
    const sid = workOrUrl.sourceIdStr || String(workOrUrl.sourceId ?? activeSourceId);
    if (ct === 'streaming' && workOrUrl.url && libraryLookupSet.has(`streaming::canonical::${workOrUrl.url}`)) {
      return true;
    }
    return libraryLookupSet.has(libItemKey(ct, sid, workOrUrl.url));
  }

  async function toggleFavorite(work: any, categoryOverride?: string) {
    if (!work?.url || favoriteBusy) return;
    favoriteBusy = true;
    try {
      const ct = work.contentType || mediaTab;
      const sid = String(work.sourceIdStr || work.sourceId || activeSourceId || '');
      const existing = libraryItems.find(
        (it) =>
          it.contentType === ct &&
          ((matchesSourceIdForMedia(it.sourceIdStr || String(it.sourceId), sid, ct) && it.url === work.url) ||
            (ct === 'streaming' && it.url === work.url))
      );
      if (existing) {
        await invoke('remove_library_item', { stableId: existing.stableId });
        libraryItems = libraryItems.filter((it) => it.stableId !== existing.stableId);
        notify('Removido da biblioteca.');
        return;
      }
      if (!categoryOverride && defaultLibCategory === '__ask__' && visibleLibCategories.length > 0) {
        pickCatTargetWork = work;
        showPickCatModal = true;
        return;
      }
      const chosenCat = categoryOverride || (defaultLibCategory && defaultLibCategory !== '__ask__' ? defaultLibCategory : 'Default');
      const stableId = `${ct}:${sid}:${work.url}`;
      const bestCover = selectWorkDetailCoverSource(work);
      const item: LibraryItem = {
        stableId,
        contentType: ct,
        sourceId: sid,
        sourceIdStr: sid,
        url: work.url,
        title: work.title || 'Sem título',
        author: work.author || null,
        coverUrl: coverRefForDb(bestCover),
        originalCoverUrl: /^https?:\/\//i.test(bestCover) ? bestCover : (work.originalCoverUrl || null),
        hasCustomCover: Boolean(work.hasCustomCover),
        category: chosenCat,
        favorite: true,
        chaptersRead: workChapters.reduce((acc, c) => acc + (c?.read ? 1 : 0), 0),
        chaptersTotal: workChapters.length,
        updatedAt: new Date().toISOString(),
      };
      await invoke('upsert_library_item', { item });
      libraryItems = [item, ...libraryItems.filter((it) => it.stableId !== stableId)];
      if (workChapters.length > 0) {
        void syncChaptersForLibraryWork(item, workChapters, true);
      }
      notify('Adicionado à biblioteca!');
    } catch (e) {
      notify(typeof e === 'string' ? e : 'Erro ao atualizar biblioteca.', 'err');
    } finally {
      favoriteBusy = false;
    }
  }

  function findPkgForSourceId(sid: string | undefined): string {
    if (!sid || sid === 'local' || sid === '0') return '';
    for (const e of installed) {
      if (e.sources?.some((s) => String(s.id) === String(sid))) {
        return e.pkgName;
      }
    }
    return '';
  }

  function coverRefForDb(rawUrl: string | undefined): string | null {
    if (!rawUrl) return null;
    // R17 §2.6/§8.2: Keep portable HTTPS/HTTP URLs in DB so Nox Sync & cache misses stay valid across devices!
    if (/^https?:\/\//i.test(rawUrl)) return rawUrl;
    const cached = coverCache.get(`f:${rawUrl}`) || coverCache.get(`t:${rawUrl}`);
    if (cached && (cached.startsWith('noxcover://') || cached.startsWith('noxthumb://') || cached.includes('noxcover.localhost') || cached.includes('noxthumb.localhost'))) {
      const cleanCached = stripCoverQuery(cached);
      const key = cleanCached.split('/').pop() || '';
      if (key) return `noxcover://${key}`;
    }
    return rawUrl.startsWith('data:') ? null : rawUrl;
  }

  $effect(() => {
    void searchLoading;
    void libPreferFullCovers;
    void filteredLibrary.length;
    void historyItems.length;
    void visibleHistCount;
    scheduleLibraryCoverHydration();
    return () => {
      if (libHydrateTimer !== null) {
        clearTimeout(libHydrateTimer);
        libHydrateTimer = null;
      }
    };
  });

  function cancelActiveChapterOpen(method?: string) {
    ++openSessionGen;
    inFlightChapterKey = '';
    chapterOpening = false;
    playerResolving = false;
    novelLoading = false;
    busy = false;
    if (method) {
      invoke('cancel_bridge_request', { method }).catch(() => {});
    } else {
      invoke('cancel_bridge_request', {}).catch(() => {});
    }
  }

  async function openChapter(ch: any, resumePageIdx = 0, resumePosSec = 0) {
    if (!ch?.url) return;
    const extObj = installed.find((e) => e.pkgName === activeExtPkg);
    const isNovel = mediaTab === 'novel' || extObj?.extClass === 'novel-js';
    const chKey = `${mediaTab}::${activeExtPkg}::${activeSourceId}::${ch.url}`;
    if (inFlightChapterKey === chKey) return;
    const myGen = ++openSessionGen;
    inFlightChapterKey = chKey;

    if (isNovel && /\.(mobi|azw|azw3|prc|epub)(#ch=\d+)?$/i.test(String(ch.url || ''))) {
      const m = String(ch.url).match(/#ch=(\d+)$/);
      const basePath = m ? String(ch.url).slice(0, m.index) : String(ch.url);
      const chIdx = m ? Number(m[1]) : Math.max(0, resumePageIdx || 0);
      inFlightChapterKey = '';
      await openLocalEbook(basePath, chIdx, resumePosSec);
      return;
    }

    if (isNovel) {
      novelEbookPath = '';
      novelToc = [];
      novelTotalChapters = 0;
      novelChapterIndex = 0;
      novelLoading = true;
      novelReaderOpen = true;
      novelChapterTitle = ch.name || '';
      novelChapterUrl = ch.url;
      novelScrollRatio = resumePosSec;
      novelChapterText = '';
      novelDocumentPath = '';
      novelDocumentKind = '';
      novelDocumentFilename = '';
      novelParentChapterUrl = '';
      novelPdfInitialPage = 0;
      try {
        // AD3-09: ALWAYS check valid offline chapter FIRST (zero network dependency!)
        const offline = await invoke<{ path: string } | null>('resolve_offline_media', {
          mediaType: 'novel',
          sourceName: activeSourceName || 'Fonte',
          workTitle: selectedWork?.title || '',
          itemName: ch.name || '',
          itemUrl: ch.url || '',
        }).catch(() => null);
        if (offline?.path) {
          const text = await invoke<string>('read_offline_novel_text', { path: offline.path });
          if (myGen !== openSessionGen) return;
          novelChapterText = text;
          novelRuntimeLabel = 'offline';
          novelLoading = false;
          inFlightChapterKey = '';
          return;
        }
        const res: any = await invoke('novel_chapter_content', {
          pluginUrl: extObj?.repoUrl || ((activeExtPkg || '').startsWith('http') ? activeExtPkg : ''),
          jsPath: extObj?.jarPath || '',
          pkgName: extObj?.pkgName || '',
          url: ch.url,
          path: ch.path || null,
        });
        if (myGen !== openSessionGen) return;
        if (res?.documentKind === 'epub' && res?.documentPath) {
          let prog: any = null;
          try {
            prog = await invoke<any>('get_chapter_progress', {
              contentType: 'novel',
              sourcePkg: activeExtPkg,
              mangaUrl: selectedWork?.url || '',
              chapterUrl: ch.url,
            });
            if (!prog) {
              prog = await invoke<any>('get_chapter_progress', {
                contentType: 'novel',
                sourcePkg: 'local.novel',
                mangaUrl: res.documentPath,
                chapterUrl: res.documentPath,
              });
            }
          } catch {}
          const savedIdx = Math.max(0, Number(prog?.pageIndex) || 0);
          const savedRatio = Math.max(0, Math.min(1, Number(prog?.positionSec) || 0));
          inFlightChapterKey = '';
          await openLocalEbook(res.documentPath, savedIdx, savedRatio, {
            work: selectedWork,
            sourcePkg: activeExtPkg,
            sourceId: activeSourceId,
            sourceName: activeSourceName || '',
            parentChapterUrl: ch.url,
            parentChapterName: ch.name || '',
            documentKind: 'epub',
            documentFilename: res.documentFilename || '',
          });
          return;
        }
        if (res?.documentKind === 'pdf' && res?.documentPath) {
          let prog: any = null;
          try {
            prog = await invoke<any>('get_chapter_progress', {
              contentType: 'novel',
              sourcePkg: activeExtPkg,
              mangaUrl: selectedWork?.url || '',
              chapterUrl: ch.url,
            });
          } catch {}
          const savedPageIdx = Math.max(0, Number(prog?.pageIndex) || 0);
          const savedRatio = Math.max(0, Math.min(1, Number(prog?.positionSec) || 0));
          novelEbookPath = '';
          novelToc = [];
          novelTotalChapters = 0;
          novelDocumentPath = res.documentPath;
          novelDocumentKind = 'pdf';
          novelDocumentFilename = res.documentFilename || '';
          novelParentChapterUrl = ch.url;
          novelChapterUrl = ch.url;
          novelPdfInitialPage = savedPageIdx;
          novelChapterIndex = savedPageIdx;
          novelScrollRatio = savedRatio;
          novelChapterText = '';
          novelRuntimeLabel = 'PDF integrado';
          syncDiscordPresence('novel', selectedWork?.title || activeSourceName, ch.name || '', false, {
            coverUrl: pickPublicDiscordCover(selectedWork) || '',
            sourceName: activeSourceName || '',
            forceImmediate: true,
          });
          if (!incognitoMode && selectedWork?.title && selectedWork?.url) {
            invoke('record_reading_history', {
              item: {
                contentType: 'novel',
                mangaTitle: selectedWork.title,
                mangaUrl: selectedWork.url,
                chapterName: ch.name || '',
                chapterUrl: ch.url,
                sourcePkg: activeExtPkg,
                sourceId: activeSourceId,
                coverUrl: coverRefForDb(selectedWork.thumbnailUrl || selectedWork.coverUrl),
                pageIndex: savedPageIdx,
                positionSec: savedRatio,
                durationSec: 1,
                readAt: new Date().toISOString(),
              },
            }).catch(() => {});
            autoPushTrackers(activeSourceId, selectedWork.url || selectedWork.title, 'novel', ch.name || '');
          }
          return;
        }
        novelChapterText = res?.text || '';
        novelDocumentPath = res?.documentPath || '';
        novelDocumentKind = res?.documentKind || '';
        novelDocumentFilename = res?.documentFilename || '';
        novelRuntimeLabel = res?.runtime || '';
        syncDiscordPresence('novel', selectedWork?.title || activeSourceName, ch.name || '', false, {
          coverUrl: pickPublicDiscordCover(selectedWork) || '',
          sourceName: activeSourceName || '',
          forceImmediate: true,
        });
        if (!incognitoMode && selectedWork?.title && selectedWork?.url) {
          invoke('record_reading_history', {
            item: {
              contentType: 'novel',
              mangaTitle: selectedWork.title,
              mangaUrl: selectedWork.url,
              chapterName: ch.name || '',
              chapterUrl: ch.url,
              sourcePkg: activeExtPkg,
              sourceId: activeSourceId,
              coverUrl: coverRefForDb(selectedWork.thumbnailUrl || selectedWork.coverUrl),
              pageIndex: 0,
              positionSec: resumePosSec,
              durationSec: 1,
              readAt: new Date().toISOString(),
            },
          }).catch(() => {});
          autoPushTrackers(activeSourceId, selectedWork.url || selectedWork.title, 'novel', ch.name || '');
        }
      } catch (e) {
        if (myGen !== openSessionGen) return;
        notify(typeof e === 'string' ? e : 'Falha ao carregar capítulo da novel.', 'err');
      } finally {
        if (myGen === openSessionGen) {
          novelLoading = false;
          inFlightChapterKey = '';
        }
      }
      return;
    }

    if (mediaTab === 'anime') {
      // AD3-09: ALWAYS check valid local offline video FIRST (instant open, zero extraction message!)
      const tClickMs = performance.now();
      const offline = await invoke<{ path: string; subtitlePaths?: string[] } | null>('resolve_offline_media', {
        mediaType: 'anime',
        sourceName: activeSourceName || 'Fonte',
        workTitle: selectedWork?.title || '',
        itemName: ch.name || '',
        itemUrl: ch.url || '',
      }).catch(() => null);
      if (offline?.path) {
        playerIsStreaming = false;
        playerModalOpen = true;
        playerResolving = false;
        playerOpenUrl = offline.path;
        playerOpenTitle = selectedWork?.title || activeSourceName || 'Anime';
        playerEpisodeName = ch.name || '';
        playerEpisodeUrl = ch.url;
        playerWorkUrl = selectedWork?.url || '';
        playerSourcePkg = activeExtPkg;
        playerSourceId = activeSourceId;
        playerCoverUrl = pickPublicDiscordCover(selectedWork) || '';
        playerStartSec = resumePosSec;
        playerHeaders = {};
        playerSubtitlePaths = offline.subtitlePaths || [];
        playerVideoOptions = [{ url: offline.path, quality: 'Offline' }];
        playerEpisodes = workChapters.map((e: any) => ({ url: e.url, name: e.name, episodeNumber: e.episodeNumber }));
        inFlightChapterKey = '';
        (window as any).__noxPlayerTimings = { mode: 'offline', clickToLoadMs: Math.round(performance.now() - tClickMs) };
        return;
      }
      // Adendo 05 #3: open player shell immediately + parallel prewarm/progress/fast anime_videos
      const pkgSnap = activeExtPkg;
      const sidSnap = activeSourceId;
      const workUrlSnap = selectedWork?.url || '';
      const cacheKey = `${pkgSnap}::${sidSnap}::${ch.url}`;
      playerIsStreaming = false;
      playerModalOpen = true;
      playerResolving = true;
      playerOpenUrl = '';
      playerOpenTitle = selectedWork?.title || activeSourceName || 'Anime';
      playerEpisodeName = ch.name || '';
      playerEpisodeUrl = ch.url;
      playerWorkUrl = workUrlSnap;
      playerSourcePkg = pkgSnap;
      playerSourceId = sidSnap;
      playerCoverUrl = pickPublicDiscordCover(selectedWork) || '';
      playerStartSec = resumePosSec;
      playerHeaders = {};
      playerSubtitlePaths = [];
      playerVideoOptions = [];
      playerEpisodes = workChapters.map((e: any) => ({ url: e.url, name: e.name, episodeNumber: e.episodeNumber }));
      busy = true;
      try {
        const preCached = preResolvedAnimeVideos.get(cacheKey);
        const usePreCached = preCached && Date.now() - preCached.ts < 60_000 && preCached.videos.length > 0;
        const videosPromise = usePreCached
          ? Promise.resolve({ videos: preCached.videos })
          : invoke<any>('anime_videos', {
              pkgName: pkgSnap,
              sourceId: sidSnap,
              url: ch.url,
              allHosters: false,
              forceRefresh: false,
            });
        const progressPromise = !resumePosSec && workUrlSnap
          ? invoke<any>('get_chapter_progress', {
              contentType: 'anime',
              sourcePkg: pkgSnap,
              mangaUrl: workUrlSnap,
              chapterUrl: ch.url,
            }).catch(() => null)
          : Promise.resolve(null);
        const [, saved, res] = await Promise.all([
          invoke('mpv_prewarm').catch(() => {}),
          progressPromise,
          videosPromise,
        ]);
        if (myGen !== openSessionGen) return;
        let vids: any[] = ((res as any)?.videos ?? []).filter((v: any) => v?.url);
        if (vids.length === 0 && retriedAnimeForceRefreshKey !== cacheKey) {
          retriedAnimeForceRefreshKey = cacheKey;
          const retryRes: any = await invoke('anime_videos', {
            pkgName: pkgSnap,
            sourceId: sidSnap,
            url: ch.url,
            allHosters: false,
            forceRefresh: true,
          }).catch(() => null);
          if (myGen !== openSessionGen) return;
          vids = (retryRes?.videos ?? []).filter((v: any) => v?.url);
        }
        const playable = vids[0];
        if (!playable) {
          playerModalOpen = false;
          playerResolving = false;
          notify('Nenhum servidor de vídeo disponível para este episódio.', 'err');
          return;
        }
        let startSec = resumePosSec;
        if (!startSec && saved?.positionSec && saved.positionSec > 5 && (!saved.durationSec || saved.positionSec / saved.durationSec < 0.92)) {
          startSec = saved.positionSec;
        }
        playerStartSec = startSec;
        playerHeaders = playable.headers || {};
        playerSubtitlePaths = Array.isArray(playable.subtitleTracks)
          ? playable.subtitleTracks.map((t: any) => String(t?.url || '').trim()).filter(Boolean)
          : [];
        playerVideoOptions = vids.map((v: any) => ({ url: v.url, quality: v.quality, headers: v.headers || {} }));
        playerEpisodes = workChapters.map((e: any) => ({ url: e.url, name: e.name, episodeNumber: e.episodeNumber }));
        playerResolving = false;
        playerOpenUrl = playable.url;
        (window as any).__noxPlayerTimings = {
          mode: 'online',
          extractMs: Math.round(performance.now() - tClickMs),
          bridgeTiming: (res as any)?.timingMs ?? null,
        };
        // AD3-02: Defer full hoster expansion until after first-frame startup (2.5s) to avoid bridge/network contention.
        window.setTimeout(() => {
          if (myGen !== openSessionGen || !playerModalOpen || playerEpisodeUrl !== ch.url) return;
          void invoke<any>('anime_videos', {
            pkgName: pkgSnap,
            sourceId: sidSnap,
            url: ch.url,
            allHosters: true,
            forceRefresh: false,
          })
            .then((allRes) => {
              if (myGen !== openSessionGen || !playerModalOpen || playerEpisodeUrl !== ch.url) return;
              const allVids: any[] = (allRes?.videos ?? []).filter((v: any) => v?.url);
              if (allVids.length === 0) return;
              const seen = new Set(playerVideoOptions.map((v) => v.url));
              const merged = [...playerVideoOptions];
              for (const v of allVids) {
                if (!seen.has(v.url)) {
                  seen.add(v.url);
                  merged.push({ url: v.url, quality: v.quality, headers: v.headers || {} });
                }
              }
              if (merged.length !== playerVideoOptions.length) {
                playerVideoOptions = merged;
              }
            })
            .catch(() => {});
        }, 2500);
      } catch (e) {
        if (myGen !== openSessionGen) return;
        if (retriedAnimeForceRefreshKey !== cacheKey) {
          retriedAnimeForceRefreshKey = cacheKey;
          try {
            const retryRes: any = await invoke('anime_videos', {
              pkgName: pkgSnap,
              sourceId: sidSnap,
              url: ch.url,
              allHosters: false,
              forceRefresh: true,
            });
            if (myGen !== openSessionGen) return;
            const vids: any[] = (retryRes?.videos ?? []).filter((v: any) => v?.url);
            const playable = vids[0];
            if (playable) {
              playerHeaders = playable.headers || {};
              playerSubtitlePaths = Array.isArray(playable.subtitleTracks)
                ? playable.subtitleTracks.map((t: any) => String(t?.url || '').trim()).filter(Boolean)
                : [];
              playerVideoOptions = vids.map((v: any) => ({ url: v.url, quality: v.quality, headers: v.headers || {} }));
              playerEpisodes = workChapters.map((e: any) => ({ url: e.url, name: e.name, episodeNumber: e.episodeNumber }));
              playerResolving = false;
              playerOpenUrl = playable.url;
              return;
            }
          } catch {
            if (myGen !== openSessionGen) return;
          }
        }
        playerModalOpen = false;
        playerResolving = false;
        notify(typeof e === 'string' ? e : 'Falha ao extrair vídeo do episódio.', 'err');
      } finally {
        if (myGen === openSessionGen) {
          busy = false;
          inFlightChapterKey = '';
        }
      }
      return;
    }

    // Issue 6.4: open manga reader shell IMMEDIATELY (<100ms) while fetching pages
    activeChapter = ch;
    readerPageIdx = resumePageIdx;
    readerPages = [];
    readerImgSrc = '';
    chapterOpening = true;
    chapterError = null;
    busy = true;
    try {
      // AD3-09: ALWAYS check valid local offline manga chapter FIRST (zero network calls!)
      const offline = await invoke<{ path: string } | null>('resolve_offline_media', {
        mediaType: 'manga',
        sourceName: activeSourceName || 'Fonte',
        workTitle: selectedWork?.title || '',
        itemName: ch.name || '',
        itemUrl: ch.url || '',
      }).catch(() => null);
      if (offline?.path) {
        let mapped: any[] = [];
        try {
          const refs = await invoke<Array<{ index: number; name: string; url: string; width?: number; height?: number; slices?: Array<{ url: string; width: number; height: number }> }>>(
            'open_offline_chapter_refs',
            { path: offline.path, maxSliceHeight: 8192 }
          );
          if (myGen !== openSessionGen) return;
          mapped = refs.map((r) => ({
            index: r.index,
            url: r.name,
            dataUrl: r.url,
            width: r.width,
            height: r.height,
            slices: r.slices,
          }));
        } catch {
          const offPages = await invoke<Array<{ index: number; name: string; mime: string; dataBase64: string }>>(
            'read_offline_chapter',
            { path: offline.path }
          );
          if (myGen !== openSessionGen) return;
          mapped = offPages.map((p) => ({
            index: p.index,
            url: p.name,
            dataUrl: `data:${p.mime};base64,${p.dataBase64}`,
          }));
        }
        readerPages = mapped;
        readerPageIdx = Math.max(0, Math.min(resumePageIdx, Math.max(0, readerPages.length - 1)));
        chapterOpening = false;
        busy = false;
        inFlightChapterKey = '';
        return;
      }
      let initPage = resumePageIdx;
      const pagesPromise = new Promise<any>((resolve, reject) => {
        const timer = window.setTimeout(() => {
          invoke('cancel_bridge_request', { method: 'page_list' }).catch(() => {});
          reject(new Error('Tempo limite esgotado (60s) ao carregar as páginas do capítulo. Tente novamente ou abra o WebView para verificar se a fonte exige confirmação manual.'));
        }, 60_000);
        invoke('get_page_list', {
          pkgName: activeExtPkg,
          sourceId: activeSourceId,
          chapterUrl: ch.url,
          chapterName: ch.name || '',
          memoJson: ch.memoJson || null,
        })
          .then((res) => { clearTimeout(timer); resolve(res); })
          .catch((err) => { clearTimeout(timer); reject(err); });
      });
      if (!initPage && selectedWork?.url) {
        const saved = await invoke<any>('get_chapter_progress', {
          contentType: 'manga',
          sourcePkg: activeExtPkg,
          mangaUrl: selectedWork.url,
          chapterUrl: ch.url,
        }).catch(() => null);
        if (myGen !== openSessionGen) return;
        if (saved?.pageIndex && saved.pageIndex > 0) initPage = saved.pageIndex;
      }
      const list: any = await pagesPromise;
      if (myGen !== openSessionGen) return;
      readerPageIdx = initPage;
      readerPages = Array.isArray(list) ? list : Array.isArray(list?.pages) ? list.pages : [];
      syncDiscordPresence(
        'manga',
        selectedWork?.title || activeSourceName,
        readerPages.length > 0 ? `${ch.name || 'Capítulo'} · Pág. ${initPage + 1}/${readerPages.length}` : (ch.name || ''),
        Boolean(installed.find((e) => e.pkgName === activeExtPkg)?.isNsfw),
        {
          coverUrl: pickPublicDiscordCover(selectedWork) || '',
          sourceName: activeSourceName || '',
          forceImmediate: true,
        },
      );
      if (!incognitoMode && selectedWork?.title && selectedWork?.url) {
        invoke('record_reading_history', {
          item: {
            contentType: 'manga',
            mangaTitle: selectedWork.title,
            mangaUrl: selectedWork.url,
            chapterName: ch.name || '',
            chapterUrl: ch.url,
            sourcePkg: activeExtPkg,
            sourceId: activeSourceId,
            coverUrl: coverRefForDb(selectedWork.thumbnailUrl || selectedWork.coverUrl),
            pageIndex: initPage,
            positionSec: 0,
            durationSec: 0,
            readAt: new Date().toISOString(),
          },
        }).catch(() => {});
        autoPushTrackers(activeSourceId, selectedWork.url || selectedWork.title, 'manga', ch.name || '');
      }
    } catch (e) {
      if (myGen !== openSessionGen) return;
      chapterError = toFriendlyError(e);
    } finally {
      if (myGen === openSessionGen) {
        chapterOpening = false;
        busy = false;
        inFlightChapterKey = '';
      }
    }
  }

  async function resumeHistoryEntry(h: HistoryEntry, openDetailsOnly = false) {
    if (scrollEl) historyScrollTop = scrollEl.scrollTop;
    activeExtPkg = h.sourcePkg;
    activeSourceId = h.sourceId;
    const targetMedia = (h.contentType === 'anime' || h.contentType === 'novel' || h.contentType === 'streaming' ? h.contentType : 'manga') as MediaTab;
    const extObj = installed.find((e) => e.pkgName === h.sourcePkg)
      || installed.find((e) => (e.mediaType || 'manga') === targetMedia && e.sources.some((s) => matchesSourceIdForMedia(s.id, h.sourceId, targetMedia)));
    activeSourceName = extObj?.name || h.sourcePkg.split('.').pop() || 'Fonte';
    mediaTab = targetMedia;
    selectedWork = {
      title: h.mangaTitle,
      url: h.mangaUrl,
      thumbnailUrl: h.coverUrl || '',
      coverUrl: h.coverUrl || '',
    };
    if (openDetailsOnly) {
      pushNavHistory();
      workOriginTab = 'history';
      if (targetMedia === 'streaming') {
        await openStreamingLibraryWork(selectedWork);
      } else {
        await openWorkDetails(selectedWork, false, true);
      }
      return;
    }
    if (targetMedia === 'streaming') {
      pushNavHistory();
      workOriginTab = 'history';
      playerEpisodes = [];
      await openStreamingLibraryWork(selectedWork);
      return;
    }
    const isLocalPath =
      (h.sourcePkg || '').startsWith('local.') ||
      (h.chapterUrl || '').startsWith('/') ||
      /^[A-Za-z]:[\\/]/.test(h.chapterUrl || '');
    if (isLocalPath) {
      await openOfflineItem(
        {
          mediaType: targetMedia,
          sourceName: 'Local',
          workTitle: h.mangaTitle,
          chapterName: h.chapterName,
          path: h.chapterUrl,
          isArchive: true,
          sizeBytes: 0,
          pageCount: 1,
        },
        h.pageIndex || 0,
        h.positionSec || 0
      );
      return;
    }
    if (targetMedia === 'anime') {
      const workUrlSnap = h.mangaUrl;
      workChapters = [];
      invoke('anime_episodes', { pkgName: h.sourcePkg, sourceId: h.sourceId, url: h.mangaUrl })
        .then((epsRes: any) => {
          if (selectedWork?.url !== workUrlSnap) return;
          const eps = Array.isArray(epsRes?.episodes) ? epsRes.episodes : [];
          workChapters = eps;
          playerEpisodes = eps.map((e: any) => ({ url: e.url, name: e.name, episodeNumber: e.episodeNumber }));
        })
        .catch(() => {});
      await openChapter({ url: h.chapterUrl, name: h.chapterName }, 0, h.positionSec || 0);
    } else if (targetMedia === 'streaming') {
      pushNavHistory();
      workOriginTab = 'history';
      await openWorkDetails(selectedWork, false, true);
    } else if (targetMedia === 'novel') {
      await openChapter({ url: h.chapterUrl, name: h.chapterName }, 0, h.positionSec || 0);
    } else {
      await openChapter({ url: h.chapterUrl, name: h.chapterName }, h.pageIndex || 0, 0);
    }
  }

  async function deleteHistoryRow(h: HistoryEntry) {
    await invoke('delete_history_item', {
      contentType: h.contentType,
      sourcePkg: h.sourcePkg,
      mangaUrl: h.mangaUrl,
    }).catch(() => {});
    historyItems = historyItems.filter(
      (x) => !(x.contentType === h.contentType && x.sourcePkg === h.sourcePkg && x.mangaUrl === h.mangaUrl)
    );
    historyCtxItem = null;
    notify('Removido do histórico.');
  }

  async function loadReaderPage(i: number) {
    const p = readerPages[i];
    if (!p) return;
    readerPageIdx = i;
    const img: any = await invoke('fetch_page_image', {
      pkgName: activeExtPkg,
      sourceId: activeSourceId,
      page: { index: p.index ?? i, url: p.url || '', imageUrl: p.imageUrl || '' },
    });
    readerImgSrc = `data:${img.mime};base64,${img.dataBase64}`;
  }

  async function nextReaderPage() {
    if (readerPageIdx + 1 < readerPages.length) await loadReaderPage(readerPageIdx + 1);
  }
  async function prevReaderPage() {
    if (readerPageIdx > 0) await loadReaderPage(readerPageIdx - 1);
  }

  async function openSupportLivePix() {
    try {
      await invoke('open_external_url', { url: 'https://livepix.gg/projectnox' });
    } catch (e) {
      notify('Abra https://livepix.gg/projectnox no seu navegador.', 'err');
    }
  }

  function formatDiscordDuration(sec: number): string {
    const total = Math.max(0, Math.floor(Number(sec) || 0));
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    const mm = String(m).padStart(2, '0');
    const ss = String(s).padStart(2, '0');
    return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`;
  }

  function resolvePublicDiscordCover(raw?: string): string | null {
    const s = String(raw || '').trim();
    if (!s || s.length > 512) return null;
    const lower = s.toLowerCase();
    if (
      lower.startsWith('tg://') ||
      lower.startsWith('telegram://') ||
      lower.includes('tg_cloud') ||
      lower.includes('telegram_cache') ||
      lower.includes('api.telegram.org/file/bot') ||
      lower.startsWith('nox-cover:') ||
      lower.startsWith('asset:') ||
      lower.startsWith('file:') ||
      lower.startsWith('data:')
    ) {
      return null;
    }
    try {
      const parsed = new URL(s);
      if (parsed.protocol !== 'https:') return null;
      const h = parsed.hostname.toLowerCase().replace(/^\[|\]$/g, '');
      if (
        h === 'localhost' ||
        h.endsWith('.localhost') ||
        h === '127.0.0.1' ||
        h === '::1' ||
        h === '0.0.0.0' ||
        h.startsWith('127.')
      ) {
        return null;
      }
      return s;
    } catch {
      return null;
    }
  }

  function pickPublicDiscordCover(work: any): string | null {
    if (!work) return null;
    return (
      resolvePublicDiscordCover(work.originalCoverUrl) ||
      resolvePublicDiscordCover(work.poster) ||
      resolvePublicDiscordCover(work.coverUrl) ||
      resolvePublicDiscordCover(work.thumbnailUrl) ||
      null
    );
  }

  function scheduleDiscordReconnect() {
    if (discordReconnectTimer !== null || !discordEnabled) return;
    discordReconnectTimer = window.setTimeout(() => {
      discordReconnectTimer = null;
      if (!discordEnabled || discordIpcAlive) return;
      if (typeof document !== 'undefined' && document.hidden) {
        scheduleDiscordReconnect();
        return;
      }
      syncDiscordPresence(
        lastDiscordPresenceArgs.kind,
        lastDiscordPresenceArgs.title,
        lastDiscordPresenceArgs.detail,
        lastDiscordPresenceArgs.isNsfw,
        { ...(lastDiscordPresenceArgs.extra || {}), forceImmediate: true },
      );
    }, 20_000);
  }

  function syncDiscordPresence(
    kind: 'nav' | 'manga' | 'anime' | 'novel' | 'streaming',
    title = '',
    detail = '',
    isNsfw = false,
    extra: { coverUrl?: string; isPaused?: boolean; posSec?: number; durSec?: number; sourceName?: string; forceImmediate?: boolean } = {},
  ) {
    lastDiscordPresenceArgs = { kind, title, detail, isNsfw, extra };
    if (!discordEnabled) return;
    const effectiveAppId = discordAppId || DEFAULT_DISCORD_APP_ID;
    const sendClear = () => {
      if (discordTrailingTimer !== null) {
        clearTimeout(discordTrailingTimer);
        discordTrailingTimer = null;
      }
      invoke('discord_update_presence', {
        appId: effectiveAppId,
        payload: {
          state: '',
          details: '',
          isNsfw: false,
          shieldNsfw: true,
          mediaVerb: 'Navegando',
          incognitoHidden: true,
        },
      }).catch(() => {});
    };
    if (incognitoMode && discordHideInIncognito) {
      sendClear();
      return;
    }
    if (kind === 'manga' && !discordShowManga) { sendClear(); return; }
    if (kind === 'anime' && !discordShowAnime) { sendClear(); return; }
    if (kind === 'novel' && !discordShowNovel) { sendClear(); return; }
    if (kind === 'streaming' && !discordShowStreaming) { sendClear(); return; }
    if (kind === 'nav' && !discordShowNav) { sendClear(); return; }

    const nowMs = Date.now();
    const sessionKey = `${kind}:${title}`;
    const detailBase = String(detail || '').replace(/\s*·\s*(?:Pág\.?\s*\d+(?:\/\d+)?|\d+(?:\.\d+)?%)\s*$/i, '').trim();
    const chapterChanged = discordSessionKey === sessionKey && discordDetailKey !== detailBase;
    if (
      !extra.forceImmediate &&
      !chapterChanged &&
      (kind === 'manga' || kind === 'novel') &&
      discordSessionKey === sessionKey &&
      nowMs - lastDiscordMediaPushMs < 15000
    ) {
      const waitMs = Math.max(250, 15000 - (nowMs - lastDiscordMediaPushMs));
      if (discordTrailingTimer === null) {
        discordTrailingTimer = window.setTimeout(() => {
          discordTrailingTimer = null;
          if (!discordEnabled) return;
          syncDiscordPresence(
            lastDiscordPresenceArgs.kind,
            lastDiscordPresenceArgs.title,
            lastDiscordPresenceArgs.detail,
            lastDiscordPresenceArgs.isNsfw,
            { ...(lastDiscordPresenceArgs.extra || {}), forceImmediate: true },
          );
        }, waitMs);
      }
      return;
    }
    if (discordTrailingTimer !== null) {
      clearTimeout(discordTrailingTimer);
      discordTrailingTimer = null;
    }

    if (discordSessionKey !== sessionKey || discordSessionStartSec <= 0) {
      discordSessionKey = sessionKey;
      discordSessionStartSec = Math.floor(nowMs / 1000);
    }
    discordDetailKey = detailBase;
    if (kind === 'manga' || kind === 'novel') {
      lastDiscordMediaPushMs = nowMs;
    }

    let effectiveNsfw = isNsfw;
    if (kind !== 'nav') {
      const candidates = [
        selectedWork?.url ? `${activeSourceId}:${selectedWork.url}` : '',
        selectedWork?.title ? `${activeSourceId}:${selectedWork.title}` : '',
        title,
      ].filter(Boolean);
      for (const ck of candidates) {
        if (typeof discordNsfwOverrides[ck] === 'boolean') {
          effectiveNsfw = discordNsfwOverrides[ck];
          break;
        }
      }
    }

    const isVideo = kind === 'anime' || kind === 'streaming';
    const isPaused = Boolean(extra.isPaused);
    const posSec = Math.max(0, Number(extra.posSec || 0));
    const durSec = Math.max(0, Number(extra.durSec || 0));
    const nowSec = Math.floor(nowMs / 1000);
    const startTimestamp = isVideo && durSec > 0
      ? Math.max(1, Math.floor(nowSec - posSec))
      : discordSessionStartSec;
    const endTimestamp = isVideo && durSec > 0 && !isPaused
      ? Math.max(startTimestamp + 1, Math.floor(nowSec + Math.max(0, durSec - posSec)))
      : null;

    let displayDetail = detail;
    if (isVideo) {
      const base = detail || (kind === 'streaming' ? 'Streaming' : 'Episódio');
      if (isPaused) {
        const timeStr = durSec > 0 ? ` · ${formatDiscordDuration(posSec)}/${formatDiscordDuration(durSec)}` : '';
        displayDetail = `Pausado · ${base}${timeStr}`;
      } else {
        displayDetail = base;
      }
    }

    const navLabel = (() => {
      if (kind !== 'nav') return '';
      if (activeTab === 'library') return 'Biblioteca';
      if (activeTab === 'updates') return 'Atualizações';
      if (activeTab === 'history') return 'Histórico';
      if (activeTab === 'browse') return activeSourceName ? `Explorando ${activeSourceName}` : 'Explorar';
      if (activeTab === 'more') return moreSection === 'downloads' ? 'Downloads' : moreSection === 'settings' ? 'Configurações' : 'Menu principal';
      return discordIdleText || 'Navegando no Project Nox';
    })();

    const verb = isVideo ? 'Assistindo' : kind === 'manga' || kind === 'novel' ? 'Lendo' : 'Navegando';
    const coverCandidate =
      resolvePublicDiscordCover(extra.coverUrl) ||
      (isVideo
        ? resolvePublicDiscordCover(playerCoverUrl) || pickPublicDiscordCover(selectedWork)
        : kind !== 'nav'
          ? pickPublicDiscordCover(selectedWork)
          : null);
    invoke<{ ipcConnected?: boolean; ipcAck?: boolean; ipcStatus?: string }>('discord_update_presence', {
      appId: effectiveAppId,
      payload: {
        state: kind === 'nav' ? (navLabel || discordIdleText) : displayDetail,
        details: kind === 'nav' ? 'Project Nox Desktop' : (discordShowTitle ? title : ''),
        isNsfw: effectiveNsfw,
        shieldNsfw: discordShieldNsfw,
        nsfwProtectionMode: discordNsfwMode,
        mediaVerb: verb,
        activityType: isVideo ? 3 : 0,
        showProgress: discordShowProgress,
        showCover: discordShowCover,
        showTimestamp: discordShowTimestamp,
        showButtons: discordShowButtons,
        showSource: discordShowSource,
        sourceName: extra.sourceName || (kind !== 'nav' ? activeSourceName : '') || null,
        freezeTimerOnPause: discordFreezeTimerOnPause,
        isPaused,
        startTimestamp,
        endTimestamp,
        coverUrl: coverCandidate,
        customMessage: discordCustomMessage || null,
        presenceStyle: discordPresenceStyle,
        coverBackdropStyle: discordCoverBackdropStyle,
        discordUsername: discordUsername || null,
        discordStatus,
        useChapterTitles: discordUseChapterTitles,
        showTitle: discordShowTitle,
        chapterTitle: displayDetail || null,
      },
    })
      .then((res) => {
        discordIpcAlive = Boolean(res?.ipcConnected);
        const reconnecting = !discordIpcAlive && discordEnabled;
        window.dispatchEvent(new CustomEvent('nox-discord-status', {
          detail: {
            connected: discordIpcAlive,
            ack: Boolean(res?.ipcAck),
            reconnecting,
          },
        }));
        if (reconnecting) {
          scheduleDiscordReconnect();
        }
      })
      .catch(() => {
        discordIpcAlive = false;
        const reconnecting = discordEnabled;
        window.dispatchEvent(new CustomEvent('nox-discord-status', {
          detail: { connected: false, ack: false, reconnecting },
        }));
        if (reconnecting) scheduleDiscordReconnect();
      });
  }

  function autoPushTrackers(sourceId: string, workRef: string, mediaType: 'manga' | 'anime' | 'novel' | 'streaming', chapterName: string) {
    if (!autoTrackSync || incognitoMode || !workRef) return;
    const { season, number: rawNum } = parseProgressAndSeason(chapterName);
    const num = Math.floor(rawNum);
    if (!Number.isFinite(num) || num <= 0) return;
    const workKey = `${sourceId || 'local'}:${workRef}`;
    invoke<any[]>('list_work_trackers', { workKey })
      .then((linked) => {
        for (const tr of linked || []) {
          if (!tr?.remoteId || !tr?.serviceId) continue;
          const prev = Number(tr.progress) || 0;
          if (num <= prev) continue;
          const status = String(tr.status || 'reading').toLowerCase();
          const scoreVal = typeof tr.score === 'number' && tr.score > 0 ? tr.score : null;
          invoke('tracker_push_progress', {
            serviceId: tr.serviceId,
            remoteId: String(tr.remoteId),
            mediaType,
            status,
            progress: num,
            score: scoreVal,
          })
            .then(() => {
              invoke('upsert_work_tracker', {
                item: {
                  ...tr,
                  progress: num,
                  status: status === 'plan_to_read' ? 'reading' : status,
                },
              }).catch(() => {});
            })
            .catch(() => {
              enqueuePendingTrackerPush({
                workKey,
                serviceId: tr.serviceId,
                remoteId: String(tr.remoteId),
                mediaType,
                status,
                progress: num,
                score: scoreVal,
                season,
                episode: num,
              });
            });
        }
      })
      .catch(() => {});
  }

  onMount(() => {
    flushPendingTrackerQueue().catch(() => {});
    const onOnline = () => { flushPendingTrackerQueue().catch(() => {}); };
    window.addEventListener('online', onOnline);
    return () => window.removeEventListener('online', onOnline);
  });

  const pageTitle = $derived.by(() => {
    if (showWorkDetail && selectedWork) {
      return workOriginTab === 'library' ? t.library : workOriginTab === 'history' ? t.history : (activeSourceName || t.browse);
    }
    if (activeTab === 'library') return t.library;
    if (activeTab === 'updates') return layout === 'Yōkai' ? t.recents : t.updates;
    if (activeTab === 'history') return t.history;
    if (activeTab === 'browse') return t.browse;
    if (moreSection === 'sync') return t.syncTitle;
    if (moreSection === 'downloads') return t.downloads;
    if (moreSection === 'categories') return t.categories;
    if (moreSection === 'stats') return t.stats;
    if (moreSection === 'local') return t.localFolder;
    if (moreSection === 'telegram') return t.telegram;
    if (moreSection === 'translation') return t.translation;
    if (moreSection === 'backup') return t.backup;
    if (moreSection === 'settings') return t.settings;
    if (moreSection === 'support') return t.support;
    if (moreSection === 'about') return t.about;
    return t.more;
  });
</script>

<div class="app theme-{theme} layout-{layout === 'Yōkai' ? 'yokai' : layout.toLowerCase()} navpos-{navPosition}" class:nav-visible={showNavigationBar} class:nav-hidden={!showNavigationBar} class:short-viewport={isShortViewport} class:ultra-short-viewport={isUltraShortViewport} class:big-picture-mode={bigPictureMode} class:reduce-motion={perfReduceMotion} data-bg-style={bgStyle} data-glass-enabled={glassEnabled ? 'true' : 'false'} data-profile-effects={profileEffects ? 'true' : 'false'} data-reduce-motion={perfReduceMotion ? 'true' : 'false'} data-display-profile={displayProfile} data-big-picture={bigPictureMode ? 'true' : 'false'} data-feed-sections-len={feedRawSections.length} dir={isRtl ? 'rtl' : 'ltr'}>
  <CosmicBackground {theme} paused={(perfPauseMinimized && motionPaused) || perfReduceMotion || Boolean(activeChapter) || ((playerModalOpen || Boolean(playerOpenUrl)) && !playerMinimized) || novelReaderOpen} />
  <AmbientOverlay effectId={ambientEffect} intensity={ambientIntensity} paused={(perfPauseMinimized && motionPaused) || perfReduceMotion || Boolean(activeChapter) || ((playerModalOpen || Boolean(playerOpenUrl)) && !playerMinimized) || novelReaderOpen} />

  <!-- Navigation Bar (Default: Android floating bottom pill; configurable: top, left, right) -->
  {#if showNavigationBar}
    <NavigationBar
      items={visibleTabs.map((v) => ({
        ...v,
        badge: v.id === 'browse' ? updatesExtensionsFiltered.length : 0,
      }))}
      active={showWorkDetail && selectedWork ? workOriginTab : activeTab}
      position={navPosition}
      layoutStyle={layout}
      hidden={navHidden}
      ariaLabel={t.mainNav || 'Navegação principal'}
      onSelect={(id) => {
        const isReselect = id === activeTab && !showWorkDetail && !activeSourceId;
        if (detailsLoading) { ++detailsGen; detailsLoading = false; }
        if (searchLoading) { ++searchGen; searchLoading = false; }
        selectedWork = null;
        showWorkDetail = false;
        showShowcaseModal = false;
        activeSourceId = '';
        if (id === 'browse') {
          if (isReselect) {
            setBrowseTabForCurrent('sources');
          } else {
            coerceBrowseTabForMedia(mediaTab);
          }
          activeExtPkg = '';
          activeSourceName = '';
          workChapters = [];
          chaptersError = null;
          searchResults = [];
          showSourceFilters = false;
        }
        if (id === 'more' && (activeTab !== 'more' || moreSection !== 'root')) {
          pushNavHistory();
          moreSection = 'root';
        } else if (id !== activeTab) {
          pushNavHistory();
        }
        activeTab = id;
        workOriginTab = id;
        navHidden = false;
        syncDiscordPresence('nav');
        const viewKey = `${id}:${moreSection}:${settingsCategory}:${browseTab}:${mediaTab}::`;
        tick().then(() => { if (scrollEl) scrollEl.scrollTop = scrollPosMap.get(viewKey) || 0; });
      }}
    />
  {/if}

  <!-- Main column -->
  <main class="main-col" class:compact-ui={isCompactViewport}>
    {#if incognitoMode && !activeChapter && !novelReaderOpen && !playerModalOpen && !playerOpenUrl}
      <div class="incognito-banner" role="status" aria-live="polite" data-testid="incognito-banner">
        <span class="incognito-banner-copy">
          <Icon name="incognito" size={16} />
          <span>Modo anônimo ativado</span>
        </span>
        <button
          type="button"
          class="incognito-banner-btn"
          onclick={() => {
            incognitoMode = false;
            saveSetting('ui.incognitoMode', false);
            syncDiscordPresence('nav');
          }}
        >Desativar</button>
      </div>
    {/if}
    <GlobalDownloadBar
      hidden={Boolean(activeChapter || novelReaderOpen || playerModalOpen || playerOpenUrl)}
      {t}
      onOpenQueue={() => openMoreSection('downloads')}
    />
    {#if globalTrActiveCount > 0 && !(activeTab === 'more' && moreSection === 'translation') && !activeChapter && !novelReaderOpen && !playerModalOpen && !playerOpenUrl}
      <div class="incognito-banner" role="status" aria-live="polite" data-testid="global-translation-bar" style="background:linear-gradient(90deg, rgba(46,16,101,0.92), rgba(20,14,38,0.95));border-bottom-color:rgba(192,132,252,0.38)">
        <span class="incognito-banner-copy">
          <Icon name="translate" size={16} />
          <span>Traduzindo {globalTrActiveCount} capítulo(s) • {globalTrPct}%{globalTrCurrent ? ` — ${globalTrCurrent}` : ''}</span>
        </span>
        <button type="button" class="incognito-banner-btn" onclick={() => openMoreSection('translation')}>
          Ver fila
        </button>
      </div>
    {/if}
    <!-- Transparent cosmic top bar (aligned with centered content shell!) -->
    <header class="topbar">
      <div class="topbar-inner">
      <div class="topbar-left">
        {#if (showWorkDetail && selectedWork) || (activeTab === 'more' && moreSection !== 'root') || (activeTab === 'browse' && activeSourceId)}
          <button
            class="icon-btn"
            style="margin-inline-start:-10px"
            onclick={navigateBackContextual}
            title="Voltar"
            aria-label="Voltar"
          >
            <Icon name="back" size={20} />
          </button>
        {/if}
        <h1 class="page-title">{pageTitle}</h1>
        {#if activeTab === 'library' && libShowItemCount && filteredLibrary.length > 0}
          <span class="count-pill">{filteredLibrary.length}</span>
        {/if}
        {#if activeTab === 'browse' && browseTab === 'extensions' && filteredExtensions.length > 0}
          <span class="count-pill">{filteredExtensions.length}</span>
        {/if}
      </div>

      {#if (activeTab === 'library' || activeTab === 'browse' || activeTab === 'updates' || activeTab === 'history') && visibleMediaList.length > 1}
        <div class="media-switch" role="tablist">
          {#if activeTab === 'updates'}
            <button type="button" role="tab" aria-selected={updatesMediaFilter === 'all'} class="media-btn" class:selected={updatesMediaFilter === 'all'} onclick={() => (updatesMediaFilter = 'all')}>
              <Icon name="layers" size={16} /> <span>Todos</span>
            </button>
          {:else if activeTab === 'history'}
            <button type="button" role="tab" aria-selected={historyAllMedia} class="media-btn" class:selected={historyAllMedia} onclick={() => (historyAllMedia = true)}>
              <Icon name="layers" size={16} /> <span>Todos</span>
            </button>
          {/if}
          {#if !hideMangas}
            <button type="button" role="tab" aria-selected={activeTab === 'updates' ? updatesMediaFilter === 'manga' : activeTab === 'library' ? !libraryAllMedia && mediaTab === 'manga' : activeTab === 'history' ? !historyAllMedia && mediaTab === 'manga' : mediaTab === 'manga'} class="media-btn" class:selected={activeTab === 'updates' ? updatesMediaFilter === 'manga' : activeTab === 'library' ? !libraryAllMedia && mediaTab === 'manga' : activeTab === 'history' ? !historyAllMedia && mediaTab === 'manga' : mediaTab === 'manga'} onclick={() => { libraryAllMedia = false; historyAllMedia = false; selectMediaTab('manga'); }}>
              <Icon name="manga" size={16} /> <span>{t.manga}</span>
            </button>
          {/if}
          {#if !hideAnimes}
            <button type="button" role="tab" aria-selected={activeTab === 'updates' ? updatesMediaFilter === 'anime' : activeTab === 'library' ? !libraryAllMedia && mediaTab === 'anime' : activeTab === 'history' ? !historyAllMedia && mediaTab === 'anime' : mediaTab === 'anime'} class="media-btn" class:selected={activeTab === 'updates' ? updatesMediaFilter === 'anime' : activeTab === 'library' ? !libraryAllMedia && mediaTab === 'anime' : activeTab === 'history' ? !historyAllMedia && mediaTab === 'anime' : mediaTab === 'anime'} onclick={() => { libraryAllMedia = false; historyAllMedia = false; selectMediaTab('anime'); }}>
              <Icon name="anime" size={16} /> <span>{t.anime}</span>
            </button>
          {/if}
          {#if !hideNovels}
            <button type="button" role="tab" aria-selected={activeTab === 'updates' ? updatesMediaFilter === 'novel' : activeTab === 'library' ? !libraryAllMedia && mediaTab === 'novel' : activeTab === 'history' ? !historyAllMedia && mediaTab === 'novel' : mediaTab === 'novel'} class="media-btn" class:selected={activeTab === 'updates' ? updatesMediaFilter === 'novel' : activeTab === 'library' ? !libraryAllMedia && mediaTab === 'novel' : activeTab === 'history' ? !historyAllMedia && mediaTab === 'novel' : mediaTab === 'novel'} onclick={() => { libraryAllMedia = false; historyAllMedia = false; selectMediaTab('novel'); }}>
              <Icon name="novel" size={16} /> <span>{t.novel}</span>
            </button>
          {/if}
          {#if !hideStreaming}
            <button type="button" role="tab" aria-selected={activeTab === 'updates' ? updatesMediaFilter === 'streaming' : activeTab === 'library' ? !libraryAllMedia && mediaTab === 'streaming' : activeTab === 'history' ? !historyAllMedia && mediaTab === 'streaming' : mediaTab === 'streaming'} class="media-btn" class:selected={activeTab === 'updates' ? updatesMediaFilter === 'streaming' : activeTab === 'library' ? !libraryAllMedia && mediaTab === 'streaming' : activeTab === 'history' ? !historyAllMedia && mediaTab === 'streaming' : mediaTab === 'streaming'} onclick={() => { libraryAllMedia = false; historyAllMedia = false; selectMediaTab('streaming'); }}>
              <Icon name="streaming" size={16} /> <span>{t.streaming || 'Streaming'}</span>
            </button>
          {/if}
        </div>
      {/if}

      <div class="topbar-actions">
        {#if activeTab === 'browse' && browseTab === 'sources' && !activeSourceId}
          <button
            type="button"
            class="icon-btn"
            data-testid="sources-global-search-btn"
            onclick={() => { srcGlobalSearchQuery = srcSearch; showGlobalSearchModal = true; }}
            title="Busca global"
            aria-label="Busca global"
          >
            <Icon name="globe" size={20} />
          </button>
          <button
            type="button"
            class="icon-btn"
            data-testid="sources-filter-btn"
            style={srcFilterActiveCount > 0 ? 'color:var(--accent)' : ''}
            onclick={() => (showInstalledSourcesFilterModal = true)}
            title="Filtrar fontes instaladas"
            aria-label="Filtrar fontes instaladas"
          >
            <Icon name="filter" size={20} />
          </button>
        {/if}
        {#if activeTab === 'browse' && (browseTab === 'extensions' || (browseTab === 'addons' && mediaTab === 'streaming'))}
          <button
            type="button"
            class="icon-btn"
            data-testid="extensions-overflow-btn"
            onclick={() => (showExtMenu = !showExtMenu)}
            title="Mais opções"
            aria-label="Mais opções"
          >
            <Icon name="dots" size={22} />
          </button>
          {#if showExtMenu}
            <div class="dropdown-menu" data-testid="extensions-overflow-menu">
              <button
                type="button"
                class="dropdown-item"
                data-testid="ext-menu-store"
                onclick={() => {
                  showExtMenu = false;
                  if (mediaTab === 'streaming' && browseTab === 'addons') addonsStoreRef?.openStore();
                  else showRepoModal = true;
                }}
              >
                <Icon name="folder" size={18} /> <span>{t.extensionStore || 'Loja de extensões'}</span>
              </button>
              <button
                type="button"
                class="dropdown-item"
                data-testid="ext-menu-filter"
                onclick={() => {
                  showExtMenu = false;
                  if (mediaTab === 'streaming' && browseTab === 'addons') addonsStoreRef?.openFilter();
                  else showLangFilterModal = true;
                }}
              >
                <Icon name="filter" size={18} /> <span>{t.filter || 'Filtrar'}</span>
              </button>
              <button
                type="button"
                class="dropdown-item"
                data-testid="ext-menu-install-all"
                disabled={batchRunning || batchUninstallRunning || (mediaTab === 'streaming' && streamingStoreState.batchBusy)}
                onclick={() => {
                  showExtMenu = false;
                  if (mediaTab === 'streaming' && browseTab === 'addons') {
                    addonsStoreRef?.triggerInstallAll();
                  } else {
                    const init: Record<string, boolean> = {};
                    for (const opt of batchLangOptions) init[opt.code] = extMatchesEnabledLangs(opt.code, enabledExtLangs);
                    batchSelectedLangs = init;
                    showBatchModal = true;
                  }
                }}
              >
                <Icon name="download" size={18} /> <span>{t.batchInstall}</span>
              </button>
              <button
                type="button"
                class="dropdown-item"
                data-testid="ext-menu-uninstall-all"
                style="color:var(--danger,#f87171)"
                disabled={activeCategoryInstalledCount === 0 || batchRunning || batchUninstallRunning || (mediaTab === 'streaming' && streamingStoreState.batchBusy)}
                onclick={() => {
                  showExtMenu = false;
                  if (mediaTab === 'streaming' && browseTab === 'addons') {
                    addonsStoreRef?.triggerUninstallAll();
                  } else {
                    batchUninstallMode = 'all';
                    showBatchUninstallModal = true;
                  }
                }}
              >
                <Icon name="trash" size={18} /> <span>{t.batchUninstall || 'Desinstalar todas'}</span>
              </button>
              <div style="height:1px;background:var(--outline-variant);margin:4px 8px"></div>
              <button
                type="button"
                class="dropdown-item"
                data-testid="ext-menu-multiselect"
                onclick={() => {
                  showExtMenu = false;
                  if (mediaTab === 'streaming' && browseTab === 'addons') addonsStoreRef?.toggleSelectMode();
                  else if (extSelectMode) clearExtSelection();
                  else extSelectMode = true;
                }}
              >
                <Icon name="check" size={18} /> <span>{extSelectMode ? 'Cancelar seleção' : 'Selecionar várias'}</span>
              </button>
              {#if !(mediaTab === 'streaming' && browseTab === 'addons')}
                <button type="button" class="dropdown-item" onclick={() => { showExtMenu = false; showImportLocalModal = true; }}>
                  <Icon name="upload" size={18} /> <span>Importar local (.apk / .js)</span>
                </button>
              {/if}
              <button
                type="button"
                class="dropdown-item"
                onclick={() => {
                  showExtMenu = false;
                  if (mediaTab === 'streaming' && browseTab === 'addons') addonsStoreRef?.triggerCheckUpdates();
                  else refreshAllRepos();
                }}
              >
                <Icon name="refresh" size={18} /> <span>{t.refresh}</span>
              </button>
            </div>
          {/if}
        {/if}
        {#if activeTab === 'updates'}
          <button type="button" class="icon-btn" onclick={() => refreshLibrary(false)} disabled={libRefreshing} title="Verificar atualizações" aria-label="Verificar atualizações">
            <Icon name="refresh" size={20} />
          </button>
          <button type="button" class="icon-btn" onclick={() => { openMoreSection('settings'); settingsCategory = 'library'; }} title="Filtros de atualizações" aria-label="Filtros de atualizações">
            <Icon name="filter" size={20} />
          </button>
        {/if}
        {#if activeTab === 'history' && (historyAllMedia ? historyItems.some((h) => isMediaVisible(h.contentType, visFlags)) : historyItems.some((h) => normalizeContentType(h.contentType) === mediaTab && isMediaVisible(h.contentType, visFlags)))}
          <button type="button" class="icon-btn" onclick={async () => {
            if (historyAllMedia) {
              for (const m of visibleMediaList) {
                await invoke('clear_history', { contentType: m }).catch(() => {});
              }
              historyItems = historyItems.filter((h) => !isMediaVisible(h.contentType, visFlags));
            } else {
              await invoke('clear_history', { contentType: mediaTab }).catch(() => {});
              historyItems = historyItems.filter((h) => normalizeContentType(h.contentType) !== mediaTab);
            }
            notify('Histórico limpo.');
          }} title="Limpar histórico" aria-label="Limpar histórico">
            <Icon name="trash" size={20} />
          </button>
        {/if}
        {#if layout === 'Yōkai'}
          <button class="icon-btn" onclick={() => (showYokaiOverflow = true)} title={t.more}>
            <Icon name="more" size={22} />
          </button>
        {/if}
        <button
          type="button"
          class="icon-btn"
          data-testid="header-profile-btn"
          title="Perfil (Nível {profileLevel})"
          aria-label="Perfil"
          onclick={() => (showShowcaseModal = true)}
          style="width:36px;height:36px;padding:0;overflow:hidden;flex-shrink:0;border-radius:999px;background:var(--primary);border:1px solid rgba(var(--accent-rgb, 251, 191, 36), 0.75);color:var(--on-primary);font-weight:800;font-size:0.86rem"
        >{#if profileAvatarDataUrl}<img src={profileAvatarDataUrl} alt="" style="width:100%;height:100%;object-fit:cover;display:block" onerror={() => (profileAvatarDataUrl = '')} />{:else}{profileAvatarInitial}{/if}</button>
      </div>
      </div>
    </header>

    <div class="content-scroll" class:reader-occluded={Boolean(activeChapter) || novelReaderOpen} bind:this={scrollEl} onscroll={handleContentScroll}>
      <div class="nox-page-shell" class:narrow={activeTab === 'history' || activeTab === 'more' || Boolean(selectedWork)}>
      <!-- === CONTEXTUAL WORK DETAIL (preserves origin tab, category, filters & scroll) === -->
      {#if showWorkDetail && selectedWork && activeTab !== 'more'}
        {@const wdCt = selectedWork.contentType || mediaTab}
        {@const wdSid = selectedWork.sourceIdStr || String(selectedWork.sourceId ?? activeSourceId)}
        {@const matchingLibItem = libraryItems.find(
          (it) => it.contentType === wdCt && (it.sourceIdStr || String(it.sourceId)) === wdSid && it.url === selectedWork.url
        ) || null}
        {@const wdHasCustom = Boolean(matchingLibItem?.hasCustomCover || selectedWork?.hasCustomCover)}
        {@const wdCoverCandidate = selectWorkDetailCoverSource({ ...selectedWork, hasCustomCover: wdHasCustom, coverUrl: wdHasCustom ? (matchingLibItem?.coverUrl || selectedWork?.coverUrl) : selectedWork?.coverUrl })}
        {@const wdOrigCover = String(matchingLibItem?.originalCoverUrl || selectedWork?.originalCoverUrl || '')}
        <WorkDetail
          bind:this={workDetailRef}
          work={selectedWork}
          mediaTab={wdCt as any}
          sourceId={activeSourceId}
          sourcePkg={activeExtPkg}
          sourceName={activeSourceName}
          sourceBaseUrl={installedSourcesList.find((x) => x.sourceId === activeSourceId)?.baseUrl || ''}
          sourceLang={installedSourcesList.find((x) => x.sourceId === activeSourceId)?.lang || ''}
          coverSrc={coverDisplaySrc(wdCoverCandidate, false)}
          originalCoverUrl={wdOrigCover}
          hasCustomCover={wdHasCustom}
          onCoverError={() => handleCoverError(wdCoverCandidate, activeExtPkg, activeSourceId, false, wdOrigCover)}
          inLibrary={isInLibrary(selectedWork)}
          stableId={matchingLibItem?.stableId || ''}
          categories={visibleLibCategories}
          trackerCount={workTrackerCount}
          chapters={workChapters}
          {detailsLoading}
          {chaptersError}
          {chapterFilter}
          {chapterSortAsc}
          hideMissingChapters={libHideMissingChapters}
          lastReadChapterUrl={historyItems.find((h) => h.mangaUrl === selectedWork.url && (h.contentType || 'manga') === wdCt)?.chapterUrl || ''}
          relatedWorks={relatedFranchiseWorks}
          detailStyle={workDetailStyle}
          {noxAmbientEnabled}
          {noxAmbientIntensity}
          dateFormatPrefs={{ ...datePrefs, locale }}
          {locale}
          onBack={navigateBackContextual}
          onSelectRecommendation={(rw) => void openLibraryWork(rw)}
          onToggleLibrary={() => toggleFavorite(selectedWork)}
          onChangeCategory={async (cat) => {
            if (!matchingLibItem) return;
            try {
              const updated = await invoke<LibraryItem>('edit_library_item_metadata', {
                stableId: matchingLibItem.stableId,
                title: matchingLibItem.title,
                author: matchingLibItem.author || null,
                category: cat,
              });
              libraryItems = libraryItems.map((it) => (it.stableId === updated.stableId ? updated : it));
              selectedWork = { ...selectedWork, category: updated.category };
              notify(`Categoria alterada para "${updated.category}".`, 'ok');
            } catch (e) {
              notify(typeof e === 'string' ? e : 'Erro ao alterar categoria.', 'err');
            }
          }}
          onMigrate={() => {
            if (matchingLibItem) startMigrateForWork(matchingLibItem);
          }}
          onTagSearch={(tag) => {
            browseQuery = tag;
            showGlobalSearchModal = true;
          }}
          onAuthorSearch={(author) => {
            browseQuery = author;
            showGlobalSearchModal = true;
          }}
          onCoverChanged={(payload) => {
            if (!selectedWork || !payload) return;
            if (typeof payload === 'object' && payload.stableId) {
              const updated = payload as LibraryItem;
              libraryItems = libraryItems.map((it) => (it.stableId === updated.stableId ? updated : it));
              const nextUrl = String(updated.coverUrl || updated.originalCoverUrl || '');
              const fullNext = nextUrl ? coverDisplaySrc(nextUrl, false) || nextUrl : '';
              if (fullNext) {
                coverCache.set(`f:${nextUrl}`, fullNext);
                if (updated.coverUrl) coverCache.set(`f:${updated.coverUrl}`, fullNext);
              }
              selectedWork = {
                ...selectedWork,
                coverUrl: updated.coverUrl,
                thumbnailUrl: updated.coverUrl,
                originalCoverUrl: updated.originalCoverUrl,
                hasCustomCover: Boolean(updated.hasCustomCover),
              };
            } else if (typeof payload === 'string') {
              selectedWork = { ...selectedWork, coverUrl: payload, thumbnailUrl: payload };
            }
          }}
          onEditMetadata={async (patch) => {
            const ct = selectedWork.contentType || mediaTab;
            const sid = selectedWork.sourceIdStr || String(selectedWork.sourceId ?? activeSourceId);
            const existing = libraryItems.find(
              (it) => it.contentType === ct && (it.sourceIdStr || String(it.sourceId)) === sid && it.url === selectedWork.url
            );
            if (!existing) return;
            try {
              const updated = await invoke<LibraryItem>('edit_library_item_metadata', {
                stableId: existing.stableId,
                title: patch.title,
                author: patch.author || null,
                category: patch.category || 'Default',
              });
              libraryItems = libraryItems.map((it) => (it.stableId === updated.stableId ? updated : it));
              selectedWork = {
                ...selectedWork,
                title: updated.title,
                author: updated.author,
                artist: patch.artist ?? selectedWork.artist,
                description: patch.description ?? selectedWork.description,
                genre: patch.genres ?? selectedWork.genre,
                status: patch.status ?? selectedWork.status,
                category: updated.category,
              };
              notify('Metadados atualizados!', 'ok');
            } catch (e) {
              notify(typeof e === 'string' ? e : 'Erro ao atualizar metadados.', 'err');
            }
          }}
          onOpenTracker={() => (showTrackerModal = true)}
          onIntervalChange={(days) => {
            workDetailCustomInterval = { url: String(selectedWork?.url || ''), days };
          }}
          webViewDisabledReason={
            wdCt === 'streaming'
              ? ((/^https?:\/\//i.test(String(streamingDetailMeta?.website || selectedWork?.website || selectedWork?.url || '')))
                  ? ''
                  : 'Este provedor não disponibiliza uma página web navegável para esta obra.')
              : ''
          }
          intervalDisabledReason={
            wdCt === 'streaming'
              ? (/movie|filme/i.test(String(selectedWork?.type || ''))
                  ? 'Filmes não possuem intervalo automático de novos episódios.'
                  : streamingDetailMeta?.provFormat === 'Nuvio JS' && !streamingDetailMeta?.hasCatalog
                    ? 'Este provedor atua apenas como resolvedor e não oferece acompanhamento automático.'
                    : '')
              : ''
          }
          streamOptions={wdCt === 'streaming' ? streamingStreamOptions : []}
          streamOptionsLoading={wdCt === 'streaming' ? streamingStreamOptionsLoading : false}
          streamOptionsForLabel={wdCt === 'streaming' ? streamingStreamOptionsForLabel : ''}
          onPlayStreamOption={(s) => void playStreamingOption(s)}
          onRefreshStreamOptions={() => {
            if (wdCt === 'streaming' && streamingDetailMeta) {
              void loadStreamingOptionsForChapter({
                url: streamingStreamOptionsVideoId || streamingDetailMeta.metaId,
                name: streamingStreamOptionsForLabel || selectedWork?.title || '',
              });
            }
          }}
          onDownloadStreamOption={async (s) => {
            if (!s?.url) return;
            try {
              await downloadStore.enqueue({
                mediaType: 'streaming',
                pkgName: '',
                sourceId: s.addonId || activeSourceId || 'streaming',
                sourceName: s.addonName || activeSourceName || 'Streaming',
                workTitle: selectedWork?.title || 'Streaming',
                itemName: streamingStreamOptionsForLabel || s.name || s.title || 'Vídeo',
                itemUrl: s.url,
                directUrl: s.url,
                headers: s.headers || {},
                subtitleUrls: Array.isArray(s.subtitles) ? s.subtitles.map((t: any) => t?.url).filter(Boolean) : [],
              });
              notify(`Download iniciado: ${streamingStreamOptionsForLabel || s.name || 'Vídeo'}`);
            } catch (e) {
              notify(typeof e === 'string' ? e : 'Erro ao iniciar download.', 'err');
            }
          }}
          onOpenWebView={() => {
            const s = installedSourcesList.find((x) => x.sourceId === activeSourceId);
            const targetUrl = wdCt === 'streaming'
              ? String(streamingDetailMeta?.website || selectedWork?.website || (/^https?:\/\//i.test(String(selectedWork?.url || '')) ? selectedWork.url : ''))
              : resolveSourceWebViewUrl(selectedWork?.url, selectedWork?.webUrl, s?.baseUrl);
            if (!targetUrl) {
              notify('Este provedor não disponibiliza uma página web navegável para esta obra.', 'err');
              return;
            }
            if (wdCt === 'streaming') {
              invoke('open_source_webview', {
                sourceId: activeSourceId,
                url: targetUrl,
                title: selectedWork.title || activeSourceName,
                userAgent: null,
              }).then(() => notify('WebView da obra aberta.')).catch((e) => notify(typeof e === 'string' ? e : 'URL indisponível.', 'err'));
            } else {
              openDirectSourceWebView(activeExtPkg, activeSourceId, activeSourceName, targetUrl, 'detail', selectedWork?.webUrl);
            }
          }}
          onOpenWebViewExternal={() => {
            const s = installedSourcesList.find((x) => x.sourceId === activeSourceId);
            const targetUrl = wdCt === 'streaming'
              ? String(streamingDetailMeta?.website || selectedWork?.website || (/^https?:\/\//i.test(String(selectedWork?.url || '')) ? selectedWork.url : ''))
              : resolveSourceWebViewUrl(selectedWork?.url, selectedWork?.webUrl, s?.baseUrl);
            if (!targetUrl) return;
            invoke('open_external_url', { url: targetUrl }).catch(() => {});
          }}
          onOpenChapter={(ch) => {
            if (wdCt === 'streaming') {
              void openStreamingChapter(ch);
            } else {
              void openChapter(ch);
            }
          }}
          onDownloadChapter={(ch) => downloadChapterNow(ch)}
          onDownloadBatch={(chs) => void downloadChaptersBulk(chs)}
          onBatchTranslateChapters={(chs) => void runBatchTranslateChapters(chs)}
          batchTranslateStatus={batchTranslateStatus}
          onCancelBatchTranslate={() => { batchTranslateCancel = true; }}
          onDeleteDownloadsBatch={async (chs) => {
            await invoke('delete_chapter_downloads_batch', {
              mediaType: wdCt,
              sourceName: activeSourceName || 'Fonte',
              workTitle: selectedWork?.title || '',
              chapters: chs.map((c) => String(c.name || '')).filter(Boolean),
            });
            downloadStore.markDeletedFromDisk(
              wdCt,
              selectedWork?.title || '',
              chs.map((c) => String(c.name || '')),
              chs.map((c) => String(c.url || ''))
            );
          }}
          onUploadTelegramCloud={(ch) => {
            const dlMatch = downloadStore.getForItem(wdCt, activeSourceId, selectedWork?.title || '', ch?.name || '', ch?.url || '');
            const lp = ch?.localPath || (dlMatch as any)?.savedPath;
            if (!lp) { notify('Baixe este item antes de enviar para o Telegram Cloud.', 'err'); return; }
            const effectiveMedia = String(selectedWork?.contentType || mediaTab || 'manga').toUpperCase();
            invoke('telegram_cloud_enqueue_upload', {
              mediaType: effectiveMedia,
              workTitle: selectedWork?.title || 'Obra',
              itemName: ch?.name || 'Capítulo',
              variant: 'ORIGINAL',
              localPath: lp,
              deleteLocalAfterVerify: false,
              translationPending: false,
            })
              .then(() => notify('Enviado para o Telegram Cloud!', 'ok'))
              .catch((err) => notify(`Telegram Cloud: ${String(err)}`, 'err'));
          }}
          onRefresh={() => {
            if (wdCt === 'streaming') void openStreamingLibraryWork(selectedWork);
            else void openWorkDetails(selectedWork, true);
          }}
          onFilterChange={(v) => (chapterFilter = v)}
          onToggleSort={() => (chapterSortAsc = !chapterSortAsc)}
          onNotify={(msg, kind) => notify(msg, kind === 'err' ? 'err' : 'ok')}
        />

      <!-- === LIBRARY === -->
      {:else if activeTab === 'library'}
        {#if libPullPx > 12 || libRefreshing}
          <div style="display:flex;justify-content:center;padding:4px 0 8px">
            <span class="chip" style="display:inline-flex;align-items:center;gap:8px;pointer-events:none;border-color:rgba(var(--primary-rgb, 147, 51, 234),0.45)">
              <Icon name="refresh" size={14} />
              <span>{libRefreshing ? 'Atualizando biblioteca...' : (libPullPx >= 72 ? 'Solte para atualizar' : 'Puxe para atualizar')}</span>
            </span>
          </div>
        {/if}

        {#if libSelectedIds.size > 0}
          <LibrarySelectionBar
            count={libSelectedIds.size}
            onCancel={clearLibSelection}
            onSelectAll={selectAllFilteredLib}
            onInvert={invertFilteredLibSelection}
            onMoveCategory={() => (libShowBatchMoveModal = true)}
            onMarkRead={() => void batchMarkLibReadState(true)}
            onMarkUnread={() => void batchMarkLibReadState(false)}
            onRemove={() => (libShowBatchRemoveModal = true)}
          />
        {:else}
          <div class="toolbar-row">
            <div class="search-box">
              <Icon name="search" size={18} />
              <input type="text" placeholder={t.search} aria-label={t.search} bind:value={libSearch} />
              {#if libSearch}
                <button type="button" class="icon-btn" style="width:28px;height:28px" aria-label="Limpar pesquisa" onclick={() => (libSearch = '')}>
                  <Icon name="close" size={15} />
                </button>
              {/if}
            </div>
            <div class="toolbar-actions-group">
              <button type="button" class="icon-btn toolbar-icon-btn" data-testid="library-settings-btn" onclick={() => (showLibSettings = true)} title="Filtrar, ordenar e visualizar" aria-label="Filtrar, ordenar e visualizar" style="position:relative">
                <Icon name="filterList" size={20} />
                {#if libHasActiveFilters}
                  <span aria-hidden="true" style="position:absolute;top:7px;right:7px;width:7px;height:7px;border-radius:999px;background:var(--accent)"></span>
                {/if}
              </button>
              <button type="button" class="icon-btn toolbar-icon-btn" onclick={() => refreshLibrary(false)} disabled={libRefreshing} title="Atualizar biblioteca" aria-label="Atualizar biblioteca">
                <Icon name="refresh" size={20} />
              </button>
              <button type="button" class="icon-btn toolbar-icon-btn" data-testid="library-history-btn" onclick={() => { pushNavHistory(); activeTab = 'history'; }} title={t.history} aria-label={t.history}>
                <Icon name="history" size={20} />
              </button>
              <button type="button" class="icon-btn toolbar-icon-btn" data-testid="open-release-calendar-btn" onclick={() => (showReleaseCalendarModal = true)} title="Calendário local de lançamentos" aria-label="Calendário local de lançamentos">
                <Icon name="clock" size={20} />
              </button>
            </div>
          </div>
        {/if}

        {#if !libSingleList && libShowCategoryTabs && visibleLibCategories.length > 0}
          {@const visibleCatsFiltered = visibleLibCategories.filter((c) => !libHiddenCategories.includes(c))}
          {#if visibleCatsFiltered.length > 0}
            <div style="display:flex;gap:6px;flex-wrap:wrap;margin-bottom:10px" role="tablist" aria-label="Categorias da biblioteca">
              <button type="button" role="tab" aria-selected={selectedLibCat === 'ALL'} class="chip" class:active={selectedLibCat === 'ALL'} onclick={() => { selectedLibCat = 'ALL'; lastLibCatByMedia[mediaTab] = 'ALL'; saveSetting('library.lastLibCatByMedia.v1', lastLibCatByMedia); }}>
                Todas categorias{#if libShowItemCount} <span style="opacity:0.75">({libCategoryCounts.get('ALL') ?? 0})</span>{/if}
              </button>
              {#each visibleCatsFiltered as cat (cat)}
                <button type="button" role="tab" aria-selected={selectedLibCat === cat} class="chip" class:active={selectedLibCat === cat} onclick={() => { selectedLibCat = cat; lastLibCatByMedia[mediaTab] = cat; saveSetting('library.lastLibCatByMedia.v1', lastLibCatByMedia); }}>
                  {cat}{#if libShowItemCount} <span style="opacity:0.75">({libCategoryCounts.get(cat) ?? 0})</span>{/if}
                </button>
              {/each}
            </div>
          {/if}
        {/if}

        {#if filteredLibrary.length === 0}
          <LibraryEmptyState
            kind={libEmptyKind}
            searchQuery={libSearch}
            emptyTitle={t.noLibraryTitle}
            emptyDesc={t.noLibraryDesc}
            browseLabel={t.browse}
            localLabel={t.localFolder}
            onBrowse={() => { pushNavHistory(); activeTab = 'browse'; setBrowseTabForCurrent('extensions'); }}
            onOpenLocal={() => openMoreSection('local')}
            onClearSearch={() => (libSearch = '')}
            onGlobalSearch={() => { srcGlobalSearchQuery = libSearch; showGlobalSearchModal = true; }}
            onClearFilters={() => {
              smartShelf = 'all';
              downloadedOnly = false;
              libFilters = { downloaded: 'DISABLED', unread: 'DISABLED', started: 'DISABLED', bookmarked: 'DISABLED', completed: 'DISABLED', tracked: 'DISABLED', translated: 'DISABLED', translationState: 'ANY', translationLang: '' };
              saveSetting('library.filters', libFilters);
            }}
            onShowAllCategories={() => (selectedLibCat = 'ALL')}
          />
        {:else}
          <VirtualGrid
            items={filteredLibrary}
            minItemWidth={libVirtualMinWidth}
            itemHeight={libVirtualItemHeight}
            aspectRatio={libVirtualAspectRatio}
            extraRowHeight={libVirtualExtraRowHeight}
            gap={effectiveLibDisplayMode === 'list' ? 6 : effectiveLibDisplayMode === 'yokai_grid' ? 6 : isShortViewport ? 10 : 14}
            scrollEl={scrollEl}
            columnsOverride={libEffectiveCols}
            getKey={(it) => it.stableId}
            onVisibleRangeChange={(r) => {
              libVisibleRange = r;
              if (Math.abs(r.cellWidth - libCellWidth) >= 2) libCellWidth = r.cellWidth;
              if (!scrollingNow) scheduleLibraryCoverHydration();
            }}
          >
            {#snippet children(item, itemIdx)}
              {@const sid = item.sourceIdStr || String(item.sourceId || 'local')}
              {@const srcMeta = sourceMetaById.get(sid)}
              {@const libSrc = coverDisplaySrc(item.coverUrl, !libPreferFullCovers)}
              {@const isLocalItem = isLibraryItemLocal(item)}
              <LibraryCard
                {item}
                displayMode={effectiveLibDisplayMode}
                coverSrc={libSrc}
                isSelected={libSelectedIds.has(item.stableId)}
                selectionMode={libSelectedIds.size > 0}
                isUltraShort={isUltraShortViewport}
                showUnreadBadge={libOverlays.unreadBadge && libShowUnreadBadge}
                showDownloadBadge={libOverlays.downloadBadge}
                showLocalBadge={libOverlays.localBadge}
                showLanguageBadge={libOverlays.languageBadge}
                showSourceIconBadge={libOverlays.sourceIconBadge !== false}
                showContinueButton={libOverlays.continueButton}
                downloadCount={isLocalItem ? 1 : 0}
                isLocal={isLocalItem}
                sourceLang={srcMeta?.lang || ''}
                sourceIconSrc={srcMeta?.iconSrc || ''}
                onOpen={(e) => {
                  if (e.ctrlKey || e.metaKey || e.shiftKey || libSelectedIds.size > 0) {
                    toggleLibSelectItem(item, itemIdx, e.shiftKey);
                  } else {
                    openLibraryWork(item);
                  }
                }}
                onToggleSelect={(e) => toggleLibSelectItem(item, itemIdx, e.shiftKey)}
                onContextMenu={(e) => { e.preventDefault(); libCtxItem = item; }}
                onContinueReading={() => openLibraryWork(item)}
                onCoverError={() => handleCoverError(item.coverUrl, srcMeta?.pkgName || findPkgForSourceId(sid), sid, !libPreferFullCovers, item.originalCoverUrl)}
              />
            {/snippet}
          </VirtualGrid>
        {/if}

      <!-- === UPDATES (or Recents in Yōkai) === -->
      {:else if activeTab === 'updates'}
        <UpdatesView
          {t}
          {locale}
          {datePrefs}
          mediaFilter={updatesMediaFilter}
          errorsRaw={updatesErrorsRaw}
          refreshing={libRefreshing}
          refreshVersion={updatesRevision}
          groupByTitle={true}
          isMediaVisible={(ct) => isMediaVisible(ct, visFlags)}
          {normalizeContentType}
          {coverDisplaySrc}
          onRefreshLibrary={() => refreshLibrary(false)}
          onClearErrors={() => { updatesErrorsRaw = ''; saveSetting('updates.errorsRaw', ''); }}
          onOpenUpdate={(u) => {
            pushNavHistory();
            workOriginTab = 'updates';
            const normCt = normalizeContentType(u.contentType) as MediaTab;
            mediaTab = normCt;
            activeSourceId = String(u.sourceId);
            const matchedExt = installed.find(
              (ex) => (ex.mediaType || 'manga') === normCt && ex.sources.some((s) => matchesSourceIdForMedia(s.id, u.sourceId, normCt))
            );
            if (matchedExt) activeExtPkg = matchedExt.pkgName;
            activeSourceName = u.sourceName || resolveSourceName(u.sourceId, u.contentType);
            openWorkDetails({ url: u.workUrl, title: u.workTitle, thumbnailUrl: u.coverUrl || '', coverUrl: u.coverUrl || '', contentType: normCt, sourceId: String(u.sourceId), sourceIdStr: String(u.sourceId) }, false, true);
          }}
          onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
        />

      <!-- === HISTORY (respects global visibility flags + Todos aggregation!) === -->
      {:else if activeTab === 'history'}
        <HistoryView
          {t}
          items={historyItems}
          {locale}
          {datePrefs}
          {mediaTab}
          {historyAllMedia}
          isMediaVisible={(ct) => isMediaVisible(ct, visFlags)}
          {normalizeContentType}
          {coverDisplaySrc}
          onCoverError={handleCoverError}
          onResume={(h, detailsOnly) => void resumeHistoryEntry(h, detailsOnly)}
          onDeleteOne={(h) => deleteHistoryRow(h)}
          onClearAll={async () => {
            await invoke('clear_history', { contentType: historyAllMedia ? null : mediaTab }).catch(() => {});
            historyItems = await invoke<HistoryEntry[]>('list_reading_history', { contentType: null }).catch(() => []);
            notify(t.r25HistClearAll || 'History cleared.', 'ok');
          }}
        />

      <!-- === BROWSE === -->
      {:else if activeTab === 'browse'}
        {#if !activeSourceId}
          <div class="subtabs-bar" role="tablist">
            <button class="subtab" class:active={browseTab === 'sources'} onclick={() => setBrowseTabForCurrent('sources')}>
              <Icon name="globe" size={16} /> <span>{t.sources}</span>
            </button>
            {#if mediaTab === 'streaming'}
              <button class="subtab" class:active={browseTab === 'addons'} onclick={() => setBrowseTabForCurrent('addons')}>
                <Icon name="ext" size={16} /> <span>{t.addons || 'Extensões'}</span>
              </button>
              <button class="subtab" class:active={browseTab === 'migrate'} onclick={() => setBrowseTabForCurrent('migrate')}>
                <Icon name="swap" size={16} /> <span>{t.migrate}</span>
              </button>
              {#if !hideFeedTab}
                <button class="subtab" class:active={browseTab === 'feed'} onclick={() => setBrowseTabForCurrent('feed')}>
                  <Icon name="rss" size={16} /> <span>{t.feed}</span>
                </button>
              {/if}
            {:else}
              <button class="subtab" class:active={browseTab === 'extensions'} onclick={() => setBrowseTabForCurrent('extensions')}>
                <Icon name="ext" size={16} /> <span>{t.extensions}</span>
              </button>
              <button class="subtab" class:active={browseTab === 'migrate'} onclick={() => setBrowseTabForCurrent('migrate')}>
                <Icon name="swap" size={16} /> <span>{t.migrate}</span>
              </button>
              {#if !hideFeedTab}
                <button class="subtab" class:active={browseTab === 'feed'} onclick={() => setBrowseTabForCurrent('feed')}>
                  <Icon name="rss" size={16} /> <span>{t.feed}</span>
                </button>
              {/if}
            {/if}
          </div>
        {/if}

        {#if activeSourceId}
          <!-- Source search results -->
          {@const savedCount = savedSearches.filter((s) => s.mediaType === mediaTab).length}
          {@const activeFilterCount = countActiveFilters(sourceFilters, defaultSourceFilters)}
          {@const totalInteractiveFilters = countAvailableInteractiveFilters(sourceFilters)}
          {@const displayedResults = browseHideInLibrary ? searchResults.filter((m) => !libraryUrlsSet.has(String(m?.url || ''))) : searchResults}
          {@const hiddenInLibCount = searchResults.length - displayedResults.length}
          <div class="toolbar-row">
            <button class="btn btn-ghost btn-sm" onclick={navigateBackContextual}>
              <Icon name="back" size={18} /> <span>{activeSourceName}</span>
            </button>
            <div class="search-box">
              <Icon name="search" size={18} />
              <input
                type="text"
                placeholder={t.search}
                data-testid="source-catalog-search-input"
                bind:value={browseQuery}
                onkeydown={(e) => e.key === 'Enter' && runSourceSearch(browseQuery.trim() ? 'search' : sourceMode)}
              />
              {#if browseQuery}
                <button
                  type="button"
                  class="icon-btn"
                  style="width:26px;height:26px"
                  aria-label="Limpar busca"
                  onclick={() => { browseQuery = ''; void runSourceSearch(sourceMode === 'search' ? 'popular' : sourceMode); }}
                >
                  <Icon name="close" size={14} />
                </button>
              {/if}
            </div>
            <button class="btn btn-primary" onclick={() => void runSourceSearch(browseQuery.trim() ? 'search' : sourceMode)} disabled={searchLoading}>
              <Icon name="search" size={16} /> <span>{t.search}</span>
            </button>
            <button
              type="button"
              class="icon-btn"
              title="Atualizar catálogo"
              aria-label="Atualizar catálogo"
              disabled={searchLoading}
              onclick={() => void runSourceSearch(sourceMode, { forceRefresh: true })}
            >
              <Icon name="refresh" size={18} />
            </button>
            <NoxSelect
              compact={true}
              minWidth="128px"
              ariaLabel="Modo de exibição do catálogo"
              value={sourceDisplayMode}
              options={[
                { value: 'compact_grid', label: 'Grade compacta' },
                { value: 'comfortable_grid', label: 'Grade ampla' },
                { value: 'cover_only_grid', label: 'Apenas capas' },
                { value: 'list', label: 'Lista' },
              ]}
              onchange={(v) => {
                sourceDisplayMode = String(v) as LibraryDisplayMode;
                saveSetting('browse.sourceDisplayMode', sourceDisplayMode);
              }}
            />
            <button class="icon-btn" title="Configurações da fonte e WebView" onclick={() => {
              const s = installedSourcesList.find((x) => x.sourceId === activeSourceId);
              settingsModalTarget = { pkgName: activeExtPkg, sourceId: activeSourceId, name: activeSourceName, baseUrl: s?.baseUrl || '' };
            }}>
              <Icon name="settings" size={20} />
            </button>
          </div>
          {#if sourceSearchHistory.length > 0}
            <div style="display:flex;gap:6px;flex-wrap:wrap;align-items:center;margin-bottom:10px" data-testid="source-search-history">
              <span style="font-size:0.76rem;color:var(--text-dim)">Recentes:</span>
              {#each sourceSearchHistory.slice(0, 8) as qItem (`sh:${qItem}`)}
                <span class="chip" style="display:inline-flex;align-items:center;gap:4px;padding:2px 8px;font-size:0.76rem">
                  <button
                    type="button"
                    style="border:none;background:transparent;color:inherit;padding:0;cursor:pointer"
                    onclick={() => { browseQuery = qItem; void runSourceSearch('search'); }}
                  >{qItem}</button>
                  <button
                    type="button"
                    aria-label={`Remover ${qItem}`}
                    style="border:none;background:transparent;color:var(--text-dim);padding:0;cursor:pointer;line-height:1"
                    onclick={() => {
                      const scope = `${mediaTab}:${activeSourceId}`;
                      const nextMap = removeSearchHistoryEntry(sourceSearchHistoryMap, scope, qItem);
                      persistSearchHistoryMap(nextMap);
                      sourceSearchHistory = nextMap[scope] || [];
                    }}
                  >×</button>
                </span>
              {/each}
              <button
                type="button"
                class="btn btn-ghost btn-sm"
                style="font-size:0.74rem;padding:2px 6px"
                onclick={() => {
                  const scope = `${mediaTab}:${activeSourceId}`;
                  const nextMap = clearSearchHistoryScope(sourceSearchHistoryMap, scope);
                  persistSearchHistoryMap(nextMap);
                  sourceSearchHistory = [];
                }}
              >Limpar</button>
            </div>
          {/if}
          <div style="display:flex;gap:8px;flex-wrap:wrap;justify-content:center;align-items:center;margin-bottom:12px">
            <button type="button" class="chip" class:active={sourceMode === 'popular'} onclick={() => { browseQuery = ''; void runSourceSearch('popular'); }}>
              Popular
            </button>
            <button
              type="button"
              class="chip"
              class:active={sourceMode === 'latest'}
              disabled={!sourceSupportsLatest}
              title={!sourceSupportsLatest ? 'Esta fonte não suporta lista de recentes' : 'Obras recentes'}
              style={!sourceSupportsLatest ? 'opacity:0.45;cursor:not-allowed' : ''}
              onclick={() => { if (sourceSupportsLatest) { browseQuery = ''; void runSourceSearch('latest'); } }}
            >
              Recentes
            </button>
            <button
              type="button"
              class="chip"
              class:active={showSourceFilters || activeFilterCount > 0}
              disabled={totalInteractiveFilters === 0}
              title={totalInteractiveFilters === 0 ? 'Nenhum filtro disponível nesta fonte' : 'Filtrar resultados'}
              style={totalInteractiveFilters === 0 ? 'opacity:0.45;cursor:not-allowed' : ''}
              onclick={() => { if (totalInteractiveFilters > 0) showSourceFilters = !showSourceFilters; }}
            >
              <Icon name="filterList" size={14} /> Filtrar{#if activeFilterCount > 0} ({activeFilterCount}){:else if totalInteractiveFilters > 0} ({totalInteractiveFilters}){/if}
            </button>
            <button
              type="button"
              class="chip"
              class:active={showSavedSearchesModal}
              onclick={() => { ssNewQuery = browseQuery; ssNewName = browseQuery; showSavedSearchesModal = true; }}
            >
              <Icon name="label" size={14} /> Pesquisas salvas{#if savedCount > 0} ({savedCount}){/if}
            </button>
            {#if hiddenInLibCount > 0}
              <span class="count-pill" title="Ocultas por já estarem na biblioteca">{hiddenInLibCount} na biblioteca</span>
            {/if}
          </div>
          <SourceFilterPanel
            open={showSourceFilters && sourceFilters.length > 0}
            filters={sourceFilters}
            defaultFilters={defaultSourceFilters}
            sourceKey={`${mediaTab}:${activeExtPkg}:${activeSourceId}`}
            onApply={(next) => {
              sourceFilters = next;
              showSourceFilters = false;
              void runSourceSearch(hasActiveFilterChanges(next, defaultSourceFilters) || browseQuery.trim() ? 'search' : 'popular');
            }}
            onCancel={() => { showSourceFilters = false; }}
            onSaveFilter={(draft) => {
              sourceFilters = draft;
              ssNewQuery = browseQuery;
              ssNewName = browseQuery;
              showSourceFilters = false;
              showSavedSearchesModal = true;
            }}
          />
          {#if searchLoading}
            <StatusState
              mode="loading"
              title={`Pesquisando em ${activeSourceName}...`}
              cancelLabel="Cancelar pesquisa"
              onCancel={() => {
                ++searchGen;
                searchLoading = false;
                busy = false;
                void invoke('cancel_bridge_request', { method: null, tag: 'browse' }).catch(() => {});
              }}
            />
          {:else if searchError}
            <StatusState
              mode="error"
              error={searchError}
              onRetry={() => void runSourceSearch(sourceMode, { forceRefresh: true })}
              onOpenWebView={() => {
                openDirectSourceWebView(activeExtPkg, activeSourceId, activeSourceName, undefined, 'catalog');
              }}
              onOpenSettings={() => {
                const s = installedSourcesList.find((x) => x.sourceId === activeSourceId);
                settingsModalTarget = { pkgName: activeExtPkg, sourceId: activeSourceId, name: activeSourceName, baseUrl: s?.baseUrl || '' };
              }}
            />
          {:else if displayedResults.length === 0}
            <StatusState
              mode="empty"
              icon="search"
              title={hiddenInLibCount > 0 ? 'Todas as obras já estão na biblioteca' : 'Nenhum resultado encontrado'}
              message={hiddenInLibCount > 0 ? 'Desative "Ocultar obras já na biblioteca" nas configurações para exibi-las.' : 'Tente outro termo de pesquisa ou verifique a sessão na WebView.'}
              onRetry={() => void runSourceSearch(sourceMode, { forceRefresh: true })}
            />
          {:else}
            {#if sourceDisplayMode === 'list'}
              <div class="chapter-list" data-testid="source-catalog-list">
                {#each displayedResults as m (m.url)}
                  <button type="button" class="chapter-row history-clickable" onclick={() => openWorkDetails(m)}>
                    <div style="width:44px;height:62px;border-radius:8px;overflow:hidden;flex-shrink:0;background:var(--surface-high);display:flex;align-items:center;justify-content:center">
                      {#if coverDisplaySrc(m.thumbnailUrl, !catalogPreferFullCovers)}
                        <img src={coverDisplaySrc(m.thumbnailUrl, !catalogPreferFullCovers)} alt={m.title} loading="lazy" style="width:100%;height:100%;object-fit:cover" onerror={() => handleCoverError(m.thumbnailUrl, activeExtPkg, activeSourceId, !catalogPreferFullCovers)} />
                      {:else}
                        {String(m.title || '?').slice(0, 1).toUpperCase()}
                      {/if}
                    </div>
                    <div style="flex:1;min-width:0;text-align:start">
                      <strong style="display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">{m.title}</strong>
                      {#if m.author}<div style="font-size:0.8rem;color:var(--text-dim)">{m.author}</div>{/if}
                    </div>
                    <Icon name="forward" size={16} />
                  </button>
                {/each}
              </div>
            {:else if sourceDisplayMode === 'comfortable_grid'}
              <VirtualGrid
                items={displayedResults}
                minItemWidth={168}
                itemHeight={292}
                gap={14}
                {scrollEl}
                overscanRows={2}
                className="media-grid"
                getKey={(m) => m.url}
              >
                {#snippet children(m)}
                  <button type="button" class="media-card" style="display:flex;flex-direction:column;gap:6px;text-align:start" onclick={() => openWorkDetails(m)}>
                    <div class="cover-wrap" style="width:100%;aspect-ratio:2/3">
                      {#if coverDisplaySrc(m.thumbnailUrl, !catalogPreferFullCovers)}
                        <img src={coverDisplaySrc(m.thumbnailUrl, !catalogPreferFullCovers)} alt={m.title} loading="lazy" decoding="async" onerror={() => handleCoverError(m.thumbnailUrl, activeExtPkg, activeSourceId, !catalogPreferFullCovers)} />
                      {:else}
                        <div class="cover-fallback">{String(m.title || '?').slice(0, 1).toUpperCase()}</div>
                      {/if}
                    </div>
                    <span class="cover-title-below" style="font-size:0.84rem;font-weight:600;line-height:1.25;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden">{m.title}</span>
                  </button>
                {/snippet}
              </VirtualGrid>
            {:else if sourceDisplayMode === 'cover_only_grid'}
              <VirtualGrid
                items={displayedResults}
                minItemWidth={168}
                itemHeight={254}
                gap={14}
                {scrollEl}
                overscanRows={2}
                className="media-grid"
                getKey={(m) => m.url}
              >
                {#snippet children(m)}
                  <button type="button" class="media-card" aria-label={m.title} title={m.title} onclick={() => openWorkDetails(m)}>
                    <div class="cover-wrap">
                      {#if coverDisplaySrc(m.thumbnailUrl, !catalogPreferFullCovers)}
                        <img src={coverDisplaySrc(m.thumbnailUrl, !catalogPreferFullCovers)} alt={m.title} loading="lazy" decoding="async" onerror={() => handleCoverError(m.thumbnailUrl, activeExtPkg, activeSourceId, !catalogPreferFullCovers)} />
                      {:else}
                        <div class="cover-fallback">{String(m.title || '?').slice(0, 1).toUpperCase()}</div>
                      {/if}
                    </div>
                  </button>
                {/snippet}
              </VirtualGrid>
            {:else}
              <VirtualGrid
                items={displayedResults}
                minItemWidth={168}
                itemHeight={254}
                gap={14}
                {scrollEl}
                overscanRows={2}
                className="media-grid"
                getKey={(m) => m.url}
              >
                {#snippet children(m)}
                  <MediaCard
                    title={m.title}
                    coverSrc={coverDisplaySrc(m.thumbnailUrl, !catalogPreferFullCovers)}
                    onClick={() => openWorkDetails(m)}
                    onCoverError={() => handleCoverError(m.thumbnailUrl, activeExtPkg, activeSourceId, !catalogPreferFullCovers)}
                  />
                {/snippet}
              </VirtualGrid>
            {/if}
            <div bind:this={searchSentinelEl} style="height:2px;width:100%" aria-hidden="true"></div>
            {#if loadingMoreSearch}
              <div style="text-align:center;margin:16px 0;color:var(--text-dim);font-size:0.86rem">
                Carregando mais resultados...
              </div>
            {:else if loadMoreError}
              <div style="text-align:center;margin:16px 0;display:flex;flex-direction:column;gap:8px;align-items:center">
                <span style="font-size:0.84rem;color:#fca5a5">{loadMoreError}</span>
                <button type="button" class="btn btn-tonal btn-sm" onclick={() => void loadNextSourcePage()}>Tentar novamente</button>
              </div>
            {:else if !searchHasNextPage && displayedResults.length > 0}
              <div style="text-align:center;margin:16px 0;color:var(--text-dim);font-size:0.8rem">
                Fim dos resultados ({displayedResults.length} itens carregados)
              </div>
            {/if}
          {/if}

        {:else if browseTab === 'sources' && mediaTab === 'streaming'}
          <StreamingView
            bind:this={streamingViewRef}
            {externalRepos}
            {t}
            initialAddonId={initialStreamingAddonId}
            onInitialAddonConsumed={() => { initialStreamingAddonId = ''; }}
            onOpenWork={({ prov, item }) => {
              pushNavHistory();
              workOriginTab = 'browse';
              const metaType = String(item?.type || 'series');
              const metaId = String(item?.url || item?.id || '');
              const canonUrl = canonicalStreamingUrl(prov.format, prov.id, metaType, metaId);
              void openStreamingLibraryWork({
                stableId: `streaming:${prov.id}:${canonUrl}`,
                contentType: 'streaming',
                sourceId: prov.id,
                sourceIdStr: prov.id,
                url: canonUrl,
                title: item?.name || item?.title || metaId,
                author: prov.name,
                coverUrl: item?.poster || item?.posterUrl || '',
                thumbnailUrl: item?.poster || item?.posterUrl || '',
                originalCoverUrl: item?.poster || item?.posterUrl || '',
                type: metaType,
                category: 'Default',
                favorite: false,
                chaptersRead: 0,
                chaptersTotal: 0,
                updatedAt: new Date().toISOString(),
              });
            }}
            detailStyle={workDetailStyle}
            displayMode={sourceDisplayMode}
            onDisplayModeChange={(m) => {
              sourceDisplayMode = m as LibraryDisplayMode;
              saveSetting('browse.sourceDisplayMode', m);
              window.dispatchEvent(new CustomEvent('nox-browse-pref-changed', { detail: { key: 'browse.sourceDisplayMode', value: m } }));
            }}
            filterLangs={srcFilterLangsByMedia.streaming || ['*']}
            hiddenIds={srcHiddenByMedia.streaming || []}
            sortMode={srcSortByMedia.streaming || 'name_asc'}
            filterFormats={srcStreamingFormats}
            pinnedIds={pinnedSourcesByMedia.streaming || []}
            telegramConnected={Boolean(telegramInfo?.authorized)}
            onTogglePin={(id) => togglePinSource(id)}
            onOpenGlobalSearch={() => { srcGlobalSearchQuery = srcSearch; showGlobalSearchModal = true; }}
            onOpenAddonsStore={() => (browseTab = 'addons')}
            onOpenLocal={() => openMoreSection('local')}
            onOpenTelegram={() => { openMoreSection('settings'); settingsCategory = 'telegram'; }}
            onOpenFilter={() => (showInstalledSourcesFilterModal = true)}
            onResetFilter={() => resetSrcFilterForMedia('streaming')}
            onPlayStream={async (url, title, opts, subs, reqHdrs, meta) => {
              activeTorrentInfoHash = meta?.infoHash || '';
              playerEpisodes = [];
              playerIsStreaming = true;
              playerCoverUrl = String((meta as any)?.coverUrl || (meta as any)?.poster || '');
              playerWorkUrl = String((meta as any)?.workUrl || '');
              playerEpisodeUrl = String((meta as any)?.episodeUrl || '');
              playerEpisodeName = String((meta as any)?.episodeName || '');
              playerSourcePkg = String((meta as any)?.sourcePkg || 'streaming');
              playerSourceId = String((meta as any)?.sourceId || 'streaming');
              let startSec = 0;
              if (playerWorkUrl && playerEpisodeUrl) {
                try {
                  const saved = await invoke<any>('get_chapter_progress', {
                    contentType: 'streaming',
                    sourcePkg: playerSourcePkg,
                    mangaUrl: playerWorkUrl,
                    chapterUrl: playerEpisodeUrl,
                  });
                  if (saved && Number(saved.positionSec) > 5 && !saved.completed) {
                    startSec = Number(saved.positionSec);
                  }
                } catch {}
              }
              playerStartSec = startSec;
              playerOpenUrl = url;
              playerOpenTitle = title;
              playerVideoOptions = opts || [];
              playerSubtitlePaths = subs || [];
              playerHeaders = reqHdrs || {};
              playerModalOpen = true;
            }}
            onAddToLibrary={async (item) => {
              try {
                await invoke('upsert_library_item', { item });
                await refreshLibrary(true);
                notify(`"${item.title}" adicionada em ${item.contentType === 'anime' ? 'Animes' : 'Streaming'}.`);
              } catch (e) {
                notify(typeof e === 'string' ? e : 'Erro ao salvar na biblioteca.', 'err');
              }
            }}
            onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
          />

        {:else if browseTab === 'sources'}
          <div class="nox-browse-search-wrap">
            <div class="search-box nox-browse-search-box">
              <Icon name="search" size={18} />
              <input type="text" placeholder={t.searchSources} bind:value={srcSearch} />
              {#if srcSearch}
                <button type="button" class="icon-btn" style="width:28px;height:28px" aria-label="Limpar pesquisa de fontes" onclick={() => (srcSearch = '')}>
                  <Icon name="close" size={15} />
                </button>
              {/if}
            </div>
          </div>

          {#if totalHiddenSourcesCount > 0 && installedSourcesList.length > 0}
            {@const filterHidden = hiddenSourcesByLangCount + hiddenSourcesManualCount}
            <div class="surface-card" data-testid="sources-hidden-lang-notice" style="display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 14px;margin-bottom:12px;flex-wrap:wrap">
              <div style="display:flex;align-items:center;gap:8px;font-size:0.86rem;color:var(--text-dim)">
                <Icon name="filter" size={16} />
                <span>
                  {#if filterHidden > 0 && hiddenSourcesByRatingCount > 0}
                    Há fontes instaladas ocultas ({hiddenSourcesByLangCount > 0 ? `${hiddenSourcesByLangCount} por idioma` : ''}{hiddenSourcesByLangCount > 0 && hiddenSourcesManualCount > 0 ? ', ' : ''}{hiddenSourcesManualCount > 0 ? formatCount(hiddenSourcesManualCount, 'desativada', 'desativadas', locale) : ''}, outras pelas preferências de conteúdo).
                  {:else if filterHidden === 1}
                    Existe 1 fonte instalada oculta pelos filtros ({hiddenSourcesByLangCount === 1 ? 'idioma' : 'desativada'}).
                  {:else if filterHidden > 1}
                    Existem {filterHidden} fontes instaladas ocultas pelos filtros ({hiddenSourcesByLangCount > 0 ? `${hiddenSourcesByLangCount} por idioma` : ''}{hiddenSourcesByLangCount > 0 && hiddenSourcesManualCount > 0 ? ', ' : ''}{hiddenSourcesManualCount > 0 ? formatCount(hiddenSourcesManualCount, 'desativada', 'desativadas', locale) : ''}).
                  {:else}
                    Há fontes instaladas ocultas pelas preferências de conteúdo.
                  {/if}
                </span>
              </div>
              <div style="display:flex;gap:8px;flex-wrap:wrap">
                {#if filterHidden > 0}
                  <button type="button" class="btn btn-tonal" style="min-height:32px;padding:4px 12px;font-size:0.82rem" onclick={() => (showInstalledSourcesFilterModal = true)}>
                    Revisar filtros
                  </button>
                {/if}
                {#if hiddenSourcesByRatingCount > 0}
                  <button type="button" class="btn btn-tonal" style="min-height:32px;padding:4px 12px;font-size:0.82rem" onclick={() => { openMoreSection('settings'); settingsCategory = 'browse'; }}>
                    Preferências de conteúdo
                  </button>
                {/if}
              </div>
            </div>
          {/if}

          {#if installedSourcesAllForMedia.length === 0 && !srcSearch.trim()}
            {#each sourcesDisplaySections as sec (sec.key)}
              <div class="section-heading" data-testid={`sources-section-${sec.key}`}>
                <span>{sec.label} ({sec.items.length})</span>
              </div>
              <div class="ext-grid">
                {#each sec.items as src (`${sec.key}:${src.pkgName}:${src.sourceId}`)}
                  <div class="surface-card" style="display:flex;align-items:center;gap:10px;padding:12px 14px" data-testid={src.isBuiltin ? `source-card-${src.builtinKind}` : undefined}>
                    <button
                      style="display:flex;align-items:center;gap:12px;flex:1;min-width:0;border:none;background:transparent;padding:0;text-align:start;color:inherit;cursor:pointer"
                      onclick={() => (src.builtinKind === 'local' ? openMoreSection('local') : src.builtinKind === 'telegram' ? (openMoreSection('settings'), (settingsCategory = 'telegram')) : void openSource(src.pkgName, src.sourceId, src.name, 'popular'))}
                    >
                      {#if src.builtinKind === 'local' || src.builtinKind === 'telegram'}
                        <BuiltinSourceIcon kind={src.builtinKind} size={48} />
                      {:else}
                        <div class="ext-icon-box" style="width:48px;height:48px;border-radius:13px;overflow:hidden;flex-shrink:0;background:linear-gradient(145deg, rgba(var(--primary-rgb, 147, 51, 234),0.35), rgba(46,16,101,0.7));display:flex;align-items:center;justify-content:center">
                          <Icon name={mediaTab === 'anime' ? 'anime' : mediaTab === 'novel' ? 'novel' : 'manga'} size={24} />
                        </div>
                      {/if}
                      <div style="flex:1;min-width:0">
                        <div style="font-weight:650;font-size:1rem;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">{src.name}</div>
                        <div style="font-size:0.82rem;color:var(--text-dim)">{src.lang === 'other' ? (t.otherLang || 'Outras') : langDisplayName(src.lang)}</div>
                      </div>
                    </button>
                    <button
                      type="button"
                      class="icon-btn"
                      title={(pinnedSourcesByMedia[mediaTab] || []).includes(src.sourceId) ? 'Desafixar fonte' : 'Fixar fonte'}
                      style={(pinnedSourcesByMedia[mediaTab] || []).includes(src.sourceId) ? 'color:var(--accent)' : ''}
                      onclick={() => togglePinSource(src.sourceId)}
                    >
                      <Icon name="bookmark" size={18} />
                    </button>
                    <button
                      type="button"
                      class="icon-btn"
                      title={src.builtinKind === 'local' ? t.localFolder : 'Telegram Cloud'}
                      onclick={() => (src.builtinKind === 'local' ? openMoreSection('local') : (openMoreSection('settings'), (settingsCategory = 'telegram')))}
                    >
                      <Icon name="settings" size={18} />
                    </button>
                  </div>
                {/each}
              </div>
            {/each}
            <div class="empty-state" style="min-height:240px;margin-bottom:108px">
              <div class="empty-icon-ring"><Icon name="globe" size={34} /></div>
              <h3>{t.noOnlineExtTitle}</h3>
              <p dir="auto">{'Acesse Fonte local ou Telegram na lista de fontes, ou instale extensões na aba Extensões.'}</p>
              <button class="btn btn-primary" onclick={() => (browseTab = 'extensions')}>
                <Icon name="ext" size={16} /> <span>{t.extensions}</span>
              </button>
            </div>
          {:else if installedSourcesList.length === 0 && !srcSearch.trim() && installedSourcesAllForMedia.length > 0}
            {@const filterHiddenEmpty = hiddenSourcesByLangCount + hiddenSourcesManualCount}
            <div class="empty-state" style="min-height:240px" data-testid="sources-filtered-empty">
              <div class="empty-icon-ring"><Icon name="filter" size={32} /></div>
              <h3>Nenhuma fonte corresponde aos filtros ativos</h3>
              <p>
                {#if filterHiddenEmpty > 0 && hiddenSourcesByRatingCount > 0}
                  Há fontes instaladas ocultas pelos filtros ({filterHiddenEmpty}) e pelas preferências de conteúdo.
                {:else if filterHiddenEmpty > 0}
                  {filterHiddenEmpty === 1 ? '1 fonte instalada está oculta pelos filtros de idioma ou desativada.' : `${filterHiddenEmpty} fontes instaladas estão ocultas pelos filtros de idioma ou desativadas.`}
                {:else}
                  Há fontes instaladas ocultas pelas preferências de conteúdo.
                {/if}
              </p>
              <div style="display:flex;gap:8px;flex-wrap:wrap;justify-content:center">
                {#if filterHiddenEmpty > 0}
                  <button class="btn btn-primary" onclick={() => (showInstalledSourcesFilterModal = true)}>Revisar filtros</button>
                  <button class="btn btn-tonal" onclick={() => resetSrcFilterForMedia(mediaTab)}>Restaurar padrões</button>
                {/if}
                {#if hiddenSourcesByRatingCount > 0}
                  <button class={filterHiddenEmpty > 0 ? 'btn btn-tonal' : 'btn btn-primary'} onclick={() => { openMoreSection('settings'); settingsCategory = 'browse'; }}>
                    Preferências de conteúdo
                  </button>
                {/if}
              </div>
            </div>
          {:else}
            {#each sourcesDisplaySections as sec (sec.key)}
              <div class="section-heading" data-testid={`sources-section-${sec.key}`}>
                <span>{sec.label} ({sec.items.length})</span>
              </div>
              <div class="ext-grid">
                {#each sec.items as src (`${sec.key}:${src.pkgName}:${src.sourceId}`)}
                  <!-- svelte-ignore a11y_no_static_element_interactions -->
                  <div
                    class="surface-card"
                    style="display:flex;align-items:center;gap:10px;padding:12px 14px"
                    data-testid={src.isBuiltin ? `source-card-${src.builtinKind}` : undefined}
                    oncontextmenu={(e) => {
                      if (src.isBuiltin) return;
                      e.preventDefault();
                      sourceContextMenu = {
                        pkgName: src.pkgName,
                        sourceId: src.sourceId,
                        name: src.name,
                        baseUrl: src.baseUrl,
                        supportsLatest: src.supportsLatest,
                      };
                    }}
                  >
                    <button
                      style="display:flex;align-items:center;gap:12px;flex:1;min-width:0;border:none;background:transparent;padding:0;text-align:start;color:inherit;cursor:pointer"
                      onclick={() => (src.builtinKind === 'local' ? openMoreSection('local') : src.builtinKind === 'telegram' ? (openMoreSection('settings'), (settingsCategory = 'telegram')) : void openSource(src.pkgName, src.sourceId, src.name, 'popular'))}
                    >
                      {#if src.builtinKind === 'local' || src.builtinKind === 'telegram'}
                        <BuiltinSourceIcon kind={src.builtinKind} size={48} />
                      {:else}
                        <div class="ext-icon-box" style="width:48px;height:48px;border-radius:13px;overflow:hidden;flex-shrink:0;background:linear-gradient(145deg, rgba(var(--primary-rgb, 147, 51, 234),0.35), rgba(46,16,101,0.7));display:flex;align-items:center;justify-content:center">
                          {#if sourceIconCache[src.pkgName]}
                            <img src={sourceIconCache[src.pkgName]} alt={src.name} style="width:100%;height:100%;object-fit:cover" />
                          {:else}
                            <Icon name={mediaTab === 'anime' ? 'anime' : mediaTab === 'novel' ? 'novel' : 'manga'} size={24} />
                          {/if}
                        </div>
                      {/if}
                      <div style="flex:1;min-width:0">
                        <div style="font-weight:650;font-size:1rem;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">{src.name}</div>
                        <div style="font-size:0.82rem;color:var(--text-dim)">{src.lang === 'other' ? (t.otherLang || 'Outras') : langDisplayName(src.lang)}</div>
                      </div>
                    </button>
                    {#if !src.isBuiltin && src.supportsLatest}
                      <button
                        type="button"
                        class="btn btn-tonal btn-sm"
                        style="padding:4px 10px;font-size:0.78rem"
                        title="Abrir recentes"
                        onclick={() => void openSource(src.pkgName, src.sourceId, src.name, 'latest')}
                      >
                        Recentes
                      </button>
                    {/if}
                    <button
                      type="button"
                      class="icon-btn"
                      title={(pinnedSourcesByMedia[mediaTab] || []).includes(src.sourceId) ? 'Desafixar fonte' : 'Fixar fonte'}
                      style={(pinnedSourcesByMedia[mediaTab] || []).includes(src.sourceId) ? 'color:var(--accent)' : ''}
                      onclick={() => togglePinSource(src.sourceId)}
                    >
                      <Icon name="bookmark" size={18} />
                    </button>
                    <button
                      type="button"
                      class="icon-btn"
                      title={src.builtinKind === 'local' ? t.localFolder : src.builtinKind === 'telegram' ? 'Telegram Cloud' : 'Configurações da fonte e WebView'}
                      onclick={() => (src.builtinKind === 'local' ? openMoreSection('local') : src.builtinKind === 'telegram' ? (openMoreSection('settings'), (settingsCategory = 'telegram')) : (settingsModalTarget = { pkgName: src.pkgName, sourceId: src.sourceId, name: src.name, baseUrl: src.baseUrl }))}
                    >
                      <Icon name="settings" size={18} />
                    </button>
                    {#if !src.isBuiltin}
                      <button
                        type="button"
                        class="icon-btn"
                        aria-label={`Mais ações de ${src.name}`}
                        onclick={() => (sourceContextMenu = { pkgName: src.pkgName, sourceId: src.sourceId, name: src.name, baseUrl: src.baseUrl, supportsLatest: src.supportsLatest })}
                      >
                        <Icon name="more" size={18} />
                      </button>
                    {/if}
                  </div>
                {/each}
              </div>
            {/each}
          {/if}

        {:else if browseTab === 'extensions'}
          <div class="nox-browse-search-wrap">
            <div class="search-box nox-browse-search-box">
              <Icon name="search" size={18} />
              <input type="text" placeholder={t.searchExtensions} bind:value={extSearch} />
              {#if extSearch}
                <button class="icon-btn" style="width:28px;height:28px" onclick={() => (extSearch = '')}>
                  <Icon name="close" size={15} />
                </button>
              {/if}
            </div>
          </div>
          <!-- AD04-03: Unified continuous extensions list (NO Disponíveis/Instaladas/Atualizações tabs!) -->
          <div style="display:flex;justify-content:center;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:10px" data-testid="extensions-centered-controls">
            <button class="btn btn-tonal btn-sm" data-testid="ext-lang-badge-btn" onclick={() => (showLangFilterModal = true)} title={t.selectedLanguages} aria-label={t.selectedLanguages}>
              <Icon name="globe" size={15} />
              <span>{enabledExtLangs.includes('*') ? t.allLanguagesBadge : formatSelectedLangsBadge(enabledExtLangs)}</span>
            </button>
            <button
              type="button"
              class="btn btn-sm {extGroupByRepo ? 'btn-primary' : 'btn-tonal'}"
              data-testid="ext-group-repo-toggle"
              aria-pressed={extGroupByRepo}
              onclick={() => {
                extGroupByRepo = !extGroupByRepo;
                extGroupByRepoByMedia = { ...extGroupByRepoByMedia, [mediaTab]: extGroupByRepo };
                extVisibleLimit = 48;
                void saveSetting(`ext.groupByRepo.${mediaTab}`, extGroupByRepo);
              }}
            >
              <Icon name="layers" size={14} /> <span>{t.groupByRepo}</span>
            </button>
            {#if availableExtensionsGrouped.length > 1}
              {@const allCollapsed = availableExtensionsGrouped.every((g) => isExtGroupCollapsed(g.lang))}
              <button
                type="button"
                class="btn btn-ghost btn-sm"
                data-testid="ext-group-expand-collapse-all"
                onclick={() => setAllExtGroupsCollapsed(!allCollapsed)}
              >
                <Icon name={allCollapsed ? 'arrowDown' : 'arrowUp'} size={14} />
                <span>{allCollapsed ? 'Expandir todos' : 'Recolher todos'}</span>
              </button>
            {/if}
            <button
              type="button"
              class="btn btn-tonal btn-sm"
              data-testid="ext-manage-repos-btn"
              onclick={() => (showRepoModal = true)}
            >
              <Icon name="folder" size={14} /> <span>{t.reposShort}</span>
            </button>
          </div>
          {#if availableReposForMedia.length > 1}
            <div style="display:flex;justify-content:center;gap:6px;flex-wrap:wrap;margin-bottom:10px" data-testid="ext-repo-filter-bar">
              <button
                type="button"
                class="chip"
                class:active={!extRepoFilter}
                onclick={() => { extRepoFilter = ''; extVisibleLimit = 48; }}
              >
                {t.allLabel} ({allExtensionsForMedia.length})
              </button>
              {#each availableReposForMedia as r (r.repoUrl)}
                <button
                  type="button"
                  class="chip"
                  class:active={extRepoFilter === r.repoUrl}
                  onclick={() => { extRepoFilter = extRepoFilter === r.repoUrl ? '' : r.repoUrl; extVisibleLimit = 48; }}
                >
                  {r.repoName} ({r.count})
                </button>
              {/each}
            </div>
          {/if}
          {#if batchUninstallProgress}
            <div class="surface-card" data-testid="batch-uninstall-progress" style="padding:10px 14px;display:flex;align-items:center;gap:12px;margin-bottom:10px">
              <div style="flex:1;min-width:0">
                <div style="font-size:0.84rem;font-weight:600">Desinstalando ({batchUninstallProgress.done}/{batchUninstallProgress.total}): {batchUninstallProgress.current}</div>
                <progress value={batchUninstallProgress.done} max={Math.max(1, batchUninstallProgress.total)} style="width:100%;height:4px;accent-color:var(--accent)"></progress>
              </div>
              <button type="button" class="btn btn-ghost btn-sm" data-testid="batch-uninstall-abort" onclick={() => (batchUninstallCancelRequested = true)}>Cancelar</button>
            </div>
          {/if}
          {#if extSelectMode}
            {@const selPkgs = Object.entries(extSelectedPkgs).filter(([, v]) => v).map(([k]) => k)}
            {@const selUpd = updatesExtensionsFiltered.filter((e) => selPkgs.includes(e.pkgName)).length}
            {@const selAvail = availableExtensionsGrouped.flatMap((g) => g.items).filter((e) => selPkgs.includes(e.pkgName)).length}
            {@const selInst = installedCategoryUninstallTargets.filter((e) => selPkgs.includes(e.pkgName)).length}
            <div class="surface-card" data-testid="ext-multiselect-bar" style="display:flex;align-items:center;gap:8px;padding:10px 14px;flex-wrap:wrap">
              <strong style="font-size:0.86rem;flex:1">{selPkgs.length} selecionada(s)</strong>
              <button type="button" class="btn btn-ghost btn-sm" onclick={selectAllFilteredExts}>Selecionar todas</button>
              {#if selAvail > 0}
                <button type="button" class="btn btn-primary btn-sm" disabled={busy || batchRunning} onclick={() => void installSelectedExts()}>
                  Instalar selecionadas ({selAvail})
                </button>
              {/if}
              {#if selUpd > 0}
                <button type="button" class="btn btn-accent btn-sm" disabled={busy} onclick={() => void updateSelectedExts()}>
                  Atualizar selecionadas ({selUpd})
                </button>
              {/if}
              {#if selInst > 0}
                <button type="button" class="btn btn-danger btn-sm" disabled={batchUninstallRunning} onclick={() => { batchUninstallMode = 'selected'; showBatchUninstallModal = true; }}>
                  Desinstalar selecionadas ({selInst})
                </button>
              {/if}
              <button type="button" class="btn btn-ghost btn-sm" onclick={clearExtSelection}>Limpar</button>
            </div>
          {/if}

          <!-- External audiovisual addons now live in the independent Explorar -> Addons e Plugins store (Adendo 12). -->

          {#if allExtensionsForMedia.length === 0 && installedForMedia.length === 0}
            <div class="empty-state">
              <div class="empty-icon-ring"><Icon name="ext" size={34} /></div>
              <h3>{t.noReposTitle}</h3>
              <p>{t.noReposDesc}</p>
              <button type="button" class="btn btn-primary" onclick={() => (showRepoModal = true)}>
                <Icon name="plus" size={16} /> <span>{t.manageRepos || 'Gerenciar repositórios'}</span>
              </button>
            </div>
          {:else}
            {@const updatePkgsSet = new Set(updatesExtensionsFiltered.map((u) => u.pkgName))}
            {@const installedUpToDate = installedExtensionsFiltered.filter((e) => !updatePkgsSet.has(e.pkgName))}
            <!-- AD04-03 Section 1: Atualizações disponíveis (hidden completely when count === 0) -->
            {#if updatesExtensionsFiltered.length > 0}
              <div class="section-heading" style="display:flex;justify-content:space-between;align-items:center;gap:10px" data-testid="ext-section-updates">
                <span>Atualizações disponíveis ({updatesExtensionsFiltered.length})</span>
                <button class="btn btn-accent btn-sm" disabled={busy} onclick={updateAllExtensionsSafe}>
                  Atualizar todas ({updatesExtensionsFiltered.length})
                </button>
              </div>
              <div class="ext-grid">
                {#each updatesExtensionsFiltered as ext (ext.repoUrl + ext.pkgName)}
                  <div style="display:flex;align-items:center;gap:8px">
                    {#if extSelectMode}
                      <input type="checkbox" aria-label={`Selecionar ${ext.name}`} checked={!!extSelectedPkgs[ext.pkgName]} onchange={() => toggleExtSelect(ext.pkgName)} />
                    {/if}
                    <div style="flex:1;min-width:0">
                      <ExtensionCard
                        {ext}
                        {t}
                        isInstalled={true}
                        installedIcon={sourceIconCache[ext.pkgName] || ''}
                        hasUpdate={true}
                        itemState={extErrorByPkg[ext.pkgName] ? 'error' : (extBusyByPkg[ext.pkgName] || 'idle')}
                        itemError={extErrorByPkg[ext.pkgName] || ''}
                        showRepoBadge={browseShowRepoBadges}
                        mediaType={mediaTab}
                        busy={false}
                        installLabel={t.install}
                        updateLabel={t.update}
                        removeLabel={t.uninstall}
                        onInstall={updateSingleExtensionSafe}
                        onRemove={() => (extPendingRemove = ext)}
                        onCancel={cancelExtensionOp}
                        onRetry={updateSingleExtensionSafe}
                        onSettings={(e) => {
                          const s = e.sources?.[0];
                          settingsModalTarget = {
                            pkgName: e.pkgName,
                            sourceId: s?.id || '',
                            name: e.name,
                            baseUrl: s?.baseUrl || '',
                          };
                        }}
                      />
                    </div>
                  </div>
                {/each}
              </div>
            {/if}

            <!-- AD04-03 Section 2: Instaladas (excludes items already shown in Atualizações) -->
            {#if installedUpToDate.length > 0}
              <div class="section-heading" data-testid="ext-section-installed"><span>{t.installed} ({installedUpToDate.length})</span></div>
              <div class="ext-grid">
                {#each installedUpToDate as ext (ext.repoUrl + ext.pkgName)}
                  <div style="display:flex;align-items:center;gap:8px">
                    {#if extSelectMode}
                      <input type="checkbox" aria-label={`Selecionar ${ext.name}`} checked={!!extSelectedPkgs[ext.pkgName]} onchange={() => toggleExtSelect(ext.pkgName)} />
                    {/if}
                    <div style="flex:1;min-width:0">
                      <ExtensionCard
                        {ext}
                        {t}
                        isInstalled={true}
                        installedIcon={sourceIconCache[ext.pkgName] || ''}
                        originBadge={installedOriginBadge(installedByPkg.get(ext.pkgName))}
                        itemState={extErrorByPkg[ext.pkgName] ? 'error' : (extBusyByPkg[ext.pkgName] || 'idle')}
                        itemError={extErrorByPkg[ext.pkgName] || ''}
                        showRepoBadge={browseShowRepoBadges}
                        mediaType={mediaTab}
                        busy={false}
                        installLabel={t.install}
                        updateLabel={t.update}
                        removeLabel={t.uninstall}
                        onInstall={installSingleExtension}
                        onRemove={() => (extPendingRemove = ext)}
                        onCancel={cancelExtensionOp}
                        onRetry={installSingleExtension}
                        onSettings={(e) => {
                          const s = e.sources?.[0];
                          settingsModalTarget = {
                            pkgName: e.pkgName,
                            sourceId: s?.id || '',
                            name: e.name,
                            baseUrl: s?.baseUrl || '',
                          };
                        }}
                      />
                    </div>
                  </div>
                {/each}
              </div>
            {/if}

            <!-- AD04-03 Section 3: Disponíveis para instalação (grouped by language or repo; windowed without artificial cap) -->
            {#if availableExtensionsGrouped.length === 0 && installedUpToDate.length === 0 && updatesExtensionsFiltered.length === 0}
              <div class="empty-state">
                <div class="empty-icon-ring"><Icon name="filter" size={30} /></div>
                <h3>{t.emptyExtensionsMatch}</h3>
                <button class="btn btn-tonal" onclick={() => (showLangFilterModal = true)}>
                  <Icon name="globe" size={16} /> <span>{t.selectedLanguages}</span>
                </button>
              </div>
            {:else if windowedAvailableGroups.length > 0}
              {#each windowedAvailableGroups as group (group.lang)}
                <button
                  type="button"
                  class="section-heading"
                  data-testid="ext-section-available"
                  aria-expanded={!group.collapsed}
                  style="width:100%;display:flex;align-items:center;justify-content:space-between;background:transparent;border:none;cursor:pointer;text-align:start;padding:6px 4px;color:inherit"
                  onclick={() => toggleExtGroupCollapsed(group.lang)}
                >
                  <span data-testid="ext-group-toggle" style="display:inline-flex;align-items:center;gap:6px">
                    <Icon name={group.collapsed ? 'forward' : 'arrowDown'} size={15} />
                    <span>{group.label} ({group.total})</span>
                  </span>
                </button>
                {#if !group.collapsed}
                <div class="ext-grid">
                  {#each group.items as ext (ext.repoUrl + ext.pkgName)}
                    <div style="display:flex;align-items:center;gap:8px">
                      {#if extSelectMode}
                        <input type="checkbox" aria-label={`Selecionar ${ext.name}`} checked={!!extSelectedPkgs[ext.pkgName]} onchange={() => toggleExtSelect(ext.pkgName)} />
                      {/if}
                      <div style="flex:1;min-width:0">
                        <ExtensionCard
                          {ext}
                          {t}
                          isInstalled={false}
                          itemState={extErrorByPkg[ext.pkgName] ? 'error' : (extBusyByPkg[ext.pkgName] || 'idle')}
                          itemError={extErrorByPkg[ext.pkgName] || ''}
                          showRepoBadge={browseShowRepoBadges}
                          mediaType={mediaTab}
                          busy={false}
                          installLabel={t.install}
                          updateLabel={t.update}
                          removeLabel={t.uninstall}
                          onInstall={installSingleExtension}
                          onRemove={() => (extPendingRemove = ext)}
                          onCancel={cancelExtensionOp}
                          onRetry={installSingleExtension}
                        />
                      </div>
                    </div>
                  {/each}
                </div>
                {/if}
              {/each}
              <div bind:this={extListSentinelEl} style="height:2px;width:100%" aria-hidden="true"></div>
              {#if renderedAvailableCount < visibleUncollapsedTotal}
                <div style="display:flex;justify-content:center;gap:10px;margin:16px 0;flex-wrap:wrap">
                  <button
                    type="button"
                    class="btn btn-tonal btn-sm"
                    data-testid="ext-load-more-btn"
                    onclick={() => { extVisibleLimit += 48; }}
                  >
                    Mostrar mais ({visibleUncollapsedTotal - renderedAvailableCount} restantes)
                  </button>
                  <button
                    type="button"
                    class="btn btn-ghost btn-sm"
                    onclick={() => { extVisibleLimit = visibleUncollapsedTotal + 100; }}
                  >
                    Mostrar todas ({visibleUncollapsedTotal})
                  </button>
                </div>
              {/if}
              {#if hiddenNsfwCount > 0}
                <div style="text-align:center;margin-top:20px;font-size:0.86rem;color:var(--text-dim)">
                  {selectPluralCategory(hiddenNsfwCount, locale) === 'one' ? `${hiddenNsfwCount} extensão +18 oculta pelo filtro de conteúdo adulto.` : `${hiddenNsfwCount} extensões +18 ocultas pelo filtro de conteúdo adulto.`}
                </div>
              {/if}
              {#if hiddenNsfwOtherLangsCount > 0}
                <div style="text-align:center;margin-top:14px;font-size:0.86rem;color:var(--accent)">
                  {selectPluralCategory(hiddenNsfwOtherLangsCount, locale) === 'one' ? `${hiddenNsfwOtherLangsCount} extensão +18 disponível em outros idiomas —` : `${hiddenNsfwOtherLangsCount} extensões +18 disponíveis em outros idiomas —`}
                  <button class="btn btn-ghost btn-sm" onclick={() => (showLangFilterModal = true)}>ajustar idiomas</button>
                </div>
              {/if}
            {/if}
          {/if}

        {:else if browseTab === 'migrate'}
          <MigrationView
            {t}
            {mediaTab}
            works={libraryItems}
            availableSources={mediaTab === 'streaming'
              ? externalRepos.filter((r) => r.enabled).map((r) => ({ id: String(r.id), name: r.name, pkgName: r.id }))
              : installed.filter((ex) => (ex.mediaType || 'manga') === mediaTab && ex.sources[0]).map((ex) => ({ id: String(ex.sources[0].id), name: ex.sources[0].name || ex.name, pkgName: ex.pkgName, lang: ex.sources[0].lang }))}
            {coverDisplaySrc}
            {resolveSourceName}
            onSearchSources={async (q, selectedSrcIds, originWork) => {
              migrateSourceWork = originWork;
              migrateQuery = q;
              await runMigrateSearch();
              return (migrateResults || [])
                .filter((r) => selectedSrcIds.length === 0 || selectedSrcIds.includes(String(r.sourceId)))
                .map((r) => ({
                  sourceId: String(r.sourceId),
                  sourceName: r.sourceName,
                  pkgName: r.extPkg,
                  item: r.item,
                })) as MigrateTargetOption[];
            }}
            onExecuteMigration={async (originWork, target, opts) => {
              const mt = originWork.contentType || 'manga';
              const newItem: LibraryItem = {
                stableId: `${mt}:${target.sourceId}:${target.item.url}`,
                contentType: mt,
                sourceId: String(target.sourceId),
                sourceIdStr: String(target.sourceId),
                url: target.item.url,
                title: target.item.title || originWork.title,
                author: originWork.author || null,
                coverUrl: target.item.thumbnailUrl || target.item.coverUrl || originWork.coverUrl || null,
                category: opts.keepCategories ? (originWork.category || 'Default') : 'Default',
                favorite: true,
                chaptersRead: opts.keepChapters ? originWork.chaptersRead : 0,
                chaptersTotal: opts.keepChapters ? originWork.chaptersTotal : 0,
                updatedAt: new Date().toISOString(),
              };
              await invoke('migrate_library_work', {
                oldStableId: originWork.stableId,
                oldSourcePkg: resolveExtPkgForItem(originWork),
                oldUrl: originWork.url,
                newItem,
                newSourcePkg: target.pkgName,
                migrateProgress: opts.keepChapters,
                migrateHistory: opts.keepChapters,
                migrateCategory: opts.keepCategories,
                migrateTrackers: opts.keepNotes,
                keepOldCopy: opts.copyOnly,
              });
              libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null });
              historyItems = await invoke<HistoryEntry[]>('list_reading_history', { contentType: null }).catch(() => historyItems);
            }}
            onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
          />

        {:else if browseTab === 'addons' && mediaTab === 'streaming'}
          <AddonsStoreView
            bind:this={addonsStoreRef}
            {externalRepos}
            onStateChange={(st) => { streamingStoreState = st; }}
            onRefreshRepos={async () => {
              externalRepos = await invoke<ExternalRepo[]>('list_external_repos').catch(() => externalRepos);
            }}
            onExploreAddon={(repo) => {
              initialStreamingAddonId = repo.id;
              if (!hideStreaming) {
                mediaTab = 'streaming';
              }
              browseTab = 'sources';
            }}
            onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
          />

        {:else if browseTab === 'feed'}
          {#if mediaTab === 'streaming'}
            <StreamingFeedView
              {externalRepos}
              {feedTimeoutSeconds}
              onOpenSource={(repoId) => {
                initialStreamingAddonId = repoId;
                setBrowseTabForCurrent('sources');
              }}
              onOpenWork={(repo, it) => {
                pushNavHistory();
                workOriginTab = 'browse';
                const metaType = String(it?.type || 'series');
                const metaId = String(it?.id || '');
                const canonUrl = canonicalStreamingUrl(repo.format, repo.id, metaType, metaId);
                void openStreamingLibraryWork({
                  stableId: `streaming:${repo.id}:${canonUrl}`,
                  contentType: 'streaming',
                  sourceId: repo.id,
                  sourceIdStr: repo.id,
                  url: canonUrl,
                  title: it?.name || metaId,
                  author: repo.name,
                  coverUrl: it?.poster || '',
                  thumbnailUrl: it?.poster || '',
                  originalCoverUrl: it?.poster || '',
                  type: metaType,
                  category: 'Default',
                  favorite: false,
                  chaptersRead: 0,
                  chaptersTotal: 0,
                  updatedAt: new Date().toISOString(),
                });
              }}
              onOpenAddonsStore={() => setBrowseTabForCurrent('addons')}
            />
          {:else}
            <FeedView
              activeMedia={mediaTab}
              installedExtensions={installedForMedia}
              libraryUrls={libraryUrlsSet}
              {feedTimeoutSeconds}
              onFeedTimeoutChange={(v) => { feedTimeoutSeconds = v; saveSetting('feed.timeoutSeconds', v); }}
              onOpenWork={(item) => {
                pushNavHistory();
                workOriginTab = 'browse';
                mediaTab = item.mediaType;
                activeExtPkg = item.pkgName;
                activeSourceId = exactSourceId(item);
                activeSourceName = resolveSourceName(item.sourceId, item.mediaType);
              openWorkDetails({
                url: item.url,
                title: item.title,
                thumbnailUrl: item.thumbnailUrl || '',
                coverUrl: item.thumbnailUrl || '',
              }, false, true);
            }}
            onOpenBrowseSources={() => (browseTab = 'sources')}
          />
          {/if}
        {/if}

      <!-- === MORE (Exact Android 3-group parity + responsive 2-column desktop layout) === -->
      {:else if activeTab === 'more'}
        <div class="more-wrap">
          {#if moreSection === 'root'}
            {#if layout !== 'Mihon'}
              <div class="more-header" class:compact={layout === 'Tadami'}>
                <div class="more-header-brand">
                  <img src="/nox-logo.png" alt="Project Nox" class="more-logo" />
                  <div style="font-size:1.25rem;font-weight:800;letter-spacing:-0.01em">Project Nox</div>
                  <span class="more-ver-pill">v{appInfo.version}-Preview</span>
                </div>
                <button
                  type="button"
                  class="chip"
                  style="cursor:pointer;gap:6px;display:inline-flex;align-items:center"
                  onclick={() => (showShowcaseModal = true)}
                >
                  <Icon name="user" size={14} />
                  <span>{t.setCatProfile || 'Profile'} · {(t.moreProfileLevel || 'Level {n}').replace('{n}', String(profileLevel))}</span>
                </button>
              </div>
            {/if}

            <div class="more-grid" data-testid="more-vertical-list">
              <!-- Group 1: Quick Modes (exact Android MoreScreen.kt order) -->
              <div class="more-group-title">{t.moreQuickModes || 'Quick modes'}</div>
              <div class="more-group-card">
                <div class="pref-row">
                  <span class="pref-icon"><Icon name="download" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.moreOfflineOnly || 'Downloaded only'}</span>
                    <span class="pref-sub">{t.moreOfflineOnlySub || 'Filters all entries in your library'}</span>
                  </span>
                  <button
                    type="button"
                    role="switch"
                    aria-checked={downloadedOnly}
                    aria-label={t.moreOfflineOnly || 'Downloaded only'}
                    class="nox-switch"
                    class:on={downloadedOnly}
                    onclick={() => { downloadedOnly = !downloadedOnly; saveSetting('ui.downloadedOnly', downloadedOnly); }}
                  ></button>
                </div>
                <div class="pref-row">
                  <span class="pref-icon"><Icon name="incognito" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.moreIncognito || 'Incognito mode'}</span>
                    <span class="pref-sub">{t.moreIncognitoSub || 'Pauses reading history and external presence'}</span>
                  </span>
                  <button
                    type="button"
                    role="switch"
                    aria-checked={incognitoMode}
                    aria-label={t.moreIncognito || 'Incognito mode'}
                    class="nox-switch"
                    class:on={incognitoMode}
                    onclick={() => {
                      incognitoMode = !incognitoMode;
                      saveSetting('ui.incognitoMode', incognitoMode);
                      syncDiscordPresence('nav');
                    }}
                  ></button>
                </div>
              </div>

              <!-- Group 2: Management (EXACT Android MoreScreen.kt order: Hist? -> Downloads -> Traduções -> Categorias -> Estatísticas -> Dados -> Nox Sync) -->
              <div class="more-group-title">{t.moreManagement || 'Management'}</div>
              <div class="more-group-card">
                {#if moveHistoryToMore}
                  <button type="button" class="pref-row" onclick={() => { pushNavHistory(); activeTab = 'history'; }}>
                    <span class="pref-icon"><Icon name="history" size={22} /></span>
                    <span class="pref-copy"><span class="pref-title">{t.history}</span></span>
                    <Icon name="forward" size={18} />
                  </button>
                {/if}
                <button type="button" class="pref-row" data-testid="more-item-downloads" onclick={() => openMoreSection('downloads')}>
                  <span class="pref-icon"><Icon name="download" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.downloads}</span>
                    <span class="pref-sub" dir="auto">{downloadStore.all.length > 0 ? (selectPluralCategory(downloadStore.all.length, locale) === 'one' ? (t.moreQueueOne || t.moreQueueCount || '{n} item in queue') : (t.moreQueueCount || '{n} items in queue')).replace('{n}', String(downloadStore.all.length)) : (t.moreQueueEmpty || 'No downloads in queue')}</span>
                  </span>
                  <Icon name="forward" size={18} />
                </button>
                <button type="button" class="pref-row" data-testid="more-item-translation" onclick={() => openMoreSection('translation')}>
                  <span class="pref-icon"><Icon name="translate" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.r25TranslationQueue || 'Translation queue'}</span>
                    <span class="pref-sub" dir="auto">{globalTrActiveCount > 0 ? `${globalTrActiveCount}` : (t.translation || 'OCR')}</span>
                  </span>
                  <Icon name="forward" size={18} />
                </button>
                <button type="button" class="pref-row" data-testid="more-item-categories" onclick={() => openMoreSection('categories')}>
                  <span class="pref-icon"><Icon name="label" size={22} /></span>
                  <span class="pref-copy"><span class="pref-title">{t.categories}</span></span>
                  <Icon name="forward" size={18} />
                </button>
                <button type="button" class="pref-row" data-testid="more-item-stats" onclick={() => openMoreSection('stats')}>
                  <span class="pref-icon"><Icon name="stats" size={22} /></span>
                  <span class="pref-copy"><span class="pref-title">{t.stats}</span></span>
                  <Icon name="forward" size={18} />
                </button>
                <button type="button" class="pref-row" onclick={() => { openMoreSection('settings'); settingsCategory = 'data'; }}>
                  <span class="pref-icon"><Icon name="storage" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.moreDataStorage || 'Data and storage'}</span>
                    <span class="pref-sub">{t.moreDataStorageSub || 'Local folder, backup, and restore'}</span>
                  </span>
                  <Icon name="forward" size={18} />
                </button>
                <button type="button" class="pref-row highlight" onclick={() => openMoreSection('sync')}>
                  <span class="pref-icon"><Icon name="sync" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.syncTitle}</span>
                    <span class="pref-sub">{syncInfo?.trustedPeers?.length ? `${syncInfo.trustedPeers.length}` : (t.moreSyncSub || 'Local network sync (Nox Sync)')}</span>
                  </span>
                  <Icon name="forward" size={18} />
                </button>
              </div>

              <!-- Group 3: Settings & Info (exact Android MoreScreen.kt order) -->
              <div class="more-group-title">{t.moreSettingsInfo || 'Settings & info'}</div>
              <div class="more-group-card">
                <button type="button" class="pref-row" data-testid="more-item-settings" onclick={() => openMoreSection('settings')}>
                  <span class="pref-icon"><Icon name="settings" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.settings}</span>
                    <span class="pref-sub">{t.moreSettingsSub || 'Appearance, navigation, reader, player, and integrations'}</span>
                  </span>
                  <Icon name="forward" size={18} />
                </button>
                <button type="button" class="pref-row highlight" data-testid="more-item-support" onclick={() => openMoreSection('support')}>
                  <span class="pref-icon"><Icon name="support" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.support}</span>
                    <span class="pref-sub">{t.supportSubtitle}</span>
                  </span>
                  <Icon name="forward" size={18} />
                </button>
                <button type="button" class="pref-row" data-testid="more-item-about" onclick={() => openMoreSection('about')}>
                  <span class="pref-icon"><Icon name="info" size={22} /></span>
                  <span class="pref-copy">
                    <span class="pref-title">{t.about}</span>
                    <span class="pref-sub">Project Nox v{appInfo.version}-Preview</span>
                  </span>
                  <Icon name="forward" size={18} />
                </button>
              </div>
            </div>

          {:else if moreSection === 'sync'}
            <SyncPanel
              {syncInfo}
              onRefresh={async () => {
                syncInfo = await invoke<SyncOverview>('nox_sync_overview');
              }}
              onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
            />

          {:else if moreSection === 'downloads'}
            <DownloadsQueueView {t} onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')} />

          {:else if moreSection === 'categories'}
            <CategoriesView
              {t}
              categories={libCategories}
              {libraryItems}
              onUpdateCategories={(next) => {
                libCategories = next;
                libCategoriesCustomized = true;
                saveSetting('library.categoriesCustomized', true);
                saveSetting('library.categories', next);
              }}
              onRefreshLibrary={async () => {
                libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null }).catch(() => libraryItems);
              }}
              onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
            />

          {:else if moreSection === 'stats'}
            <StatsView
              {t}
              {locale}
              {hideMangas}
              {hideAnimes}
              {hideNovels}
              {hideStreaming}
              {statsData}
              {advancedStats}
              libraryCounts={{
                manga: libraryItems.filter((x) => x.contentType === 'manga').length,
                anime: libraryItems.filter((x) => x.contentType === 'anime').length,
                novel: libraryItems.filter((x) => x.contentType === 'novel').length,
                streaming: libraryItems.filter((x) => x.contentType === 'streaming').length,
              }}
              extensionsCount={installed.length}
              reposCount={savedRepos.length}
              mangaSecPerPage={readingTelemetry.mangaSecPerPage}
            />

          {:else if moreSection === 'local'}
            <StoragePanel
              status={storageStatus}
              indexed={indexedDownloads}
              onRefresh={() => refreshStorage(false)}
              onOpenOffline={openOfflineItem}
              onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
            />
            <div class="surface-card" style="padding:18px;margin-top:14px">
              <div style="display:flex;justify-content:space-between;align-items:center;gap:10px;margin-bottom:10px">
                <h3 style="margin:0">Arquivos na pasta local ({localItems.length})</h3>
                <button class="btn btn-tonal btn-sm" onclick={async () => {
                  localItems = await invoke<LocalItem[]>('scan_local_folder', { customPath: null });
                  notify(`${localItems.length} arquivos locais encontrados.`);
                }}>
                  <Icon name="refresh" size={14} /> <span>Atualizar</span>
                </button>
              </div>
              {#if localItems.length === 0}
                <div style="font-size:0.86rem;color:var(--text-dim)">Coloque ou arraste arquivos CBZ, EPUB, MOBI, AZW, AZW3, MP4 ou MKV em local/, localanime/, localnovel/ ou localstreaming/.</div>
              {:else}
                <div class="chapter-list">
                  {#each localItems as item}
                    <div class="chapter-row">
                      <div>
                        <strong>{item.title}</strong>
                        <div style="font-size:12px;color:var(--text-dim)">{item.kind} • {item.format.toUpperCase()}</div>
                      </div>
                      {#if ['mp4', 'mkv', 'webm', 'avi', 'mov', 'm4v', 'ts'].includes((item.format || '').toLowerCase())}
                        <button class="btn btn-accent btn-sm" onclick={() => {
                          playerModalOpen = true;
                          playerResolving = false;
                          playerEpisodeName = '';
                          playerEpisodeUrl = '';
                          playerHeaders = {};
                          playerSubtitlePaths = Array.isArray((item as any).subtitlePaths) ? (item as any).subtitlePaths : [];
                          playerVideoOptions = [];
                          playerOpenUrl = item.path;
                          playerOpenTitle = item.title;
                        }}>
                          <Icon name="play" size={14} /> <span>Reproduzir</span>
                        </button>
                      {:else if item.format === 'txt' || item.format === 'epub' || item.format === 'mobi' || item.format === 'azw' || item.format === 'azw3' || item.format === 'prc' || item.format === 'html' || item.format === 'htm'}
                        <div style="display:flex;gap:6px;align-items:center">
                          <button class="btn btn-tonal btn-sm" onclick={async () => {
                            try {
                              const res: any = await invoke('import_local_book', { sourcePath: item.path, addToLibrary: true });
                              libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null }).catch(() => libraryItems);
                              notify(`Adicionado à biblioteca: ${res?.title || item.title}`);
                            } catch (e) {
                              notify(typeof e === 'string' ? e : 'Não foi possível adicionar à biblioteca.', 'err');
                            }
                          }}>
                            <Icon name="plus" size={14} /> <span>Biblioteca</span>
                          </button>
                          <button class="btn btn-accent btn-sm" onclick={() => openOfflineItem({
                            mediaType: 'novel',
                            sourceName: 'Local',
                            workTitle: item.title,
                            chapterName: item.title,
                            path: item.path,
                            format: item.format.toUpperCase(),
                            sizeBytes: item.sizeBytes,
                            modifiedAt: '',
                          })}>
                            <Icon name="novel" size={14} /> <span>Ler</span>
                          </button>
                        </div>
                      {:else if item.format === 'cbz' || item.format === 'cbr' || item.format === 'zip'}
                        <button class="btn btn-accent btn-sm" onclick={() => openOfflineItem({
                          mediaType: 'manga',
                          sourceName: 'Local',
                          workTitle: item.title,
                          chapterName: item.title,
                          path: item.path,
                          format: item.format.toUpperCase(),
                          sizeBytes: item.sizeBytes,
                          modifiedAt: '',
                        })}>
                          <Icon name="manga" size={14} /> <span>Ler</span>
                        </button>
                      {/if}
                    </div>
                  {/each}
                </div>
              {/if}
            </div>

          {:else if moreSection === 'telegram'}
            <SettingsTelegram
              {telegramInfo}
              onRefreshTelegram={() => { invoke<any>('telegram_status').then((v) => (telegramInfo = v)).catch(() => {}); }}
              onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
            />

          {:else if moreSection === 'translation'}
            <TranslationQueueView {t} onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')} />

          {:else if moreSection === 'backup'}
            <div class="surface-card" style="display:flex;flex-direction:column;gap:12px;padding:18px">
              <h3 style="margin:0">{t.backup}</h3>
              <p style="margin:0;color:var(--text-muted);font-size:14px">Exporte biblioteca, histórico, progresso e configurações (sem tokens) ou valide backups .tachibk do Project Nox Android.</p>
              <div style="display:flex;gap:8px;flex-wrap:wrap">
                <button type="button" class="btn btn-primary btn-sm" disabled={backupBusy} onclick={async () => {
                  backupBusy = true;
                  try {
                    lastBackupInfo = await invoke<any>('export_full_backup', { destPath: null });
                    backupPathInput = lastBackupInfo.path || '';
                    notify(`Backup salvo (${formatCount(lastBackupInfo.libraryCount, 'obra', 'obras', locale)}, ${formatCount(lastBackupInfo.historyCount, 'registro de histórico', 'registros de histórico', locale)}).`);
                  } catch (e) { notify(typeof e === 'string' ? e : 'Erro no backup.', 'err'); }
                  finally { backupBusy = false; }
                }}>{backupBusy ? 'Exportando...' : 'Exportar backup agora'}</button>
              </div>
              <div style="display:flex;gap:8px;flex-wrap:wrap">
                <input class="nox-input" style="flex:1;min-width:220px" placeholder="Caminho .noxbackup.json ou .tachibk" bind:value={backupPathInput} />
                <button type="button" class="btn btn-ghost btn-sm" disabled={backupBusy || !backupPathInput.trim()} onclick={async () => {
                  backupBusy = true;
                  try {
                    backupPreview = await invoke<any>('preview_backup_import', { path: backupPathInput.trim() });
                    notify('Pré-visualização do backup carregada.');
                  } catch (e) { notify(typeof e === 'string' ? e : 'Falha pré-visualizando backup.', 'err'); }
                  finally { backupBusy = false; }
                }}>Pré-visualizar</button>
                <button type="button" class="btn btn-tonal btn-sm" disabled={backupBusy || !backupPathInput.trim()} onclick={async () => {
                  backupBusy = true;
                  try {
                    const res = await invoke<any>('import_full_backup', { path: backupPathInput.trim() });
                    lastBackupInfo = res;
                    backupPreview = null;
                    notify(res?.kind === 'tachibk_validated' ? res.message : `Backup restaurado (${formatCount(res.restoredLibrary, 'obra', 'obras', locale)}).`);
                  } catch (e) { notify(typeof e === 'string' ? e : 'Falha restaurando backup.', 'err'); }
                  finally { backupBusy = false; }
                }}>Importar / Validar</button>
              </div>
              {#if backupPreview}
                <div class="surface-card" style="padding:10px;font-size:12px;color:var(--text-muted);display:flex;flex-direction:column;gap:4px">
                  <strong>Pré-visualização (sem alterar o banco)</strong>
                  <span>Obras: {formatCount(backupPreview.library?.new ?? 0, 'nova', 'novas', locale)} / {formatCount(backupPreview.library?.updated ?? 0, 'atualizada', 'atualizadas', locale)} · Histórico: {formatCount(backupPreview.history?.new ?? 0, 'novo', 'novos', locale)} · Progresso: {formatCount(backupPreview.chapterProgress?.new ?? 0, 'novo', 'novos', locale)} · Repos: {formatCount(backupPreview.repos?.new ?? 0, 'novo', 'novos', locale)} · Ext. fila: {backupPreview.installedExtensions?.queuedForReinstall ?? 0}</span>
                  <span>Segredos ignorados: {backupPreview.skippedSecrets ?? 0} · Caminhos estrangeiros ignorados: {backupPreview.skippedForeignPaths ?? 0} · URLs inválidas: {backupPreview.skippedInvalidUrls ?? 0}</span>
                </div>
              {/if}
              {#if lastBackupInfo}
                <div style="font-size:12px;color:var(--text-dim);word-break:break-all">{lastBackupInfo.path || lastBackupInfo.backupCopy || ''}</div>
              {/if}
              <details style="margin-top:6px;border-top:1px solid var(--border);padding-top:10px">
                <summary style="cursor:pointer;font-size:13px;font-weight:600;color:var(--text-muted)">
                  Pacote criptografado de credenciais (opcional — excluído por padrão)
                </summary>
                <div style="display:flex;flex-direction:column;gap:8px;margin-top:10px">
                  <p style="margin:0;font-size:12px;color:var(--text-dim)">
                    Por padrão, nenhuma chave/token sai do dispositivo. Use apenas se quiser transferir segredos protegidos por senha (AES-256-GCM + PBKDF2-HMAC-SHA256 310k).
                  </p>
                  <input class="nox-input" type="password" autocomplete="off" placeholder="Senha forte (mínimo 8 caracteres)" bind:value={credPassphrase} />
                  <input class="nox-input" placeholder="Chaves separadas por vírgula" bind:value={credKeysInput} />
                  <div style="display:flex;gap:8px;flex-wrap:wrap">
                    <button type="button" class="btn btn-tonal btn-sm" disabled={credBusy || credPassphrase.length < 8} onclick={async () => {
                      credBusy = true;
                      try {
                        const keys = credKeysInput.split(',').map((s) => s.trim()).filter(Boolean);
                        credBundleJson = await invoke<string>('export_encrypted_cred_bundle', { secretKeys: keys, passphrase: credPassphrase });
                        notify('Pacote criptografado gerado.');
                      } catch (e) { notify(typeof e === 'string' ? e : 'Erro exportando credenciais.', 'err'); }
                      finally { credBusy = false; }
                    }}>Exportar pacote</button>
                    <button type="button" class="btn btn-primary btn-sm" disabled={credBusy || credPassphrase.length < 8 || !credBundleJson.trim()} onclick={async () => {
                      credBusy = true;
                      try {
                        const count = await invoke<number>('import_encrypted_cred_bundle', { bundleJson: credBundleJson.trim(), passphrase: credPassphrase });
                        credPassphrase = '';
                        credBundleJson = '';
                        notify(selectPluralCategory(count, locale) === 'one' ? `${count} credencial importada para o cofre local.` : `${count} credenciais importadas para o cofre local.`);
                      } catch (e) { notify(typeof e === 'string' ? e : 'Falha importando credenciais.', 'err'); }
                      finally { credBusy = false; }
                    }}>Importar pacote</button>
                  </div>
                  <textarea class="nox-textarea" rows="3" placeholder="Cole aqui o JSON criptografado para importar (ou copie o gerado)" bind:value={credBundleJson}></textarea>
                </div>
              </details>
            </div>

          {:else if moreSection === 'settings'}
            <SettingsView
              {t}
              category={settingsCategory}
              searchQuery={settingsSearchQuery}
              onSearchQueryChange={(q) => (settingsSearchQuery = q)}
              onCategoryChange={(c) => { if (c !== settingsCategory) { settingsCategory = c; } }}
              onRegisterBackHandler={(fn) => { settingsBackHandler = fn; }}
              onSettingsReset={() => {
                theme = 'obsidian';
                appTheme = 'NOX_OBSIDIAN';
                pureAmoled = true;
                accentPrimaryHex = '';
                accentSecondaryHex = '';
                layout = 'Nox';
                navPosition = 'bottom_floating';
                navAutoHide = false;
                uiScaleMode = 'auto';
                locale = 'pt-BR';
                moveHistoryToMore = false;
                hideFeedTab = false;
                showSavedSearches = true;
                feedTimeoutSeconds = 45;
                hideMangas = false;
                hideAnimes = false;
                hideNovels = false;
                hideStreaming = false;
                downloadedOnly = false;
                incognitoMode = false;
                skipDuplicates = false;
                showNsfw = false;
                autoCheckExtUpdates = true;
                datePrefs = { dateFormat: '', timeFormat: 'FOLLOW_LANGUAGE', relativeTime: true };
                applyFullThemeToDocument(appTheme, theme, pureAmoled, accentPrimaryHex || undefined, accentSecondaryHex || undefined, bgStyle);
                ensureVisibleMediaTab();
              }}
              {theme}
              onThemeChange={(v) => {
                theme = v;
                saveSetting('ui.theme', v);
                applyFullThemeToDocument(appTheme, theme, pureAmoled, accentPrimaryHex || undefined, accentSecondaryHex || undefined, bgStyle);
              }}
              {navPosition}
              onNavPositionChange={(v) => { navPosition = v; navHidden = false; saveSetting('ui.navPosition', v); }}
              {navAutoHide}
              onNavAutoHideChange={(v) => { navAutoHide = v; if (!v) navHidden = false; saveSetting('ui.navAutoHide', v); }}
              {uiScaleMode}
              {effectiveUiScale}
              onUiScaleChange={(v) => { uiScaleMode = v; saveSetting('ui.scaleMode', v); }}
              {layout}
              onLayoutChange={(v) => { layout = v; saveSetting('ui.layout', v); }}
              {locale}
              onLocaleChange={(v) => { locale = v; saveSetting('ui.locale', v); }}
              {moveHistoryToMore}
              onMoveHistoryChange={(v) => { moveHistoryToMore = v; saveSetting('ui.moveHistoryToMore', v); }}
              {hideFeedTab}
              onHideFeedChange={(v) => { hideFeedTab = v; if (v && browseTab === 'feed') browseTab = 'sources'; saveSetting('ui.hideFeedTab', v); }}
              {showSavedSearches}
              onShowSavedSearchesChange={(v) => { showSavedSearches = v; saveSetting('feed.showSavedSearches', v); }}
              {feedTimeoutSeconds}
              onFeedTimeoutChange={(v) => { feedTimeoutSeconds = v; saveSetting('feed.timeoutSeconds', v); }}
              {hideMangas}
              onHideMangasChange={(v) => {
                if (v && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1) return;
                hideMangas = v;
                ensureVisibleMediaTab();
                saveSetting('ui.hideMangas', v);
              }}
              {hideAnimes}
              onHideAnimesChange={(v) => {
                if (v && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1) return;
                hideAnimes = v;
                ensureVisibleMediaTab();
                saveSetting('ui.hideAnimes', v);
              }}
              {hideNovels}
              onHideNovelsChange={(v) => {
                if (v && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1) return;
                hideNovels = v;
                ensureVisibleMediaTab();
                saveSetting('ui.hideNovels', v);
              }}
              {hideStreaming}
              onHideStreamingChange={(v) => {
                if (v && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1) return;
                hideStreaming = v;
                ensureVisibleMediaTab();
                saveSetting('ui.hideStreaming', v);
              }}
              {skipDuplicates}
              onSkipDuplicatesChange={(v) => { skipDuplicates = v; saveSetting('lib.skipDuplicates', v); }}
              {showNsfw}
              onShowNsfwChange={(v) => { showNsfw = v; saveSetting('ext.showNsfw', v); window.dispatchEvent(new CustomEvent('nox-ext-prefs-changed', { detail: { key: 'ext.showNsfw', value: v } })); }}
              {autoCheckExtUpdates}
              onAutoCheckExtUpdatesChange={(v) => { autoCheckExtUpdates = v; saveSetting('ext.autoCheckUpdates', v); }}
              onCheckExtUpdatesNow={() => checkExtUpdatesNow(true)}
              {discordShieldNsfw}
              onDiscordShieldChange={(v) => (discordShieldNsfw = v)}
              {playerOpenUrl}
              {playerOpenTitle}
              {storageStatus}
              {indexedDownloads}
              onRefreshStorage={() => refreshStorage(false)}
              onOpenOffline={openOfflineItem}
              {telegramInfo}
              onRefreshTelegram={() => { invoke<any>('telegram_status').then((v) => (telegramInfo = v)).catch(() => {}); }}
              {aiProviders}
              onLoadAiProviders={() => { invoke<any[]>('list_ai_providers').then((v) => (aiProviders = v)).catch(() => {}); }}
              {bridgeInfo}
              {keiyoushiInfo}
              {appInfo}
              onOpenSync={() => openMoreSection('sync')}
              onOpenSupport={openSupportLivePix}
              onOpenProfile={() => { showShowcaseModal = true; }}
              onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
            />

          {:else if moreSection === 'support'}
            <SupportPanel {t} onOpenLivePix={openSupportLivePix} onBack={() => (moreSection = 'root')} />

          {:else if moreSection === 'about'}
            <AboutPanel
              {t}
              {appInfo}
              supportLabel={t.support}
              onOpenSupport={() => openMoreSection('support')}
              onCheckUpdates={runOfficialUpdateCheck}
              onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
            />
          {/if}
        </div>
      {/if}
      </div>
    </div>
  </main>

  {#if appLocked}
    <div class="modal-backdrop" role="dialog" aria-modal="true" style="z-index:9999;backdrop-filter:blur(var(--glass-blur, 0px))">
      <div class="modal-card" style="max-width:360px;text-align:center;display:flex;flex-direction:column;gap:12px">
        <h3 style="margin:0">Project Nox bloqueado</h3>
        <p style="margin:0;color:var(--text-dim);font-size:0.9rem">Bloqueio automático por inatividade ({securityLockMins} min).</p>
        <button type="button" class="btn btn-primary" onclick={() => { lastActivityAt = Date.now(); appLocked = false; }}>Desbloquear</button>
      </div>
    </div>
  {/if}

  <!-- True Full-Window Immersive Video Player (hides dock & saves history ONLY after real playback!) -->
  {#if playerModalOpen || playerOpenUrl}
    <VideoPlayer
      immersive={true}
      minimized={playerMinimized}
      onToggleMinimize={() => (playerMinimized = !playerMinimized)}
      resolving={playerResolving}
      sourceUrl={playerOpenUrl}
      title={playerOpenTitle}
      episodeName={playerEpisodeName}
      initialPositionSec={playerStartSec}
      headers={playerHeaders}
      subtitlePaths={playerSubtitlePaths}
      videoOptions={playerVideoOptions}
      episodes={playerEpisodes}
      currentEpisodeUrl={playerEpisodeUrl}
      onSelectEpisode={(ep) => openChapter(ep, 0, 0)}
      onPreResolveNext={preResolveNextAnimeEpisode}
      onCancelLoad={() => {
        cancelActiveChapterOpen('anime_videos');
        retriedAnimeForceRefreshKey = '';
        playerModalOpen = false;
        playerResolving = false;
        playerOpenUrl = '';
        playerOpenTitle = '';
        playerEpisodeName = '';
        playerEpisodeUrl = '';
        playerCoverUrl = '';
        syncDiscordPresence('nav');
      }}
      onPlaybackStarted={(durSec) => {
        syncDiscordPresence(
          playerIsStreaming ? 'streaming' : 'anime',
          playerOpenTitle,
          playerEpisodeName || (playerIsStreaming ? 'Streaming' : ''),
          false,
          { coverUrl: playerCoverUrl, isPaused: false, posSec: playerStartSec, durSec, sourceName: activeSourceName || '', forceImmediate: true },
        );
        if (!incognitoMode && playerWorkUrl && playerOpenTitle && playerEpisodeUrl) {
          const playbackContentType = playerIsStreaming ? 'streaming' : 'anime';
          invoke('record_reading_history', {
            item: {
              contentType: playbackContentType,
              mangaTitle: playerOpenTitle,
              mangaUrl: playerWorkUrl,
              chapterName: playerEpisodeName,
              chapterUrl: playerEpisodeUrl,
              sourcePkg: playerSourcePkg,
              sourceId: playerSourceId,
              coverUrl: playerCoverUrl || null,
              pageIndex: 0,
              positionSec: playerStartSec,
              durationSec: durSec,
              readAt: new Date().toISOString(),
            },
          }).catch(() => {});
          autoPushTrackers(
            playerSourceId,
            playerWorkUrl || playerOpenTitle,
            playerIsStreaming ? 'streaming' : 'anime',
            playerEpisodeName,
          );
        }
      }}
      onProgress={(posSec, durSec) => {
        if (!incognitoMode && playerWorkUrl && playerEpisodeUrl && durSec > 0) {
          invoke('upsert_chapter_progress', {
            progress: {
              contentType: playerIsStreaming ? 'streaming' : 'anime',
              sourcePkg: playerSourcePkg,
              mangaUrl: playerWorkUrl,
              chapterUrl: playerEpisodeUrl,
              chapterName: playerEpisodeName,
              pageIndex: 0,
              positionSec: posSec,
              durationSec: durSec,
              completed: posSec / durSec >= 0.85,
              readAt: new Date().toISOString(),
            },
          }).catch(() => {});
        }
      }}
      onPauseChange={(paused, posSec, durSec) => {
        syncDiscordPresence(
          playerIsStreaming ? 'streaming' : 'anime',
          playerOpenTitle,
          playerEpisodeName || (playerIsStreaming ? 'Streaming' : ''),
          false,
          { coverUrl: playerCoverUrl, isPaused: paused, posSec, durSec, sourceName: activeSourceName || '', forceImmediate: true },
        );
      }}
      onSeek={(posSec, durSec, paused) => {
        syncDiscordPresence(
          playerIsStreaming ? 'streaming' : 'anime',
          playerOpenTitle,
          playerEpisodeName || (playerIsStreaming ? 'Streaming' : ''),
          false,
          { coverUrl: playerCoverUrl, isPaused: paused, posSec, durSec, sourceName: activeSourceName || '', forceImmediate: true },
        );
      }}
      onClose={() => {
        cancelActiveChapterOpen('anime_videos');
        if (activeTorrentInfoHash) {
          const ih = activeTorrentInfoHash;
          activeTorrentInfoHash = '';
          invoke('torrent_stop_stream', { infoHash: ih }).catch(() => {});
        }
        retriedAnimeForceRefreshKey = '';
        playerModalOpen = false;
        playerResolving = false;
        playerMinimized = false;
        playerIsStreaming = false;
        playerOpenUrl = '';
        playerOpenTitle = '';
        playerCoverUrl = '';
        syncDiscordPresence('nav');
        playerEpisodeName = '';
        playerEpisodeUrl = '';
      }}
    />
  {/if}

  <!-- AD7-01 Drag-and-drop ebook import overlay -->
  {#if dropOverlayActive}
    <div style="position:fixed;inset:0;z-index:2600;background:var(--scrim);display:flex;align-items:center;justify-content:center;pointer-events:none;border:3px dashed var(--primary);margin:14px;border-radius:18px">
      <div style="text-align:center;color:var(--text);padding:24px">
        <strong style="font-size:1.3rem;display:block;color:var(--accent)">Solte o livro para importar e ler</strong>
        <span style="font-size:0.9rem;opacity:0.85">EPUB, MOBI, AZW, AZW3, HTML ou TXT (sem DRM)</span>
      </div>
    </div>
  {/if}

  <!-- Light Novel Reader Overlay (Rhino 1.8.0 LNReader JS + Native MOBI/AZW/AZW3/EPUB) -->
  {#if novelReaderOpen}
    <NovelReader
      workTitle={selectedWork?.title || activeSourceName}
      chapterTitle={novelChapterTitle}
      text={novelChapterText}
      ebookPath={novelEbookPath}
      toc={novelToc}
      currentChapterIndex={novelChapterIndex}
      totalChapters={novelTotalChapters}
      documentPath={novelDocumentPath}
      documentKind={novelDocumentKind}
      documentFilename={novelDocumentFilename}
      initialScrollRatio={novelScrollRatio}
      initialPageIndex={novelPdfInitialPage}
      hasPrev={novelEbookPath ? novelChapterIndex > 0 : (novelOnlineIdx > 0)}
      hasNext={novelEbookPath ? novelChapterIndex + 1 < novelTotalChapters : (novelOnlineIdx >= 0 && novelOnlineIdx + 1 < novelOnlineChapters.length)}
      loading={novelLoading}
      runtimeLabel={novelRuntimeLabel}
      onBack={() => {
        cancelActiveChapterOpen('novel_chapter_content');
        novelReaderOpen = false;
        novelEbookPath = '';
        novelParentChapterUrl = '';
        novelDocumentPath = '';
        novelDocumentKind = '';
        novelDocumentFilename = '';
        novelPdfInitialPage = 0;
        novelToc = [];
        novelTotalChapters = 0;
        novelChapterIndex = 0;
        syncDiscordPresence('nav');
      }}
      onPrev={() => {
        if (novelEbookPath && novelChapterIndex > 0) {
          void openLocalEbook(novelEbookPath, novelChapterIndex - 1, 0, novelParentChapterUrl ? {
            work: selectedWork,
            sourcePkg: activeExtPkg,
            sourceId: activeSourceId,
            sourceName: activeSourceName || '',
            parentChapterUrl: novelParentChapterUrl,
            documentKind: novelDocumentKind || 'epub',
            documentFilename: novelDocumentFilename || '',
          } : undefined);
        } else if (!novelEbookPath && novelOnlineIdx > 0) {
          void openChapter(novelOnlineChapters[novelOnlineIdx - 1]);
        }
      }}
      onNext={() => {
        if (novelEbookPath && novelChapterIndex + 1 < novelTotalChapters) {
          void openLocalEbook(novelEbookPath, novelChapterIndex + 1, 0, novelParentChapterUrl ? {
            work: selectedWork,
            sourcePkg: activeExtPkg,
            sourceId: activeSourceId,
            sourceName: activeSourceName || '',
            parentChapterUrl: novelParentChapterUrl,
            documentKind: novelDocumentKind || 'epub',
            documentFilename: novelDocumentFilename || '',
          } : undefined);
        } else if (!novelEbookPath && novelOnlineIdx >= 0 && novelOnlineIdx + 1 < novelOnlineChapters.length) {
          void openChapter(novelOnlineChapters[novelOnlineIdx + 1]);
        }
      }}
      onSelectChapter={(idx, ratio = 0) => {
        if (novelEbookPath) {
          void openLocalEbook(novelEbookPath, idx, ratio, novelParentChapterUrl ? {
            work: selectedWork,
            sourcePkg: activeExtPkg,
            sourceId: activeSourceId,
            sourceName: activeSourceName || '',
            parentChapterUrl: novelParentChapterUrl,
            documentKind: novelDocumentKind || 'epub',
            documentFilename: novelDocumentFilename || '',
          } : undefined);
        }
      }}
      onPageChange={(pgIdx, tot) => {
        novelChapterIndex = pgIdx;
        novelTotalChapters = tot;
      }}
      onProgress={(ratio) => {
        const pct = Math.max(0, Math.min(100, Math.round(ratio * 100)));
        syncDiscordPresence(
          'novel',
          selectedWork?.title || activeSourceName,
          `${novelChapterTitle || 'Capítulo'} · ${pct}%`,
          false,
          { coverUrl: pickPublicDiscordCover(selectedWork) || '', sourceName: activeSourceName || '' },
        );
        const saveChapterUrl = novelParentChapterUrl || novelChapterUrl;
        if (!incognitoMode && selectedWork?.url && saveChapterUrl) {
          invoke('upsert_chapter_progress', {
            progress: {
              contentType: 'novel',
              sourcePkg: activeExtPkg,
              mangaUrl: selectedWork.url,
              chapterUrl: saveChapterUrl,
              chapterName: novelChapterTitle,
              pageIndex: (novelEbookPath || novelDocumentKind === 'pdf') ? novelChapterIndex : 0,
              positionSec: ratio,
              durationSec: 1,
              completed: ratio >= 0.92,
              readAt: new Date().toISOString(),
            },
          }).catch(() => {});
        }
      }}
    />
  {/if}

  <!-- Manga & Webtoon Reader Overlay (no max-height compression, full modes, zoom/pan) -->
  {#if activeChapter}
    {#if chapterOpening}
      <div class="modal-backdrop">
        <div class="modal-card">
          <StatusState mode="loading" title="Abrindo capítulo..." message={activeChapter.name} onCancel={() => { cancelActiveChapterOpen('page_list'); activeChapter = null; }} />
        </div>
      </div>
    {:else if chapterError}
      <div class="modal-backdrop">
        <div class="modal-card">
          <StatusState
            mode="error"
            error={chapterError}
            onRetry={() => openChapter(activeChapter)}
            onOpenWebView={() => {
              openDirectSourceWebView(activeExtPkg, activeSourceId, activeSourceName, activeChapter?.url || selectedWork?.url, 'chapter');
            }}
            onCancel={() => { cancelActiveChapterOpen('page_list'); activeChapter = null; chapterError = null; }}
            cancelLabel="Fechar"
          />
        </div>
      </div>
    {:else if readerPages.length > 0}
      <MangaReader
        title={selectedWork?.title || activeSourceName}
        chapterName={activeChapter.name}
        pkgName={activeExtPkg}
        sourceId={activeSourceId}
        pages={readerPages}
        initialIndex={readerPageIdx}
        initialMode={readerMode}
        preloadPages={perfPreloadPages}
        initialFit={readerFit}
        initialWidthPct={readerWidthPct}
        nextChapterName={activeMangaNextChapter?.name || ''}
        onOpenNextChapter={activeMangaNextChapter ? () => void openChapter(activeMangaNextChapter) : undefined}
        onClose={() => { activeChapter = null; readerPages = []; readerImgSrc = ''; syncDiscordPresence('nav'); }}
        onPageChange={(i) => {
          readerPageIdx = i;
          syncDiscordPresence(
            'manga',
            selectedWork?.title || activeSourceName,
            `${activeChapter?.name || 'Capítulo'} · Pág. ${i + 1}/${readerPages.length || 1}`,
            Boolean(installed.find((e) => e.pkgName === activeExtPkg)?.isNsfw),
            { coverUrl: pickPublicDiscordCover(selectedWork) || '', sourceName: activeSourceName || '' },
          );
          if (!incognitoMode && selectedWork?.url && activeChapter?.url) {
            invoke('upsert_chapter_progress', {
              progress: {
                contentType: 'manga',
                sourcePkg: activeExtPkg,
                mangaUrl: selectedWork.url,
                chapterUrl: activeChapter.url,
                chapterName: activeChapter.name || '',
                pageIndex: i,
                positionSec: 0,
                durationSec: 0,
                completed: readerPages.length > 0 && i >= readerPages.length - 1,
                readAt: new Date().toISOString(),
              },
            }).catch(() => {});
          }
        }}
        onModeChange={(m, f, w) => {
          readerMode = m;
          readerFit = f;
          readerWidthPct = w;
          saveSetting('reader.mode', m);
          saveSetting('reader.fit', f);
          saveSetting('reader.widthPct', w);
        }}
        onOpenWebView={() => {
          openDirectSourceWebView(activeExtPkg, activeSourceId, activeSourceName, activeChapter?.url || selectedWork?.url, 'chapter');
        }}
      />
    {/if}
  {/if}

  {#if showShowcaseModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" style="padding:20px;z-index:9999;background:rgba(4,2,10,0.88);backdrop-filter:blur(10px);-webkit-backdrop-filter:blur(10px)">
      <div class="modal-card" style="width:min(1160px,96%);max-height:92%;padding:0;overflow:hidden;border-radius:22px;background:var(--surface-container);border:1px solid var(--outline-variant);display:flex;flex-direction:column">
        <div style="overflow-y:auto;margin:10px 6px 10px 0;padding:10px 16px 10px 22px;flex:1;min-height:0">
          <ProfileShowcaseView
            {t}
            {locale}
            {hideMangas}
            {hideAnimes}
            {hideNovels}
            {hideStreaming}
            onBack={() => {
              showShowcaseModal = false;
              window.dispatchEvent(new CustomEvent('nox-profile-updated'));
            }}
            onNotify={(msg, kind) => notify(msg, kind === 'err' ? 'err' : 'ok')}
          />
        </div>
      </div>
    </div>
  {/if}

  <AppUpdateDialog
    open={updateDialogOpen}
    {t}
    currentVersion={appInfo?.version || '0.4.1'}
    latestVersion={updateDialogLatest}
    changelog={updateDialogChangelog}
    releaseUrl={updateDialogReleaseUrl}
    hasUpdate={updateDialogHasUpdate}
    checking={updateDialogChecking}
    error={updateDialogError}
    onClose={() => (updateDialogOpen = false)}
    onCheckAgain={runOfficialUpdateCheck}
    onOpenRelease={async (url) => {
      await invoke('open_external_url', { url }).catch(() => window.open(url, '_blank', 'noopener,noreferrer'));
    }}
  />

  {#if libCtxItem}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={() => (libCtxItem = null)} onkeydown={(e) => { if (e.key === 'Escape') libCtxItem = null; }}>
      <div class="modal-card" style="max-width:360px;display:flex;flex-direction:column;gap:8px" role="document" onclick={(e) => e.stopPropagation()} onkeydown={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h3 style="margin:0;font-size:1rem;overflow-wrap:anywhere" dir="auto">{libCtxItem.title}</h3>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (libCtxItem = null)}><Icon name="close" size={16} /></button>
        </div>
        <button type="button" class="btn btn-primary" onclick={() => {
          const item = libCtxItem!;
          libCtxItem = null;
          openLibraryWork(item);
        }}>Abrir detalhes</button>
        <button type="button" class="btn btn-tonal" onclick={() => {
          const it = libCtxItem!;
          libCtxItem = null;
          const idx = filteredLibrary.findIndex((x) => x.stableId === it.stableId);
          toggleLibSelectItem(it, Math.max(0, idx), false);
        }}>Selecionar obra</button>
        <button type="button" class="btn btn-tonal" onclick={() => {
          const it = libCtxItem!;
          libCtxItem = null;
          libSelectedIds = new Set([it.stableId]);
          libShowBatchMoveModal = true;
        }}>Mover categoria</button>
        <button type="button" class="btn btn-tonal" onclick={() => { const it = libCtxItem!; libCtxItem = null; void pickAndSetCustomCover(it); }}>Alterar capa personalizada</button>
        {#if libCtxItem.hasCustomCover}
          <button type="button" class="btn btn-tonal" onclick={() => { const it = libCtxItem!; libCtxItem = null; void resetCustomCoverFor(it); }}>Restaurar capa original</button>
        {/if}
        <button type="button" class="btn btn-tonal" onclick={() => { const it = libCtxItem!; libCtxItem = null; startMigrateForWork(it); }}>Migrar de fonte</button>
        <button type="button" class="btn btn-tonal" onclick={() => { libCtxItem = null; openDuplicatesScan(); }}>Buscar duplicados</button>
        <button type="button" class="btn btn-danger" onclick={async () => {
          const it = libCtxItem!; libCtxItem = null;
          await invoke('remove_library_item', { stableId: it.stableId }).catch(() => {});
          libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null });
          notify('Removido da biblioteca.');
        }}>Remover da biblioteca</button>
      </div>
    </div>
  {/if}

  {#if libShowBatchMoveModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={() => (libShowBatchMoveModal = false)} onkeydown={(e) => { if (e.key === 'Escape') libShowBatchMoveModal = false; }}>
      <div class="modal-card" style="max-width:380px;display:flex;flex-direction:column;gap:8px" role="document" onclick={(e) => e.stopPropagation()} onkeydown={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h3 style="margin:0;font-size:1rem">Mover {libSelectedIds.size} obra(s) para...</h3>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (libShowBatchMoveModal = false)}><Icon name="close" size={16} /></button>
        </div>
        <button type="button" class="btn btn-tonal" onclick={() => void batchMoveLibCategory('Default')}>Padrão</button>
        {#each visibleLibCategories as cat (cat)}
          <button type="button" class="btn btn-tonal" onclick={() => void batchMoveLibCategory(cat)}>{cat}</button>
        {/each}
      </div>
    </div>
  {/if}

  {#if libShowCustomCoverModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={() => (libShowCustomCoverModal = null)} onkeydown={(e) => { if (e.key === 'Escape') libShowCustomCoverModal = null; }}>
      <div class="modal-card" style="max-width:440px;display:flex;flex-direction:column;gap:10px" role="document" onclick={(e) => e.stopPropagation()} onkeydown={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h3 style="margin:0;font-size:1rem">Capa personalizada — {libShowCustomCoverModal.title}</h3>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (libShowCustomCoverModal = null)}><Icon name="close" size={16} /></button>
        </div>
        <input class="nox-input" placeholder="/caminho/para/capa.jpg, .png, .webp, .avif ou .gif" bind:value={libCustomCoverPath} onkeydown={(e) => e.key === 'Enter' && void applyCustomCoverPath()} />
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-ghost" onclick={() => (libShowCustomCoverModal = null)}>Cancelar</button>
          <button type="button" class="btn btn-primary" disabled={!libCustomCoverPath.trim()} onclick={() => void applyCustomCoverPath()}>Aplicar capa</button>
        </div>
      </div>
    </div>
  {/if}

  {#if libShowBatchRemoveModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={() => (libShowBatchRemoveModal = false)} onkeydown={(e) => { if (e.key === 'Escape') libShowBatchRemoveModal = false; }}>
      <div class="modal-card" style="max-width:400px;display:flex;flex-direction:column;gap:12px" role="document" onclick={(e) => e.stopPropagation()} onkeydown={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h3 style="margin:0;font-size:1rem">Remover obras selecionadas?</h3>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (libShowBatchRemoveModal = false)}><Icon name="close" size={16} /></button>
        </div>
        <p style="margin:0;font-size:0.9rem;color:var(--text-muted)">
          Tem certeza de que deseja remover <strong>{libSelectedIds.size}</strong> obra(s) da sua biblioteca?
        </p>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-ghost" onclick={() => (libShowBatchRemoveModal = false)}>Cancelar</button>
          <button type="button" class="btn btn-danger" onclick={() => void batchRemoveLibSelected()}>Remover</button>
        </div>
      </div>
    </div>
  {/if}

  {#if showDuplicatesModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" onclick={() => (showDuplicatesModal = false)}>
      <div class="modal-card" style="width:min(680px,94vw);max-height:84vh;overflow:auto;display:flex;flex-direction:column;gap:12px" onclick={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h3 style="margin:0">Obras duplicadas na biblioteca</h3>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (showDuplicatesModal = false)}><Icon name="close" size={18} /></button>
        </div>
        {#if dupLoading}
          <div class="setting-sub">Analisando biblioteca...</div>
        {:else if duplicateGroups.length === 0}
          <div class="empty-state" style="min-height:140px">
            <h3>Nenhuma duplicata encontrada</h3>
            <p>Todas as obras na sua biblioteca possuem títulos distintos por tipo de mídia.</p>
          </div>
        {:else}
          {#each duplicateGroups as grp (`${grp.contentType}:${grp.normalizedTitle}`)}
            <div class="surface-card" style="padding:12px;display:flex;flex-direction:column;gap:8px">
              <div style="font-weight:700">{grp.items[0]?.title || grp.normalizedTitle} <span class="setting-sub">({grp.contentType === 'anime' ? 'Anime' : grp.contentType === 'novel' ? 'Light Novel' : 'Mangá'} · {grp.items.length} cópias)</span></div>
              {#each grp.items as dupItem (dupItem.stableId)}
                <div style="display:flex;align-items:center;gap:8px;justify-content:space-between;flex-wrap:wrap">
                  <div>
                    <strong>{dupItem.title}</strong>
                    <div class="setting-sub">{resolveSourceName(dupItem.sourceId, dupItem.contentType)} · {dupItem.chaptersRead}/{dupItem.chaptersTotal}</div>
                  </div>
                  <div style="display:flex;gap:6px">
                    <button type="button" class="btn btn-tonal btn-sm" onclick={() => { showDuplicatesModal = false; startMigrateForWork(dupItem); }}>Migrar</button>
                    <button type="button" class="btn btn-danger btn-sm" onclick={async () => {
                      await invoke('remove_library_item', { stableId: dupItem.stableId }).catch(() => {});
                      libraryItems = await invoke<LibraryItem[]>('list_library', { contentType: null });
                      openDuplicatesScan();
                    }}>Remover</button>
                  </div>
                </div>
              {/each}
            </div>
          {/each}
        {/if}
      </div>
    </div>
  {/if}

  {#if migrateTarget && migrateSourceWork}
    <div class="modal-backdrop" role="dialog" aria-modal="true" onclick={() => (migrateTarget = null)}>
      <div class="modal-card" style="width:min(480px,92vw);display:flex;flex-direction:column;gap:12px" onclick={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h3 style="margin:0">Confirmar migração</h3>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (migrateTarget = null)}><Icon name="close" size={18} /></button>
        </div>
        <div class="setting-sub">Migrar <strong>{migrateSourceWork.title}</strong> → <strong>{migrateTarget.item.title}</strong> ({migrateTarget.sourceName})</div>
        <label style="display:flex;gap:8px;align-items:center"><input type="checkbox" bind:checked={migrateOpts.progress} /> Preservar progresso de capítulos</label>
        <label style="display:flex;gap:8px;align-items:center"><input type="checkbox" bind:checked={migrateOpts.history} /> Preservar histórico</label>
        <label style="display:flex;gap:8px;align-items:center"><input type="checkbox" bind:checked={migrateOpts.category} /> Preservar categoria ({(migrateSourceWork.category || 'Default') === 'Default' ? 'Padrão' : migrateSourceWork.category})</label>
        <label style="display:flex;gap:8px;align-items:center"><input type="checkbox" bind:checked={migrateOpts.trackers} /> Preservar trackers vinculados</label>
        <label style="display:flex;gap:8px;align-items:center"><input type="checkbox" bind:checked={migrateOpts.keepOldCopy} /> Manter cópia na fonte original</label>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-ghost" onclick={() => (migrateTarget = null)}>Cancelar</button>
          <button type="button" class="btn btn-primary" onclick={confirmMigrateWork}>Migrar agora</button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Source Individual Preferences & Isolated WebView Modal -->
  {#if settingsModalTarget}
    <SourceSettingsModal
      pkgName={settingsModalTarget.pkgName}
      sourceId={settingsModalTarget.sourceId}
      sourceName={settingsModalTarget.name}
      baseUrl={settingsModalTarget.baseUrl}
      onClose={() => (settingsModalTarget = null)}
      onNotify={(msg, kind) => notify(msg, kind === 'err' ? 'err' : 'ok')}
      onSessionChanged={() => {
        if (settingsModalTarget && activeSourceId === settingsModalTarget.sourceId) {
          for (const k of Array.from(catalogSnapshots.keys())) {
            if (k.includes(`::${activeSourceId}::`)) catalogSnapshots.delete(k);
          }
          for (const m of searchResults) {
            if (m?.thumbnailUrl) {
              coverFailed.delete(`t:${m.thumbnailUrl}`);
              coverFailed.delete(`f:${m.thumbnailUrl}`);
            }
          }
          void runSourceSearch(sourceMode, { forceRefresh: true });
        }
      }}
    />
  {/if}

  <!-- Modal: Import Local Extension (.apk / .js) -->
  {#if showImportLocalModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true">
      <div class="modal-card">
        <div class="modal-head">
          <h2>Importar extensão local</h2>
          <button class="icon-btn" onclick={() => (showImportLocalModal = false)}><Icon name="close" /></button>
        </div>
        <p style="margin:0;color:var(--text-dim);font-size:13px">
          Informe o caminho completo de um arquivo <code>.apk</code> (Mangá/Anime) ou <code>.js</code> (Light Novel).
          Versões de desenvolvimento permanecem separadas do catálogo oficial.
        </p>
        <div style="display:flex;gap:8px">
          <input
            class="nox-input"
            placeholder="/caminho/para/extensao.apk ou plugin.js"
            bind:value={importLocalPath}
            onkeydown={(e) => e.key === 'Enter' && importLocalExtFile()}
          />
          <button class="btn btn-primary" onclick={importLocalExtFile} disabled={busy || !importLocalPath.trim()}>
            Importar
          </button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Signature Conflict (Adendo 11) -->
  {#if signatureConflictMsg}
    <div class="modal-backdrop" role="dialog" aria-modal="true">
      <div class="modal-card">
        <div class="modal-head">
          <h2>Conflito de assinatura</h2>
          <button class="icon-btn" onclick={() => (signatureConflictMsg = '')}><Icon name="close" /></button>
        </div>
        <p style="margin:0;line-height:1.5;font-size:14px">{signatureConflictMsg}</p>
        <div style="display:flex;justify-content:flex-end;margin-top:8px">
          <button class="btn btn-primary" onclick={() => (signatureConflictMsg = '')}>Entendi</button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Manage Repositories (R22) -->
  <RepositoriesModal
    open={showRepoModal}
    {mediaTab}
    repos={savedRepos}
    {t}
    onClose={() => (showRepoModal = false)}
    onChanged={refreshReposAndCatalogs}
    onAddExternalRepo={mediaTab === 'anime' ? addExternalRepoFromUrl : undefined}
    onNotify={notify}
  />

  <!-- Modal: Confirm single extension removal (R22) -->
  {#if extPendingRemove}
    <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) extPendingRemove = null; }}>
      <div class="modal-card" style="max-width:440px">
        <div class="modal-head">
          <h2>Desinstalar extensão</h2>
          <button class="icon-btn" aria-label={t.close} onclick={() => (extPendingRemove = null)}><Icon name="close" /></button>
        </div>
        <p style="margin:6px 0;color:var(--text-dim);font-size:0.9rem">
          Deseja desinstalar <strong>{extPendingRemove.name}</strong> ({extPendingRemove.pkgName})?
        </p>
        <div style="display:flex;justify-content:flex-end;gap:8px;margin-top:10px">
          <button type="button" class="btn btn-ghost" onclick={() => (extPendingRemove = null)}>{t.cancel}</button>
          <button
            type="button"
            class="btn btn-danger"
            onclick={() => {
              const pkg = extPendingRemove?.pkgName;
              extPendingRemove = null;
              if (pkg) void removeSingleExtension(pkg);
            }}
          >{t.uninstall}</button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Source context menu (R22) -->
  {#if sourceContextMenu}
    <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) sourceContextMenu = null; }}>
      <div class="modal-card" style="max-width:380px" data-testid="source-context-menu">
        <div class="modal-head">
          <h2>{sourceContextMenu.name}</h2>
          <button class="icon-btn" aria-label={t.close} onclick={() => (sourceContextMenu = null)}><Icon name="close" /></button>
        </div>
        <div style="display:flex;flex-direction:column;gap:6px">
          <button type="button" class="chapter-row history-clickable" onclick={() => {
            const s = sourceContextMenu;
            sourceContextMenu = null;
            if (s) void openSource(s.pkgName, s.sourceId, s.name, 'popular');
          }}>
            <Icon name="heart" size={18} /> <span>Abrir Populares</span>
          </button>
          {#if sourceContextMenu.supportsLatest}
            <button type="button" class="chapter-row history-clickable" onclick={() => {
              const s = sourceContextMenu;
              sourceContextMenu = null;
              if (s) void openSource(s.pkgName, s.sourceId, s.name, 'latest');
            }}>
              <Icon name="clock" size={18} /> <span>Abrir Recentes</span>
            </button>
          {/if}
          <button type="button" class="chapter-row history-clickable" onclick={() => {
            const s = sourceContextMenu;
            sourceContextMenu = null;
            if (s) togglePinSource(s.sourceId);
          }}>
            <Icon name="bookmark" size={18} /> <span>{(pinnedSourcesByMedia[mediaTab] || []).includes(sourceContextMenu.sourceId) ? 'Desafixar fonte' : 'Fixar fonte'}</span>
          </button>
          <button type="button" class="chapter-row history-clickable" onclick={() => {
            const s = sourceContextMenu;
            sourceContextMenu = null;
            if (s) toggleSrcHidden(s.sourceId);
          }}>
            <Icon name="eyeOff" size={18} /> <span>Ocultar fonte</span>
          </button>
          <button type="button" class="chapter-row history-clickable" onclick={() => {
            const s = sourceContextMenu;
            sourceContextMenu = null;
            if (s) settingsModalTarget = { pkgName: s.pkgName, sourceId: s.sourceId, name: s.name, baseUrl: s.baseUrl };
          }}>
            <Icon name="settings" size={18} /> <span>Configurações da fonte</span>
          </button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Library Settings (1:1 Android LibrarySettingsDialog) -->
  <LibrarySettingsSheet
    open={showLibSettings}
    filters={libFilters}
    smartShelf={smartShelf}
    savedFilters={savedLibFilters}
    sortBy={libSortMode}
    sortAsc={libSortAsc}
    displayMode={libDisplayMode}
    gridColumns={libGridColumns}
    overlays={libOverlays}
    tabs={{ categoryTabs: libShowCategoryTabs, categoryNumberOfItems: libShowItemCount }}
    onClose={() => (showLibSettings = false)}
    onFilterChange={(next) => {
      libFilters = next;
      saveSetting('library.filters', next);
      if ((next.translated ?? 'DISABLED') !== 'DISABLED' || (next.translationState && next.translationState !== 'ANY') || next.translationLang) {
        void refreshVerifiedTranslations();
      }
    }}
    onSmartShelfChange={(sh) => { smartShelf = sh; }}
    onSaveCurrentFilter={(name) => saveCurrentLibraryFilter(name)}
    onApplySavedFilter={(sf) => applySavedLibraryFilter(sf)}
    onRemoveSavedFilter={(id) => removeSavedLibraryFilter(id)}
    onOpenDuplicates={openDuplicatesScan}
    onSortChange={(sb, asc) => { libSortMode = sb; libSortAsc = asc; saveSetting('library.sortMode', sb); saveSetting('library.sortAsc', asc); }}
    onRandomRefresh={() => { libRandomSeed = (libRandomSeed + 1) | 0; }}
    onDisplayModeChange={(m) => { libDisplayMode = m; saveSetting('library.displayMode', m); }}
    onGridColumnsChange={(c) => {
      libGridColumns = c;
      if ((viewportW / Math.max(0.5, effectiveUiScale)) < 900) {
        libGridColumnsCompact = c;
        saveSetting('library.gridColumns.compact', c);
      } else {
        libGridColumnsWide = c;
        saveSetting('library.gridColumns.wide', c);
      }
      saveSetting('library.gridColumns', c);
    }}
    onOverlaysChange={(next) => {
      libOverlays = next;
      libShowUnreadBadge = next.unreadBadge;
      saveSetting('library.overlays', next);
      saveSetting('library.showUnreadBadge', next.unreadBadge);
      saveSetting('library.showDownloadBadge', next.downloadBadge);
      saveSetting('library.showLocalBadge', next.localBadge);
      saveSetting('library.showLanguageBadge', next.languageBadge);
      saveSetting('library.showSourceIconBadge', next.sourceIconBadge !== false);
      saveSetting('library.showContinueReadingButton', next.continueButton);
    }}
    onTabsChange={(next) => { libShowCategoryTabs = next.categoryTabs; libShowItemCount = next.categoryNumberOfItems; saveSetting('library.showCategoryTabs', next.categoryTabs); saveSetting('library.showItemCount', next.categoryNumberOfItems); }}
    onResetFilters={() => {
      smartShelf = 'all';
      libFilters = { downloaded: 'DISABLED', unread: 'DISABLED', started: 'DISABLED', bookmarked: 'DISABLED', completed: 'DISABLED', tracked: 'DISABLED', translated: 'DISABLED', translationState: 'ANY', translationLang: '' };
      saveSetting('library.filters', libFilters);
    }}
    onResetDisplay={resetLibraryDisplayDefaults}
  />

  <!-- Modal: Installed Sources Filter (Adendo 05 AD5-01 — independent per mediaTab!) -->
  {#if showInstalledSourcesFilterModal}
    {@const activeLangs = srcFilterLangsByMedia[mediaTab] || (mediaTab === 'streaming' ? ['*'] : defaultEnabledExtLangs('pt-BR'))}
    {@const activeHidden = srcHiddenByMedia[mediaTab] || []}
    {@const activeSort = srcSortByMedia[mediaTab] || 'name_asc'}
    {@const mediaLabel = mediaTab === 'anime' ? 'Animes' : mediaTab === 'novel' ? 'Light Novels' : mediaTab === 'streaming' ? 'Streaming' : 'Mangás'}
    <div class="modal-backdrop" role="dialog" aria-modal="true" data-testid="installed-sources-filter-modal">
      <div class="modal-card" style="max-width:520px">
        <div class="modal-head">
          <h2>Filtrar fontes — {mediaLabel}</h2>
          <button class="icon-btn" aria-label="Fechar" onclick={() => (showInstalledSourcesFilterModal = false)}><Icon name="close" /></button>
        </div>
        <div style="display:flex;gap:6px;flex-wrap:wrap;align-items:center">
          <span style="font-size:0.82rem;color:var(--text-dim);margin-inline-end:4px">Ordenação:</span>
          {#each [{ id: 'name_asc', label: 'A → Z' }, { id: 'name_desc', label: 'Z → A' }, { id: 'lang_asc', label: 'Idioma' }] as opt}
            <button type="button" class="chip" class:active={activeSort === opt.id} onclick={() => setSrcSortMode(opt.id)}>{opt.label}</button>
          {/each}
        </div>
        {#if mediaTab === 'streaming'}
          <div style="display:flex;flex-direction:column;gap:6px">
            <div style="font-size:0.82rem;font-weight:600;color:var(--text-dim)">Formatos</div>
            <div style="display:flex;gap:6px;flex-wrap:wrap">
              {#each ['Stremio', 'CloudStream', 'Nuvio JS'] as fmt}
                <button
                  type="button"
                  class="chip"
                  class:active={srcStreamingFormats.includes(fmt)}
                  onclick={() => {
                    const next = srcStreamingFormats.includes(fmt) ? srcStreamingFormats.filter((x) => x !== fmt) : [...srcStreamingFormats, fmt];
                    srcStreamingFormats = next;
                    saveSetting('src.filter.formats.streaming', next);
                  }}
                >{fmt}</button>
              {/each}
            </div>
          </div>
        {/if}
        <div style="display:flex;flex-direction:column;gap:4px;max-height:220px;overflow-y:auto">
          <div style="font-size:0.82rem;font-weight:600;color:var(--text-dim)">Idiomas</div>
          {#each srcFilterAvailableLangs as opt}
            <label class="chapter-row" style="cursor:pointer">
              <span style="display:flex;align-items:center;gap:10px">
                <input
                  type="checkbox"
                  checked={srcMatchesLangFilter(opt.code, activeLangs)}
                  onchange={() => toggleSrcFilterLang(opt.code)}
                />
                <span>{opt.label}</span>
              </span>
              {#if opt.count > 0}<span class="count-pill">{opt.count}</span>{/if}
            </label>
          {/each}
        </div>
        {#if mediaTab !== 'streaming' && installedSourcesAllowedForMedia.length > 0}
          <div style="display:flex;flex-direction:column;gap:4px;max-height:200px;overflow-y:auto">
            <div style="font-size:0.82rem;font-weight:600;color:var(--text-dim)">Fontes instaladas (ocultar sem desinstalar)</div>
            {#each installedSourcesAllowedForMedia as s (`${s.pkgName}:${s.sourceId}`)}
              <label class="chapter-row" style="cursor:pointer">
                <span style="display:flex;align-items:center;gap:10px;min-width:0">
                  <input
                    type="checkbox"
                    checked={!activeHidden.includes(s.sourceId)}
                    onchange={() => toggleSrcHidden(s.sourceId)}
                  />
                  <span style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis">{s.name}</span>
                </span>
                <span class="count-pill">{langBadge(s.lang)}</span>
              </label>
            {/each}
          </div>
        {/if}
        <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
          <button type="button" class="btn btn-ghost btn-sm" onclick={() => resetSrcFilterForMedia(mediaTab)}>Restaurar padrões</button>
          <button type="button" class="btn btn-primary" onclick={() => (showInstalledSourcesFilterModal = false)}>{t.close}</button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Full 4-Category Global Search (Adendo 08 AD8-01..AD8-04, AD8-08) -->
  {#if showGlobalSearchModal}
    <GlobalSearchModal
      {mediaTab}
      initialQuery={srcGlobalSearchQuery}
      allSourcesForMedia={installedSourcesAllowedForMedia}
      visibleSourcesForMedia={installedSourcesList}
      pinnedIds={pinnedSourcesByMedia[mediaTab] || []}
      defaultPinnedOnly={browseSearchPinnedOnly}
      defaultOnlyHasResults={browseGlobalSearchOnlyHasResults}
      {externalRepos}
      concurrency={globalSearchConcurrency}
      installedExts={installed}
      coverDisplaySrc={(u, eager) => coverDisplaySrc(u, eager)}
      onRequestCover={(u, pkg, sid) => void fetchCoverLazy(u, pkg, sid, true)}
      onClose={() => (showGlobalSearchModal = false)}
      onOpenExtensions={() => { browseTab = mediaTab === 'streaming' ? 'addons' : 'extensions'; }}
      onOpenFilters={() => (showInstalledSourcesFilterModal = true)}
      onOpenWork={(pkgName, sourceId, sourceName, item, mt) => {
        showGlobalSearchModal = false;
        activeExtPkg = pkgName;
        activeSourceId = sourceId;
        activeSourceName = sourceName;
        void openWorkDetails({
          ...item,
          title: item.title || item.name || 'Sem título',
          url: item.url || item.path || '',
          thumbnailUrl: item.thumbnailUrl || item.cover || '',
          coverUrl: item.thumbnailUrl || item.cover || '',
          contentType: mt,
          sourceId,
          sourceIdStr: sourceId,
        });
      }}
      onOpenStreamingItem={(addonId) => {
        showGlobalSearchModal = false;
        initialStreamingAddonId = addonId;
        mediaTab = 'streaming';
        browseTab = 'sources';
      }}
    />
  {/if}

  <!-- Modal: Language Filter -->
  {#if showLangFilterModal}
    <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showLangFilterModal = false; }}>
      <div class="modal-card">
        <div class="modal-head">
          <h2>{t.selectedLanguages}</h2>
          <button class="icon-btn" aria-label={t.close} onclick={() => (showLangFilterModal = false)}><Icon name="close" /></button>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between;padding:6px 2px">
          <span style="font-size:14px">{t.showNsfw}</span>
          <button type="button" role="switch" aria-checked={showNsfw} aria-label={t.showNsfw} class="nox-switch" class:on={showNsfw} onclick={() => { showNsfw = !showNsfw; saveSetting('ext.showNsfw', showNsfw); }}></button>
        </div>
        <label class="chapter-row" style="cursor:pointer;border:1px solid var(--outline-variant)">
          <span style="display:flex;align-items:center;gap:10px;font-weight:600">
            <input
              type="checkbox"
              checked={enabledExtLangs.includes('*')}
              onchange={() => toggleEnabledLang('*')}
            />
            <span>Todos os idiomas</span>
          </span>
          <span class="count-pill">{allExtensionsForMedia.length}</span>
        </label>
        <div style="display:flex;flex-direction:column;gap:4px;max-height:360px;overflow-y:auto">
          {#each availableExtLangs as opt}
            <label class="chapter-row" style="cursor:pointer">
              <span style="display:flex;align-items:center;gap:10px">
                <input
                  type="checkbox"
                  checked={enabledExtLangs.includes('*') || enabledExtLangs.includes(opt.code)}
                  onchange={() => toggleEnabledLang(opt.code)}
                />
                <span>{opt.label}</span>
              </span>
              <span class="count-pill">{opt.count}</span>
            </label>
          {/each}
        </div>
        <div style="display:flex;justify-content:flex-end">
          <button class="btn btn-primary" onclick={() => (showLangFilterModal = false)}>{t.close}</button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Per-Language Batch Extension Install (Addendum 1 #2) -->
  {#if showBatchModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true">
      <div class="modal-card">
        <div class="modal-head">
          <h2>{t.batchInstallTitle}</h2>
          <button class="icon-btn" onclick={() => { if (batchRunning) batchCancelRequested = true; else showBatchModal = false; }}>
            <Icon name="close" />
          </button>
        </div>
        {#if batchRunning}
          <div style="display:flex;flex-direction:column;gap:10px">
            <div style="font-size:14px">{batchProgress.current} ({batchProgress.done}/{batchProgress.total})</div>
            <progress value={batchProgress.done} max={Math.max(1, batchProgress.total)} style="width:100%;accent-color:var(--accent)"></progress>
            <button class="btn btn-danger btn-sm" onclick={() => (batchCancelRequested = true)}>{t.cancel}</button>
          </div>
        {:else}
          <div style="display:flex;flex-direction:column;gap:4px;max-height:340px;overflow-y:auto">
            {#each batchLangOptions as opt}
              <label class="chapter-row" style="cursor:pointer">
                <span style="display:flex;align-items:center;gap:10px">
                  <input type="checkbox" bind:checked={batchSelectedLangs[opt.code]} />
                  <span>{opt.label}</span>
                </span>
                <span class="count-pill">{opt.count}</span>
              </label>
            {/each}
          </div>
          <div style="display:flex;justify-content:space-between;align-items:center">
            <span style="font-size:13px;color:var(--text-dim)">{batchSelectedCount} {t.extensionsCount}</span>
            <div style="display:flex;gap:8px">
              <button class="btn btn-ghost" onclick={() => (showBatchModal = false)}>{t.cancel}</button>
              <button class="btn btn-accent" disabled={batchSelectedCount === 0} onclick={runBatchInstall}>
                {t.batchInstallConfirm} ({batchSelectedCount})
              </button>
            </div>
          </div>
        {/if}
      </div>
    </div>
  {/if}

  <!-- Modal: Confirmação Desinstalar todas / selecionadas (Adendo 02) -->
  {#if showBatchUninstallModal}
    {@const selTargets = installedCategoryUninstallTargets.filter((e) => !!extSelectedPkgs[e.pkgName])}
    {@const targets = batchUninstallMode === 'all' ? installedCategoryUninstallTargets : selTargets}
    {@const count = targets.length}
    <div class="modal-backdrop" role="dialog" aria-modal="true" data-testid="batch-uninstall-modal">
      <div class="modal-card" style="max-width:580px;gap:14px">
        <div class="modal-head">
          <h2>{batchUninstallMode === 'all' ? `Desinstalar todas as extensões de ${mediaCategoryLabel(mediaTab)}?` : 'Desinstalar extensões selecionadas?'}</h2>
          <button class="icon-btn" onclick={() => (showBatchUninstallModal = false)}>
            <Icon name="close" />
          </button>
        </div>
        <p style="margin:0;font-size:0.9rem;color:var(--text-muted);line-height:1.5">
          Você está prestes a desinstalar {count} {count === 1 ? 'extensão' : 'extensões'}. Sua biblioteca, histórico, downloads e repositórios serão preservados.
        </p>
        <div style="display:flex;justify-content:flex-end;gap:8px">
          <button class="btn btn-ghost" data-testid="batch-uninstall-cancel" onclick={() => (showBatchUninstallModal = false)}>{t.cancel}</button>
          <button
            class="btn btn-danger"
            data-testid="batch-uninstall-confirm"
            disabled={count === 0}
            onclick={() => {
              const chosen = targets.slice();
              showBatchUninstallModal = false;
              clearExtSelection();
              void runBatchUninstall(chosen);
            }}
          >
            {batchUninstallMode === 'all' ? (t.batchUninstall || 'Desinstalar todas') : 'Desinstalar selecionadas'}
          </button>
        </div>
      </div>
    </div>
  {/if}

  {#if batchUninstallSummary}
    <div class="modal-backdrop" role="dialog" aria-modal="true">
      <div class="modal-card" style="max-width:460px;gap:12px">
        <div class="modal-head">
          <h2>Desinstalação em lote concluída</h2>
          <button class="icon-btn" onclick={() => (batchUninstallSummary = null)}>
            <Icon name="close" />
          </button>
        </div>
        <p style="margin:0;font-size:0.88rem">{batchUninstallSummary.ok} removida(s), {batchUninstallSummary.failed.length} falha(s).</p>
        {#if batchUninstallSummary.failed.length > 0}
          <div style="max-height:180px;overflow-y:auto;font-size:0.82rem;color:var(--danger,#f87171)">
            {#each batchUninstallSummary.failed as f}
              <div>• {f.name}: {f.error}</div>
            {/each}
          </div>
        {/if}
        <div style="display:flex;justify-content:flex-end">
          <button class="btn btn-primary btn-sm" onclick={() => (batchUninstallSummary = null)}>OK</button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Yōkai quick overflow sheet (full Android parity + backdrop dismiss) -->
  {#if showYokaiOverflow}
    <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showYokaiOverflow = false; }}>
      <div class="modal-card" style="max-width:440px;max-height:86vh;overflow-y:auto;gap:4px">
        <div class="modal-head">
          <h2>Project Nox</h2>
          <button type="button" class="icon-btn" aria-label={t.close || 'Fechar'} onclick={() => (showYokaiOverflow = false)}><Icon name="close" /></button>
        </div>
        <div class="pref-row">
          <span class="pref-icon"><Icon name="download" size={20} /></span>
          <span class="pref-copy"><span class="pref-title">Somente disponíveis offline</span></span>
          <button type="button" role="switch" aria-checked={downloadedOnly} class="nox-switch" class:on={downloadedOnly} onclick={() => { downloadedOnly = !downloadedOnly; saveSetting('ui.downloadedOnly', downloadedOnly); }}></button>
        </div>
        <div class="pref-row">
          <span class="pref-icon"><Icon name="incognito" size={20} /></span>
          <span class="pref-copy"><span class="pref-title">Modo anônimo</span></span>
          <button type="button" role="switch" aria-checked={incognitoMode} class="nox-switch" class:on={incognitoMode} onclick={() => { incognitoMode = !incognitoMode; saveSetting('ui.incognitoMode', incognitoMode); syncDiscordPresence('nav'); }}></button>
        </div>
        <div class="pref-divider"></div>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; showShowcaseModal = true; }}>
          <span class="pref-icon"><Icon name="user" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.setCatProfile || 'Perfil'}</span></span>
        </button>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; openMoreSection('downloads'); }}>
          <span class="pref-icon"><Icon name="download" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.downloads}</span></span>
        </button>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; openMoreSection('translation'); }}>
          <span class="pref-icon"><Icon name="translate" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.r25TranslationQueue || 'Fila de traduções'}</span></span>
        </button>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; openMoreSection('categories'); }}>
          <span class="pref-icon"><Icon name="label" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.categories}</span></span>
        </button>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; openMoreSection('stats'); }}>
          <span class="pref-icon"><Icon name="stats" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.stats}</span></span>
        </button>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; openMoreSection('settings'); settingsCategory = 'data'; }}>
          <span class="pref-icon"><Icon name="storage" size={20} /></span><span class="pref-copy"><span class="pref-title">Dados e armazenamento</span></span>
        </button>
        <button type="button" class="pref-row highlight" onclick={() => { showYokaiOverflow = false; openMoreSection('sync'); }}>
          <span class="pref-icon"><Icon name="sync" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.syncTitle}</span></span>
        </button>
        <div class="pref-divider"></div>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; openMoreSection('settings'); }}>
          <span class="pref-icon"><Icon name="settings" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.settings}</span></span>
        </button>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; openMoreSection('support'); }}>
          <span class="pref-icon"><Icon name="support" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.support}</span></span>
        </button>
        <button type="button" class="pref-row" onclick={() => { showYokaiOverflow = false; openMoreSection('about'); }}>
          <span class="pref-icon"><Icon name="info" size={20} /></span><span class="pref-copy"><span class="pref-title">{t.about}</span></span>
        </button>
      </div>
    </div>
  {/if}

  <!-- First-Launch Storage Onboarding Modal (Adendo 6) -->
  {#if showStorageOnboarding && storageStatus}
    <div class="modal-backdrop" role="dialog" aria-modal="true" data-testid="storage-onboarding-modal">
      <div class="modal-card" style="max-width:560px">
        <div class="modal-head">
          <h2>Escolher pasta de armazenamento</h2>
        </div>
        <p style="margin:0;color:var(--text-muted);font-size:0.92rem;line-height:1.45">
          Escolha onde o Project Nox salvará seus downloads de mangás, animes, light novels, traduções e backups — organizados exatamente como no Android para acesso fácil pelo gerenciador de arquivos.
        </p>
        <div style="display:flex;flex-direction:column;gap:6px">
          <div style="font-size:0.78rem;color:var(--text-dim)">Pasta recomendada: {storageStatus.recommendedDefaultDir}</div>
          <div style="display:flex;align-items:center;gap:8px">
            <input class="nox-input" style="flex:1" bind:value={onboardDir} placeholder="Ex.: /home/usuario/Project Nox" />
            <button
              class="btn btn-tonal btn-sm"
              style="flex-shrink:0;white-space:nowrap"
              onclick={async () => {
                const chosen = await invoke<string | null>('storage_pick_folder', {
                  title: 'Selecionar pasta principal do Project Nox',
                  initialDir: onboardDir || storageStatus?.recommendedDefaultDir || null,
                });
                if (chosen) onboardDir = chosen;
              }}
            >
              <Icon name="folder" size={15} /> <span>Escolher pasta</span>
            </button>
          </div>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between;gap:12px">
          <div>
            <div style="font-weight:600;font-size:0.92rem">Salvar capítulos em arquivos .CBZ</div>
            <div style="font-size:0.78rem;color:var(--text-dim)">Quando desligado, salva imagens diretamente em pastas acessíveis.</div>
          </div>
          <button type="button" role="switch" aria-checked={onboardCbz} aria-label="Salvar em CBZ" class="nox-switch" class:on={onboardCbz} onclick={() => (onboardCbz = !onboardCbz)}></button>
        </div>
        <div style="font-size:0.78rem;color:var(--text-dim);padding:10px 12px;border-radius:10px;background:rgba(139,92,246,0.08)">
          Credenciais, tokens, banco de dados e chaves do Nox Sync permanecem privados e separados fora desta pasta.
        </div>
        {#if onboardErr}
          <div style="font-size:0.84rem;color:var(--danger, #f87171)">{onboardErr}</div>
        {/if}
        <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
          <button class="btn btn-ghost btn-sm" disabled={onboardBusy} onclick={() => { onboardDir = storageStatus!.recommendedDefaultDir; }}>
            Usar padrão recomendado
          </button>
          <button class="btn btn-accent" disabled={onboardBusy || !onboardDir.trim()} onclick={completeStorageOnboarding}>
            {onboardBusy ? 'Configurando...' : 'Continuar'}
          </button>
        </div>
      </div>
    </div>
  {/if}

  {#if showCategoryPopup && !showStorageOnboarding && !appLocked}
    <CategoryVisibilityPopup
      {t}
      onMarkShown={() => {
        if (!categoryCustomizationPopupShown) {
          categoryCustomizationPopupShown = true;
          saveSetting('ui.categoryCustomizationPopupShown', true);
        }
      }}
      onCustomize={() => {
        showCategoryPopup = false;
        openMoreSection('settings');
        settingsCategory = 'appearance';
      }}
      onDismiss={() => {
        showCategoryPopup = false;
      }}
    />
  {/if}

  {#if showSyncHelp}
    <div class="modal-backdrop" role="dialog" aria-modal="true">
      <div class="modal-card" style="max-width:560px;max-height:82vh;overflow-y:auto">
        <div class="modal-head">
          <h2>Ajuda — Sincronização entre dispositivos</h2>
          <button class="icon-btn" onclick={() => (showSyncHelp = false)}><Icon name="close" /></button>
        </div>
        <div style="font-size:0.88rem;line-height:1.55;color:var(--text-muted);display:flex;flex-direction:column;gap:8px">
          <p style="margin:0"><strong>O que é:</strong> O Nox Sync conecta seus dispositivos <strong>Android, Linux e Windows</strong> na mesma rede Wi-Fi/LAN para sincronizar biblioteca, progresso, histórico, favoritos e categorias com criptografia SPAKE2 + Ed25519.</p>
          <p style="margin:0"><strong>Como conectar:</strong> Deixe os dispositivos na mesma rede local, gere o código alfanumérico e pareie manualmente (ou via descoberta automática).</p>
          <p style="margin:0"><strong>Primeira sincronização:</strong> Os dois lados precisam escolher a mesma opção (manter este dispositivo, usar o outro ou unificar ambos). Escolhas divergentes são bloqueadas e uma cópia de segurança é sempre criada antes.</p>
          <p style="margin:0"><strong>Recuperação e remoção:</strong> Use <em>Cópias de segurança</em> para restaurar o estado anterior ou <em>Revogar</em> para desconectar um aparelho pareado.</p>
        </div>
        <div style="display:flex;justify-content:flex-end">
          <button class="btn btn-primary btn-sm" onclick={() => (showSyncHelp = false)}>Entendi</button>
        </div>
      </div>
    </div>
  {/if}

  {#if showTrackerModal && selectedWork}
    <TrackerModal
      workKey={`${activeSourceId || 'local'}:${selectedWork.url || selectedWork.title}`}
      workTitle={selectedWork.title}
      {mediaTab}
      totalUnits={workChapters.length}
      intervalLabel={computedUpdateIntervalLabel}
      onClose={() => (showTrackerModal = false)}
      onNotify={(m, k) => notify(m, k === 'err' ? 'err' : 'ok')}
      onCountChange={(count) => { workTrackerCount = count; }}
    />
  {/if}

  {#if showReleaseCalendarModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" data-testid="release-calendar-modal" onclick={() => (showReleaseCalendarModal = false)} onkeydown={(e) => { if (e.key === 'Escape') showReleaseCalendarModal = false; }}>
      <div class="modal-card" style="width:min(620px,94vw);max-height:82vh;overflow-y:auto;display:flex;flex-direction:column;gap:12px" role="document" onclick={(e) => e.stopPropagation()} onkeydown={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.1rem">Calendário local de lançamentos</h2>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (showReleaseCalendarModal = false)}><Icon name="close" /></button>
        </div>
        <p style="margin:0;font-size:0.8rem;color:var(--text-dim)">Previsão local baseada na cadência de capítulos/episódios da sua biblioteca (zero telemetria externa).</p>
        {#each releaseCalendarBuckets as bk (bk.id)}
          {#if bk.items.length > 0}
            <div>
              <div style="font-size:0.78rem;font-weight:700;color:var(--accent);text-transform:uppercase;margin-bottom:6px">{bk.label} ({bk.items.length})</div>
              <div style="display:flex;flex-direction:column;gap:6px">
                {#each bk.items.slice(0, 8) as row (row.item.stableId)}
                  <button type="button" class="pref-row" style="border-radius:10px" onclick={() => { showReleaseCalendarModal = false; void openLibraryWork(row.item); }}>
                    <span class="pref-copy"><span class="pref-title">{row.item.title}</span><span class="pref-sub">{row.item.contentType === 'manga' ? 'MANGÁ' : row.item.contentType === 'novel' ? 'LIGHT NOVEL' : row.item.contentType.toUpperCase()}</span></span>
                    <span class="chip">{row.nextLabel}</span>
                  </button>
                {/each}
              </div>
            </div>
          {/if}
        {/each}
      </div>
    </div>
  {/if}

  {#if showSavedSearchesModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" onclick={() => (showSavedSearchesModal = false)}>
      <div class="modal-card" style="width:min(560px,94vw);max-height:82vh;overflow-y:auto;display:flex;flex-direction:column;gap:12px" onclick={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.1rem">Pesquisas salvas</h2>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (showSavedSearchesModal = false)}><Icon name="close" /></button>
        </div>
        <div style="display:flex;flex-direction:column;gap:8px;padding:10px;border-radius:12px;background:rgba(var(--primary-rgb, 147, 51, 234),0.08);border:1px solid var(--outline-variant)">
          <div style="font-size:0.8rem;font-weight:700;color:var(--accent)">Nova pesquisa salva</div>
          <div style="display:flex;gap:8px;flex-wrap:wrap">
            <input class="nox-input" style="flex:1;min-width:140px;height:34px" placeholder="Nome (ex.: Ação recente)" bind:value={ssNewName} />
            <input class="nox-input" style="flex:1;min-width:140px;height:34px" placeholder="Termo de busca..." bind:value={ssNewQuery} onkeydown={(e) => e.key === 'Enter' && addSavedSearchEntry(ssNewName, ssNewQuery, true)} />
            <button type="button" class="btn btn-primary btn-sm" onclick={() => addSavedSearchEntry(ssNewName, ssNewQuery, true)}>
              <Icon name="plus" size={14} /> Salvar
            </button>
          </div>
          {#if sourceFilters.length > 0}
            <div style="font-size:0.75rem;color:var(--text-dim)">Inclui automaticamente os filtros atuais da fonte ({sourceFilters.length}).</div>
          {/if}
        </div>
        {#if visibleSavedSearches.length === 0}
          <div style="text-align:center;padding:24px 8px;color:var(--text-dim);font-size:0.9rem">Nenhuma pesquisa salva ainda.</div>
        {:else}
          <div style="display:flex;flex-direction:column;gap:8px">
            {#each visibleSavedSearches as ss (ss.id)}
              <div class="chapter-row" style="gap:8px;align-items:center;flex-wrap:wrap">
                {#if ssEditingId === ss.id}
                  <input class="nox-input" style="flex:1;min-width:120px;height:32px" placeholder="Nome" bind:value={ssEditName} />
                  <input class="nox-input" style="flex:1;min-width:120px;height:32px" placeholder="Consulta" bind:value={ssEditQuery} />
                  <button type="button" class="btn btn-primary btn-sm" onclick={() => renameSavedSearchEntry(ss.id, ssEditName, ssEditQuery)}>Salvar</button>
                  <button type="button" class="btn btn-ghost btn-sm" onclick={() => (ssEditingId = '')}>Cancelar</button>
                {:else}
                  <button type="button" style="all:unset;cursor:pointer;flex:1;min-width:140px;display:flex;flex-direction:column;gap:2px" onclick={() => applySavedSearchEntry(ss)}>
                    <strong style="font-size:0.92rem">{ss.name || ss.query}</strong>
                    <span style="font-size:0.76rem;color:var(--text-dim)">{ss.sourceName} · {ss.mediaType}{ss.query ? ` · "${ss.query}"` : ''}{ss.filters?.length ? ` · ${ss.filters.length} filtro(s)` : ''}</span>
                  </button>
                  <button type="button" class="btn btn-tonal btn-sm" onclick={() => applySavedSearchEntry(ss)}>Aplicar</button>
                  <button type="button" class="icon-btn" title="Renomear / editar" aria-label="Editar pesquisa" onclick={() => { ssEditingId = ss.id; ssEditName = ss.name || ss.query; ssEditQuery = ss.query; }}>
                    <Icon name="edit" size={16} />
                  </button>
                  <button type="button" class="icon-btn" title="Excluir pesquisa" aria-label="Excluir pesquisa" onclick={() => deleteSavedSearchEntry(ss.id)}>
                    <Icon name="trash" size={16} />
                  </button>
                {/if}
              </div>
            {/each}
          </div>
        {/if}
      </div>
    </div>
  {/if}

  {#if showPickCatModal && pickCatTargetWork}
    <div class="modal-backdrop" role="dialog" aria-modal="true" onclick={() => { showPickCatModal = false; pickCatTargetWork = null; }}>
      <div class="modal-card" style="width:min(380px,92vw);display:flex;flex-direction:column;gap:10px" onclick={(e) => e.stopPropagation()}>
        <div class="modal-head">
          <h3 style="margin:0;font-size:1rem">Escolher categoria</h3>
          <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => { showPickCatModal = false; pickCatTargetWork = null; }}><Icon name="close" size={16} /></button>
        </div>
        <button type="button" class="btn btn-tonal" onclick={() => { const w = pickCatTargetWork; showPickCatModal = false; pickCatTargetWork = null; toggleFavorite(w, 'Default'); }}>Padrão</button>
        {#each visibleLibCategories as cat}
          <button type="button" class="btn btn-tonal" onclick={() => { const w = pickCatTargetWork; showPickCatModal = false; pickCatTargetWork = null; toggleFavorite(w, cat); }}>{cat}</button>
        {/each}
      </div>
    </div>
  {/if}

  {#if toastMsg}
    <div class="toast {toastKind}" role="status">
      <Icon name={toastKind === 'ok' ? 'check' : 'alert'} size={18} />
      <span>{toastMsg}</span>
      <button class="icon-btn" style="width:24px;height:24px" onclick={() => (toastMsg = '')}><Icon name="close" size={14} /></button>
    </div>
  {/if}

  <AchievementUnlockBanner />
</div>

<style>
  /* R8/R20/R20.5: Shared bottom bar clearance via CSS token (tokens.css) */
  .more-header-brand {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 8px;
  }
  .more-grid {
    display: flex;
    flex-direction: column;
    gap: 8px;
    max-width: min(var(--page-reading-max-w, 860px), 840px);
    width: 100%;
    margin: 0 auto;
  }
  .more-grid .more-group-title {
    padding: 8px 6px 2px;
    line-height: 1.25;
  }
  :global(.more-grid .more-group-card) {
    display: flex;
    flex-direction: column;
    padding: 4px;
    gap: 0;
  }
  :global(.more-grid .pref-row + .pref-row) {
    border-top: 1px solid rgba(255, 255, 255, 0.06);
  }
  @media (min-width: 960px) {
    :global(.more-header) {
      flex-direction: row;
      justify-content: space-between;
      align-items: center;
      padding: 4px 8px 8px;
      margin: 0 auto 6px;
      max-width: min(var(--page-reading-max-w, 860px), 840px);
      width: 100%;
      gap: 6px;
    }
    .more-header-brand {
      flex-direction: row;
      align-items: center;
      gap: 12px;
    }
    :global(.more-header .more-logo) {
      width: 40px;
      height: 40px;
    }
    :global(.more-grid .pref-row) {
      padding: 10px 14px;
      gap: 12px;
      min-height: 52px;
    }
    :global(.more-grid .pref-copy) {
      gap: 2px;
      line-height: 1.25;
    }
    :global(.more-grid .pref-title) {
      font-size: 0.95rem;
      line-height: 1.25;
    }
    :global(.more-grid .pref-sub) {
      font-size: 0.81rem;
      line-height: 1.22;
    }
  }
  .more-col {
    display: flex;
    flex-direction: column;
    gap: 6px;
    min-width: 0;
  }
  .more-group-title {
    font-size: 0.78rem;
    font-weight: 800;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: var(--accent);
    padding: 8px 6px 2px;
  }
  .more-header.compact .more-logo {
    width: 48px;
    height: 48px;
  }
  .source-health-bar {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 14px;
    margin-bottom: 12px;
    border-color: var(--outline-variant);
  }
  .source-health-bar.ok {
    border-color: rgba(52, 211, 153, 0.45);
  }
  .source-health-bar.warn {
    border-color: rgba(var(--accent-rgb, 251, 191, 36), 0.55);
  }
  :global(.main-col.compact-ui .nox-page-shell) {
    min-width: 0;
    overflow-x: hidden;
  }
  :global(.main-col.compact-ui .topbar) {
    padding: 10px calc(14px + 8px) 6px;
  }
  :global(.main-col.compact-ui .content-scroll) {
    padding-left: 14px;
    padding-right: 14px;
  }
  :global(.main-col.compact-ui .topbar-inner) {
    min-width: 0;
    gap: 8px;
  }
  :global(.main-col.compact-ui .topbar-inner .media-switch) {
    width: fit-content;
    max-width: 100%;
    overflow-x: auto;
    scrollbar-width: none;
  }
  :global(.main-col.compact-ui .subtabs-bar) {
    max-width: 100%;
    flex-wrap: nowrap;
    overflow-x: auto;
    justify-content: flex-start;
    margin: 0 auto 12px;
    padding: 4px;
    gap: 4px;
    scrollbar-width: none;
  }
  :global(.main-col.compact-ui .subtabs-bar .subtab) {
    white-space: nowrap;
    flex-shrink: 0;
    padding: 7px 12px;
    font-size: 0.84rem;
    gap: 6px;
  }
  :global(.main-col.compact-ui .toolbar-row) {
    flex-wrap: wrap;
    gap: 8px;
  }
  :global(.main-col.compact-ui .ext-grid) {
    grid-template-columns: repeat(auto-fill, minmax(min(100%, 410px), 1fr));
  }
  :global(.main-col.compact-ui .media-grid) {
    grid-template-columns: repeat(auto-fill, minmax(min(100%, 124px), 1fr));
  }
  @media (max-width: 820px) {
    :global(.topbar) {
      padding: 10px calc(14px + 8px) 6px;
    }
    :global(.content-scroll) {
      padding-left: 14px;
      padding-right: 14px;
    }
    :global(.ext-grid) {
      grid-template-columns: repeat(auto-fill, minmax(min(100%, 410px), 1fr));
    }
    :global(.media-grid) {
      grid-template-columns: repeat(auto-fill, minmax(min(100%, 124px), 1fr));
    }
  }
  @media (max-height: 520px) {
    :global(.app.navpos-bottom_floating.nav-visible .content-scroll) {
      padding-bottom: 108px;
    }
  }
</style>
