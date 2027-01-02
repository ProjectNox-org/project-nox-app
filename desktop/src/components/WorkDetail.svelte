<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import type { FriendlyError } from '../lib/errors';
  import { downloadStore } from '../lib/downloadStore.svelte';
  import { formatNoxDate, type DateFormatPrefs } from '../lib/dateFormat';
  import { formatCount } from '../lib/pluralize';
  import {
    applyAmbientCssVars,
    DEFAULT_NOX_PALETTE,
    normalizeAmbientIntensity,
    normalizeWorkDetailStyle,
    resolveAmbientPalette,
    type NoxAmbientIntensity,
    type WorkDetailStyle,
  } from '../lib/noxAmbient';
  import {
    computeFetchIntervalDays,
    computeMissingChaptersCount,
    computeMissingGapBetween,
    detectDuplicateChaptersSmart,
    formatChapterNumber,
    formatDurationSeconds,
    formatEpisodeNumber,
    normalizeChapterList,
    resolveNextChapterToRead,
    sanitizeSynopsisText,
    seasonLabel,
    type ChSortMode,
    type NormalizedChapter,
    type WorkMediaType,
  } from '../lib/workDetailChapters';
  import {
    buildWorkDetailKey,
    createAsyncGuard,
    DEFAULT_WORK_DETAIL_PREFS,
    invertVisibleSelection,
    mergeWorkDetailPrefs,
    selectAfterKey,
    selectBeforeKey,
    selectRangeKeys,
    type ChBmFilter,
    type ChDisplayMode,
    type ChDlFilter,
    type ChReadFilter,
    type ChTrFilter,
    type WorkDetailPrefs,
  } from '../lib/workDetailState';
  import ChapterDownloadButton from './ChapterDownloadButton.svelte';
  import Icon from './Icon.svelte';
  import StatusState from './StatusState.svelte';
  import VirtualChapterList from './VirtualChapterList.svelte';
  import WorkDetailCoverModal from './WorkDetailCoverModal.svelte';
  import WorkDetailNotesModal from './WorkDetailNotesModal.svelte';

  function portalToApp(node: HTMLElement) {
    const target = document.querySelector('.app') || document.body;
    target.appendChild(node);
    return {
      destroy() {
        node.remove();
      },
    };
  }

  interface Props {
    work: any;
    mediaTab: WorkMediaType;
    sourceId: string;
    sourcePkg: string;
    sourceName: string;
    sourceBaseUrl: string;
    sourceLang?: string;
    coverSrc: string;
    originalCoverUrl?: string;
    hasCustomCover?: boolean;
    onCoverError?: () => void;
    inLibrary: boolean;
    stableId?: string;
    categories?: string[];
    trackerCount?: number;
    hideMissingChapters?: boolean;
    chapters: any[];
    detailsLoading: boolean;
    chaptersError: FriendlyError | null;
    chapterFilter: string;
    chapterSortAsc: boolean;
    lastReadChapterUrl?: string;
    recommendations?: any[];
    relatedWorks?: any[];
    detailStyle?: WorkDetailStyle;
    noxAmbientEnabled?: boolean;
    noxAmbientIntensity?: NoxAmbientIntensity;
    dateFormatPrefs?: DateFormatPrefs;
    locale?: string;
    onBack: () => void;
    onToggleLibrary: () => void | Promise<void>;
    onChangeCategory?: (category: string) => Promise<void>;
    onEditMetadata?: (patch: {
      title: string;
      author: string;
      artist?: string;
      category: string;
      description?: string;
      genres?: string;
      status?: number;
    }) => Promise<void>;
    onMigrate?: () => void;
    onOpenTracker: () => void;
    onOpenWebView: () => void;
    onOpenWebViewExternal: () => void;
    onOpenChapter: (ch: any) => void;
    onDownloadChapter: (ch: any) => void;
    onDownloadBatch?: (chs: any[]) => void;
    onBatchTranslateChapters?: (chs: any[]) => void;
    onDeleteDownloadsBatch?: (chs: any[]) => Promise<void>;
    batchTranslateStatus?: { running: boolean; done: number; total: number; current: string } | null;
    onCancelBatchTranslate?: () => void;
    onUploadTelegramCloud?: (ch: any) => void;
    onTagSearch?: (tag: string) => void;
    onAuthorSearch?: (author: string) => void;
    onRefresh: () => void;
    onFilterChange: (v: string) => void;
    onToggleSort: () => void;
    onSelectRecommendation?: (item: any) => void;
    onCoverChanged?: (payload: any) => void;
    onIntervalChange?: (days: number | null) => void;
    onNotify: (msg: string, kind?: 'ok' | 'err' | 'info') => void;
    webViewDisabledReason?: string;
    intervalDisabledReason?: string;
    streamOptions?: any[];
    streamOptionsLoading?: boolean;
    streamOptionsForLabel?: string;
    onPlayStreamOption?: (s: any) => void;
    onDownloadStreamOption?: (s: any) => void;
    onRefreshStreamOptions?: () => void;
  }

  let {
    work,
    mediaTab,
    sourceId,
    sourcePkg,
    sourceName,
    sourceBaseUrl,
    sourceLang = '',
    coverSrc,
    originalCoverUrl = '',
    hasCustomCover = false,
    onCoverError,
    inLibrary,
    stableId = '',
    categories = [],
    trackerCount = 0,
    hideMissingChapters = false,
    chapters,
    detailsLoading,
    chaptersError,
    chapterFilter,
    chapterSortAsc,
    lastReadChapterUrl = '',
    recommendations = [],
    relatedWorks = [],
    detailStyle = 'nox',
    noxAmbientEnabled = true,
    noxAmbientIntensity = 'medium',
    dateFormatPrefs = { dateFormat: '', timeFormat: 'FOLLOW_LANGUAGE', relativeTime: true, locale: 'pt-BR' },
    locale = 'pt-BR',
    onBack: _onBack,
    onToggleLibrary,
    onChangeCategory,
    onEditMetadata,
    onMigrate,
    onOpenTracker,
    onOpenWebView,
    onOpenWebViewExternal,
    onOpenChapter,
    onDownloadChapter,
    onDownloadBatch,
    onBatchTranslateChapters,
    onDeleteDownloadsBatch,
    batchTranslateStatus = null,
    onCancelBatchTranslate,
    onUploadTelegramCloud,
    onTagSearch,
    onAuthorSearch,
    onRefresh,
    onFilterChange,
    onToggleSort,
    onSelectRecommendation,
    onCoverChanged,
    onIntervalChange,
    onNotify,
    webViewDisabledReason = '',
    intervalDisabledReason = '',
    streamOptions = [],
    streamOptionsLoading = false,
    streamOptionsForLabel = '',
    onPlayStreamOption,
    onDownloadStreamOption,
    onRefreshStreamOptions,
  }: Props = $props();

  const isEpisodeMedia = $derived(mediaTab === 'anime' || mediaTab === 'streaming');
  const isNovel = $derived(mediaTab === 'novel');
  const effectiveSourcePkg = $derived((sourcePkg || '').trim() || 'local');
  const workDetailKey = $derived(buildWorkDetailKey(mediaTab, effectiveSourcePkg, work?.url || ''));
  const bookmarkSettingKey = $derived(work?.url ? `chapter.bookmarks.${effectiveSourcePkg}|${work.url}` : '');
  const isLocalWork = $derived(sourceId === 'local' || sourceId === '0' || !sourcePkg);
  const isMovieWithoutEpisodes = $derived(
    mediaTab === 'streaming' &&
      !detailsLoading &&
      !chaptersError &&
      chapters.length === 0 &&
      /movie|filme/i.test(String(work?.type || work?.mediaKind || ''))
  );

  // Guard all async effects so rapid work switching never overwrites the current work
  const bundleGuard = createAsyncGuard();
  const ambientGuard = createAsyncGuard();

  // Ephemeral UI states (all reset cleanly whenever workDetailKey changes)
  let synopsisExpanded = $state(false);
  let coverLightboxOpen = $state(false);
  let notesModalOpen = $state(false);
  let showIntervalDialog = $state(false);
  let showEditMetaDialog = $state(false);
  let showMoreMenu = $state(false);
  let showBatchDlMenu = $state(false);
  let showCategoryModal = $state(false);
  let showRemoveConfirm = $state(false);
  let chapterFilterModalOpen = $state(false);
  let chapterFilterTab = $state<'filter' | 'sort' | 'display'>('filter');
  let activeTagMenu = $state<string | null>(null);
  let rowMenuKey = $state<string | null>(null);
  let rowMenuPos = $state<{ x: number; y: number } | null>(null);
  let confirmDeleteTrOpen = $state(false);
  let confirmDeleteDlOpen = $state(false);
  let deleteTrBusy = $state(false);
  let deleteDlBusy = $state(false);
  let libraryBusy = $state(false);
  let batchReadBusy = $state(false);
  let editMetaBusy = $state(false);
  let expandedSummaryKeys = $state<Record<string, boolean>>({});
  let collapsedSeasons = $state<Record<string, boolean>>({});

  // Persisted per-work states
  let workNotes = $state('');
  let customMetaOverride = $state<{ artist?: string; description?: string; genres?: string; status?: number } | null>(null);
  let customIntervalDays = $state<number | null>(null);
  let readMap = $state<Record<string, boolean>>({});
  let progressMeta = $state<Record<string, any>>({});
  let bookmarkSet = $state<string[]>([]);
  let translatedInfo = $state<Record<string, { bytes: number; filesCount: number }>>({});
  let globalDefaults = $state<Partial<WorkDetailPrefs>>({});
  let perWorkPrefs = $state<WorkDetailPrefs>({ ...DEFAULT_WORK_DETAIL_PREFS });
  let swipeStartAction = $state<'toggle_read' | 'toggle_bookmark' | 'download' | 'disabled'>('toggle_read');
  let swipeEndAction = $state<'toggle_read' | 'toggle_bookmark' | 'download' | 'disabled'>('toggle_bookmark');

  // Selection state
  let selectMode = $state(false);
  let selectedUrls = $state<Record<string, boolean>>({});
  let lastSelectAnchorKey = $state<string | null>(null);

  // Edit metadata fields
  let editMetaTitle = $state('');
  let editMetaAuthor = $state('');
  let editMetaArtist = $state('');
  let editMetaCategory = $state('Default');
  let editMetaDesc = $state('');
  let editMetaGenres = $state('');
  let editMetaStatus = $state(0);

  // Cover & detail style state
  let coverBroken = $state(false);
  let coverLoaded = $state(false);
  let coverFallbackFull = $state('');
  let coverAspectClass = $state<'portrait' | 'landscape' | 'square'>('portrait');
  let localDetailStyle = $state<WorkDetailStyle | null>(null);
  let lastDetailStyleProp = $state<WorkDetailStyle | null>(null);
  let heroEl = $state<HTMLDivElement | null>(null);
  let shellEl = $state<HTMLDivElement | null>(null);
  let leftPaneEl = $state<HTMLElement | null>(null);
  let effW = $state(1280);
  let effH = $state(720);
  const isTwoCol = $derived(effW >= 1100 && effH >= 600);
  const isShortEff = $derived(isTwoCol && effH <= 780);
  const isSingleCompactH = $derived(!isTwoCol && effH <= 680);
  let leftPaneOverflowBottom = $state(false);
  let pullPx = $state(0);
  let touchPullActive = false;
  let touchStartY = 0;

  function updateEffectiveViewport() {
    if (typeof window === 'undefined') return;
    const zRaw = parseFloat(getComputedStyle(document.documentElement).zoom || '1');
    const z = Number.isFinite(zRaw) && zRaw > 0.2 ? zRaw : 1;
    effW = (window.innerWidth || 1280) / z;
    effH = (window.innerHeight || 720) / z;
  }

  function updateLeftPaneOverflow() {
    const el = leftPaneEl;
    if (!el || !isTwoCol) {
      leftPaneOverflowBottom = false;
      return;
    }
    leftPaneOverflowBottom = el.scrollHeight > el.clientHeight + 4 && el.scrollTop + el.clientHeight < el.scrollHeight - 4;
  }

  $effect(() => {
    if (typeof window === 'undefined') return;
    const onResize = () => {
      updateEffectiveViewport();
      requestAnimationFrame(updateLeftPaneOverflow);
    };
    const onPref = (ev: Event) => {
      const k = (ev as CustomEvent)?.detail?.key;
      if (!k || k === 'ui.scaleMode' || k === 'ui.workDetailStyle' || k === 'ui.navPosition') {
        requestAnimationFrame(() => {
          updateEffectiveViewport();
          requestAnimationFrame(updateLeftPaneOverflow);
        });
      }
    };
    updateEffectiveViewport();
    window.addEventListener('resize', onResize);
    window.addEventListener('nox-appearance-pref-changed', onPref);
    return () => {
      window.removeEventListener('resize', onResize);
      window.removeEventListener('nox-appearance-pref-changed', onPref);
    };
  });

  $effect(() => {
    const el = leftPaneEl;
    void isTwoCol;
    void synopsisExpanded;
    void workDetailKey;
    void workNotes;
    if (!el || typeof ResizeObserver === 'undefined') {
      requestAnimationFrame(updateLeftPaneOverflow);
      return;
    }
    const ro = new ResizeObserver(() => requestAnimationFrame(updateLeftPaneOverflow));
    ro.observe(el);
    if (heroEl) ro.observe(heroEl);
    requestAnimationFrame(updateLeftPaneOverflow);
    return () => ro.disconnect();
  });

  // Keep detailStyle synced whenever Settings updates the prop
  $effect(() => {
    const incoming = normalizeWorkDetailStyle(detailStyle);
    if (lastDetailStyleProp !== null && incoming !== lastDetailStyleProp) {
      localDetailStyle = null;
    }
    lastDetailStyleProp = incoming;
  });
  const activeDetailStyle = $derived<WorkDetailStyle>(localDetailStyle ?? normalizeWorkDetailStyle(detailStyle));
  const styleLabel = $derived(
    activeDetailStyle === 'nox'
      ? 'Nox Original'
      : activeDetailStyle === 'cinematic'
        ? 'Cinematográfico'
        : activeDetailStyle === 'centered'
          ? 'Centralizado'
          : 'Compacto'
  );
  function cycleDetailStyle() {
    const order: WorkDetailStyle[] = ['nox', 'cinematic', 'centered', 'compact'];
    const next = order[(order.indexOf(activeDetailStyle) + 1) % order.length];
    localDetailStyle = next;
    invoke('set_app_setting', { key: 'ui.workDetailStyle', valueJson: JSON.stringify(next) }).catch(() => {});
    window.dispatchEvent(new CustomEvent('nox-appearance-pref-changed', { detail: { key: 'ui.workDetailStyle', value: next } }));
    onNotify(`Estilo: ${next === 'nox' ? 'Nox Original' : next === 'cinematic' ? 'Cinematográfico' : next === 'centered' ? 'Centralizado' : 'Compacto'}`, 'info');
  }

  // Expose overlay dismissal hook so App.svelte's capture-phase Escape closes strictly the top modal/menu/selection!
  export function hasOpenOverlay(): boolean {
    return Boolean(
      coverLightboxOpen ||
        notesModalOpen ||
        chapterFilterModalOpen ||
        confirmDeleteDlOpen ||
        confirmDeleteTrOpen ||
        showEditMetaDialog ||
        showIntervalDialog ||
        showCategoryModal ||
        showRemoveConfirm ||
        showMoreMenu ||
        showBatchDlMenu ||
        activeTagMenu !== null ||
        rowMenuKey !== null ||
        selectMode
    );
  }
  export function dismissOverlay(): boolean {
    if (rowMenuKey !== null) { rowMenuKey = null; rowMenuPos = null; return true; }
    if (activeTagMenu !== null) { activeTagMenu = null; return true; }
    if (showMoreMenu) { showMoreMenu = false; return true; }
    if (showBatchDlMenu) { showBatchDlMenu = false; return true; }
    if (coverLightboxOpen) { coverLightboxOpen = false; return true; }
    if (notesModalOpen) { notesModalOpen = false; return true; }
    if (showRemoveConfirm) { showRemoveConfirm = false; return true; }
    if (showCategoryModal) { showCategoryModal = false; return true; }
    if (confirmDeleteDlOpen) { confirmDeleteDlOpen = false; return true; }
    if (confirmDeleteTrOpen) { confirmDeleteTrOpen = false; return true; }
    if (showEditMetaDialog) { showEditMetaDialog = false; return true; }
    if (showIntervalDialog) { showIntervalDialog = false; return true; }
    if (chapterFilterModalOpen) { chapterFilterModalOpen = false; return true; }
    if (selectMode) { clearSelection(); return true; }
    return false;
  }

  // Reset all work-scoped transient state immediately on work switch (zero flash of previous work!)
  let prevWorkKey = '';
  $effect(() => {
    const key = workDetailKey;
    if (key !== prevWorkKey) {
      prevWorkKey = key;
      synopsisExpanded = false;
      coverLightboxOpen = false;
      notesModalOpen = false;
      showIntervalDialog = false;
      showEditMetaDialog = false;
      showMoreMenu = false;
      showBatchDlMenu = false;
      showCategoryModal = false;
      showRemoveConfirm = false;
      chapterFilterModalOpen = false;
      activeTagMenu = null;
      rowMenuKey = null;
      rowMenuPos = null;
      confirmDeleteDlOpen = false;
      confirmDeleteTrOpen = false;
      expandedSummaryKeys = {};
      collapsedSeasons = {};
      selectMode = false;
      selectedUrls = {};
      lastSelectAnchorKey = null;
      workNotes = '';
      customMetaOverride = null;
      customIntervalDays = null;
      readMap = {};
      progressMeta = {};
      bookmarkSet = [];
      translatedInfo = {};
      coverBroken = false;
      coverLoaded = false;
      coverFallbackFull = '';
      coverAspectClass = 'portrait';
      perWorkPrefs = mergeWorkDetailPrefs(globalDefaults, null);
    }
  });

  function normQuickAction(raw: unknown, fallback: 'toggle_read' | 'toggle_bookmark' | 'download' | 'disabled') {
    const s = String(raw ?? '').trim().toLowerCase();
    if (s === 'toggle_read' || s === 'toggleread') return 'toggle_read';
    if (s === 'toggle_bookmark' || s === 'togglebookmark') return 'toggle_bookmark';
    if (s === 'download') return 'download';
    if (s === 'disabled' || s === 'none') return 'disabled';
    return fallback;
  }

  // Load global library defaults via targeted single-key reads (no heavy get_all_app_settings scan!)
  function applyLibPrefKey(key: string, val: any) {
    if (key === 'library.defaultChapterFilterRead' && (val === 'all' || val === 'unread' || val === 'read')) {
      globalDefaults = { ...globalDefaults, filterRead: val };
    } else if (key === 'library.defaultChapterFilterDownloaded' && (val === 'all' || val === 'downloaded' || val === 'not_downloaded')) {
      globalDefaults = { ...globalDefaults, filterDl: val };
    } else if (key === 'library.defaultChapterFilterBookmarked' && (val === 'all' || val === 'bookmarked' || val === 'not_bookmarked')) {
      globalDefaults = { ...globalDefaults, filterBm: val };
    } else if (key === 'library.defaultChapterSortMode' && (val === 'source' || val === 'number' || val === 'upload_date' || val === 'alphabetical')) {
      globalDefaults = { ...globalDefaults, sortMode: val };
    } else if (key === 'library.defaultChapterDisplayMode' && (val === 'name' || val === 'number')) {
      globalDefaults = { ...globalDefaults, displayMode: val };
    } else if (key === 'library.defaultChapterSortAsc' && typeof val === 'boolean') {
      globalDefaults = { ...globalDefaults, sortAsc: val };
    } else if (key === 'library.swipeStartAction') {
      swipeStartAction = normQuickAction(val, 'toggle_read');
    } else if (key === 'library.swipeEndAction') {
      swipeEndAction = normQuickAction(val, 'toggle_bookmark');
    }
  }

  $effect(() => {
    const keys = [
      'library.defaultChapterFilterRead',
      'library.defaultChapterFilterDownloaded',
      'library.defaultChapterFilterBookmarked',
      'library.defaultChapterSortMode',
      'library.defaultChapterDisplayMode',
      'library.defaultChapterSortAsc',
      'library.swipeStartAction',
      'library.swipeEndAction',
    ];
    Promise.all(
      keys.map((k) =>
        invoke<string | null>('get_app_setting', { key: k })
          .then((raw) => {
            if (raw !== null && raw !== undefined) {
              try { applyLibPrefKey(k, JSON.parse(raw)); } catch {}
            }
          })
          .catch(() => {})
      )
    );
    const onLibPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key) applyLibPrefKey(key, value);
    };
    window.addEventListener('nox-library-pref-changed', onLibPref);
    return () => window.removeEventListener('nox-library-pref-changed', onLibPref);
  });

  // Single-IPC state bundle fetch (guarded against stale responses on fast work switch!)
  function refreshBundle(includeTranslations = true) {
    const mUrl = work?.url || '';
    if (!mUrl) return;
    const token = bundleGuard.next();
    const chNames = includeTranslations && !isEpisodeMedia ? chapters.map((c) => String(c?.name || '')).filter(Boolean) : [];
    invoke<string | null>('get_app_setting', { key: `work.customMeta.${workDetailKey}` })
      .then((raw) => {
        if (!bundleGuard.isCurrent(token) || !raw) return;
        try {
          const parsed = JSON.parse(raw);
          if (parsed && typeof parsed === 'object') customMetaOverride = parsed;
        } catch {}
      })
      .catch(() => {});
    invoke<any>('get_work_detail_state_bundle', {
      contentType: mediaTab,
      sourcePkg: effectiveSourcePkg,
      mangaUrl: mUrl,
      workTitle: includeTranslations && !isEpisodeMedia ? String(work?.title || '') : null,
      chapters: chNames.length > 0 ? chNames : null,
    })
      .then((bundle) => {
        if (!bundleGuard.isCurrent(token) || !bundle) return;
        const nextRead: Record<string, boolean> = {};
        const nextMeta: Record<string, any> = {};
        for (const r of Array.isArray(bundle.progress) ? bundle.progress : []) {
          if (r?.chapterUrl) {
            nextRead[r.chapterUrl] = Boolean(r.completed);
            nextMeta[r.chapterUrl] = r;
          }
        }
        readMap = nextRead;
        progressMeta = nextMeta;
        bookmarkSet = Array.isArray(bundle.bookmarks) ? bundle.bookmarks.map(String) : [];
        workNotes = typeof bundle.notes === 'string' ? bundle.notes : '';
        if (bundle.detailPrefs && typeof bundle.detailPrefs === 'object') {
          perWorkPrefs = mergeWorkDetailPrefs(globalDefaults, bundle.detailPrefs);
        } else {
          perWorkPrefs = mergeWorkDetailPrefs(globalDefaults, { sortAsc: chapterSortAsc });
        }
        if (typeof bundle.fetchIntervalDays === 'number' && bundle.fetchIntervalDays > 0) {
          customIntervalDays = bundle.fetchIntervalDays;
          onIntervalChange?.(bundle.fetchIntervalDays);
        } else if (bundle.fetchIntervalDays === null) {
          customIntervalDays = null;
          onIntervalChange?.(null);
        }
        if (includeTranslations && Array.isArray(bundle.translatedChapters)) {
          const nextTr: Record<string, { bytes: number; filesCount: number }> = {};
          for (const r of bundle.translatedChapters) {
            if (r?.chapter) {
              nextTr[r.chapter] = { bytes: Number(r.bytes || 0), filesCount: Number(r.filesCount || 0) };
            }
          }
          translatedInfo = nextTr;
        }
      })
      .catch(() => {});
  }

  $effect(() => {
    void workDetailKey;
    void chapters.length;
    refreshBundle(true);
  });

  function persistPerWorkPrefs(patch: Partial<WorkDetailPrefs>) {
    const next: WorkDetailPrefs = { ...perWorkPrefs, ...patch };
    perWorkPrefs = next;
    if (work?.url) {
      invoke('set_work_detail_prefs', { workKey: workDetailKey, prefs: next }).catch(() => {});
    }
  }

  function applyCurrentPrefsAsDefault() {
    invoke('set_app_setting', { key: 'library.defaultChapterFilterRead', valueJson: JSON.stringify(perWorkPrefs.filterRead) }).catch(() => {});
    invoke('set_app_setting', { key: 'library.defaultChapterFilterDownloaded', valueJson: JSON.stringify(perWorkPrefs.filterDl) }).catch(() => {});
    invoke('set_app_setting', { key: 'library.defaultChapterFilterBookmarked', valueJson: JSON.stringify(perWorkPrefs.filterBm) }).catch(() => {});
    invoke('set_app_setting', { key: 'library.defaultChapterSortMode', valueJson: JSON.stringify(perWorkPrefs.sortMode) }).catch(() => {});
    invoke('set_app_setting', { key: 'library.defaultChapterDisplayMode', valueJson: JSON.stringify(perWorkPrefs.displayMode) }).catch(() => {});
    invoke('set_app_setting', { key: 'library.defaultChapterSortAsc', valueJson: JSON.stringify(perWorkPrefs.sortAsc) }).catch(() => {});
    globalDefaults = { ...perWorkPrefs };
    onNotify('Padrão de exibição atualizado para novas obras.', 'ok');
  }

  function resetChapterFilters() {
    const cleared: WorkDetailPrefs = { ...DEFAULT_WORK_DETAIL_PREFS };
    perWorkPrefs = cleared;
    if (work?.url) {
      invoke('set_work_detail_prefs', { workKey: workDetailKey, prefs: cleared }).catch(() => {});
    }
    onFilterChange('');
  }

  // Cover & Nox Ambient palette (with stale guard so delayed palette never flashes wrong work!)
  function toFullCoverUrl(url: string): string {
    if (!url) return '';
    return url
      .replace('noxthumb://localhost/', 'noxcover://localhost/')
      .replace('noxthumb.localhost/', 'noxcover.localhost/')
      .replace(/^noxthumb:\/\//i, 'noxcover://');
  }
  $effect(() => {
    void coverSrc;
    coverBroken = false;
    coverLoaded = false;
    coverFallbackFull = '';
  });
  const effectiveCoverSrc = $derived(coverFallbackFull || toFullCoverUrl(coverSrc));
  const bannerUrl = $derived(String(work?.bannerUrl || work?.backdropUrl || work?.background || '').trim());

  $effect(() => {
    const el = heroEl;
    const url = effectiveCoverSrc;
    const enabled = noxAmbientEnabled;
    const intensity = normalizeAmbientIntensity(noxAmbientIntensity);
    if (!el) return;
    const token = ambientGuard.next();
    if (!enabled) {
      applyAmbientCssVars(el, DEFAULT_NOX_PALETTE, false, intensity);
      return;
    }
    const lite = typeof document !== 'undefined' && document.documentElement.dataset.noxPerfLite === 'true';
    applyAmbientCssVars(el, DEFAULT_NOX_PALETTE, true, intensity, lite);
    resolveAmbientPalette(url).then((pal) => {
      if (!ambientGuard.isCurrent(token)) return;
      const isLite = typeof document !== 'undefined' && document.documentElement.dataset.noxPerfLite === 'true';
      applyAmbientCssVars(el, pal, true, intensity, isLite);
    });
  });

  // Normalized chapters (fixes anime episodeNumber, Season 0, unnumbered extras, title numbers like "86"!)
  const normalizedChapters = $derived<NormalizedChapter[]>(
    normalizeChapterList(chapters, String(work?.title || ''), mediaTab)
  );
  const duplicateChapterKeys = $derived(detectDuplicateChaptersSmart(normalizedChapters, String(work?.title || '')));
  const hasDuplicateChapters = $derived(duplicateChapterKeys.size > 0);

  const availableScanlators = $derived(
    Array.from(new Set(normalizedChapters.map((c) => c.scanlator).filter(Boolean))).sort((a, b) => a.localeCompare(b))
  );
  const availableSeasons = $derived.by(() => {
    if (!isEpisodeMedia) return [] as Array<{ key: string; label: string; count: number }>;
    const counts = new Map<string, { label: string; order: number; count: number }>();
    for (const c of normalizedChapters) {
      const k = c.season === null ? 'none' : String(c.season);
      const cur = counts.get(k);
      if (cur) cur.count++;
      else counts.set(k, { label: seasonLabel(c.season), order: c.season === null ? 9999 : c.season === 0 ? 9998 : c.season, count: 1 });
    }
    if (counts.size <= 1) return [];
    return Array.from(counts.entries())
      .sort((a, b) => a[1].order - b[1].order)
      .map(([key, v]) => ({ key, label: v.label, count: v.count }));
  });

  const activeChapterFilterCount = $derived(
    (perWorkPrefs.filterRead !== 'all' ? 1 : 0) +
      (perWorkPrefs.filterDl !== 'all' ? 1 : 0) +
      (perWorkPrefs.filterBm !== 'all' ? 1 : 0) +
      (perWorkPrefs.filterTr !== 'all' ? 1 : 0) +
      (perWorkPrefs.filterScanlator !== 'all' ? 1 : 0) +
      (perWorkPrefs.filterSeason !== 'all' ? 1 : 0) +
      (perWorkPrefs.hideDuplicates ? 1 : 0) +
      (perWorkPrefs.sortMode !== 'source' ? 1 : 0) +
      (perWorkPrefs.displayMode !== 'name' ? 1 : 0)
  );
  const hasFilterPredicate = $derived(
    Boolean(chapterFilter.trim()) ||
      perWorkPrefs.filterRead !== 'all' ||
      perWorkPrefs.filterDl !== 'all' ||
      perWorkPrefs.filterBm !== 'all' ||
      perWorkPrefs.filterTr !== 'all' ||
      perWorkPrefs.filterScanlator !== 'all' ||
      perWorkPrefs.filterSeason !== 'all' ||
      perWorkPrefs.hideDuplicates
  );

  function getDownloadState(ch: NormalizedChapter) {
    return downloadStore.getForItem(mediaTab, sourceId, work?.title || '', ch.name || '', ch.url);
  }
  function isChapterDownloaded(ch: NormalizedChapter): boolean {
    return Boolean(ch.localPath || getDownloadState(ch)?.status === 'done');
  }
  function isChapterRead(ch: NormalizedChapter): boolean {
    return Boolean(readMap[ch.url] ?? ch.raw?.read);
  }
  function isChapterBookmarked(ch: NormalizedChapter): boolean {
    return bookmarkSet.includes(ch.url) || Boolean(ch.raw?.bookmark);
  }

  function formatChapterTitle(ch: NormalizedChapter): string {
    if (perWorkPrefs.displayMode === 'number' && ch.chapterNumber >= 0) {
      if (isEpisodeMedia) {
        return `Episódio ${formatEpisodeNumber(ch.chapterNumber, ch.name)}`;
      }
      return `Capítulo ${formatChapterNumber(ch.chapterNumber)}`;
    }
    return ch.name;
  }

  const filteredChapters = $derived.by(() => {
    const q = chapterFilter.trim().toLowerCase();
    const list = normalizedChapters.filter((c) => {
      if (q && !c.name.toLowerCase().includes(q) && !c.scanlator.toLowerCase().includes(q)) return false;
      if (perWorkPrefs.filterRead === 'read' && !isChapterRead(c)) return false;
      if (perWorkPrefs.filterRead === 'unread' && isChapterRead(c)) return false;
      if (perWorkPrefs.filterDl === 'downloaded' && !isChapterDownloaded(c)) return false;
      if (perWorkPrefs.filterDl === 'not_downloaded' && isChapterDownloaded(c)) return false;
      if (perWorkPrefs.filterBm === 'bookmarked' && !isChapterBookmarked(c)) return false;
      if (perWorkPrefs.filterBm === 'not_bookmarked' && isChapterBookmarked(c)) return false;
      if (perWorkPrefs.filterTr === 'translated' && !translatedInfo[c.name]) return false;
      if (perWorkPrefs.filterTr === 'not_translated' && translatedInfo[c.name]) return false;
      if (perWorkPrefs.filterScanlator !== 'all' && c.scanlator !== perWorkPrefs.filterScanlator) return false;
      if (perWorkPrefs.filterSeason !== 'all') {
        const sKey = c.season === null ? 'none' : String(c.season);
        if (sKey !== perWorkPrefs.filterSeason) return false;
      }
      if (perWorkPrefs.hideDuplicates && duplicateChapterKeys.has(c.uniqueKey)) return false;
      return true;
    });

    if (perWorkPrefs.sortMode === 'number') {
      const sorted = [...list].sort((a, b) => b.chapterNumber - a.chapterNumber);
      return perWorkPrefs.sortAsc ? sorted.reverse() : sorted;
    }
    if (perWorkPrefs.sortMode === 'upload_date') {
      const sorted = [...list].sort((a, b) => b.dateUpload - a.dateUpload);
      return perWorkPrefs.sortAsc ? sorted.reverse() : sorted;
    }
    if (perWorkPrefs.sortMode === 'alphabetical') {
      const sorted = [...list].sort((a, b) => a.name.localeCompare(b.name, locale, { numeric: true, sensitivity: 'base' }));
      return perWorkPrefs.sortAsc ? sorted : sorted.reverse();
    }
    return perWorkPrefs.sortAsc ? [...list].reverse() : list;
  });

  const filteredOrderedKeys = $derived(filteredChapters.map((c) => c.uniqueKey));
  const useSeasonGroups = $derived(
    isEpisodeMedia && perWorkPrefs.filterSeason === 'all' && availableSeasons.length > 1
  );
  type VirtualListEntry =
    | { kind: 'header'; key: string; seasonKey: string; label: string; total: number; watched: number; collapsed: boolean }
    | { kind: 'chapter'; key: string; ch: NormalizedChapter; chIdx: number };
  function toggleSeasonCollapsed(seasonKey: string) {
    collapsedSeasons = { ...collapsedSeasons, [seasonKey]: !collapsedSeasons[seasonKey] };
  }
  const virtualDisplayItems = $derived.by<VirtualListEntry[]>(() => {
    if (!useSeasonGroups) {
      return filteredChapters.map((ch, chIdx) => ({ kind: 'chapter', key: ch.uniqueKey, ch, chIdx }));
    }
    const groups = new Map<string, { label: string; order: number; entries: Array<{ ch: NormalizedChapter; chIdx: number }>; watched: number }>();
    filteredChapters.forEach((ch, chIdx) => {
      const sk = ch.season === null ? 'none' : String(ch.season);
      let g = groups.get(sk);
      if (!g) {
        g = {
          label: seasonLabel(ch.season),
          order: ch.season === null ? 9999 : ch.season === 0 ? 9998 : ch.season,
          entries: [],
          watched: 0,
        };
        groups.set(sk, g);
      }
      g.entries.push({ ch, chIdx });
      if (isChapterRead(ch)) g.watched++;
    });
    const out: VirtualListEntry[] = [];
    for (const [sk, g] of Array.from(groups.entries()).sort((a, b) => a[1].order - b[1].order)) {
      const collapsed = Boolean(collapsedSeasons[sk]);
      out.push({ kind: 'header', key: `hdr:${sk}`, seasonKey: sk, label: g.label, total: g.entries.length, watched: g.watched, collapsed });
      if (!collapsed) {
        for (const e of g.entries) {
          out.push({ kind: 'chapter', key: e.ch.uniqueKey, ch: e.ch, chIdx: e.chIdx });
        }
      }
    }
    return out;
  });
  const readCountDisplay = $derived(normalizedChapters.reduce((acc, c) => acc + (isChapterRead(c) ? 1 : 0), 0));
  const progressPct = $derived(normalizedChapters.length > 0 ? Math.min(100, Math.round((readCountDisplay / normalizedChapters.length) * 100)) : 0);
  const missingTotal = $derived(hideMissingChapters ? 0 : computeMissingChaptersCount(normalizedChapters));
  const nextToRead = $derived(resolveNextChapterToRead(normalizedChapters, readMap, progressMeta, lastReadChapterUrl));

  // Metadata display helpers (never invent fields that don't exist!)
  const effectiveArtist = $derived(customMetaOverride?.artist !== undefined ? customMetaOverride.artist : String(work?.artist || ''));
  const effectiveStatusCode = $derived(
    customMetaOverride?.status !== undefined ? Number(customMetaOverride.status) : Number(work?.status || 0)
  );
  const statusLabel = $derived(
    effectiveStatusCode === 1
      ? 'Em andamento'
      : effectiveStatusCode === 2
        ? 'Concluído'
        : effectiveStatusCode === 3
          ? 'Licenciado'
          : effectiveStatusCode === 4
            ? 'Encerrado'
            : effectiveStatusCode === 5
              ? 'Cancelado'
              : effectiveStatusCode === 6
                ? 'Hiato'
                : typeof work?.showStatus === 'string' && work.showStatus.trim()
                  ? work.showStatus === 'Ongoing'
                    ? 'Em andamento'
                    : work.showStatus === 'Completed'
                      ? 'Concluído'
                      : work.showStatus
                  : 'Desconhecido'
  );
  const displaySourceName = $derived.by(() => {
    const sn = (sourceName || '').trim();
    if (!sn) return '';
    return /^Fonte\s*-?\d+$/.test(sn) || /^-?\d{6,}$/.test(sn) ? 'Fonte externa' : sn;
  });
  const fetchIntervalLabel = $derived.by(() => {
    if (customIntervalDays !== null && customIntervalDays > 0) {
      return formatCount(customIntervalDays, 'dia', 'dias', locale);
    }
    const autoDays = computeFetchIntervalDays(normalizedChapters);
    return autoDays === null ? 'N/A' : formatCount(autoDays, 'dia', 'dias', locale);
  });
  const cleanSynopsis = $derived(
    sanitizeSynopsisText(
      customMetaOverride?.description !== undefined ? customMetaOverride.description : (work?.description || work?.plot || '')
    )
  );
  const altTitles = $derived.by(() => {
    const raw = work?.altTitles ?? work?.alternativeTitles ?? work?.originalTitle;
    if (Array.isArray(raw)) return raw.map((x) => String(x || '').trim()).filter((x) => x && x !== work?.title);
    if (typeof raw === 'string' && raw.trim() && raw.trim() !== work?.title) return [raw.trim()];
    return [];
  });
  const genreList = $derived.by(() => {
    const raw = customMetaOverride?.genres !== undefined ? customMetaOverride.genres : (work?.genre ?? work?.genres ?? work?.tags);
    if (Array.isArray(raw)) return raw.map((x) => String(x || '').trim()).filter(Boolean);
    if (typeof raw === 'string') return raw.split(',').map((g) => g.trim()).filter(Boolean);
    return [];
  });
  const extraMetaRows = $derived.by(() => {
    const rows: Array<{ label: string; value: string }> = [];
    const add = (label: string, val: unknown) => {
      const s = Array.isArray(val) ? val.filter(Boolean).join(', ') : String(val ?? '').trim();
      if (s && s !== 'null' && s !== 'undefined' && s !== '0') rows.push({ label, value: s });
    };
    add('Estúdio', work?.studio);
    add('Direção', work?.director);
    add('Editora', work?.publisher);
    add('Ano', work?.year || work?.releaseInfo);
    add('Classificação', work?.contentRating || work?.rating);
    add('Avaliação', work?.score ? `★ ${Number(work.score).toFixed(1)}` : work?.imdbRating ? `★ ${work.imdbRating}` : '');
    if (work?.duration) {
      add('Duração', `${work.duration} min`);
    } else if (work?.runtime) {
      const rt = String(work.runtime).trim();
      if (/^\d|\b(min|mins|hr|h|sec|seg)\b/i.test(rt)) {
        add('Duração', rt);
      } else if (isNovel) {
        add('Motor', rt);
      }
    }
    add('País / Origem', work?.country || work?.origin);
    add('Elenco', work?.cast);
    return rows;
  });

  // Selection helpers
  const selectedChapters = $derived(normalizedChapters.filter((c) => selectedUrls[c.uniqueKey]));
  const selectedTranslatedChapters = $derived(selectedChapters.filter((c) => Boolean(translatedInfo[c.name])));
  const selectedDownloadedChapters = $derived(selectedChapters.filter((c) => getDownloadState(c)?.status === 'done'));
  const selectedTranslatedBytes = $derived(
    selectedTranslatedChapters.reduce((acc, c) => acc + (translatedInfo[c.name]?.bytes || 0), 0)
  );
  const quickActions = $derived.by(() => {
    const raw = [swipeStartAction, swipeEndAction].filter((a) => a !== 'disabled');
    return Array.from(new Set(raw));
  });

  function clearSelection() {
    selectedUrls = {};
    selectMode = false;
    lastSelectAnchorKey = null;
  }

  function handleSelectToggle(ch: NormalizedChapter, shiftKey = false) {
    if (shiftKey && lastSelectAnchorKey) {
      selectedUrls = selectRangeKeys(filteredOrderedKeys, lastSelectAnchorKey, ch.uniqueKey, selectedUrls, true);
    } else {
      selectedUrls = { ...selectedUrls, [ch.uniqueKey]: !selectedUrls[ch.uniqueKey] };
      lastSelectAnchorKey = ch.uniqueKey;
    }
  }

  function selectAllVisible() {
    const next: Record<string, boolean> = {};
    for (const c of filteredChapters) next[c.uniqueKey] = true;
    selectedUrls = next;
  }
  function invertSelection() {
    selectedUrls = invertVisibleSelection(filteredOrderedKeys, selectedUrls);
  }
  function selectOnlyTranslated() {
    const next: Record<string, boolean> = {};
    for (const c of filteredChapters) {
      if (translatedInfo[c.name]) next[c.uniqueKey] = true;
    }
    selectedUrls = next;
  }

  // Confirmed backend mutations (never claim success before confirmation or during Incognito!)
  async function toggleChapterRead(ch: NormalizedChapter) {
    if (!ch.url || !work?.url) return;
    const nextVal = !isChapterRead(ch);
    const prevRead = readMap[ch.url];
    readMap = { ...readMap, [ch.url]: nextVal };
    const existing = progressMeta[ch.url];
    const progress = {
      contentType: mediaTab,
      sourcePkg: effectiveSourcePkg,
      mangaUrl: work.url,
      chapterUrl: ch.url,
      chapterName: ch.name,
      pageIndex: nextVal ? Number(existing?.pageIndex ?? 0) : 0,
      positionSec: nextVal ? Number(existing?.positionSec ?? 0) : 0,
      durationSec: Number(existing?.durationSec ?? ch.durationSec ?? 0),
      completed: nextVal,
      readAt: new Date().toISOString(),
    };
    try {
      const res = await invoke<{ persisted: boolean; incognitoSkipped: boolean }>('set_chapter_read_state', { progress });
      if (res?.incognitoSkipped) {
        onNotify('Modo anônimo ativo: status alterado apenas nesta sessão.', 'info');
      } else {
        progressMeta = { ...progressMeta, [ch.url]: progress };
        onNotify(
          nextVal
            ? isEpisodeMedia
              ? 'Marcado como assistido.'
              : 'Marcado como lido.'
            : isEpisodeMedia
              ? 'Marcado como não assistido.'
              : 'Marcado como não lido.',
          'ok'
        );
      }
    } catch (e) {
      readMap = { ...readMap, [ch.url]: Boolean(prevRead) };
      onNotify(typeof e === 'string' ? e : 'Erro ao atualizar status.', 'err');
    }
  }

  async function batchSetRead(targets: NormalizedChapter[], completed: boolean) {
    if (targets.length === 0 || !work?.url || batchReadBusy) return;
    batchReadBusy = true;
    const now = new Date().toISOString();
    const items = targets.map((ch) => ({
      contentType: mediaTab,
      sourcePkg: effectiveSourcePkg,
      mangaUrl: work.url,
      chapterUrl: ch.url,
      chapterName: ch.name,
      pageIndex: completed ? Number(progressMeta[ch.url]?.pageIndex ?? 0) : 0,
      positionSec: completed ? Number(progressMeta[ch.url]?.positionSec ?? 0) : 0,
      durationSec: Number(progressMeta[ch.url]?.durationSec ?? ch.durationSec ?? 0),
      completed,
      readAt: now,
    }));
    const prevMap = { ...readMap };
    const nextMap = { ...readMap };
    for (const ch of targets) nextMap[ch.url] = completed;
    readMap = nextMap;
    try {
      const res = await invoke<{ updated: number; incognitoSkipped: boolean }>('batch_set_chapters_read', { items });
      if (res?.incognitoSkipped) {
        onNotify('Modo anônimo ativo: alterações mantidas apenas nesta sessão.', 'info');
      } else {
        const nextMeta = { ...progressMeta };
        for (const it of items) {
          nextMeta[it.chapterUrl] = it;
        }
        progressMeta = nextMeta;
        onNotify(
          `${formatCount(targets.length, isEpisodeMedia ? 'episódio atualizado' : 'capítulo atualizado', isEpisodeMedia ? 'episódios atualizados' : 'capítulos atualizados', locale)}.`,
          'ok'
        );
      }
      clearSelection();
    } catch (e) {
      readMap = prevMap;
      onNotify(typeof e === 'string' ? e : 'Erro ao atualizar itens em lote.', 'err');
    } finally {
      batchReadBusy = false;
    }
  }

  async function markPreviousAsRead(ch: NormalizedChapter) {
    const idx = filteredChapters.findIndex((x) => x.uniqueKey === ch.uniqueKey);
    if (idx < 0) return;
    const targets = perWorkPrefs.sortAsc ? filteredChapters.slice(0, idx) : filteredChapters.slice(idx + 1);
    if (targets.length === 0) return;
    await batchSetRead(targets, true);
  }

  async function toggleChapterBookmark(ch: NormalizedChapter) {
    if (!ch.url || !bookmarkSettingKey) return;
    const prev = bookmarkSet;
    const next = prev.includes(ch.url) ? prev.filter((x) => x !== ch.url) : [...prev, ch.url];
    bookmarkSet = next;
    try {
      await invoke('set_app_setting', { key: bookmarkSettingKey, valueJson: JSON.stringify(next) });
      onNotify(
        next.includes(ch.url)
          ? isEpisodeMedia
            ? 'Episódio favoritado.'
            : 'Capítulo favoritado.'
          : 'Favorito removido.',
        'ok'
      );
    } catch (e) {
      bookmarkSet = prev;
      onNotify(typeof e === 'string' ? e : 'Erro ao atualizar favorito.', 'err');
    }
  }

  async function batchSetBookmark(targets: NormalizedChapter[], add: boolean) {
    if (!bookmarkSettingKey || targets.length === 0) return;
    const prev = bookmarkSet;
    const targetUrls = new Set(targets.map((c) => c.url));
    const next = add
      ? Array.from(new Set([...prev, ...targetUrls]))
      : prev.filter((u) => !targetUrls.has(u));
    bookmarkSet = next;
    try {
      await invoke('set_app_setting', { key: bookmarkSettingKey, valueJson: JSON.stringify(next) });
      onNotify(add ? 'Favoritos adicionados.' : 'Favoritos removidos.', 'ok');
      clearSelection();
    } catch (e) {
      bookmarkSet = prev;
      onNotify(typeof e === 'string' ? e : 'Erro ao atualizar favoritos.', 'err');
    }
  }

  function triggerBatchDownload(mode: 'next1' | 'next5' | 'next10' | 'next25' | 'unread' | 'all') {
    showBatchDlMenu = false;
    const unread = normalizedChapters.filter((c) => !isChapterRead(c));
    const ascUnread = [...unread].sort((a, b) => a.chapterNumber - b.chapterNumber);
    let picks: NormalizedChapter[] = [];
    if (mode === 'next1') picks = ascUnread.slice(0, 1);
    else if (mode === 'next5') picks = ascUnread.slice(0, 5);
    else if (mode === 'next10') picks = ascUnread.slice(0, 10);
    else if (mode === 'next25') picks = ascUnread.slice(0, 25);
    else if (mode === 'unread') picks = ascUnread;
    else picks = [...normalizedChapters];
    if (picks.length === 0) {
      onNotify('Nenhum item elegível para download.', 'info');
      return;
    }
    const raws = picks.map((p) => p.raw);
    if (onDownloadBatch) onDownloadBatch(raws);
    else raws.forEach((r) => onDownloadChapter(r));
  }

  async function handleLibraryClick() {
    if (libraryBusy) return;
    if (inLibrary) {
      showRemoveConfirm = true;
      return;
    }
    libraryBusy = true;
    try {
      await onToggleLibrary();
    } finally {
      libraryBusy = false;
    }
  }
  async function confirmRemoveLibrary() {
    if (libraryBusy) return;
    libraryBusy = true;
    try {
      await onToggleLibrary();
      showRemoveConfirm = false;
    } finally {
      libraryBusy = false;
    }
  }

  async function saveCustomInterval(days: number | null) {
    customIntervalDays = days;
    onIntervalChange?.(days);
    showIntervalDialog = false;
    try {
      await invoke('set_work_fetch_interval', { workKey: workDetailKey, days });
      onNotify(days ? `Intervalo definido para ${formatCount(days, 'dia', 'dias', locale)}.` : 'Intervalo voltou ao cálculo automático.', 'ok');
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro salvando intervalo.', 'err');
    }
  }

  async function saveNotes(notes: string) {
    await invoke('set_work_notes', { workKey: workDetailKey, notes });
    workNotes = notes;
    onNotify('Notas salvas!', 'ok');
  }

  function openEditMetaDialog() {
    editMetaTitle = String(work?.title || '');
    editMetaAuthor = String(work?.author || '');
    editMetaArtist = effectiveArtist;
    editMetaCategory = String(work?.category || 'Default');
    editMetaDesc = cleanSynopsis;
    editMetaGenres = genreList.join(', ');
    editMetaStatus = effectiveStatusCode;
    showEditMetaDialog = true;
    showMoreMenu = false;
  }
  async function saveEditMeta() {
    if (!onEditMetadata || !editMetaTitle.trim() || editMetaBusy) return;
    editMetaBusy = true;
    try {
      const extended = {
        artist: editMetaArtist.trim(),
        description: editMetaDesc.trim(),
        genres: editMetaGenres.trim(),
        status: editMetaStatus,
      };
      await invoke('set_app_setting', {
        key: `work.customMeta.${workDetailKey}`,
        valueJson: JSON.stringify(extended),
      }).catch(() => {});
      customMetaOverride = extended;
      await onEditMetadata({
        title: editMetaTitle.trim(),
        author: editMetaAuthor.trim(),
        artist: extended.artist,
        category: editMetaCategory.trim() || 'Default',
        description: extended.description,
        genres: extended.genres,
        status: extended.status,
      });
      showEditMetaDialog = false;
    } finally {
      editMetaBusy = false;
    }
  }

  async function copyText(text: string, label: string) {
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
      onNotify(`${label} copiado!`, 'ok');
    } catch {
      onNotify(`Falha ao copiar ${label.toLowerCase()}.`, 'err');
    }
  }

  function getWorkShareUrl(): string {
    const raw = String(work?.url || '');
    if (/^https?:\/\//i.test(raw)) return raw;
    if (sourceBaseUrl && raw) return sourceBaseUrl.replace(/\/$/, '') + (raw.startsWith('/') ? raw : '/' + raw);
    return raw;
  }

  async function confirmDeleteDownloads() {
    const targets = selectedDownloadedChapters;
    if (targets.length === 0) return;
    deleteDlBusy = true;
    try {
      if (onDeleteDownloadsBatch) {
        await onDeleteDownloadsBatch(targets.map((c) => c.raw));
      } else {
        await invoke('delete_chapter_downloads_batch', {
          mediaType: mediaTab,
          sourceName,
          workTitle: work?.title || '',
          chapters: targets.map((c) => c.name).filter(Boolean),
        });
        downloadStore.markDeletedFromDisk(
          mediaTab,
          work?.title || '',
          targets.map((c) => c.name),
          targets.map((c) => c.url)
        );
      }
      confirmDeleteDlOpen = false;
      clearSelection();
      onNotify(`${formatCount(targets.length, 'download excluído', 'downloads excluídos', locale)}.`, 'ok');
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro excluindo downloads.', 'err');
    } finally {
      deleteDlBusy = false;
    }
  }

  async function confirmDeleteTranslationsBatch() {
    const targets = selectedTranslatedChapters.map((c) => c.name).filter(Boolean);
    if (targets.length === 0 || !work?.title) return;
    deleteTrBusy = true;
    try {
      const res = await invoke<{ deletedCount: number; freedBytes: number; failedItems: string[] }>('delete_translations_batch', {
        workTitle: work.title,
        chapters: targets,
        clearTranslationCache: false,
      });
      const mb = (Number(res.freedBytes || 0) / (1024 * 1024)).toFixed(2);
      if (Array.isArray(res.failedItems) && res.failedItems.length > 0) {
        onNotify(`${res.deletedCount} removida(s), ${res.failedItems.length} falha(s).`, 'err');
      } else {
        onNotify(`${formatCount(res.deletedCount, 'tradução removida', 'traduções removidas', locale)} (~${mb} MB).`, 'ok');
      }
      confirmDeleteTrOpen = false;
      clearSelection();
      refreshBundle(true);
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro excluindo traduções.', 'err');
    } finally {
      deleteTrBusy = false;
    }
  }

  function openRowContextMenu(e: MouseEvent, ch: NormalizedChapter) {
    e.preventDefault();
    e.stopPropagation();
    rowMenuKey = ch.uniqueKey;
    rowMenuPos = {
      x: Math.min(window.innerWidth - 230, Math.max(12, e.clientX)),
      y: Math.min(window.innerHeight - 310, Math.max(12, e.clientY)),
    };
  }

  function rowProgressLabel(ch: NormalizedChapter): string {
    const pm = progressMeta[ch.url];
    const read = isChapterRead(ch);
    if (isEpisodeMedia) {
      const dur = Number(pm?.durationSec || ch.durationSec || 0);
      const pos = Number(pm?.positionSec || 0);
      if (!read && pos > 0) {
        return dur > 0 ? `${formatDurationSeconds(pos)} / ${formatDurationSeconds(dur)}` : formatDurationSeconds(pos);
      }
      return dur > 0 ? formatDurationSeconds(dur) : '';
    }
    if (isNovel) {
      const pct = Number(pm?.pageIndex ?? 0);
      if (!read && pct > 0 && pct < 100) return `${pct}%`;
      return '';
    }
    const page = Number(pm?.pageIndex ?? 0);
    if (!read && page > 0) return `Pág. ${page + 1}`;
    return '';
  }

  // Touch-only pull-to-refresh (does NOT hijack mouse text selection on synopsis/title!)
  $effect(() => {
    const el = shellEl;
    if (!el) return;
    const scroller = el.closest('.content-scroll') as HTMLElement | null;
    if (!scroller) return;
    const isInteractive = (target: EventTarget | null) =>
      Boolean((target as HTMLElement | null)?.closest('button, input, select, textarea, a'));
    const onTouchStart = (e: TouchEvent) => {
      if (e.touches.length !== 1 || isInteractive(e.target) || scroller.scrollTop > 0) return;
      touchPullActive = true;
      touchStartY = e.touches[0].clientY;
    };
    const onTouchMove = (e: TouchEvent) => {
      if (!touchPullActive || e.touches.length !== 1) return;
      if (scroller.scrollTop > 0) { touchPullActive = false; pullPx = 0; return; }
      const dy = e.touches[0].clientY - touchStartY;
      pullPx = dy > 0 ? Math.min(96, dy * 0.65) : 0;
    };
    const onTouchEnd = () => {
      if (!touchPullActive) return;
      touchPullActive = false;
      if (pullPx >= 72 && !detailsLoading) {
        pullPx = 0;
        onRefresh();
      } else {
        pullPx = 0;
      }
    };
    el.addEventListener('touchstart', onTouchStart, { passive: true });
    el.addEventListener('touchmove', onTouchMove, { passive: true });
    el.addEventListener('touchend', onTouchEnd, { passive: true });
    return () => {
      el.removeEventListener('touchstart', onTouchStart);
      el.removeEventListener('touchmove', onTouchMove);
      el.removeEventListener('touchend', onTouchEnd);
    };
  });

  const activeRowMenuChapter = $derived(rowMenuKey ? filteredChapters.find((c) => c.uniqueKey === rowMenuKey) || null : null);
  const allShelves = $derived([
    ...(relatedWorks.length > 0 ? [{ id: 'related', title: 'Mesma franquia na biblioteca', items: relatedWorks, testid: 'wd-related-franchise' }] : []),
    ...(recommendations.length > 0 ? [{ id: 'recs', title: 'Recomendações', items: recommendations, testid: 'wd-recommendations' }] : []),
  ]);
</script>

<div class="wd-shell" class:is-single-col={!isTwoCol} class:is-short-eff={isShortEff} class:is-compact-h={isSingleCompactH} bind:this={shellEl}>
  {#if pullPx > 12}
    <div class="ptr-pill" style={`opacity:${Math.min(1, pullPx / 64)}`}>
      <span class="ptr-spin" class:ready={pullPx >= 72}></span>
      <span>{pullPx >= 72 ? 'Solte para atualizar' : 'Puxe para atualizar'}</span>
    </div>
  {/if}

  <!-- Top Utility Bar -->
  <div class="wd-topbar">
    <div class="wd-topbar-actions">
      <button type="button" class="btn btn-ghost btn-sm" onclick={cycleDetailStyle} title="Alternar estilo da página de detalhes">
        <Icon name="palette" size={15} />
        <span class="hide-xs">{styleLabel}</span>
      </button>
      <button type="button" class="btn btn-ghost btn-sm" onclick={onRefresh} disabled={detailsLoading} aria-label="Atualizar obra">
        <Icon name="refresh" size={16} />
        <span class="hide-xs">Atualizar</span>
      </button>
      <div class="wd-menu-anchor">
        <button
          type="button"
          class="icon-btn"
          aria-label="Mais opções"
          aria-expanded={showMoreMenu}
          data-testid="wd-more-menu-btn"
          onclick={() => (showMoreMenu = !showMoreMenu)}
        >
          <Icon name="dots" size={18} />
        </button>
        {#if showMoreMenu}
          <div class="wd-popover" role="menu">
            {#if inLibrary && onChangeCategory && categories.length > 0}
              <button type="button" role="menuitem" onclick={() => { showMoreMenu = false; showCategoryModal = true; }}>
                <Icon name="bookmark" size={15} /> <span>Alterar categoria</span>
              </button>
            {/if}
            {#if inLibrary && onEditMetadata}
              <button type="button" role="menuitem" data-testid="wd-edit-meta-btn" onclick={openEditMetaDialog}>
                <Icon name="edit" size={15} /> <span>Editar metadados</span>
              </button>
            {/if}
            <button type="button" role="menuitem" onclick={() => { showMoreMenu = false; notesModalOpen = true; }}>
              <Icon name="info" size={15} /> <span>Notas pessoais</span>
            </button>
            {#if inLibrary && onMigrate}
              <button type="button" role="menuitem" onclick={() => { showMoreMenu = false; onMigrate(); }}>
                <Icon name="swap" size={15} /> <span>Migrar obra</span>
              </button>
            {/if}
            <button type="button" role="menuitem" onclick={() => { showMoreMenu = false; void copyText(getWorkShareUrl(), 'Link da obra'); }}>
              <Icon name="external" size={15} /> <span>Copiar link</span>
            </button>
            {#if !isLocalWork && !webViewDisabledReason}
              <button type="button" role="menuitem" onclick={() => { showMoreMenu = false; onOpenWebViewExternal(); }}>
                <Icon name="globe" size={15} /> <span>Abrir no navegador externo</span>
              </button>
            {:else if mediaTab === 'streaming' && webViewDisabledReason}
              <button type="button" role="menuitem" disabled title={webViewDisabledReason} aria-disabled="true" style="opacity:0.5;cursor:not-allowed">
                <Icon name="globe" size={15} /> <span>WebView indisponível</span>
              </button>
            {/if}
            <button type="button" role="menuitem" onclick={() => { showMoreMenu = false; void copyText(String(work?.title || ''), 'Título'); }}>
              <Icon name="layers" size={15} /> <span>Copiar título</span>
            </button>
          </div>
        {/if}
      </div>
    </div>
  </div>

  <!-- Adaptive Two-Column Editorial Layout driven by effective (zoom-aware) viewport width/height -->
  <div class="wd-layout" class:is-two-col={isTwoCol}>
    <aside class="wd-left-pane" class:has-overflow-bottom={isTwoCol && leftPaneOverflowBottom} bind:this={leftPaneEl} onscroll={updateLeftPaneOverflow}>
      <div
        class="wd-hero"
        class:style-nox={activeDetailStyle === 'nox'}
        class:style-cinematic={activeDetailStyle === 'cinematic'}
        class:style-centered={activeDetailStyle === 'centered'}
        class:style-compact={activeDetailStyle === 'compact'}
        data-testid="wd-hero"
        data-detail-style={activeDetailStyle}
        bind:this={heroEl}
      >
        {#if activeDetailStyle === 'cinematic'}
          <div class="wd-cine-banner" class:has-img={Boolean(bannerUrl)}>
            {#if bannerUrl}
              <img src={bannerUrl} alt="" class="wd-cine-banner-img" decoding="async" />
            {/if}
            <div class="wd-cine-gradient"></div>
          </div>
        {:else if noxAmbientEnabled}
          <div class="wd-ambient-glow"></div>
        {/if}

        <div class="wd-hero-inner">
          <button
            type="button"
            class={`wd-cover-zoom-btn aspect-${coverAspectClass}`}
            onclick={() => { if (effectiveCoverSrc && !coverBroken) coverLightboxOpen = true; }}
            title="Ampliar capa"
            aria-label="Ampliar capa"
          >
            {#if !effectiveCoverSrc || coverBroken || !coverLoaded}
              <div class="wd-cover-fallback" aria-hidden={Boolean(effectiveCoverSrc && !coverBroken)}>
                {(work.title || '?').slice(0, 1)}
              </div>
            {/if}
            {#if effectiveCoverSrc && !coverBroken}
              <img
                src={effectiveCoverSrc}
                alt={work.title}
                decoding="async"
                class:is-loading={!coverLoaded}
                onload={(e) => {
                  const img = e.currentTarget as HTMLImageElement;
                  if (img.naturalWidth > 0) {
                    const ratio = img.naturalHeight > 0 ? img.naturalWidth / img.naturalHeight : 0.66;
                    coverAspectClass = ratio > 1.25 ? 'landscape' : ratio > 0.88 ? 'square' : 'portrait';
                    coverLoaded = true;
                  }
                }}
                onerror={() => {
                  coverLoaded = false;
                  if (!coverFallbackFull && originalCoverUrl && /^https?:\/\//i.test(originalCoverUrl) && originalCoverUrl !== effectiveCoverSrc) {
                    coverFallbackFull = originalCoverUrl;
                    onCoverError?.();
                  } else {
                    onCoverError?.();
                    coverBroken = true;
                  }
                }}
              />
            {/if}
          </button>

          <div class="wd-info">
            <h1 class="wd-title" dir="auto">{work.title}</h1>
            {#if altTitles.length > 0}
              <div class="wd-alt-titles" dir="auto">{altTitles.slice(0, 2).join(' · ')}</div>
            {/if}
            {#if (work.author && String(work.author).trim().toLowerCase() !== String(displaySourceName || sourceName || '').trim().toLowerCase()) || (effectiveArtist && effectiveArtist !== work.author)}
              <div class="wd-byline" dir="auto">
                {#if work.author && String(work.author).trim().toLowerCase() !== String(displaySourceName || sourceName || '').trim().toLowerCase()}
                  <button
                    type="button"
                    class="wd-inline-link"
                    onclick={() => (onAuthorSearch ? onAuthorSearch(String(work.author)) : void copyText(String(work.author), 'Autor'))}
                    title="Buscar ou copiar autor"
                  >
                    {work.author}
                  </button>
                {/if}
                {#if effectiveArtist && effectiveArtist !== work.author}
                  {#if work.author && String(work.author).trim().toLowerCase() !== String(displaySourceName || sourceName || '').trim().toLowerCase()}
                    <span aria-hidden="true">•</span>
                  {/if}
                  <button
                    type="button"
                    class="wd-inline-link"
                    onclick={() => (onAuthorSearch ? onAuthorSearch(effectiveArtist) : void copyText(effectiveArtist, 'Artista'))}
                    title="Buscar ou copiar artista"
                  >
                    {effectiveArtist}
                  </button>
                {/if}
              </div>
            {/if}

            <div class="wd-pills">
              <span class="wd-pill status">{statusLabel}</span>
              {#if sourceName}
                <span class="wd-pill source">{displaySourceName}</span>
              {/if}
              {#if sourceLang}<span class="wd-pill lang">{sourceLang.toUpperCase()}</span>{/if}
              {#if isLocalWork && !String(displaySourceName || '').toLowerCase().includes('local') && !String(displaySourceName || '').toLowerCase().includes('externa')}<span class="wd-pill">Local</span>{/if}
              {#if missingTotal > 0}
                <span class="wd-pill warn">
                  {formatCount(missingTotal, isEpisodeMedia ? 'episódio ausente' : 'capítulo ausente', isEpisodeMedia ? 'episódios ausentes' : 'capítulos ausentes', locale)}
                </span>
              {/if}
            </div>

            {#if nextToRead || normalizedChapters.length > 0}
              <div class="wd-primary-cta-row">
                {#if nextToRead}
                  <button
                    type="button"
                    class="btn btn-accent"
                    data-testid="wd-primary-start-btn"
                    onclick={() => onOpenChapter(nextToRead.raw)}
                  >
                    <Icon name="play" size={16} />
                    <span>
                      {isEpisodeMedia
                        ? readCountDisplay > 0 || lastReadChapterUrl ? 'Continuar' : 'Assistir'
                        : readCountDisplay > 0 || lastReadChapterUrl ? 'Continuar' : 'Iniciar'}
                    </span>
                  </button>
                {/if}
                {#if normalizedChapters.length > 0}
                  <div class="wd-progress-wrap" aria-label={`Progresso ${progressPct}%`}>
                    <div class="wd-progress-track">
                      <div class="wd-progress-fill" style={`width:${progressPct}%`}></div>
                    </div>
                    <span class="wd-progress-text">{readCountDisplay}/{normalizedChapters.length} ({progressPct}%)</span>
                  </div>
                {/if}
              </div>
            {/if}

            <!-- Organic Nox Action Pill Dock -->
            <div class="wd-action-row" role="group" aria-label="Ações da obra">
              <button
                type="button"
                class="wd-action-btn"
                class:active={inLibrary}
                disabled={libraryBusy}
                data-testid="wd-library-btn"
                aria-pressed={inLibrary}
                onclick={() => void handleLibraryClick()}
              >
                <span class="wd-act-icon"><Icon name={inLibrary ? 'heart' : 'heartOutline'} size={17} /></span>
                <span>{inLibrary ? 'Na biblioteca' : 'Adicionar'}</span>
              </button>
              <button
                type="button"
                class="wd-action-btn"
                class:active={customIntervalDays !== null && !intervalDisabledReason}
                data-testid="wd-interval-btn"
                aria-pressed={customIntervalDays !== null && !intervalDisabledReason}
                aria-disabled={!inLibrary || Boolean(intervalDisabledReason)}
                disabled={!inLibrary || Boolean(intervalDisabledReason)}
                onclick={() => { if (inLibrary && !intervalDisabledReason) showIntervalDialog = true; }}
                title={intervalDisabledReason || (inLibrary ? 'Intervalo médio de atualização' : 'Adicione à biblioteca para personalizar')}
              >
                <span class="wd-act-icon"><Icon name="clock" size={17} /></span>
                <span>{intervalDisabledReason ? 'N/A' : fetchIntervalLabel}</span>
              </button>
              <button
                type="button"
                class="wd-action-btn"
                class:active={trackerCount > 0}
                data-testid="wd-tracker-btn"
                aria-pressed={trackerCount > 0}
                onclick={onOpenTracker}
              >
                <span class="wd-act-icon"><Icon name={trackerCount > 0 ? 'trackActive' : 'trackChanges'} size={17} /></span>
                <span>{trackerCount === 0 ? 'Monitorar' : formatCount(trackerCount, 'monitorador', 'monitoradores', locale)}</span>
              </button>
              {#if !isLocalWork || mediaTab === 'streaming'}
                <button
                  type="button"
                  class="wd-action-btn"
                  class:is-unavailable={Boolean(webViewDisabledReason)}
                  data-testid="wd-webview-btn"
                  disabled={Boolean(webViewDisabledReason)}
                  aria-disabled={Boolean(webViewDisabledReason)}
                  onclick={() => { if (!webViewDisabledReason) onOpenWebView(); }}
                  oncontextmenu={(e) => { e.preventDefault(); if (!webViewDisabledReason) onOpenWebViewExternal(); }}
                  title={webViewDisabledReason || 'Clique para WebView interna; clique direito para navegador externo'}
                >
                  <span class="wd-act-icon"><Icon name="globe" size={17} /></span>
                  <span>WebView</span>
                </button>
              {/if}
            </div>

            <!-- Extra real metadata fields (only shown when actually present) -->
            {#if extraMetaRows.length > 0}
              <dl class="wd-meta-grid">
                {#each extraMetaRows as row (row.label)}
                  <div class="wd-meta-cell">
                    <dt>{row.label}</dt>
                    <dd dir="auto">{row.value}</dd>
                  </div>
                {/each}
              </dl>
            {/if}

            <!-- Personal Notes Preview -->
            {#if workNotes.trim()}
              <div class="wd-notes-preview">
                <div class="wd-notes-preview-head">
                  <strong>Notas pessoais</strong>
                  <button type="button" class="wd-inline-link" onclick={() => (notesModalOpen = true)}>Editar notas</button>
                </div>
                <p dir="auto">{workNotes}</p>
              </div>
            {/if}

            <!-- Safe Sanitized Synopsis (plain text only, preserves Unicode/emojis/RTL) -->
            {#if cleanSynopsis}
              <div class="wd-synopsis-box">
                <p class="wd-synopsis" class:expanded={synopsisExpanded} class:is-clamped={!synopsisExpanded && cleanSynopsis.length > 140} dir="auto">
                  {synopsisExpanded || cleanSynopsis.length <= 320 ? cleanSynopsis : cleanSynopsis.slice(0, 320) + '…'}
                </p>
                <div class="wd-synopsis-actions">
                  {#if cleanSynopsis.length > 140}
                    <button type="button" class="btn btn-ghost btn-sm" onclick={() => (synopsisExpanded = !synopsisExpanded)}>
                      {synopsisExpanded ? 'Mostrar menos' : 'Mostrar mais'}
                    </button>
                  {/if}
                  <button type="button" class="btn btn-ghost btn-sm" onclick={() => void copyText(cleanSynopsis, 'Sinopse')}>
                    Copiar sinopse
                  </button>
                </div>
              </div>
            {/if}

            <!-- Clickable Tags / Genres -->
            {#if genreList.length > 0}
              <div class="wd-tags">
                {#each genreList as tag (tag)}
                  <div class="wd-tag-anchor">
                    <button
                      type="button"
                      class="chip"
                      onclick={() => (activeTagMenu = activeTagMenu === tag ? null : tag)}
                    >
                      {tag}
                    </button>
                    {#if activeTagMenu === tag}
                      <div class="wd-popover tag-pop" role="menu">
                        {#if onTagSearch}
                          <button type="button" role="menuitem" onclick={() => { activeTagMenu = null; onTagSearch(tag); }}>
                            Buscar "{tag}"
                          </button>
                        {/if}
                        <button type="button" role="menuitem" onclick={() => { activeTagMenu = null; void copyText(tag, 'Tag'); }}>
                          Copiar tag
                        </button>
                      </div>
                    {/if}
                  </div>
                {/each}
              </div>
            {/if}
          </div>
        </div>
      </div>
    </aside>

    <!-- Right Pane: Related/Recommendations + Seasons + Virtualized Chapters/Episodes -->
    <section class="wd-right-pane">
      {#each allShelves as shelf (shelf.id)}
        <div class="wd-recs" data-testid={shelf.testid}>
          <div class="section-heading" style="margin-top:0">
            <span>{shelf.title}</span>
          </div>
          <div class="wd-recs-row">
            {#each shelf.items.slice(0, 14) as rw, idx (`${rw.stableId || rw.url || rw.title}#${idx}`)}
              <button type="button" class="wd-rec-card" onclick={() => onSelectRecommendation?.(rw)}>
                <div class="wd-rec-cover">
                  {#if rw.coverUrl || rw.thumbnailUrl}
                    <img src={rw.coverUrl || rw.thumbnailUrl} alt={rw.title} loading="lazy" decoding="async" />
                  {:else}
                    <span>{(rw.title || '?').slice(0, 1)}</span>
                  {/if}
                </div>
                <div class="wd-rec-title" dir="auto">{rw.title}</div>
              </button>
            {/each}
          </div>
        </div>
      {/each}

      {#if isMovieWithoutEpisodes}
        <div class="surface-card wd-movie-card" data-testid="wd-movie-no-episodes">
          <div>
            <h3 style="margin:0 0 4px">Filme</h3>
            <p style="margin:0;color:var(--text-dim);font-size:0.88rem">Esta obra não é dividida em episódios.</p>
          </div>
          <button type="button" class="btn btn-accent" data-testid="wd-movie-play-btn" onclick={() => onOpenChapter(work)}>
            <Icon name="play" size={16} /> <span>Assistir filme</span>
          </button>
        </div>
      {/if}

      {#if mediaTab === 'streaming' && (streamOptionsLoading || streamOptions.length > 0)}
        <div class="surface-card wd-stream-options-panel" data-testid="wd-stream-options-panel">
          <div class="wd-stream-options-head">
            <div>
              <strong>Opções de reprodução ({streamOptionsLoading ? '...' : streamOptions.length})</strong>
              {#if streamOptionsForLabel}
                <span class="wd-stream-options-sub">{streamOptionsForLabel}</span>
              {/if}
            </div>
            {#if onRefreshStreamOptions}
              <button type="button" class="btn btn-ghost btn-sm" disabled={streamOptionsLoading} onclick={onRefreshStreamOptions}>
                <Icon name="refresh" size={14} /> <span>Atualizar</span>
              </button>
            {/if}
          </div>
          {#if streamOptionsLoading}
            <div style="font-size:0.85rem;color:var(--text-dim);padding:6px 0">Buscando servidores e qualidades...</div>
          {:else}
            <div class="wd-stream-options-list">
              {#each streamOptions as s, si (`${s?.addonId || ''}:${s?.url || s?.info_hash || s?.name || ''}:${si}`)}
                {@const downloadable = Boolean(s?.url && /^https?:\/\//i.test(s.url) && !s?.is_torrent_info_hash && !s?.info_hash && !s?.yt_id && !s?.external_url)}
                {@const dlOptState = downloadable ? downloadStore.getForItem('streaming', s?.addonId || sourceId, work?.title || '', streamOptionsForLabel || s?.name || s?.title || 'Vídeo', s.url) : null}
                <div class="wd-stream-option-row" data-testid="wd-stream-option-row">
                  <button
                    type="button"
                    class="wd-stream-option-main"
                    onclick={() => onPlayStreamOption?.(s)}
                  >
                    <div class="wd-stream-option-title">
                      <span>{s?.name || s?.addonName || 'Fonte'}</span>
                      {#if s?.addonName}
                        <span class="wd-pill source" style="font-size:0.68rem;padding:1px 7px">{s.addonName}</span>
                      {/if}
                      {#if s?.ecosystem}
                        <span class="wd-pill" style="font-size:0.66rem;padding:1px 6px">{s.ecosystem}</span>
                      {/if}
                    </div>
                    {#if s?.title}
                      <div class="wd-stream-option-desc">{s.title}</div>
                    {/if}
                    <div class="wd-stream-option-meta">
                      {[
                        s?.filename || null,
                        s?.video_size ? `${(Number(s.video_size) / (1024 * 1024 * 1024)).toFixed(2)} GB` : null,
                        s?.subtitles?.length ? `${s.subtitles.length} legenda${s.subtitles.length === 1 ? '' : 's'}` : null,
                        s?.unsupported_reason || null,
                      ].filter(Boolean).join(' · ') || (downloadable ? 'HTTP direto' : '')}
                    </div>
                  </button>
                  {#if downloadable && onDownloadStreamOption}
                    <ChapterDownloadButton
                      state={dlOptState}
                      label="Baixar vídeo"
                      onStart={() => onDownloadStreamOption(s)}
                      onPause={() => dlOptState && void downloadStore.pause(dlOptState.id)}
                      onResume={() => dlOptState && void downloadStore.resume(dlOptState.id)}
                      onCancel={() => dlOptState && void downloadStore.cancel(dlOptState.id)}
                      onRetry={() => dlOptState && void downloadStore.retry(dlOptState.id)}
                    />
                  {/if}
                  <button type="button" class="icon-btn" aria-label="Assistir" onclick={() => onPlayStreamOption?.(s)}>
                    <Icon name="play" size={18} />
                  </button>
                </div>
              {/each}
            </div>
          {/if}
        </div>
      {/if}

      {#if !isMovieWithoutEpisodes}
        {#if availableSeasons.length > 0}
          <div class="wd-season-strip" role="tablist" aria-label="Temporadas">
            <button
              type="button"
              class="chip"
              class:active={perWorkPrefs.filterSeason === 'all'}
              onclick={() => persistPerWorkPrefs({ filterSeason: 'all' })}
            >
              Todas ({normalizedChapters.length})
            </button>
            {#each availableSeasons as s (s.key)}
              <button
                type="button"
                class="chip"
                class:active={perWorkPrefs.filterSeason === s.key}
                onclick={() => persistPerWorkPrefs({ filterSeason: s.key })}
              >
                {s.label} ({s.count})
              </button>
            {/each}
          </div>
        {/if}

        <div class="section-heading wd-ch-head">
          <span>
            {isEpisodeMedia ? 'Episódios' : 'Capítulos'}
            {#if !detailsLoading && !chaptersError}
              ({filteredChapters.length}{#if filteredChapters.length !== normalizedChapters.length} de {normalizedChapters.length}{/if})
            {/if}
          </span>
          <div class="wd-ch-toolbar">
            <input
              class="nox-input wd-ch-search"
              data-testid="wd-chapter-search"
              placeholder={isEpisodeMedia ? 'Buscar episódio...' : 'Filtrar...'}
              value={chapterFilter}
              oninput={(e) => onFilterChange((e.currentTarget as HTMLInputElement).value)}
            />
            <button
              type="button"
              class="btn btn-sm"
              class:btn-accent={activeChapterFilterCount > 0}
              class:btn-ghost={activeChapterFilterCount === 0}
              aria-label={isEpisodeMedia ? 'Filtros de episódios' : 'Filtros de capítulos'}
              data-testid="wd-chapter-filter-btn"
              onclick={() => { chapterFilterTab = 'filter'; chapterFilterModalOpen = true; }}
            >
              <Icon name="filterList" size={16} />
              {#if activeChapterFilterCount > 0}
                <span>{activeChapterFilterCount}</span>
              {/if}
            </button>
            {#if normalizedChapters.length > 0 && !isLocalWork}
              <div class="wd-menu-anchor">
                <button
                  type="button"
                  class="btn btn-ghost btn-sm"
                  aria-label="Opções de download"
                  onclick={() => (showBatchDlMenu = !showBatchDlMenu)}
                >
                  <Icon name="download" size={16} />
                </button>
                {#if showBatchDlMenu}
                  <div class="wd-popover" role="menu">
                    <button type="button" role="menuitem" onclick={() => triggerBatchDownload('next1')}>Próximo 1</button>
                    <button type="button" role="menuitem" onclick={() => triggerBatchDownload('next5')}>Próximos 5</button>
                    <button type="button" role="menuitem" onclick={() => triggerBatchDownload('next10')}>Próximos 10</button>
                    <button type="button" role="menuitem" onclick={() => triggerBatchDownload('next25')}>Próximos 25</button>
                    <button type="button" role="menuitem" onclick={() => triggerBatchDownload('unread')}>Todos não {isEpisodeMedia ? 'assistidos' : 'lidos'}</button>
                    <button type="button" role="menuitem" onclick={() => triggerBatchDownload('all')}>Todos ({normalizedChapters.length})</button>
                  </div>
                {/if}
              </div>
            {/if}
            {#if hasDuplicateChapters}
              <button
                type="button"
                class="btn btn-sm"
                class:btn-accent={perWorkPrefs.hideDuplicates}
                class:btn-ghost={!perWorkPrefs.hideDuplicates}
                data-testid="wd-toggle-dup-chapters"
                onclick={() => persistPerWorkPrefs({ hideDuplicates: !perWorkPrefs.hideDuplicates })}
              >
                {perWorkPrefs.hideDuplicates
                  ? `Duplicados ocultos (${duplicateChapterKeys.size})`
                  : `Ocultar duplicados (${duplicateChapterKeys.size})`}
              </button>
            {/if}
            {#if normalizedChapters.length > 0}
              <button
                type="button"
                class="btn btn-ghost btn-sm"
                class:btn-tonal={selectMode}
                onclick={() => (selectMode ? clearSelection() : (selectMode = true))}
              >
                {selectMode ? 'Cancelar' : 'Selecionar'}
              </button>
            {/if}
          </div>
        </div>

        {#if selectMode}
          <div class="wd-sel-bar" data-testid="wd-selection-bar">
            <strong>{formatCount(selectedChapters.length, 'selecionado', 'selecionados', locale)}</strong>
            <button type="button" class="chip" onclick={selectAllVisible}>Todos</button>
            <button type="button" class="chip" onclick={invertSelection}>Inverter</button>
            {#if !isEpisodeMedia && Object.keys(translatedInfo).length > 0}
              <button type="button" class="chip" onclick={selectOnlyTranslated}>Traduzidos ({Object.keys(translatedInfo).length})</button>
            {/if}
            <button type="button" class="chip" disabled={batchReadBusy || selectedChapters.length === 0} onclick={() => void batchSetRead(selectedChapters, true)}>
              {isEpisodeMedia ? 'Marcar assistido' : 'Marcar lido'}
            </button>
            <button type="button" class="chip" disabled={batchReadBusy || selectedChapters.length === 0} onclick={() => void batchSetRead(selectedChapters, false)}>
              {isEpisodeMedia ? 'Marcar não assistido' : 'Marcar não lido'}
            </button>
            <button type="button" class="chip" disabled={selectedChapters.length === 0} onclick={() => void batchSetBookmark(selectedChapters, true)}>
              Favoritar
            </button>
            <button type="button" class="chip" disabled={selectedChapters.length === 0} onclick={() => void batchSetBookmark(selectedChapters, false)}>
              Desfavoritar
            </button>
            {#if selectedChapters.length === 1}
              <button type="button" class="chip" onclick={() => void markPreviousAsRead(selectedChapters[0])}>
                Marcar anteriores
              </button>
            {/if}
            {#if !isLocalWork && selectedChapters.length > 0}
              <button
                type="button"
                class="chip"
                onclick={() => {
                  const raws = selectedChapters.map((c) => c.raw);
                  if (onDownloadBatch) onDownloadBatch(raws);
                  else raws.forEach((r) => onDownloadChapter(r));
                  clearSelection();
                }}
              >
                Baixar ({selectedChapters.length})
              </button>
            {/if}
            {#if !isEpisodeMedia && onBatchTranslateChapters && selectedChapters.length > 0}
              <button type="button" class="chip" onclick={() => { onBatchTranslateChapters(selectedChapters.map((c) => c.raw)); clearSelection(); }}>
                Traduzir ({selectedChapters.length})
              </button>
            {/if}
            {#if selectedDownloadedChapters.length > 0}
              <button type="button" class="btn btn-sm wd-warn-btn" onclick={() => (confirmDeleteDlOpen = true)}>
                Excluir downloads ({selectedDownloadedChapters.length})
              </button>
            {/if}
            {#if !isEpisodeMedia && selectedTranslatedChapters.length > 0}
              <button type="button" class="btn btn-sm wd-danger-btn" onclick={() => (confirmDeleteTrOpen = true)}>
                Excluir traduções ({selectedTranslatedChapters.length})
              </button>
            {/if}
          </div>
        {/if}

        {#if batchTranslateStatus?.running}
          <div class="surface-card wd-batch-tr">
            <div style="flex:1;min-width:0">
              <div style="font-size:0.84rem;font-weight:600">
                Baixando traduções: {batchTranslateStatus.done}/{batchTranslateStatus.total} {batchTranslateStatus.current ? `• ${batchTranslateStatus.current}` : ''}
              </div>
              <div class="wd-progress-track" style="margin-top:6px;height:4px">
                <div class="wd-progress-fill" style={`width:${batchTranslateStatus.total > 0 ? Math.round((batchTranslateStatus.done / batchTranslateStatus.total) * 100) : 0}%`}></div>
              </div>
            </div>
            {#if onCancelBatchTranslate}
              <button type="button" class="btn btn-ghost btn-sm" onclick={onCancelBatchTranslate}>Cancelar</button>
            {/if}
          </div>
        {/if}

        {#if detailsLoading}
          <StatusState mode="loading" title={`Carregando obra e ${isEpisodeMedia ? 'episódios' : 'capítulos'}...`} message="Aguardando resposta da fonte..." />
        {:else if chaptersError}
          <StatusState mode="error" error={chaptersError} onRetry={onRefresh} onOpenWebView={isLocalWork ? undefined : onOpenWebView} />
        {:else if filteredChapters.length === 0}
          <StatusState
            mode="empty"
            icon="inbox"
            title={isEpisodeMedia ? 'Nenhum episódio encontrado' : 'Nenhum capítulo encontrado'}
            message={hasFilterPredicate ? 'Nenhum item corresponde aos filtros ativos.' : 'Tente atualizar a obra.'}
            onRetry={hasFilterPredicate ? resetChapterFilters : onRefresh}
          />
        {:else}
          <VirtualChapterList
            items={virtualDisplayItems}
            itemKey={(entry) => entry.key}
            estimatedRowHeight={isEpisodeMedia ? 68 : 60}
            ariaLabel={isEpisodeMedia ? 'Lista de episódios' : 'Lista de capítulos'}
          >
            {#snippet row(entry: VirtualListEntry)}
              {#if entry.kind === 'header'}
                <button
                  type="button"
                  class="wd-season-group-hdr"
                  data-testid="wd-season-group-toggle"
                  data-season-key={entry.seasonKey}
                  aria-expanded={!entry.collapsed}
                  onclick={() => toggleSeasonCollapsed(entry.seasonKey)}
                >
                  <span class="wd-season-group-title">
                    <Icon name={entry.collapsed ? 'forward' : 'arrowDown'} size={15} />
                    <span>{entry.label}</span>
                  </span>
                  <span class="wd-season-group-count">
                    {entry.watched}/{entry.total} {entry.total === 1 ? 'assistido' : 'assistidos'}
                  </span>
                </button>
              {:else}
              {@const ch = entry.ch}
              {@const idx = entry.chIdx}
              {@const nextCh = filteredChapters[idx + 1]}
              {@const sameSeasonNext = !useSeasonGroups || (nextCh && nextCh.season === ch.season)}
              {@const gap = hideMissingChapters || !sameSeasonNext ? 0 : computeMissingGapBetween(ch, nextCh, perWorkPrefs.sortMode, perWorkPrefs.sortAsc, hasFilterPredicate)}
              {@const read = isChapterRead(ch)}
              {@const bookmarked = isChapterBookmarked(ch)}
              {@const dlState = getDownloadState(ch)}
              {@const downloaded = Boolean(ch.localPath || dlState?.status === 'done')}
              {@const progText = rowProgressLabel(ch)}
              {@const epCode = isEpisodeMedia
                ? (ch.season === 0 && ch.episode !== null
                    ? `Especial ${ch.episode}`
                    : ch.season !== null && ch.episode !== null
                      ? `T${ch.season}·E${ch.episode}`
                      : ch.season === null && ch.episode === null
                        ? ''
                        : ch.episode !== null
                          ? `E${ch.episode}`
                          : ch.chapterNumber >= 0
                            ? `E${formatEpisodeNumber(ch.chapterNumber, ch.name)}`
                            : '')
                : ''}
              {@const showEpCodeBadge = Boolean(epCode) && (duplicateChapterKeys.has(ch.uniqueKey) || (mediaTab === 'streaming' && ch.season !== null))}
              {@const subText = [
                epCode && !showEpCodeBadge ? epCode : '',
                perWorkPrefs.displayMode === 'number' && ch.name ? ch.name : '',
                ch.volume !== null ? `Vol. ${ch.volume}` : '',
                ch.scanlator,
                ch.language && ch.language !== ch.scanlator ? ch.language.toUpperCase() : '',
                ch.dateUpload > 0 ? formatNoxDate(ch.dateUpload, dateFormatPrefs) : '',
                progText,
                read ? (isEpisodeMedia ? 'Assistido' : 'Lido') : '',
              ].filter(Boolean).join(' • ') || 'Disponível'}
              <div
                class="chapter-row"
                class:is-read={read}
                class:is-selected={Boolean(selectedUrls[ch.uniqueKey])}
                oncontextmenu={(e) => openRowContextMenu(e, ch)}
              >
                {#if selectMode}
                  <input
                    type="checkbox"
                    aria-label={isEpisodeMedia ? 'Selecionar episódio' : 'Selecionar capítulo'}
                    checked={Boolean(selectedUrls[ch.uniqueKey])}
                    onclick={(e) => { e.stopPropagation(); handleSelectToggle(ch, e.shiftKey); }}
                    onchange={() => {}}
                  />
                {/if}
                {#if isEpisodeMedia && ch.previewUrl}
                  <img src={ch.previewUrl} alt="" class="ch-ep-thumb" loading="lazy" decoding="async" />
                {/if}
                <button
                  type="button"
                  class="ch-main"
                  onclick={(e) => (selectMode ? handleSelectToggle(ch, e.shiftKey) : onOpenChapter(ch.raw))}
                >
                  <span class="ch-name" dir="auto">
                    {#if !read}<span class="ch-unread-dot" aria-hidden="true"></span>{/if}
                    {#if bookmarked}<span class="ch-bm-dot" aria-label="Favorito">★</span>{/if}
                    {#if ch.filler}<span class="ch-filler-badge">FILLER</span>{/if}
                    {#if showEpCodeBadge}<span class="ch-ep-code">{epCode}</span>{/if}
                    {formatChapterTitle(ch)}
                    {#if translatedInfo[ch.name]}<span class="chip ch-tr-badge">Traduzido</span>{/if}
                  </span>
                  <span class="ch-sub" dir="auto">{subText}</span>
                </button>
                {#if isEpisodeMedia && ch.summary}
                  <button
                    type="button"
                    class="icon-btn"
                    aria-label="Sinopse do episódio"
                    onclick={(e) => { e.stopPropagation(); expandedSummaryKeys = { ...expandedSummaryKeys, [ch.uniqueKey]: !expandedSummaryKeys[ch.uniqueKey] }; }}
                  >
                    <Icon name="info" size={16} />
                  </button>
                {/if}
                {#if quickActions.includes('toggle_read')}
                  <button
                    type="button"
                    class="icon-btn"
                    class:act-on={read}
                    title={read ? (isEpisodeMedia ? 'Marcar como não assistido' : 'Marcar como não lido') : isEpisodeMedia ? 'Marcar como assistido' : 'Marcar como lido'}
                    aria-label={read ? (isEpisodeMedia ? 'Marcar como não assistido' : 'Marcar como não lido') : isEpisodeMedia ? 'Marcar como assistido' : 'Marcar como lido'}
                    onclick={(e) => { e.stopPropagation(); void toggleChapterRead(ch); }}
                  >
                    <Icon name={read ? 'eyeOff' : 'check'} size={17} />
                  </button>
                {/if}
                {#if quickActions.includes('toggle_bookmark')}
                  <button
                    type="button"
                    class="icon-btn"
                    class:act-on={bookmarked}
                    title={bookmarked ? 'Remover favorito' : 'Favoritar'}
                    aria-label={bookmarked ? 'Remover favorito' : 'Favoritar'}
                    onclick={(e) => { e.stopPropagation(); void toggleChapterBookmark(ch); }}
                  >
                    <Icon name={bookmarked ? 'heart' : 'heartOutline'} size={17} />
                  </button>
                {/if}
                {#if !isLocalWork}
                  <ChapterDownloadButton
                    state={dlState}
                    label={isEpisodeMedia ? 'Baixar episódio' : 'Baixar capítulo'}
                    onStart={() => onDownloadChapter(ch.raw)}
                    onPause={() => dlState && void downloadStore.pause(dlState.id)}
                    onResume={() => dlState && void downloadStore.resume(dlState.id)}
                    onCancel={() => dlState && void downloadStore.cancel(dlState.id)}
                    onRetry={() => (dlState ? void downloadStore.retry(dlState.id) : onDownloadChapter(ch.raw))}
                    onDelete={async () => {
                      await invoke('delete_chapter_downloads_batch', {
                        mediaType: mediaTab,
                        sourceName,
                        workTitle: work?.title || '',
                        chapters: [ch.name],
                      });
                      downloadStore.markDeletedFromDisk(mediaTab, work?.title || '', [ch.name], [ch.url]);
                      onNotify('Download excluído.', 'ok');
                    }}
                  />
                {/if}
                {#if onUploadTelegramCloud && downloaded && !isEpisodeMedia}
                  <button
                    type="button"
                    class="icon-btn"
                    title="Enviar para Telegram Cloud"
                    aria-label="Enviar para Telegram Cloud"
                    onclick={(e) => { e.stopPropagation(); onUploadTelegramCloud(ch.raw); }}
                  >
                    <Icon name="cloud" size={17} />
                  </button>
                {/if}
                <button
                  type="button"
                  class="icon-btn"
                  aria-label="Ações do item"
                  onclick={(e) => openRowContextMenu(e, ch)}
                >
                  <Icon name="dots" size={16} />
                </button>
              </div>
              {#if expandedSummaryKeys[ch.uniqueKey] && ch.summary}
                <div class="ch-summary-expand" dir="auto">{sanitizeSynopsisText(ch.summary)}</div>
              {/if}
              {#if gap > 0}
                <div class="missing-sep">
                  — {formatCount(gap, isEpisodeMedia ? 'episódio ausente' : 'capítulo ausente', isEpisodeMedia ? 'episódios ausentes' : 'capítulos ausentes', locale)} —
                </div>
              {/if}
              {/if}
            {/snippet}
          </VirtualChapterList>
        {/if}
      {/if}
    </section>
  </div>
</div>

<!-- Row Contextual Menu -->
{#if activeRowMenuChapter && rowMenuPos}
  <div
    class="wd-ctx-backdrop"
    use:portalToApp
    role="presentation"
    onclick={() => { rowMenuKey = null; rowMenuPos = null; }}
  >
    <div
      class="wd-popover fixed-pop"
      style={`left:${rowMenuPos.x}px;top:${rowMenuPos.y}px`}
      role="menu"
    >
      <button type="button" role="menuitem" onclick={() => { const r = activeRowMenuChapter.raw; rowMenuKey = null; onOpenChapter(r); }}>
        Abrir
      </button>
      <button type="button" role="menuitem" onclick={() => { const c = activeRowMenuChapter; rowMenuKey = null; void toggleChapterRead(c); }}>
        {isChapterRead(activeRowMenuChapter)
          ? isEpisodeMedia ? 'Marcar como não assistido' : 'Marcar como não lido'
          : isEpisodeMedia ? 'Marcar como assistido' : 'Marcar como lido'}
      </button>
      <button type="button" role="menuitem" onclick={() => { const c = activeRowMenuChapter; rowMenuKey = null; void markPreviousAsRead(c); }}>
        Marcar anteriores como {isEpisodeMedia ? 'assistidos' : 'lidos'}
      </button>
      <button type="button" role="menuitem" onclick={() => { const c = activeRowMenuChapter; rowMenuKey = null; void toggleChapterBookmark(c); }}>
        {isChapterBookmarked(activeRowMenuChapter) ? 'Remover favorito' : 'Favoritar'}
      </button>
      <button type="button" role="menuitem" onclick={() => { const c = activeRowMenuChapter; rowMenuKey = null; selectMode = true; selectedUrls = selectBeforeKey(filteredOrderedKeys, c.uniqueKey); }}>
        Selecionar este e anteriores
      </button>
      <button type="button" role="menuitem" onclick={() => { const c = activeRowMenuChapter; rowMenuKey = null; selectMode = true; selectedUrls = selectAfterKey(filteredOrderedKeys, c.uniqueKey); }}>
        Selecionar este e posteriores
      </button>
    </div>
  </div>
{/if}

<!-- Chapter Filter / Sort / Display Modal (FIXED: uses mediaTab instead of undefined mediaType!) -->
{#if chapterFilterModalOpen}
  <div
    class="modal-backdrop"
    use:portalToApp
    role="dialog"
    aria-modal="true"
    aria-label={isEpisodeMedia ? 'Filtros de episódios' : 'Filtros de capítulos'}
    tabindex="-1"
    onclick={(e) => { if (e.target === e.currentTarget) chapterFilterModalOpen = false; }}
    onkeydown={(e) => { if (e.key === 'Escape') chapterFilterModalOpen = false; }}
  >
    <div class="modal-card" style="max-width:440px;gap:14px" data-testid="wd-chapter-filter-modal">
      <div class="modal-head">
        <h2 style="margin:0;font-size:1.08rem">{isEpisodeMedia ? 'Configurações de episódios' : 'Configurações de capítulos'}</h2>
        <button type="button" class="icon-btn" aria-label="Fechar" onclick={() => (chapterFilterModalOpen = false)}>
          <Icon name="close" size={18} />
        </button>
      </div>
      <div class="wd-tab-bar">
        <button type="button" class="chip" class:active={chapterFilterTab === 'filter'} onclick={() => (chapterFilterTab = 'filter')}>Filtros</button>
        <button type="button" class="chip" class:active={chapterFilterTab === 'sort'} onclick={() => (chapterFilterTab = 'sort')}>Ordenação</button>
        <button type="button" class="chip" class:active={chapterFilterTab === 'display'} onclick={() => (chapterFilterTab = 'display')}>Exibição</button>
      </div>
      {#if chapterFilterTab === 'filter'}
        <div style="display:flex;flex-direction:column;gap:12px">
          <div>
            <div class="wd-sub-lbl">Baixados</div>
            <div class="wd-chip-wrap">
              {#each [['all', 'Todos'], ['downloaded', 'Baixados'], ['not_downloaded', 'Não baixados']] as [val, lbl]}
                <button type="button" class="chip" class:active={perWorkPrefs.filterDl === val} onclick={() => persistPerWorkPrefs({ filterDl: val as ChDlFilter })}>{lbl}</button>
              {/each}
            </div>
          </div>
          <div>
            <div class="wd-sub-lbl">{isEpisodeMedia ? 'Assistidos' : 'Leitura'}</div>
            <div class="wd-chip-wrap">
              {#each [['all', 'Todos'], ['unread', isEpisodeMedia ? 'Não assistidos' : 'Não lidos'], ['read', isEpisodeMedia ? 'Assistidos' : 'Lidos']] as [val, lbl]}
                <button type="button" class="chip" class:active={perWorkPrefs.filterRead === val} onclick={() => persistPerWorkPrefs({ filterRead: val as ChReadFilter })}>{lbl}</button>
              {/each}
            </div>
          </div>
          <div>
            <div class="wd-sub-lbl">Favoritos</div>
            <div class="wd-chip-wrap">
              {#each [['all', 'Todos'], ['bookmarked', 'Favoritos'], ['not_bookmarked', 'Não favoritos']] as [val, lbl]}
                <button type="button" class="chip" class:active={perWorkPrefs.filterBm === val} onclick={() => persistPerWorkPrefs({ filterBm: val as ChBmFilter })}>{lbl}</button>
              {/each}
            </div>
          </div>
          {#if !isEpisodeMedia && !isNovel && !isLocalWork}
            <div>
              <div class="wd-sub-lbl">Tradução offline</div>
              <div class="wd-chip-wrap">
                {#each [['all', 'Todos'], ['translated', 'Traduzidos'], ['not_translated', 'Não traduzidos']] as [val, lbl]}
                  <button type="button" class="chip" class:active={perWorkPrefs.filterTr === val} onclick={() => persistPerWorkPrefs({ filterTr: val as ChTrFilter })}>{lbl}</button>
                {/each}
              </div>
            </div>
          {/if}
          {#if availableScanlators.length > 0}
            <div>
              <div class="wd-sub-lbl">{isEpisodeMedia ? 'Grupo / Idioma' : 'Scanlator'}</div>
              <div class="wd-chip-wrap" style="max-height:110px;overflow-y:auto">
                <button type="button" class="chip" class:active={perWorkPrefs.filterScanlator === 'all'} onclick={() => persistPerWorkPrefs({ filterScanlator: 'all' })}>Todos</button>
                {#each availableScanlators as sc (sc)}
                  <button type="button" class="chip" class:active={perWorkPrefs.filterScanlator === sc} onclick={() => persistPerWorkPrefs({ filterScanlator: sc })}>{sc}</button>
                {/each}
              </div>
            </div>
          {/if}
        </div>
      {:else if chapterFilterTab === 'sort'}
        <div style="display:flex;flex-direction:column;gap:8px">
          {#each [['source', 'Por fonte'], ['number', 'Por número'], ['upload_date', 'Por data de envio'], ['alphabetical', 'Alfabética (A–Z)']] as [val, lbl]}
            <button
              type="button"
              class="chip"
              class:active={perWorkPrefs.sortMode === val}
              style="justify-content:space-between"
              onclick={() => {
                if (perWorkPrefs.sortMode === val) {
                  persistPerWorkPrefs({ sortAsc: !perWorkPrefs.sortAsc });
                  onToggleSort();
                } else {
                  persistPerWorkPrefs({ sortMode: val as ChSortMode });
                }
              }}
            >
              <span>{lbl}</span>
              {#if perWorkPrefs.sortMode === val}
                <span>{perWorkPrefs.sortAsc ? '↑ Crescente' : '↓ Decrescente'}</span>
              {/if}
            </button>
          {/each}
        </div>
      {:else}
        <div style="display:flex;flex-direction:column;gap:8px">
          {#each [['name', 'Mostrar título'], ['number', isEpisodeMedia ? 'Mostrar número do episódio' : 'Mostrar número do capítulo']] as [val, lbl]}
            <button
              type="button"
              class="chip"
              class:active={perWorkPrefs.displayMode === val}
              style="justify-content:flex-start"
              onclick={() => persistPerWorkPrefs({ displayMode: val as ChDisplayMode })}
            >
              {lbl}
            </button>
          {/each}
        </div>
      {/if}
      <div class="wd-modal-foot">
        <button type="button" class="btn btn-ghost btn-sm" onclick={resetChapterFilters}>Limpar</button>
        <div style="display:flex;gap:8px">
          <button type="button" class="btn btn-tonal btn-sm" onclick={applyCurrentPrefsAsDefault}>Definir padrão</button>
          <button type="button" class="btn btn-primary btn-sm" onclick={() => (chapterFilterModalOpen = false)}>Fechar</button>
        </div>
      </div>
    </div>
  </div>
{/if}

{#if showRemoveConfirm}
  <div class="modal-backdrop" use:portalToApp role="dialog" aria-modal="true" aria-label="Remover da biblioteca?" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showRemoveConfirm = false; }}>
    <div class="modal-card" style="width:min(420px,92vw);display:flex;flex-direction:column;gap:12px">
      <h3 style="margin:0">Remover da biblioteca?</h3>
      <p style="margin:0;color:var(--text-dim);font-size:0.9rem">
        <strong>{work?.title}</strong> será removida da sua biblioteca.
      </p>
      <div style="display:flex;gap:8px;justify-content:flex-end">
        <button type="button" class="btn btn-ghost" disabled={libraryBusy} onclick={() => (showRemoveConfirm = false)}>Cancelar</button>
        <button type="button" class="btn wd-danger-solid" disabled={libraryBusy} onclick={() => void confirmRemoveLibrary()}>
          {libraryBusy ? 'Removendo...' : 'Remover'}
        </button>
      </div>
    </div>
  </div>
{/if}

{#if showCategoryModal && onChangeCategory}
  <div class="modal-backdrop" use:portalToApp role="dialog" aria-modal="true" aria-label="Alterar categoria" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showCategoryModal = false; }}>
    <div class="modal-card" style="width:min(400px,92vw);display:flex;flex-direction:column;gap:12px">
      <h3 style="margin:0">Alterar categoria</h3>
      <div class="wd-chip-wrap">
        {#each ['Default', ...categories.filter((c) => c !== 'Default')] as cat (cat)}
          <button
            type="button"
            class="chip"
            class:active={String(work?.category || 'Default') === cat}
            onclick={async () => { await onChangeCategory(cat); showCategoryModal = false; }}
          >
            {cat}
          </button>
        {/each}
      </div>
      <div style="display:flex;justify-content:flex-end">
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => (showCategoryModal = false)}>Fechar</button>
      </div>
    </div>
  </div>
{/if}

{#if confirmDeleteDlOpen}
  <div class="modal-backdrop" use:portalToApp role="dialog" aria-modal="true" aria-label="Excluir downloads?" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget && !deleteDlBusy) confirmDeleteDlOpen = false; }}>
    <div class="modal-card" style="width:min(440px,92vw);display:flex;flex-direction:column;gap:12px">
      <h3 style="margin:0">Excluir downloads?</h3>
      <p style="margin:0;color:var(--text-dim);font-size:0.9rem">
        Os arquivos baixados de <strong>{selectedDownloadedChapters.length}</strong> {isEpisodeMedia ? 'episódio(s)' : 'capítulo(s)'} serão removidos.
      </p>
      <div style="display:flex;gap:8px;justify-content:flex-end">
        <button type="button" class="btn btn-ghost" disabled={deleteDlBusy} onclick={() => (confirmDeleteDlOpen = false)}>Cancelar</button>
        <button type="button" class="btn wd-warn-solid" disabled={deleteDlBusy} onclick={() => void confirmDeleteDownloads()}>
          {deleteDlBusy ? 'Removendo...' : 'Excluir downloads'}
        </button>
      </div>
    </div>
  </div>
{/if}

{#if confirmDeleteTrOpen}
  <div class="modal-backdrop" use:portalToApp role="dialog" aria-modal="true" aria-label="Excluir traduções?" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget && !deleteTrBusy) confirmDeleteTrOpen = false; }}>
    <div class="modal-card" style="width:min(440px,92vw);display:flex;flex-direction:column;gap:12px">
      <h3 style="margin:0">Excluir traduções?</h3>
      <p style="margin:0;color:var(--text-dim);font-size:0.9rem">
        As traduções de <strong>{selectedTranslatedChapters.length}</strong> capítulo(s) serão removidas (~{(selectedTranslatedBytes / (1024 * 1024)).toFixed(2)} MB liberados).
      </p>
      <div style="display:flex;gap:8px;justify-content:flex-end">
        <button type="button" class="btn btn-ghost" disabled={deleteTrBusy} onclick={() => (confirmDeleteTrOpen = false)}>Cancelar</button>
        <button type="button" class="btn wd-danger-solid" disabled={deleteTrBusy} onclick={() => void confirmDeleteTranslationsBatch()}>
          {deleteTrBusy ? 'Removendo...' : 'Excluir traduções'}
        </button>
      </div>
    </div>
  </div>
{/if}

{#if showEditMetaDialog}
  <div class="modal-backdrop" use:portalToApp role="dialog" aria-modal="true" aria-label="Editar metadados da obra" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget && !editMetaBusy) showEditMetaDialog = false; }}>
    <div class="modal-card" style="width:min(480px,92vw);display:flex;flex-direction:column;gap:12px">
      <h3 style="margin:0">Editar metadados da obra</h3>
      <label class="wd-field"><span>Título</span><input class="nox-input" type="text" bind:value={editMetaTitle} /></label>
      <label class="wd-field"><span>Autor</span><input class="nox-input" type="text" bind:value={editMetaAuthor} /></label>
      <label class="wd-field"><span>Artista</span><input class="nox-input" type="text" bind:value={editMetaArtist} /></label>
      <label class="wd-field"><span>Categoria</span><input class="nox-input" type="text" bind:value={editMetaCategory} /></label>
      <label class="wd-field"><span>Gêneros (separados por vírgula)</span><input class="nox-input" type="text" bind:value={editMetaGenres} /></label>
      <label class="wd-field"><span>Sinopse</span><textarea class="nox-input" rows="4" bind:value={editMetaDesc}></textarea></label>
      <div style="display:flex;gap:8px;justify-content:flex-end">
        <button type="button" class="btn btn-ghost" disabled={editMetaBusy} onclick={() => (showEditMetaDialog = false)}>Cancelar</button>
        <button type="button" class="btn btn-primary" disabled={editMetaBusy || !editMetaTitle.trim()} onclick={() => void saveEditMeta()}>
          {editMetaBusy ? 'Salvando...' : 'Salvar'}
        </button>
      </div>
    </div>
  </div>
{/if}

{#if showIntervalDialog}
  <div class="modal-backdrop" use:portalToApp role="dialog" aria-modal="true" aria-label="Intervalo de atualização" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showIntervalDialog = false; }}>
    <div class="modal-card" style="width:min(420px,92vw);display:flex;flex-direction:column;gap:12px">
      <h3 style="margin:0">Intervalo de atualização</h3>
      <p style="margin:0;color:var(--text-dim);font-size:0.88rem">Estimativa atual: <strong>{fetchIntervalLabel}</strong>.</p>
      <div class="wd-chip-wrap">
        {#each [null, 1, 3, 7, 14, 28] as d}
          <button type="button" class="chip" class:active={customIntervalDays === d} onclick={() => void saveCustomInterval(d)}>
            {d === null ? 'Automático' : `${d}d`}
          </button>
        {/each}
      </div>
      <div style="display:flex;justify-content:flex-end">
        <button type="button" class="btn btn-ghost" onclick={() => (showIntervalDialog = false)}>Fechar</button>
      </div>
    </div>
  </div>
{/if}

<WorkDetailCoverModal
  open={coverLightboxOpen}
  title={String(work?.title || '')}
  coverSrc={effectiveCoverSrc}
  {inLibrary}
  {stableId}
  isCustomCover={Boolean(hasCustomCover)}
  onClose={() => (coverLightboxOpen = false)}
  onCoverChanged={(payload) => onCoverChanged?.(payload)}
  {onNotify}
/>

<WorkDetailNotesModal
  open={notesModalOpen}
  workTitle={String(work?.title || '')}
  initialNotes={workNotes}
  onSave={saveNotes}
  onClose={() => (notesModalOpen = false)}
/>

<style>
  .wd-shell { width: 100%; max-width: 1520px; margin: 0 auto; display: flex; flex-direction: column; gap: 12px; padding-bottom: 24px; }
  .wd-topbar { display: flex; justify-content: flex-end; align-items: center; }
  .wd-topbar-actions { display: flex; gap: 6px; align-items: center; }
  .wd-menu-anchor, .wd-tag-anchor { position: relative; }
  .wd-popover {
    position: absolute;
    inset-inline-end: 0;
    top: calc(100% + 6px);
    z-index: 60;
    min-width: 210px;
    padding: 6px;
    border-radius: 14px;
    background: var(--surface-container-highest, #1e1330);
    border: 1px solid var(--outline-variant, rgba(255, 255, 255, 0.14));
    box-shadow: 0 16px 40px rgba(0, 0, 0, 0.55);
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .wd-popover.tag-pop { inset-inline-end: auto; inset-inline-start: 0; min-width: 160px; }
  .wd-popover.fixed-pop { position: fixed; inset-inline-end: auto; top: auto; z-index: 900; }
  .wd-popover button {
    display: flex;
    align-items: center;
    gap: 8px;
    width: 100%;
    padding: 8px 10px;
    border: none;
    border-radius: 9px;
    background: transparent;
    color: var(--text);
    font-size: 0.84rem;
    text-align: start;
    cursor: pointer;
  }
  .wd-popover button:hover { background: rgba(var(--primary-rgb, 147, 51, 234), 0.22); }
  .wd-popover button:focus-visible { outline: 2px solid var(--accent, #fbbf24); outline-offset: -2px; }
  .wd-ctx-backdrop { position: fixed; inset: 0; z-index: 890; }

  .wd-shell.is-single-col { padding-bottom: calc(var(--nox-nav-clearance, 128px) + 16px); }
  .wd-layout { display: grid; grid-template-columns: minmax(0, 1fr); gap: 18px; align-items: start; }
  .wd-layout.is-two-col { grid-template-columns: minmax(418px, 464px) minmax(0, 1fr); gap: 24px; }
  .wd-layout.is-two-col .wd-left-pane {
    position: sticky;
    top: 8px;
    max-height: calc(100dvh - 168px);
    overflow-y: auto;
    border-radius: 22px;
    padding-bottom: 4px;
    scroll-padding-bottom: 20px;
    scrollbar-width: thin;
    scrollbar-color: rgba(255, 255, 255, 0.28) transparent;
  }
  :global(.app.navpos-bottom_floating.nav-visible:not(.short-viewport)) .wd-layout.is-two-col .wd-left-pane {
    max-height: calc(100dvh - 148px - var(--nox-nav-float-height, 76px) - var(--nox-nav-float-bottom, 16px) - 16px);
    padding-bottom: 4px;
  }
  .wd-layout.is-two-col .wd-left-pane.has-overflow-bottom {
    -webkit-mask-image: linear-gradient(to bottom, #000 calc(100% - 28px), transparent 100%);
    mask-image: linear-gradient(to bottom, #000 calc(100% - 28px), transparent 100%);
  }
  .wd-layout.is-two-col .wd-hero-inner { flex-direction: column; flex-wrap: nowrap; align-items: center; text-align: center; padding: 14px 16px; gap: 10px; }
  .wd-layout.is-two-col .wd-cover-zoom-btn { align-self: center; margin-inline: auto; }
  .wd-layout.is-two-col .wd-info { align-items: center; width: 100%; gap: 7px; }
  .wd-layout.is-two-col .wd-byline,
  .wd-layout.is-two-col .wd-pills,
  .wd-layout.is-two-col .wd-tags,
  .wd-layout.is-two-col .wd-primary-cta-row,
  .wd-layout.is-two-col .wd-action-row,
  .wd-layout.is-two-col .wd-synopsis-actions { justify-content: center; }
  .wd-layout.is-two-col .wd-synopsis { text-align: start; }
  .wd-layout.is-two-col .wd-meta-grid { text-align: start; }
  .wd-layout.is-two-col .wd-hero.style-compact .wd-hero-inner { flex-direction: row; flex-wrap: nowrap; align-items: flex-start; text-align: start; }
  .wd-layout.is-two-col .wd-hero.style-compact .wd-cover-zoom-btn { margin-inline: 0; align-self: flex-start; width: 78px; }
  .wd-layout.is-two-col .wd-hero.style-compact .wd-info { align-items: flex-start; min-width: 0; }
  .wd-layout.is-two-col .wd-hero.style-compact .wd-byline,
  .wd-layout.is-two-col .wd-hero.style-compact .wd-pills,
  .wd-layout.is-two-col .wd-hero.style-compact .wd-tags,
  .wd-layout.is-two-col .wd-hero.style-compact .wd-primary-cta-row,
  .wd-layout.is-two-col .wd-hero.style-compact .wd-action-row,
  .wd-layout.is-two-col .wd-hero.style-compact .wd-synopsis-actions { justify-content: flex-start; }

  .wd-hero {
    position: relative;
    border-radius: 22px;
    overflow: hidden;
    border: 1px solid var(--glass-border, rgba(255, 255, 255, 0.1));
    /* Preserves ambient gradient without sheen override (fixed R23 bug). */
    background: linear-gradient(
      165deg,
      rgba(var(--nox-ambient-rgb, 147, 51, 234), calc(var(--nox-ambient-alpha, 0.23) * 0.62)) 0%,
      rgba(13, 8, 22, 0.96) 54%,
      rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), calc(var(--nox-ambient-alpha, 0.23) * 0.24)) 100%
    );
    backdrop-filter: blur(var(--glass-blur, 16px));
    -webkit-backdrop-filter: blur(var(--glass-blur, 16px));
  }
  .wd-cine-banner {
    position: absolute;
    inset: 0 0 auto 0;
    height: 100%;
    max-height: 360px;
    pointer-events: none;
    overflow: hidden;
    background:
      radial-gradient(ellipse 85% 85% at 22% 10%, rgba(var(--nox-ambient-rgb, 147, 51, 234), calc(var(--nox-ambient-alpha, 0.23) * 1.65)), transparent 70%),
      radial-gradient(ellipse 75% 75% at 86% 12%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), calc(var(--nox-ambient-alpha, 0.23) * 0.85)), transparent 65%),
      linear-gradient(180deg, rgba(20, 11, 34, 0.88), transparent 100%);
  }
  .wd-cine-banner-img { width: 100%; height: 100%; object-fit: cover; opacity: 0.34; display: block; mask-image: linear-gradient(180deg, #000 18%, transparent 100%); -webkit-mask-image: linear-gradient(180deg, #000 18%, transparent 100%); }
  .wd-cine-gradient { position: absolute; inset: 0; background: linear-gradient(180deg, rgba(var(--surface-rgb, 10, 6, 18), 0.1) 0%, rgba(13, 8, 22, 0.82) 72%, rgba(13, 8, 22, 0) 100%); }
  .wd-ambient-glow {
    position: absolute;
    inset: 0;
    pointer-events: none;
    background:
      radial-gradient(ellipse 68% 65% at 48% 18%, rgba(var(--nox-ambient-rgb, 147, 51, 234), calc(var(--nox-ambient-alpha, 0.23) * 1.2)), transparent 64%),
      radial-gradient(ellipse 52% 58% at 82% 76%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), calc(var(--nox-ambient-alpha, 0.23) * 0.45)), transparent 60%);
  }
  .wd-hero-inner { position: relative; z-index: 1; display: flex; gap: 20px; padding: 20px; align-items: flex-start; flex-wrap: wrap; }
  .wd-hero.style-nox {
    border: none;
    border-radius: 24px;
    background:
      radial-gradient(ellipse 80% 90% at 14% 12%, rgba(var(--nox-ambient-rgb, 147, 51, 234), calc(var(--nox-ambient-alpha, 0.23) * 1.15)), transparent 66%),
      radial-gradient(ellipse 65% 75% at 88% 22%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), calc(var(--nox-ambient-alpha, 0.23) * 0.42)), transparent 62%),
      linear-gradient(180deg, rgba(16, 10, 28, 0.58) 0%, transparent 100%);
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }
  .wd-hero.style-cinematic {
    border: 1.5px solid rgba(var(--accent-rgb, 251, 191, 36), 0.42);
    background: linear-gradient(180deg, rgba(var(--nox-ambient-rgb, 147, 51, 234), 0.34) 0%, rgba(12, 6, 22, 0.96) 56%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), 0.16) 100%);
    box-shadow: 0 22px 48px -14px rgba(var(--nox-ambient-rgb, 147, 51, 234), 0.48);
  }
  .wd-hero.style-cinematic .wd-hero-inner { padding-top: 34px; }
  .wd-hero.style-cinematic .wd-cover-zoom-btn { border: 2px solid rgba(var(--accent-rgb, 251, 191, 36), 0.55); box-shadow: 0 20px 38px -8px rgba(0, 0, 0, 0.85); }
  .wd-hero.style-centered {
    background: rgba(18, 12, 32, 0.92);
    border: 1px solid rgba(255, 255, 255, 0.18);
    border-radius: 28px;
  }
  .wd-hero.style-centered .wd-hero-inner { flex-direction: column; flex-wrap: nowrap; align-items: center; text-align: center; }
  .wd-hero.style-centered .wd-cover-zoom-btn { align-self: center; margin-inline: auto; border-radius: 999px 999px 18px 18px; }
  .wd-hero.style-centered .wd-action-row { border-top: 1px solid rgba(255, 255, 255, 0.12); padding-top: 8px; background: transparent; border-inline: none; border-bottom: none; border-radius: 0; width: 100%; }
  .wd-hero.style-centered .wd-info { align-items: center; }
  .wd-hero.style-centered .wd-byline, .wd-hero.style-centered .wd-pills, .wd-hero.style-centered .wd-tags, .wd-hero.style-centered .wd-primary-cta-row, .wd-hero.style-centered .wd-action-row { justify-content: center; }
  .wd-hero.style-compact .wd-hero-inner { padding: 12px 14px; gap: 12px; }
  .wd-hero.style-compact .wd-cover-zoom-btn { width: 82px; border-radius: 12px; }
  .wd-right-pane :global(.err-tech summary),
  .wd-right-pane :global(details summary) { color: #d8b4fe; }
  :global(.app.theme-light) .wd-right-pane :global(details summary) { color: #5b21b6; }

  .wd-cover-zoom-btn {
    position: relative;
    border: 1px solid rgba(255, 255, 255, 0.14);
    padding: 0;
    cursor: zoom-in;
    display: block;
    width: min(176px, 42vw);
    aspect-ratio: 2 / 3;
    border-radius: 16px;
    overflow: hidden;
    flex-shrink: 0;
    box-shadow: 0 18px 34px -8px rgba(0, 0, 0, 0.68);
    background: #160c26;
    transition: transform 180ms cubic-bezier(0.2, 0, 0, 1);
  }
  .wd-cover-zoom-btn.aspect-landscape { width: min(260px, 82%); aspect-ratio: 16 / 9; }
  .wd-cover-zoom-btn.aspect-square { width: min(180px, 58%); aspect-ratio: 1 / 1; }
  .wd-cover-zoom-btn:hover { transform: translateY(-2px) scale(1.015); }
  .wd-cover-zoom-btn:focus-visible { outline: 2px solid var(--accent, #fbbf24); outline-offset: 3px; }
  .wd-cover-zoom-btn img { width: 100%; height: 100%; object-fit: cover; display: block; }
  .wd-cover-zoom-btn img.is-loading { position: absolute; inset: 0; opacity: 0; pointer-events: none; }
  .wd-cover-fallback { width: 100%; height: 100%; display: flex; align-items: center; justify-content: center; font-size: 3rem; font-weight: 800; color: var(--accent); background: linear-gradient(145deg, #2e1065, #120720); }

  .wd-info { flex: 1; min-width: min(100%, 220px); display: flex; flex-direction: column; gap: 10px; }
  .wd-title { margin: 0; font-size: clamp(1.32rem, 2.2vw, 1.75rem); font-weight: 800; line-height: 1.22; letter-spacing: -0.02em; overflow-wrap: anywhere; }
  .wd-alt-titles { font-size: 0.82rem; color: var(--text-dim); overflow-wrap: anywhere; }
  .wd-byline { font-size: 0.92rem; color: var(--text-dim); display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
  .wd-inline-link { border: none; background: transparent; color: inherit; font: inherit; padding: 0; cursor: pointer; text-decoration: underline dotted transparent; }
  .wd-inline-link:hover { text-decoration-color: currentColor; color: var(--text); }
  .wd-inline-link:focus-visible { outline: 2px solid var(--accent, #fbbf24); outline-offset: 2px; border-radius: 4px; }
  .wd-pills { display: flex; gap: 6px; flex-wrap: wrap; }
  .wd-pill { padding: 3px 10px; border-radius: 999px; font-size: 0.76rem; font-weight: 700; background: rgba(var(--primary-rgb, 147, 51, 234), 0.2); border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.38); color: var(--text); }
  .wd-pill.warn { background: rgba(245, 158, 11, 0.18); border-color: rgba(245, 158, 11, 0.48); color: #fcd34d; }

  .wd-primary-cta-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; width: 100%; }
  .wd-progress-wrap { display: flex; align-items: center; gap: 8px; flex: 1; min-width: 140px; }
  .wd-progress-track { flex: 1; height: 7px; border-radius: 999px; background: rgba(255, 255, 255, 0.12); overflow: hidden; }
  .wd-progress-fill { height: 100%; border-radius: 999px; background: linear-gradient(90deg, var(--primary, #9333ea), var(--accent, #fbbf24)); transition: width 220ms ease; }
  .wd-progress-text { font-size: 0.76rem; font-weight: 700; color: var(--text-dim); font-variant-numeric: tabular-nums; white-space: nowrap; }

  .wd-action-row { display: inline-flex; flex-wrap: wrap; align-items: center; justify-content: center; gap: 3px; padding: 3px; max-width: 100%; box-sizing: border-box; border-radius: 20px; background: rgba(255, 255, 255, 0.045); border: 1px solid rgba(255, 255, 255, 0.09); }
  .wd-action-btn { display: inline-flex; align-items: center; gap: 4px; height: 34px; padding: 0 7px 0 3px; border-radius: 999px; border: 1px solid transparent; background: transparent; color: var(--text); font-size: 0.74rem; font-weight: 600; white-space: nowrap; cursor: pointer; transition: background-color 160ms ease, border-color 160ms ease; }
  .wd-action-btn:disabled { opacity: 0.5; cursor: not-allowed; }
  .wd-act-icon { width: 24px; height: 24px; border-radius: 999px; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; background: rgba(255, 255, 255, 0.08); }
  .wd-action-btn:hover:not(:disabled) { background: rgba(var(--primary-rgb, 147, 51, 234), 0.18); border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.34); }
  .wd-action-btn:focus-visible { outline: 2px solid var(--accent, #fbbf24); outline-offset: 2px; }
  .wd-action-btn.active { background: var(--primary-action-bg, #4c1d95); border-color: var(--primary-action-border, rgba(var(--accent-rgb, 251, 191, 36), 0.65)); color: var(--primary-action-fg, var(--accent)); }

  .wd-meta-grid { margin: 2px 0 0; display: grid; grid-template-columns: repeat(auto-fill, minmax(120px, 1fr)); gap: 6px 10px; width: 100%; }
  .wd-meta-cell { display: flex; flex-direction: column; gap: 1px; font-size: 0.78rem; }
  .wd-meta-cell dt { color: var(--text-dim); font-weight: 600; }
  .wd-meta-cell dd { margin: 0; color: var(--text); overflow-wrap: anywhere; }

  .wd-notes-preview { width: 100%; padding: 8px 10px; border-radius: 10px; background: rgba(var(--primary-rgb, 147, 51, 234), 0.12); border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.25); font-size: 0.83rem; }
  .wd-notes-preview-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 4px; }
  .wd-notes-preview p { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; color: var(--text); }

  .wd-synopsis-box { width: 100%; display: flex; flex-direction: column; gap: 4px; }
  .wd-synopsis { margin: 0; font-size: 0.9rem; line-height: 1.56; color: rgba(245, 243, 255, 0.92); white-space: pre-wrap; overflow-wrap: anywhere; }
  .wd-synopsis.is-clamped { display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
  .wd-synopsis-actions { display: flex; gap: 6px; flex-wrap: wrap; }
  .wd-tags { display: flex; gap: 6px; flex-wrap: wrap; }

  .wd-right-pane { display: flex; flex-direction: column; gap: 12px; min-width: 0; padding-bottom: 36px; }
  .wd-recs-row { display: flex; gap: 10px; overflow-x: auto; padding-bottom: 6px; }
  .wd-rec-card { border: none; background: transparent; padding: 0; color: inherit; cursor: pointer; width: 108px; flex-shrink: 0; display: flex; flex-direction: column; gap: 5px; text-align: start; border-radius: 12px; }
  .wd-rec-card:focus-visible { outline: 2px solid var(--accent, #fbbf24); outline-offset: 2px; }
  .wd-rec-cover { width: 108px; aspect-ratio: 2 / 3; border-radius: 11px; overflow: hidden; background: linear-gradient(145deg, #2e1065, #120720); display: flex; align-items: center; justify-content: center; font-size: 1.5rem; font-weight: 800; color: var(--accent); border: 1px solid var(--outline-variant); }
  .wd-rec-cover img { width: 100%; height: 100%; object-fit: cover; display: block; }
  .wd-rec-title { font-size: 0.78rem; color: var(--text); line-height: 1.25; overflow-wrap: anywhere; }

  .wd-movie-card { padding: 18px; display: flex; align-items: center; justify-content: space-between; gap: 14px; flex-wrap: wrap; }
  .wd-season-strip { display: flex; gap: 6px; flex-wrap: nowrap; overflow-x: auto; padding-bottom: 4px; }
  .wd-season-group-hdr { width: 100%; display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 9px 12px; margin: 6px 0 2px; border-radius: 11px; border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.28); background: rgba(var(--primary-rgb, 147, 51, 234), 0.1); color: var(--text); font-size: 0.86rem; font-weight: 700; cursor: pointer; text-align: start; transition: background-color 140ms ease; }
  .wd-season-group-hdr:hover { background: rgba(var(--primary-rgb, 147, 51, 234), 0.18); }
  .wd-season-group-hdr:focus-visible { outline: 2px solid var(--accent, #fbbf24); outline-offset: 2px; }
  .wd-season-group-title { display: inline-flex; align-items: center; gap: 6px; min-width: 0; }
  .wd-season-group-count { font-size: 0.76rem; font-weight: 600; color: var(--text-dim); font-variant-numeric: tabular-nums; white-space: nowrap; }
  :global(.app.theme-light) .wd-season-group-hdr { background: rgba(var(--primary-rgb, 147, 51, 234), 0.08); border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.24); color: #1c1230; }
  :global(.app.theme-light) .wd-season-group-count { color: #4b3a66; }
  .wd-ch-head { justify-content: flex-start; gap: 12px; flex-wrap: wrap; margin-top: 2px; }
  .wd-ch-toolbar { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; margin-inline-start: auto; }
  .wd-ch-search { max-width: 190px; height: 34px; font-size: 0.85rem; }
  .wd-sel-bar { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; padding: 8px 12px; border-radius: 12px; background: rgba(var(--primary-rgb, 147, 51, 234), 0.12); border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.32); font-size: 0.82rem; }
  .wd-batch-tr { padding: 10px 14px; display: flex; align-items: center; gap: 12px; }

  .chapter-row { display: flex; align-items: center; gap: 8px; padding: 9px 10px; border-radius: 10px; }
  .chapter-row:hover { background: rgba(255, 255, 255, 0.04); }
  .chapter-row.is-selected { background: rgba(var(--primary-rgb, 147, 51, 234), 0.18); }
  .chapter-row.is-read .ch-name { opacity: 0.6; }
  .ch-ep-thumb { width: 88px; aspect-ratio: 16 / 9; border-radius: 7px; object-fit: cover; flex-shrink: 0; }
  .ch-main { border: none; background: transparent; padding: 2px 0; color: inherit; cursor: pointer; flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; text-align: start; border-radius: 6px; }
  .ch-main:focus-visible { outline: 2px solid var(--accent, #fbbf24); outline-offset: 2px; }
  .ch-name { font-weight: 600; font-size: 0.94rem; overflow-wrap: anywhere; display: block; line-height: 1.35; }
  .ch-sub { font-size: 0.78rem; color: var(--text-dim); overflow-wrap: anywhere; }
  .ch-unread-dot { display: inline-block; width: 6px; height: 6px; border-radius: 999px; background: var(--primary, #9333ea); vertical-align: middle; margin-inline-end: 6px; }
  .ch-bm-dot { color: var(--accent); font-size: 0.9em; margin-inline-end: 4px; }
  .ch-filler-badge { font-size: 0.66rem; padding: 1px 5px; border-radius: 4px; background: rgba(245, 158, 11, 0.22); color: #fcd34d; font-weight: 700; margin-inline-end: 4px; }
  .ch-ep-code { font-size: 0.68rem; padding: 1px 6px; border-radius: 999px; background: rgba(var(--primary-rgb, 147, 51, 234), 0.22); border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.4); color: var(--secondary, #e9d5ff); font-weight: 700; font-variant-numeric: tabular-nums; margin-inline-end: 5px; vertical-align: middle; }
  .ch-tr-badge { padding: 1px 6px; font-size: 0.68rem; margin-inline-start: 4px; }
  .ch-summary-expand { margin: 0 10px 6px; padding: 6px 10px; border-radius: 8px; background: rgba(255, 255, 255, 0.04); font-size: 0.8rem; color: var(--text-dim); line-height: 1.45; overflow-wrap: anywhere; }
  .icon-btn.act-on { color: var(--accent); }
  .missing-sep { text-align: center; font-size: 0.78rem; color: var(--accent); opacity: 0.85; padding: 5px 0; }

  .wd-tab-bar { display: flex; gap: 6px; border-bottom: 1px solid var(--outline-variant); padding-bottom: 8px; }
  .wd-sub-lbl { font-size: 0.8rem; font-weight: 600; color: var(--text-dim); margin-bottom: 6px; }
  .wd-chip-wrap { display: flex; gap: 6px; flex-wrap: wrap; }
  .wd-modal-foot { display: flex; justify-content: space-between; gap: 8px; flex-wrap: wrap; border-top: 1px solid var(--outline-variant); padding-top: 10px; }
  .wd-field { display: flex; flex-direction: column; gap: 4px; font-size: 0.84rem; }
  .wd-warn-btn { background: rgba(245, 158, 11, 0.18); color: #fde68a; border: 1px solid rgba(245, 158, 11, 0.4); }
  .wd-warn-solid { background: rgba(245, 158, 11, 0.9); color: #0f0a18; }
  .wd-danger-btn { background: rgba(239, 68, 68, 0.2); color: #fca5a5; border: 1px solid rgba(239, 68, 68, 0.45); }
  .wd-danger-solid { background: rgba(239, 68, 68, 0.88); color: #fff; }
  .ptr-pill { display: inline-flex; align-items: center; gap: 8px; align-self: center; padding: 6px 14px; border-radius: 999px; font-size: 0.8rem; font-weight: 600; color: var(--accent); background: rgba(var(--primary-rgb, 147, 51, 234), 0.16); border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.35); pointer-events: none; }
  .ptr-spin { width: 14px; height: 14px; border-radius: 50%; border: 2px solid rgba(var(--primary-rgb, 147, 51, 234), 0.35); border-top-color: var(--accent); animation: wd-spin 0.7s linear infinite; }
  .ptr-spin.ready { border-top-color: #4ade80; }
  @keyframes wd-spin { to { transform: rotate(360deg); } }

  /* Light theme high-contrast overrides */
  :global(.app.theme-light) .wd-hero { background: linear-gradient(165deg, rgba(var(--nox-ambient-rgb, 147, 51, 234), 0.14) 0%, #f8f5ff 58%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), 0.12) 100%); border-color: rgba(22, 13, 38, 0.12); color: #1a102b; }
  :global(.app.theme-light) .wd-hero.style-nox { background: radial-gradient(ellipse 80% 90% at 14% 12%, rgba(var(--nox-ambient-rgb, 147, 51, 234), 0.16), transparent 66%), radial-gradient(ellipse 65% 75% at 88% 22%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), 0.12), transparent 62%), linear-gradient(180deg, rgba(244, 240, 255, 0.92) 0%, rgba(255, 255, 255, 0.85) 100%); }
  :global(.app.theme-light) .wd-hero.style-centered { background: rgba(255, 255, 255, 0.94); border-color: rgba(22, 13, 38, 0.16); }
  :global(.app.theme-light) .wd-title { color: #160c26; }
  :global(.app.theme-light) .wd-alt-titles,
  :global(.app.theme-light) .wd-byline,
  :global(.app.theme-light) .wd-progress-text,
  :global(.app.theme-light) .wd-meta-cell dt { color: #4b3a66; }
  :global(.app.theme-light) .wd-meta-cell dd,
  :global(.app.theme-light) .wd-notes-preview p,
  :global(.app.theme-light) .wd-action-btn,
  :global(.app.theme-light) .wd-inline-link { color: #1c1230; }
  :global(.app.theme-light) .wd-synopsis { color: #241936; }
  :global(.app.theme-light) .wd-progress-track { background: rgba(22, 13, 38, 0.12); }
  :global(.app.theme-light) .wd-action-row { background: rgba(22, 13, 38, 0.05); border-color: rgba(22, 13, 38, 0.12); }
  :global(.app.theme-light) .wd-act-icon { background: rgba(22, 13, 38, 0.09); color: #2e1065; }
  :global(.app.theme-light) .wd-popover { background: #fff; border-color: rgba(22, 13, 38, 0.14); color: #1c1230; }
  :global(.app.theme-light) .chapter-row { background: rgba(255, 255, 255, 0.72); border: 1px solid rgba(22, 13, 38, 0.08); margin-bottom: 2px; }
  :global(.app.theme-light) .chapter-row:hover { background: rgba(255, 255, 255, 0.92); }
  :global(.app.theme-light) .wd-ch-search::placeholder { color: #5b4978; opacity: 1; }
  :global(.app.theme-light) .wd-pill { color: #1c1230; }
  :global(.app.theme-light) .wd-pill.warn { color: #92400e; background: rgba(245, 158, 11, 0.2); border-color: rgba(217, 119, 6, 0.45); }
  :global(.app.theme-light) .wd-rec-cover { background: linear-gradient(145deg, var(--primary-container), var(--surface)); color: var(--primary); }
  :global(.app[data-glass-enabled="false"]) .wd-hero { backdrop-filter: none; -webkit-backdrop-filter: none; background: var(--surface-high); }

  :global(.app.navpos-bottom_floating.nav-visible .content-scroll) { scroll-padding-bottom: var(--nox-nav-clearance, 128px); }

  /* Placed after base rules so CSS cascade wins on short effective desktop viewports (1280x720, 1366x768) and zoom-scaled single-col! */
  .wd-shell.is-short-eff .wd-hero-inner { padding: 9px 12px; gap: 5px; }
  .wd-shell.is-short-eff .wd-hero.style-cinematic .wd-cine-banner { max-height: 76px; border-bottom: 1px solid rgba(var(--accent-rgb, 251, 191, 36), 0.32); }
  .wd-shell.is-short-eff .wd-hero.style-cinematic .wd-hero-inner { padding-top: 16px; }
  .wd-shell.is-short-eff .wd-cover-zoom-btn { width: 84px; }
  .wd-shell.is-short-eff .wd-cover-zoom-btn.aspect-landscape { width: min(176px, 70%); }
  .wd-shell.is-short-eff .wd-hero.style-compact .wd-cover-zoom-btn { width: 68px; }
  .wd-shell.is-short-eff .wd-title { font-size: clamp(0.98rem, 1.3vw, 1.14rem); line-height: 1.16; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
  .wd-shell.is-short-eff .wd-alt-titles { font-size: 0.72rem; }
  .wd-shell.is-short-eff .wd-byline { font-size: 0.76rem; }
  .wd-shell.is-short-eff .wd-pills { gap: 4px; }
  .wd-shell.is-short-eff .wd-pill { padding: 1px 7px; font-size: 0.68rem; }
  .wd-shell.is-short-eff .wd-info { gap: 4px; }
  .wd-shell.is-short-eff .wd-primary-cta-row { gap: 6px; }
  .wd-shell.is-short-eff .wd-primary-cta-row :global(.btn) { padding: 4px 11px; font-size: 0.78rem; }
  .wd-shell.is-short-eff .wd-action-row { padding: 2px; gap: 2px; }
  .wd-shell.is-short-eff .wd-action-btn { height: 26px; padding: 0 7px 0 3px; font-size: 0.7rem; gap: 4px; }
  .wd-shell.is-short-eff .wd-act-icon { width: 18px; height: 18px; }
  .wd-shell.is-short-eff .wd-synopsis { font-size: 0.8rem; line-height: 1.38; }
  .wd-shell.is-short-eff .wd-synopsis.is-clamped { -webkit-line-clamp: 2; }
  .wd-shell.is-short-eff .wd-synopsis-actions :global(.btn) { padding: 2px 8px; font-size: 0.72rem; }
  .wd-shell.is-short-eff .wd-tags { gap: 4px; }
  .wd-shell.is-short-eff .wd-tags :global(.chip) { padding: 2px 8px; font-size: 0.7rem; }

  .wd-shell.is-compact-h .wd-hero-inner { padding: 12px 14px; gap: 10px; }
  .wd-shell.is-compact-h .wd-cover-zoom-btn { width: 128px; }
  .wd-shell.is-compact-h .wd-info { gap: 6px; }
  .wd-shell.is-compact-h .wd-synopsis { font-size: 0.82rem; line-height: 1.4; }
  .wd-shell.is-compact-h .wd-synopsis.is-clamped { -webkit-line-clamp: 2; }
  .wd-shell.is-compact-h .wd-action-btn { height: 30px; padding: 0 8px 0 4px; font-size: 0.74rem; }
  .wd-shell.is-compact-h .wd-act-icon { width: 22px; height: 22px; }

  @media (max-width: 600px) {
    .hide-xs { display: none; }
    .wd-ch-toolbar { margin-inline-start: 0; width: 100%; }
    .wd-ch-search { max-width: none; flex: 1; }
  }
  .wd-action-btn.is-unavailable { opacity: 0.48; cursor: not-allowed; }
  .wd-stream-options-panel { padding: 14px 16px; display: flex; flex-direction: column; gap: 10px; }
  .wd-stream-options-head { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
  .wd-stream-options-head > div { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
  .wd-stream-options-sub { font-size: 0.78rem; color: var(--text-dim); }
  .wd-stream-options-list { display: flex; flex-direction: column; gap: 6px; max-height: 340px; overflow-y: auto; }
  .wd-stream-option-row { display: flex; align-items: center; gap: 8px; padding: 10px 12px; border-radius: 12px; border: 1px solid var(--border, rgba(255,255,255,0.1)); background: var(--surface-container, rgba(255,255,255,0.03)); }
  .wd-stream-option-main { flex: 1; min-width: 0; background: transparent; border: none; color: inherit; text-align: start; padding: 0; cursor: pointer; display: flex; flex-direction: column; gap: 2px; }
  .wd-stream-option-main:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; border-radius: 6px; }
  .wd-stream-option-title { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; font-weight: 650; font-size: 0.88rem; }
  .wd-stream-option-desc { font-size: 0.8rem; color: var(--text-secondary, var(--text-dim)); white-space: pre-wrap; word-break: break-word; }
  .wd-stream-option-meta { font-size: 0.74rem; color: var(--text-dim); }
</style>
