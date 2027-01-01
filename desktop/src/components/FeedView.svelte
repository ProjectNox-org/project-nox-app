<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { onDestroy, untrack } from 'svelte';
  import { SvelteMap } from 'svelte/reactivity';
  import { toFriendlyError, type FriendlyError } from '../lib/errors';
  import {
    ALLOWED_FEED_TIMEOUT_SECONDS,
    DEFAULT_FEED_TIMEOUT_SECONDS,
    describeFeedSectionKind,
    makeStableFeedSectionId,
    migrateLegacyFeedConfig,
    moveSectionInMedia,
    normalizeFeedTimeoutSeconds,
    sanitizeFeedSections,
    type FeedSectionItem,
  } from '../lib/feedSections';
  import { langBadge, langDisplayName } from '../lib/lang';
  import Icon from './Icon.svelte';
  import NoxSelect from './ui/NoxSelect.svelte';

  type MediaType = 'manga' | 'anime' | 'novel';
  type FeedSectionKind = 'search' | 'latest' | 'popular';
  type EnabledSourcesConfig = Partial<Record<MediaType, string[]>>;

  interface FeedWorkOpenPayload {
    pkgName: string;
    sourceId: string;
    url: string;
    title: string;
    thumbnailUrl?: string;
    mediaType: MediaType;
    origin: 'feed';
  }

  interface Props {
    activeMedia: MediaType;
    installedExtensions: any[];
    libraryUrls: Set<string>;
    feedTimeoutSeconds?: number;
    onFeedTimeoutChange?: (seconds: number) => void;
    onOpenWork: (item: FeedWorkOpenPayload) => void;
    onOpenBrowseSources?: () => void;
  }

  interface FeedSource {
    key: string;
    pkgName: string;
    sourceId: string;
    name: string;
    extName: string;
    lang: string;
    baseUrl: string;
    iconUrl: string;
    repoUrl: string;
    extClass: string;
    mediaType: MediaType;
  }

  interface SavedSearchEntry {
    id: string;
    name?: string;
    query: string;
    sourceId?: string;
    sourceName: string;
    pkgName?: string;
    mediaType: string;
    kind?: FeedSectionKind;
    filters?: any[] | null;
  }

  interface FeedEntry {
    url: string;
    title: string;
    thumbnailUrl: string;
    path?: string;
  }

  interface FeedRowState {
    rowKey: string;
    kind: FeedSectionKind;
    title: string;
    subtitle: string;
    pkgName: string;
    sourceId: string;
    sourceName: string;
    sourceLang: string;
    repoUrl: string;
    baseUrl: string;
    query: string;
    filters: any[] | null;
    savedSearchId?: string;
    isSavedSearch: boolean;
    status: 'loading' | 'loaded' | 'empty' | 'error';
    entries: FeedEntry[];
    error: FriendlyError | null;
    usedFallbackPopular?: boolean;
    missingSource?: boolean;
  }

  interface MediaCacheSnapshot {
    mode: 'latest' | 'popular';
    sourceSig: string;
    configSig: string;
    rows: FeedRowState[];
    loadedAutoCount: number;
    totalAutoCount: number;
  }

  const MAX_CONCURRENCY = 4;
  const INITIAL_BATCH_SIZE = 6;
  const LOAD_MORE_STEP = 6;
  const COVER_BATCH_SIZE = 6;

  let {
    activeMedia,
    installedExtensions,
    libraryUrls,
    feedTimeoutSeconds: feedTimeoutProp = DEFAULT_FEED_TIMEOUT_SECONDS,
    onFeedTimeoutChange,
    onOpenWork,
    onOpenBrowseSources,
  }: Props = $props();

  let settingsLoaded = $state(false);
  let settingsLoading = $state(true);
  let savedSearches = $state<SavedSearchEntry[]>([]);
  let enabledSourcesByMedia = $state<EnabledSourcesConfig>({});
  let feedSections = $state<FeedSectionItem[]>([]);
  let hasExplicitSectionsConfig = $state(false);
  let showSavedSearches = $state(true);
  let localTimeoutSeconds = $state(DEFAULT_FEED_TIMEOUT_SECONDS);
  let feedMode = $state<'latest' | 'popular'>('latest');
  let feedFilterText = $state('');

  const effectiveTimeoutSeconds = $derived(normalizeFeedTimeoutSeconds(localTimeoutSeconds));
  const effectiveTimeoutMs = $derived(effectiveTimeoutSeconds * 1000);

  let lastIncomingTimeout: number | null = null;
  $effect(() => {
    const incoming = normalizeFeedTimeoutSeconds(feedTimeoutProp);
    if (lastIncomingTimeout === null || incoming !== lastIncomingTimeout) {
      lastIncomingTimeout = incoming;
      localTimeoutSeconds = incoming;
    }
  });

  let rows = $state<FeedRowState[]>([]);
  let isRefreshing = $state(false);
  let isInitialLoading = $state(false);
  let isLoadingMore = $state(false);
  let loadedAutoCount = $state(0);
  let totalAutoCount = $state(0);
  let expandedErrorRows = new SvelteMap<string, boolean>();
  let noticeMsg = $state('');
  let noticeKind = $state<'ok' | 'err'>('ok');

  let coverCache = new SvelteMap<string, string>();
  let coverFailed = new SvelteMap<string, boolean>();
  let sourceIcons = new SvelteMap<string, string>();
  const coverInFlight = new Set<string>();
  const iconInFlight = new Set<string>();
  const rowScrollEls = new Map<string, HTMLElement>();
  const mediaCache = new Map<MediaType, MediaCacheSnapshot>();

  // Manage Feed Modal
  let showConfigModal = $state(false);
  let configTab = $state<'rows' | 'sources'>('rows');
  let configSearch = $state('');
  let configDirty = $state(false);
  let modalSaving = $state(false);
  let modalError = $state('');

  // Add / edit unified Feed row form inside modal
  let ssFormSourceKey = $state('');
  let ssFormKind = $state<'latest' | 'popular' | 'search' | 'saved_search'>('latest');
  let ssFormName = $state('');
  let ssFormQuery = $state('');
  let ssEditingId = $state('');
  let ssEditKind = $state<'latest' | 'popular' | 'search' | 'saved_search'>('latest');
  let ssEditName = $state('');
  let ssEditQuery = $state('');

  let alive = true;
  let loadGen = 0;
  let lastLoadedKey = '';
  let noticeTimer: ReturnType<typeof setTimeout> | null = null;
  const rowRetryGens = new Map<string, number>();

  onDestroy(() => {
    alive = false;
    loadGen++;
    if (noticeTimer) clearTimeout(noticeTimer);
  });

  function showNotice(msg: string, kind: 'ok' | 'err' = 'ok') {
    noticeMsg = msg;
    noticeKind = kind;
    if (noticeTimer) clearTimeout(noticeTimer);
    noticeTimer = setTimeout(() => {
      if (alive) noticeMsg = '';
    }, 3200);
  }

  function normalizeMedia(raw: unknown): MediaType {
    const v = String(raw || '').trim().toLowerCase();
    if (v === 'anime' || v === 'animes') return 'anime';
    if (v === 'novel' || v === 'novels' || v === 'light novel' || v === 'lightnovel') return 'novel';
    return 'manga';
  }

  function resolveExtMediaType(ex: any): MediaType {
    const raw = String(ex?.mediaType || '').trim().toLowerCase();
    if (raw === 'anime' || raw === 'novel' || raw === 'manga') return raw;
    const pkg = String(ex?.pkgName || '').toLowerCase();
    const repo = String(ex?.repoUrl || '').toLowerCase();
    const cls = String(ex?.extClass || '').toLowerCase();
    if (pkg.includes('animeextension') || repo.includes('anime-extensoes')) return 'anime';
    if (repo.includes('novel-extensoes') || cls === 'novel-js' || pkg.startsWith('lnreader.')) return 'novel';
    return 'manga';
  }

  function mediaDisplayLabel(media: MediaType): string {
    if (media === 'anime') return 'Animes';
    if (media === 'novel') return 'Light Novels';
    return 'Mangás';
  }

  function mediaIconName(media: MediaType): 'manga' | 'anime' | 'novel' {
    return media;
  }

  function sourceKeyOf(pkgName: string, sourceId: string): string {
    return `${pkgName}::${sourceId}`;
  }

  function isPlatformCoverUrl(url: string): boolean {
    return url.startsWith('noxcover://localhost/') || url.includes('noxcover.localhost/');
  }

  function isPlatformThumbUrl(url: string): boolean {
    return url.startsWith('noxthumb://localhost/') || url.includes('noxthumb.localhost/');
  }

  function rewriteThumbToCover(url: string): string {
    return url
      .replace('noxthumb://localhost/', 'noxcover://localhost/')
      .replace('noxthumb.localhost/', 'noxcover.localhost/')
      .replace(/^noxthumb:\/\//i, 'noxcover://');
  }

  function coverCacheKey(sourceId: string, rawUrl: string): string {
    return `t:${sourceId}|${rawUrl}`;
  }

  function coverSrcFor(sourceId: string, rawUrl: string): string {
    if (!rawUrl) return '';
    if (isPlatformThumbUrl(rawUrl) || isPlatformCoverUrl(rawUrl)) return rawUrl;
    return coverCache.get(coverCacheKey(sourceId, rawUrl)) || '';
  }

  function withTimeout<T>(promise: Promise<T>, ms: number, label: string): Promise<T> {
    return new Promise<T>((resolve, reject) => {
      const timer = setTimeout(() => {
        reject(new Error(`Timeout após ${Math.round(ms / 1000)}s ao carregar ${label}`));
      }, ms);
      promise.then(
        (val) => {
          clearTimeout(timer);
          resolve(val);
        },
        (err) => {
          clearTimeout(timer);
          reject(err);
        }
      );
    });
  }

  function safeParseJson<T>(raw: string | undefined, fallback: T): T {
    if (raw === undefined || raw === null || raw === '') return fallback;
    try {
      return JSON.parse(raw) as T;
    } catch {
      return fallback;
    }
  }

  // Strictly isolated list of installed sources compatible with activeMedia
  const compatibleSources = $derived.by<FeedSource[]>(() => {
    const out: FeedSource[] = [];
    const seenKeys = new Set<string>();
    const list = Array.isArray(installedExtensions) ? installedExtensions : [];
    for (const ex of list) {
      if (!ex || resolveExtMediaType(ex) !== activeMedia) continue;
      const pkgName = String(ex.pkgName || '');
      if (!pkgName) continue;
      const extName = String(ex.name || pkgName);
      const repoUrl = String(ex.repoUrl || '');
      const extClass = String(ex.extClass || '');
      const iconUrl = String(ex.iconUrl || '');
      const rawSources = Array.isArray(ex.sources) ? ex.sources : [];
      if (rawSources.length > 0) {
        for (const s of rawSources) {
          const sourceId = String(s?.id ?? '');
          if (!sourceId) continue;
          const key = sourceKeyOf(pkgName, sourceId);
          if (seenKeys.has(key)) continue;
          seenKeys.add(key);
          out.push({
            key,
            pkgName,
            sourceId,
            name: String(s?.name || extName),
            extName,
            lang: String(s?.lang || ex?.lang || ''),
            baseUrl: String(s?.baseUrl || ''),
            iconUrl,
            repoUrl,
            extClass,
            mediaType: activeMedia,
          });
        }
      } else if (activeMedia === 'novel' || extClass === 'novel-js') {
        const key = sourceKeyOf(pkgName, pkgName);
        if (!seenKeys.has(key)) {
          seenKeys.add(key);
          out.push({
            key,
            pkgName,
            sourceId: pkgName,
            name: extName,
            extName,
            lang: String(ex?.lang || ''),
            baseUrl: String(ex?.baseUrl || ''),
            iconUrl,
            repoUrl,
            extClass,
            mediaType: 'novel',
          });
        }
      }
    }
    return out.sort((a, b) => a.name.localeCompare(b.name, 'pt-BR'));
  });

  const compatibleSourcesByKey = $derived.by(() => {
    const map = new Map<string, FeedSource>();
    for (const s of compatibleSources) map.set(s.key, s);
    return map;
  });

  const duplicateSourceNames = $derived.by(() => {
    const counts = new Map<string, number>();
    for (const s of compatibleSources) {
      counts.set(s.name, (counts.get(s.name) || 0) + 1);
    }
    const dups = new Set<string>();
    for (const [name, count] of counts) {
      if (count > 1) dups.add(name);
    }
    return dups;
  });

  const mediaSavedSearches = $derived.by(() =>
    savedSearches.filter((ss) => normalizeMedia(ss.mediaType) === activeMedia)
  );

  const mediaSections = $derived.by(() =>
    feedSections.filter((s) => s.mediaType === activeMedia)
  );

  const visibleMediaSections = $derived.by(() =>
    showSavedSearches
      ? mediaSections
      : mediaSections.filter((s) => s.kind !== 'saved_search')
  );

  const otherMediaSectionsCount = $derived(feedSections.length - mediaSections.length);

  const otherMediaSavedCount = $derived(savedSearches.length - mediaSavedSearches.length);

  const activeSavedSearches = $derived(showSavedSearches ? mediaSavedSearches : []);

  const hasExplicitEnabledConfig = $derived(
    hasExplicitSectionsConfig ||
      (Object.prototype.hasOwnProperty.call(enabledSourcesByMedia, activeMedia) &&
        Array.isArray(enabledSourcesByMedia[activeMedia]))
  );

  const enabledKeysForMedia = $derived<string[]>(
    !hasExplicitSectionsConfig &&
      Object.prototype.hasOwnProperty.call(enabledSourcesByMedia, activeMedia) &&
      Array.isArray(enabledSourcesByMedia[activeMedia])
      ? enabledSourcesByMedia[activeMedia] ?? []
      : []
  );

  const orderedEnabledSources = $derived.by(() => {
    if (hasExplicitSectionsConfig) return [] as FeedSource[];
    if (!enabledKeysForMedia.length) return [] as FeedSource[];
    const out: FeedSource[] = [];
    const seen = new Set<string>();
    for (const k of enabledKeysForMedia) {
      const s = compatibleSourcesByKey.get(k);
      if (s && !seen.has(s.key)) {
        seen.add(s.key);
        out.push(s);
      }
    }
    return out;
  });

  const effectiveMode = $derived<'latest' | 'popular'>(
    activeMedia === 'novel' ? 'popular' : feedMode
  );

  const isConfiguredForMedia = $derived(
    hasExplicitSectionsConfig ? mediaSections.length > 0 : activeSavedSearches.length > 0 || hasExplicitEnabledConfig
  );

  const sourceListSig = $derived(compatibleSources.map((s) => s.key).join('|'));
  const configSig = $derived.by(() => {
    if (hasExplicitSectionsConfig) {
      const secSig = visibleMediaSections
        .map((s) => `${s.id}:${s.kind}:${s.sourceId}:${s.pkgName}:${s.query || ''}:${s.name || ''}:${s.filters?.length || 0}`)
        .join('|');
      return `sec::${showSavedSearches ? '1' : '0'}::${secSig}`;
    }
    const ssSig = activeSavedSearches
      .map((s) => `${s.id}:${s.kind || 'search'}:${s.sourceId || ''}:${s.pkgName || ''}:${s.query}`)
      .join('|');
    const enSig = hasExplicitEnabledConfig ? enabledKeysForMedia.join(',') : '__auto__';
    return `${showSavedSearches ? '1' : '0'}::${enSig}::${ssSig}`;
  });

  const filteredRows = $derived.by(() => {
    const q = feedFilterText.trim().toLowerCase();
    if (!q) return rows;
    return rows.filter(
      (r) =>
        r.title.toLowerCase().includes(q) ||
        r.sourceName.toLowerCase().includes(q) ||
        r.subtitle.toLowerCase().includes(q) ||
        r.entries.some((e) => e.title.toLowerCase().includes(q))
    );
  });

  const failedRows = $derived(rows.filter((r) => r.status === 'error' && !r.missingSource));
  const hasMoreAutoSources = $derived(
    !hasExplicitEnabledConfig && loadedAutoCount < totalAutoCount
  );

  const modalOrderedSources = $derived.by(() => {
    const q = configSearch.trim().toLowerCase();
    const enabledSet = new Set(enabledKeysForMedia);
    const enabledOrdered = hasExplicitEnabledConfig
      ? enabledKeysForMedia
          .map((k) => compatibleSourcesByKey.get(k))
          .filter((s): s is FeedSource => Boolean(s))
      : [];
    const rest = compatibleSources.filter((s) => !enabledSet.has(s.key));
    const combined = [...enabledOrdered, ...rest];
    if (!q) return combined;
    return combined.filter(
      (s) =>
        s.name.toLowerCase().includes(q) ||
        s.extName.toLowerCase().includes(q) ||
        langDisplayName(s.lang).toLowerCase().includes(q)
    );
  });

  function formatSourceLabel(src: { name: string; lang: string }): string {
    if (duplicateSourceNames.has(src.name) && src.lang) {
      return `${src.name} (${langBadge(src.lang)})`;
    }
    return src.name;
  }

  function isWorkInLibrary(sourceId: string, url: string): boolean {
    if (!url || !libraryUrls) return false;
    return libraryUrls.has(url) || libraryUrls.has(`${sourceId}|${url}`);
  }

  function sectionKindLabel(kind: FeedSectionKind): string {
    if (kind === 'popular') return 'Populares';
    if (kind === 'latest') return 'Recentes';
    return 'Pesquisa salva';
  }

  // Load persisted extension icons for compatible sources
  $effect(() => {
    const pkgs = new Set(compatibleSources.map((s) => s.pkgName));
    for (const pkgName of pkgs) {
      if (sourceIcons.has(pkgName) || iconInFlight.has(pkgName)) continue;
      iconInFlight.add(pkgName);
      invoke<string>('get_installed_extension_icon', { pkgName })
        .then((dataUrl) => {
          if (alive && dataUrl) sourceIcons.set(pkgName, dataUrl);
        })
        .catch(() => {})
        .finally(() => {
          iconInFlight.delete(pkgName);
        });
    }
  });

  async function loadFeedSettings() {
    settingsLoading = true;
    try {
      const all = await invoke<Record<string, string>>('get_all_app_settings');
      if (!alive) return;
      const rawSaved = safeParseJson<any>(all?.['feed.savedSearches'], []);
      savedSearches = Array.isArray(rawSaved)
        ? rawSaved.filter((item) => item && typeof item === 'object' && item.id)
        : [];

      const rawEnabled = safeParseJson<any>(all?.['feed.enabledSources'], null);
      if (rawEnabled && typeof rawEnabled === 'object' && !Array.isArray(rawEnabled)) {
        const cleaned: EnabledSourcesConfig = {};
        for (const mt of ['manga', 'anime', 'novel'] as MediaType[]) {
          if (Array.isArray(rawEnabled[mt])) {
            cleaned[mt] = rawEnabled[mt].filter((k: unknown) => typeof k === 'string');
          }
        }
        enabledSourcesByMedia = cleaned;
      } else {
        enabledSourcesByMedia = {};
      }

      const rawShowSS = safeParseJson<any>(all?.['feed.showSavedSearches'], true);
      if (typeof rawShowSS === 'boolean') showSavedSearches = rawShowSS;

      const rawTimeout = safeParseJson<any>(all?.['feed.timeoutSeconds'], feedTimeoutProp);
      localTimeoutSeconds = normalizeFeedTimeoutSeconds(rawTimeout);

      const hasSectionsKey = all && Object.prototype.hasOwnProperty.call(all, 'feed.sections');
      if (hasSectionsKey) {
        const parsedSections = sanitizeFeedSections(safeParseJson<any>(all['feed.sections'], []));
        feedSections = parsedSections;
        hasExplicitSectionsConfig = true;
      } else {
        const hasLegacy =
          savedSearches.length > 0 ||
          Object.keys(enabledSourcesByMedia).some((k) => Array.isArray(enabledSourcesByMedia[k as MediaType]));
        if (hasLegacy) {
          feedSections = migrateLegacyFeedConfig(
            savedSearches,
            enabledSourcesByMedia,
            compatibleSourcesByKey
          );
          hasExplicitSectionsConfig = feedSections.length > 0;
        } else {
          feedSections = [];
          hasExplicitSectionsConfig = false;
        }
      }
    } catch {
      // Keep defaults when backend settings are unavailable
    } finally {
      if (alive) {
        settingsLoaded = true;
        settingsLoading = false;
      }
    }
  }

  $effect(() => {
    loadFeedSettings();
  });

  // React to activeMedia / installed extensions / mode / config changes
  $effect(() => {
    const media = activeMedia;
    const ready = settingsLoaded;
    const mode = effectiveMode;
    const srcSig = sourceListSig;
    const cfgSig = configSig;
    if (!ready) return;

    const triggerKey = `${media}::${mode}::${srcSig}::${cfgSig}`;
    if (triggerKey === lastLoadedKey) return;

    untrack(() => {
      feedFilterText = '';
      expandedErrorRows.clear();
      if (!ssFormSourceKey || !compatibleSourcesByKey.has(ssFormSourceKey)) {
        ssFormSourceKey = compatibleSources[0]?.key || '';
      }
      if (activeMedia === 'novel' && ssFormKind === 'latest') {
        ssFormKind = 'popular';
      }

      const cached = mediaCache.get(media);
      if (cached && cached.mode === mode && cached.sourceSig === srcSig && cached.configSig === cfgSig) {
        lastLoadedKey = triggerKey;
        rows = cached.rows;
        loadedAutoCount = cached.loadedAutoCount;
        totalAutoCount = cached.totalAutoCount;
        isInitialLoading = false;
        isRefreshing = false;
        return;
      }

      void loadFeed(false);
    });
  });

  function resolveSavedSearchSource(ss: SavedSearchEntry): FeedSource | null {
    if (ss.pkgName && ss.sourceId) {
      const exact = compatibleSourcesByKey.get(sourceKeyOf(ss.pkgName, String(ss.sourceId)));
      if (exact) return exact;
    }
    if (ss.sourceId) {
      const byId = compatibleSources.find((s) => s.sourceId === String(ss.sourceId));
      if (byId) return byId;
    }
    if (ss.sourceName) {
      const low = ss.sourceName.trim().toLowerCase();
      const byName = compatibleSources.find((s) => s.name.toLowerCase() === low);
      if (byName) return byName;
    }
    if (!ss.sourceId && !ss.pkgName && compatibleSources.length > 0) {
      return compatibleSources[0];
    }
    return null;
  }

  function resolveSectionSource(item: { pkgName?: string; sourceId?: string; sourceName?: string }): FeedSource | null {
    if (item.pkgName && item.sourceId) {
      const exact = compatibleSourcesByKey.get(sourceKeyOf(item.pkgName, String(item.sourceId)));
      if (exact) return exact;
    }
    if (item.sourceId) {
      const byId = compatibleSources.find((s) => s.sourceId === String(item.sourceId));
      if (byId) return byId;
    }
    if (item.sourceName) {
      const low = item.sourceName.trim().toLowerCase();
      const byName = compatibleSources.find((s) => s.name.toLowerCase() === low);
      if (byName) return byName;
    }
    return null;
  }

  function buildRowSpecs(autoLimit: number): { specs: FeedRowState[]; totalAuto: number; autoIncluded: number } {
    const specs: FeedRowState[] = [];

    // Unified feed.sections mode: preserves exact user order across multiple rows of the same extension.
    if (hasExplicitSectionsConfig) {
      for (const sec of visibleMediaSections) {
        const src = resolveSectionSource(sec);
        const mappedKind: FeedSectionKind =
          sec.kind === 'popular'
            ? 'popular'
            : sec.kind === 'latest'
              ? activeMedia === 'novel'
                ? 'popular'
                : 'latest'
              : 'search';
        const isSaved = sec.kind === 'saved_search' || sec.kind === 'search';
        const desc = describeFeedSectionKind(sec);
        const displayName = (sec.name || '').trim() || (src ? formatSourceLabel(src) : sec.sourceName);
        if (!src) {
          specs.push({
            rowKey: sec.id,
            kind: mappedKind,
            title: displayName,
            subtitle: `${sec.sourceName || 'Fonte removida'} · ${desc}`,
            pkgName: sec.pkgName || '',
            sourceId: String(sec.sourceId || ''),
            sourceName: sec.sourceName || 'Fonte indisponível',
            sourceLang: '',
            repoUrl: '',
            baseUrl: '',
            query: sec.query || '',
            filters: Array.isArray(sec.filters) && sec.filters.length > 0 ? sec.filters : null,
            savedSearchId: sec.savedSearchId,
            isSavedSearch: isSaved,
            status: 'error',
            entries: [],
            missingSource: true,
            error: {
              kind: 'extension',
              title: 'Fonte não instalada para esta mídia',
              message: `A fonte "${sec.sourceName || sec.pkgName || 'desconhecida'}" não está disponível em ${mediaDisplayLabel(activeMedia)}. Instale-a ou edite esta linha.`,
              technical: '',
            },
          });
          continue;
        }
        const subtitleParts = [formatSourceLabel(src), desc];
        if (sec.query?.trim() && !desc.includes(sec.query.trim())) {
          subtitleParts.push(`"${sec.query.trim()}"`);
        }
        specs.push({
          rowKey: sec.id,
          kind: mappedKind,
          title: sec.name?.trim() ? sec.name.trim() : formatSourceLabel(src),
          subtitle: subtitleParts.join(' · '),
          pkgName: src.pkgName,
          sourceId: src.sourceId,
          sourceName: src.name,
          sourceLang: src.lang,
          repoUrl: src.repoUrl,
          baseUrl: src.baseUrl,
          query: sec.query || '',
          filters: Array.isArray(sec.filters) && sec.filters.length > 0 ? sec.filters : null,
          savedSearchId: sec.savedSearchId,
          isSavedSearch: isSaved,
          status: 'loading',
          entries: [],
          error: null,
        });
      }
      return { specs, totalAuto: 0, autoIncluded: 0 };
    }

    // 1. Saved search / custom sections for activeMedia
    for (const ss of activeSavedSearches) {
      const src = resolveSavedSearchSource(ss);
      const inferredKind: FeedSectionKind =
        ss.kind === 'popular' || ss.kind === 'latest' || ss.kind === 'search'
          ? ss.kind
          : ss.query?.trim()
            ? 'search'
            : activeMedia === 'novel'
              ? 'popular'
              : 'latest';
      const effectiveKind: FeedSectionKind =
        activeMedia === 'novel' && inferredKind === 'latest' ? 'popular' : inferredKind;
      const displayName = (ss.name || '').trim() || ss.query?.trim() || sectionKindLabel(effectiveKind);

      if (!src) {
        specs.push({
          rowKey: `saved::${ss.id}`,
          kind: effectiveKind,
          title: displayName,
          subtitle: `${ss.sourceName || 'Fonte removida'} · ${sectionKindLabel(effectiveKind)}`,
          pkgName: ss.pkgName || '',
          sourceId: String(ss.sourceId || ''),
          sourceName: ss.sourceName || 'Fonte indisponível',
          sourceLang: '',
          repoUrl: '',
          baseUrl: '',
          query: ss.query || '',
          filters: Array.isArray(ss.filters) && ss.filters.length > 0 ? ss.filters : null,
          savedSearchId: ss.id,
          isSavedSearch: true,
          status: 'error',
          entries: [],
          missingSource: true,
          error: {
            kind: 'extension',
            title: 'Fonte não instalada para esta mídia',
            message: `A fonte "${ss.sourceName || ss.pkgName || 'desconhecida'}" não está disponível em ${mediaDisplayLabel(activeMedia)}. Instale-a ou edite esta pesquisa salva.`,
            technical: '',
          },
        });
        continue;
      }

      const subtitleParts = [formatSourceLabel(src), sectionKindLabel(effectiveKind)];
      if (effectiveKind === 'search' && ss.query?.trim() && displayName !== ss.query.trim()) {
        subtitleParts.push(`"${ss.query.trim()}"`);
      }
      if (Array.isArray(ss.filters) && ss.filters.length > 0) {
        subtitleParts.push(`${ss.filters.length} filtro(s)`);
      }

      specs.push({
        rowKey: `saved::${ss.id}`,
        kind: effectiveKind,
        title: displayName,
        subtitle: subtitleParts.join(' · '),
        pkgName: src.pkgName,
        sourceId: src.sourceId,
        sourceName: src.name,
        sourceLang: src.lang,
        repoUrl: src.repoUrl,
        baseUrl: src.baseUrl,
        query: ss.query || '',
        filters: Array.isArray(ss.filters) && ss.filters.length > 0 ? ss.filters : null,
        savedSearchId: ss.id,
        isSavedSearch: true,
        status: 'loading',
        entries: [],
        error: null,
      });
    }

    // 2. Enabled sources (explicit config) OR automatic first N compatible sources when unconfigured
    let totalAuto = 0;
    let autoIncluded = 0;

    if (hasExplicitEnabledConfig) {
      for (const src of orderedEnabledSources) {
        specs.push({
          rowKey: `src::${src.key}::${effectiveMode}`,
          kind: effectiveMode,
          title: formatSourceLabel(src),
          subtitle: activeMedia === 'novel' ? 'Populares · Light Novel' : `${sectionKindLabel(effectiveMode)} · ${langDisplayName(src.lang)}`,
          pkgName: src.pkgName,
          sourceId: src.sourceId,
          sourceName: src.name,
          sourceLang: src.lang,
          repoUrl: src.repoUrl,
          baseUrl: src.baseUrl,
          query: '',
          filters: null,
          isSavedSearch: false,
          status: 'loading',
          entries: [],
          error: null,
        });
      }
    } else if (activeSavedSearches.length === 0) {
      totalAuto = compatibleSources.length;
      const slice = compatibleSources.slice(0, autoLimit);
      autoIncluded = slice.length;
      for (const src of slice) {
        specs.push({
          rowKey: `auto::${src.key}::${effectiveMode}`,
          kind: effectiveMode,
          title: formatSourceLabel(src),
          subtitle: activeMedia === 'novel' ? 'Populares · Light Novel' : `${sectionKindLabel(effectiveMode)} · ${langDisplayName(src.lang)}`,
          pkgName: src.pkgName,
          sourceId: src.sourceId,
          sourceName: src.name,
          sourceLang: src.lang,
          repoUrl: src.repoUrl,
          baseUrl: src.baseUrl,
          query: '',
          filters: null,
          isSavedSearch: false,
          status: 'loading',
          entries: [],
          error: null,
        });
      }
    }

    return { specs, totalAuto, autoIncluded };
  }

  function normalizeEntries(rawList: any[]): FeedEntry[] {
    const out: FeedEntry[] = [];
    const seen = new Set<string>();
    for (const raw of rawList) {
      if (!raw || typeof raw !== 'object') continue;
      const url = String(raw.url || raw.path || '').trim();
      if (!url || seen.has(url)) continue;
      seen.add(url);
      out.push({
        url,
        title: String(raw.title || raw.name || 'Sem título').trim(),
        thumbnailUrl: String(raw.thumbnailUrl || raw.coverUrl || raw.cover || '').trim(),
        path: typeof raw.path === 'string' ? raw.path : undefined,
      });
    }
    return out;
  }

  async function invokeRowData(
    row: FeedRowState,
    media: MediaType,
    forceRefresh: boolean
  ): Promise<{ entries: FeedEntry[]; usedFallbackPopular: boolean }> {
    const label = row.sourceName || row.title;
    const timeoutMs = effectiveTimeoutMs;
    if (media === 'novel') {
      const hasQuery = row.kind === 'search' && row.query.trim().length > 0;
      const res: any = await withTimeout(
        hasQuery
          ? invoke('novel_search', {
              pluginUrl: row.repoUrl || '',
              pkgName: row.pkgName || '',
              site: row.baseUrl || '',
              query: row.query.trim(),
              page: 1,
              timeoutMs,
            })
          : invoke('novel_popular', {
              pluginUrl: row.repoUrl || '',
              pkgName: row.pkgName || '',
              site: row.baseUrl || '',
              page: 1,
              timeoutMs,
            }),
        timeoutMs,
        label
      );
      const list = Array.isArray(res?.novels) ? res.novels : Array.isArray(res) ? res : [];
      return { entries: normalizeEntries(list), usedFallbackPopular: false };
    }

    const isAnime = media === 'anime';
    const listField = isAnime ? 'animes' : 'mangas';
    const popularCmd = isAnime ? 'anime_popular' : 'manga_popular';
    const latestCmd = isAnime ? 'anime_latest' : 'manga_latest';
    const searchCmd = isAnime ? 'anime_search' : 'search_manga';

    if (row.kind === 'search' && (row.query.trim() || row.filters?.length)) {
      const res: any = await withTimeout(
        invoke(searchCmd, {
          pkgName: row.pkgName,
          sourceId: row.sourceId,
          query: row.query.trim(),
          page: 1,
          filters: row.filters && row.filters.length > 0 ? row.filters : null,
          timeoutMs,
        }),
        timeoutMs,
        label
      );
      return { entries: normalizeEntries(Array.isArray(res?.[listField]) ? res[listField] : []), usedFallbackPopular: false };
    }

    if (row.kind === 'latest') {
      try {
        const res: any = await withTimeout(
          invoke(latestCmd, {
            pkgName: row.pkgName,
            sourceId: row.sourceId,
            page: 1,
            forceRefresh,
            timeoutMs,
          }),
          timeoutMs,
          label
        );
        const parsed = normalizeEntries(Array.isArray(res?.[listField]) ? res[listField] : []);
        if (parsed.length > 0) {
          return { entries: parsed, usedFallbackPopular: false };
        }
        // Fallback to popular if latest returned empty
        const popRes: any = await withTimeout(
          invoke(popularCmd, {
            pkgName: row.pkgName,
            sourceId: row.sourceId,
            page: 1,
            forceRefresh,
            timeoutMs,
          }),
          timeoutMs,
          label
        );
        const popParsed = normalizeEntries(Array.isArray(popRes?.[listField]) ? popRes[listField] : []);
        return { entries: popParsed, usedFallbackPopular: popParsed.length > 0 };
      } catch (err) {
        const rawErr = String(err ?? '').toLowerCase();
        const latestUnsupported =
          rawErr.includes('unsupported') ||
          rawErr.includes('not implemented') ||
          rawErr.includes('latest') ||
          rawErr.includes('supportslatest');
        if (!latestUnsupported) throw err;
        const popRes: any = await withTimeout(
          invoke(popularCmd, {
            pkgName: row.pkgName,
            sourceId: row.sourceId,
            page: 1,
            forceRefresh,
            timeoutMs,
          }),
          timeoutMs,
          label
        );
        return {
          entries: normalizeEntries(Array.isArray(popRes?.[listField]) ? popRes[listField] : []),
          usedFallbackPopular: true,
        };
      }
    }

    const res: any = await withTimeout(
      invoke(popularCmd, {
        pkgName: row.pkgName,
        sourceId: row.sourceId,
        page: 1,
        forceRefresh,
        timeoutMs,
      }),
      timeoutMs,
      label
    );
    return { entries: normalizeEntries(Array.isArray(res?.[listField]) ? res[listField] : []), usedFallbackPopular: false };
  }

  async function fetchCoversForRow(row: FeedRowState, gen: number) {
    const urls = row.entries
      .map((e) => e.thumbnailUrl)
      .filter((u) => {
        if (!u || isPlatformCoverUrl(u) || isPlatformThumbUrl(u)) return false;
        const key = coverCacheKey(row.sourceId, u);
        return !coverCache.has(key) && !coverFailed.get(key) && !coverInFlight.has(key);
      });

    for (let i = 0; i < urls.length; i += COVER_BATCH_SIZE) {
      if (!alive || gen !== loadGen) return;
      const chunk = urls.slice(i, i + COVER_BATCH_SIZE);
      await Promise.allSettled(
        chunk.map(async (rawUrl) => {
          const key = coverCacheKey(row.sourceId, rawUrl);
          coverInFlight.add(key);
          try {
            const protoUrl = await invoke<string>('resolve_cover_url', {
              pkgName: row.pkgName || '',
              sourceId: row.sourceId || 'local',
              url: rawUrl,
              thumb: true,
            });
            if (!alive) return;
            if (protoUrl) {
              coverCache.set(key, protoUrl);
            } else {
              coverFailed.set(key, true);
            }
          } catch {
            if (alive) coverFailed.set(key, true);
          } finally {
            coverInFlight.delete(key);
          }
        })
      );
    }
  }

  function handleCoverError(row: FeedRowState, entry: FeedEntry) {
    const rawUrl = entry.thumbnailUrl;
    if (!rawUrl) return;
    const key = coverCacheKey(row.sourceId, rawUrl);
    const current = coverCache.get(key) || '';
    if (current && isPlatformThumbUrl(current)) {
      coverCache.set(key, rewriteThumbToCover(current));
      return;
    }
    coverFailed.set(key, true);
  }

  function saveMediaCache(media: MediaType, snapRows: FeedRowState[], loadedAuto: number, totalAuto: number) {
    mediaCache.set(media, {
      mode: effectiveMode,
      sourceSig: sourceListSig,
      configSig,
      rows: snapRows,
      loadedAutoCount: loadedAuto,
      totalAutoCount: totalAuto,
    });
  }

  async function runRowQueue(targets: FeedRowState[], media: MediaType, forceRefresh: boolean, gen: number) {
    const actionable = targets.filter((r) => !r.missingSource);
    let cursor = 0;

    async function worker() {
      while (alive && gen === loadGen) {
        const idx = cursor++;
        if (idx >= actionable.length) return;
        const spec = actionable[idx];
        try {
          const { entries, usedFallbackPopular } = await invokeRowData(spec, media, forceRefresh);
          if (!alive || gen !== loadGen) return;
          const updated: FeedRowState = {
            ...spec,
            status: entries.length > 0 ? 'loaded' : 'empty',
            entries,
            error: null,
            usedFallbackPopular,
            subtitle:
              usedFallbackPopular && !spec.isSavedSearch
                ? `Populares (sem recentes) · ${langDisplayName(spec.sourceLang)}`
                : spec.subtitle,
          };
          rows = rows.map((r) => (r.rowKey === spec.rowKey ? updated : r));
          if (entries.length > 0) {
            void fetchCoversForRow(updated, gen);
          }
        } catch (err) {
          if (!alive || gen !== loadGen) return;
          const updated: FeedRowState = {
            ...spec,
            status: 'error',
            entries: [],
            error: toFriendlyError(err),
          };
          rows = rows.map((r) => (r.rowKey === spec.rowKey ? updated : r));
        }
      }
    }

    const workers = Array.from({ length: Math.min(MAX_CONCURRENCY, actionable.length) }, () => worker());
    await Promise.allSettled(workers);
  }

  async function loadFeed(forceRefresh: boolean) {
    const media = activeMedia;
    const mode = effectiveMode;
    const gen = ++loadGen;
    lastLoadedKey = `${media}::${mode}::${sourceListSig}::${configSig}`;

    const { specs, totalAuto, autoIncluded } = buildRowSpecs(INITIAL_BATCH_SIZE);
    loadedAutoCount = autoIncluded;
    totalAutoCount = totalAuto;

    if (specs.length === 0) {
      rows = [];
      isInitialLoading = false;
      isRefreshing = false;
      saveMediaCache(media, [], autoIncluded, totalAuto);
      return;
    }

    if (forceRefresh && rows.length > 0) {
      isRefreshing = true;
      isInitialLoading = false;
    } else {
      isInitialLoading = true;
      isRefreshing = false;
    }

    rows = specs;

    await runRowQueue(specs, media, forceRefresh, gen);
    if (!alive || gen !== loadGen) return;

    isInitialLoading = false;
    isRefreshing = false;
    saveMediaCache(media, rows, loadedAutoCount, totalAutoCount);
  }

  async function loadMoreAutoSources() {
    if (isLoadingMore || !hasMoreAutoSources) return;
    const media = activeMedia;
    const gen = loadGen;
    const nextSlice = compatibleSources.slice(loadedAutoCount, loadedAutoCount + LOAD_MORE_STEP);
    if (nextSlice.length === 0) return;

    isLoadingMore = true;
    const newSpecs: FeedRowState[] = nextSlice.map((src) => ({
      rowKey: `auto::${src.key}::${effectiveMode}`,
      kind: effectiveMode,
      title: formatSourceLabel(src),
      subtitle:
        media === 'novel'
          ? 'Populares · Light Novel'
          : `${sectionKindLabel(effectiveMode)} · ${langDisplayName(src.lang)}`,
      pkgName: src.pkgName,
      sourceId: src.sourceId,
      sourceName: src.name,
      sourceLang: src.lang,
      repoUrl: src.repoUrl,
      baseUrl: src.baseUrl,
      query: '',
      filters: null,
      isSavedSearch: false,
      status: 'loading',
      entries: [],
      error: null,
    }));

    const existingKeys = new Set(rows.map((r) => r.rowKey));
    const uniqueNew = newSpecs.filter((s) => !existingKeys.has(s.rowKey));
    rows = [...rows, ...uniqueNew];
    loadedAutoCount = Math.min(loadedAutoCount + nextSlice.length, compatibleSources.length);

    await runRowQueue(uniqueNew, media, false, gen);
    if (!alive || gen !== loadGen) return;
    isLoadingMore = false;
    saveMediaCache(media, rows, loadedAutoCount, totalAutoCount);
  }

  async function retryRow(rowKey: string) {
    const target = rows.find((r) => r.rowKey === rowKey);
    // Double-click guard + preserve sibling rows/scroll positions untouched.
    if (!target || target.missingSource || target.status === 'loading') return;

    const media = activeMedia;
    const parentGen = loadGen;
    const retryGen = (rowRetryGens.get(rowKey) || 0) + 1;
    rowRetryGens.set(rowKey, retryGen);
    const siblingsUntouched = Math.max(0, rows.length - 1);
    console.info(
      `[NoxFeedRetry] start rowKey=${rowKey} media=${media} siblingsUntouched=${siblingsUntouched} timeoutSec=${effectiveTimeoutSeconds}`
    );

    rows = rows.map((r) =>
      r.rowKey === rowKey ? { ...r, status: 'loading', error: null } : r
    );

    try {
      const { entries, usedFallbackPopular } = await invokeRowData(target, media, true);
      if (!alive || parentGen !== loadGen || rowRetryGens.get(rowKey) !== retryGen) return;
      const updated: FeedRowState = {
        ...target,
        status: entries.length > 0 ? 'loaded' : 'empty',
        entries,
        error: null,
        usedFallbackPopular,
        subtitle:
          usedFallbackPopular && !target.isSavedSearch
            ? `Populares (sem recentes) · ${langDisplayName(target.sourceLang)}`
            : target.subtitle,
      };
      rows = rows.map((r) => (r.rowKey === rowKey ? updated : r));
      saveMediaCache(media, rows, loadedAutoCount, totalAutoCount);
      console.info(
        `[NoxFeedRetry] done rowKey=${rowKey} status=${updated.status} entries=${entries.length}`
      );
      if (entries.length > 0) {
        void fetchCoversForRow(updated, parentGen);
      }
    } catch (err) {
      if (!alive || parentGen !== loadGen || rowRetryGens.get(rowKey) !== retryGen) return;
      rows = rows.map((r) =>
        r.rowKey === rowKey
          ? { ...r, status: 'error', entries: [], error: toFriendlyError(err) }
          : r
      );
      saveMediaCache(media, rows, loadedAutoCount, totalAutoCount);
      console.info(
        `[NoxFeedRetry] done rowKey=${rowKey} status=error`
      );
    }
  }

  async function retryAllFailed() {
    const targets = rows.filter((r) => r.status === 'error' && !r.missingSource);
    if (targets.length === 0) return;
    await Promise.allSettled(targets.map((r) => retryRow(r.rowKey)));
  }

  async function handleManualRefresh() {
    await loadFeedSettings();
    await loadFeed(true);
    if (alive) showNotice(`Feed de ${mediaDisplayLabel(activeMedia)} atualizado.`);
  }

  function switchFeedMode(next: 'latest' | 'popular') {
    if (activeMedia === 'novel' || feedMode === next) return;
    feedMode = next;
  }

  function openWorkCard(row: FeedRowState, entry: FeedEntry) {
    onOpenWork({
      pkgName: row.pkgName,
      sourceId: row.sourceId,
      url: entry.url,
      title: entry.title,
      thumbnailUrl: entry.thumbnailUrl || undefined,
      mediaType: activeMedia,
      origin: 'feed',
    });
  }

  function scrollCarousel(rowKey: string, direction: -1 | 1) {
    const el = rowScrollEls.get(rowKey);
    if (!el) return;
    el.scrollBy({ left: direction * Math.max(320, el.clientWidth * 0.72), behavior: 'smooth' });
  }

  function registerCarousel(node: HTMLElement, rowKey: string) {
    rowScrollEls.set(rowKey, node);
    return {
      update(nextKey: string) {
        if (nextKey !== rowKey) {
          rowScrollEls.delete(rowKey);
          rowKey = nextKey;
          rowScrollEls.set(rowKey, node);
        }
      },
      destroy() {
        rowScrollEls.delete(rowKey);
      },
    };
  }

  function toggleErrorDetails(rowKey: string) {
    expandedErrorRows.set(rowKey, !expandedErrorRows.get(rowKey));
  }

  // --- Persistence helpers ---
  async function persistEnabledSources(next: EnabledSourcesConfig) {
    modalSaving = true;
    modalError = '';
    try {
      await invoke('set_app_setting', {
        key: 'feed.enabledSources',
        valueJson: JSON.stringify(next),
      });
      enabledSourcesByMedia = next;
      configDirty = true;
    } catch (err) {
      modalError = toFriendlyError(err).message;
    } finally {
      modalSaving = false;
    }
  }

  async function persistSavedSearches(next: SavedSearchEntry[]) {
    modalSaving = true;
    modalError = '';
    try {
      await invoke('set_saved_searches', { items: next });
      savedSearches = next;
      configDirty = true;
    } catch (err) {
      modalError = toFriendlyError(err).message;
    } finally {
      modalSaving = false;
    }
  }

  async function persistShowSavedSearches(val: boolean) {
    showSavedSearches = val;
    configDirty = true;
    try {
      await invoke('set_app_setting', {
        key: 'feed.showSavedSearches',
        valueJson: JSON.stringify(val),
      });
    } catch (err) {
      modalError = toFriendlyError(err).message;
    }
  }

  async function persistFeedSections(next: FeedSectionItem[]) {
    modalSaving = true;
    modalError = '';
    try {
      await invoke('set_app_setting', {
        key: 'feed.sections',
        valueJson: JSON.stringify(next),
      });
      feedSections = next;
      hasExplicitSectionsConfig = true;
      configDirty = true;
    } catch (err) {
      modalError = toFriendlyError(err).message;
    } finally {
      modalSaving = false;
    }
  }

  async function persistFeedTimeout(sec: number) {
    const normalized = normalizeFeedTimeoutSeconds(sec);
    localTimeoutSeconds = normalized;
    onFeedTimeoutChange?.(normalized);
    try {
      await invoke('set_app_setting', {
        key: 'feed.timeoutSeconds',
        valueJson: JSON.stringify(normalized),
      });
      showNotice(`Tempo limite do Feed ajustado para ${normalized}s.`);
    } catch (err) {
      modalError = toFriendlyError(err).message;
    }
  }

  async function openManageModal(tab: 'rows' | 'sources' | 'saved') {
    modalError = '';
    configSearch = '';
    configTab = tab === 'sources' ? 'sources' : 'rows';
    configDirty = false;
    if (!ssFormSourceKey || !compatibleSourcesByKey.has(ssFormSourceKey)) {
      ssFormSourceKey = compatibleSources[0]?.key || '';
    }
    if (activeMedia === 'novel' && ssFormKind === 'latest') {
      ssFormKind = 'popular';
    }
    showConfigModal = true;
    await loadFeedSettings();
  }

  async function addUnifiedSectionRow(
    src: FeedSource,
    kind: 'latest' | 'popular' | 'search' | 'saved_search',
    name = '',
    query = '',
    filters: unknown[] | null = null,
  ) {
    const effectiveKind = activeMedia === 'novel' && kind === 'latest' ? 'popular' : kind;
    if (effectiveKind === 'search' && !query.trim() && !(filters && filters.length > 0)) {
      modalError = 'Digite um termo de busca para criar uma linha de busca.';
      return;
    }
    const newRow: FeedSectionItem = {
      id: makeStableFeedSectionId('sec'),
      mediaType: activeMedia,
      pkgName: src.pkgName,
      sourceId: src.sourceId,
      sourceName: src.name,
      kind: effectiveKind,
      name: name.trim() || undefined,
      query: effectiveKind === 'search' || effectiveKind === 'saved_search' ? query.trim() : '',
      filters: filters && filters.length > 0 ? filters : null,
    };
    const base = hasExplicitSectionsConfig ? feedSections : [];
    await persistFeedSections([...base, newRow]);
    if (!modalError) {
      showNotice(`Linha "${describeFeedSectionKind(newRow)}" de ${src.name} adicionada.`);
    }
  }

  async function addFormSectionRow() {
    const src = compatibleSourcesByKey.get(ssFormSourceKey);
    if (!src) {
      modalError = 'Selecione uma fonte instalada compatível.';
      return;
    }
    await addUnifiedSectionRow(src, ssFormKind, ssFormName, ssFormQuery, null);
    if (!modalError) {
      ssFormName = '';
      ssFormQuery = '';
    }
  }

  function startEditSectionRow(sec: FeedSectionItem) {
    ssEditingId = sec.id;
    ssEditKind = sec.kind;
    ssEditName = sec.name || '';
    ssEditQuery = sec.query || '';
    modalError = '';
  }

  async function saveEditSectionRow(sec: FeedSectionItem) {
    const effectiveKind = activeMedia === 'novel' && ssEditKind === 'latest' ? 'popular' : ssEditKind;
    if (effectiveKind === 'search' && !ssEditQuery.trim() && !(sec.filters && sec.filters.length > 0)) {
      modalError = 'O termo de busca não pode ficar vazio.';
      return;
    }
    const next = feedSections.map((item) =>
      item.id === sec.id
        ? {
            ...item,
            kind: effectiveKind,
            name: ssEditName.trim() || undefined,
            query: effectiveKind === 'search' || effectiveKind === 'saved_search' ? ssEditQuery.trim() : '',
          }
        : item
    );
    await persistFeedSections(next);
    if (!modalError) ssEditingId = '';
  }

  async function deleteSectionRow(id: string) {
    await persistFeedSections(feedSections.filter((s) => s.id !== id));
  }

  async function moveSectionRow(id: string, delta: -1 | 1) {
    const next = moveSectionInMedia(feedSections, id, delta, activeMedia);
    await persistFeedSections(next);
  }

  async function clearMediaSections() {
    await persistFeedSections(feedSections.filter((s) => s.mediaType !== activeMedia));
  }

  async function enableAllSourcesAsSections() {
    const existingOther = feedSections.filter((s) => s.mediaType !== activeMedia);
    const additions: FeedSectionItem[] = compatibleSources.map((src) => ({
      id: makeStableFeedSectionId('sec'),
      mediaType: activeMedia,
      pkgName: src.pkgName,
      sourceId: src.sourceId,
      sourceName: src.name,
      kind: activeMedia === 'novel' ? 'popular' : 'latest',
      query: '',
      filters: null,
    }));
    await persistFeedSections([...existingOther, ...additions]);
    showNotice(`${additions.length} fonte(s) adicionada(s) ao Feed.`);
  }

  async function resetToAutoMode() {
    modalSaving = true;
    modalError = '';
    try {
      const next: EnabledSourcesConfig = { ...enabledSourcesByMedia };
      delete next[activeMedia];
      await invoke('set_app_setting', {
        key: 'feed.enabledSources',
        valueJson: JSON.stringify(next),
      });
      await invoke('set_app_setting', {
        key: 'feed.sections',
        valueJson: JSON.stringify(feedSections.filter((s) => s.mediaType !== activeMedia)),
      });
      enabledSourcesByMedia = next;
      feedSections = feedSections.filter((s) => s.mediaType !== activeMedia);
      hasExplicitSectionsConfig = false;
      configDirty = true;
      showNotice('Feed restaurado para seleção automática das primeiras fontes.');
    } catch (err) {
      modalError = toFriendlyError(err).message;
    } finally {
      modalSaving = false;
    }
  }

  function closeManageModal() {
    showConfigModal = false;
    ssEditingId = '';
    modalError = '';
    if (configDirty) {
      configDirty = false;
      mediaCache.delete(activeMedia);
      void loadFeed(true);
    }
  }

  function handleWindowKeydown(e: KeyboardEvent) {
    if (e.key === 'Escape' && showConfigModal) {
      if (ssEditingId) {
        ssEditingId = '';
      } else {
        closeManageModal();
      }
    }
  }

  async function toggleSourceEnabled(sourceKey: string) {
    const current = hasExplicitEnabledConfig
      ? [...(enabledSourcesByMedia[activeMedia] ?? [])]
      : compatibleSources.slice(0, INITIAL_BATCH_SIZE).map((s) => s.key);
    const idx = current.indexOf(sourceKey);
    if (idx >= 0) {
      current.splice(idx, 1);
    } else {
      current.push(sourceKey);
    }
    await persistEnabledSources({ ...enabledSourcesByMedia, [activeMedia]: current });
  }

  async function moveEnabledSource(sourceKey: string, delta: -1 | 1) {
    if (!hasExplicitEnabledConfig) return;
    const current = [...(enabledSourcesByMedia[activeMedia] ?? [])];
    const idx = current.indexOf(sourceKey);
    if (idx < 0) return;
    const target = idx + delta;
    if (target < 0 || target >= current.length) return;
    const [item] = current.splice(idx, 1);
    current.splice(target, 0, item);
    await persistEnabledSources({ ...enabledSourcesByMedia, [activeMedia]: current });
  }

  async function enableAllSources() {
    const allKeys = compatibleSources.map((s) => s.key);
    await persistEnabledSources({ ...enabledSourcesByMedia, [activeMedia]: allKeys });
    showNotice(`${allKeys.length} fonte(s) ativada(s) no Feed.`);
  }

  async function resetToAutoSources() {
    const next: EnabledSourcesConfig = { ...enabledSourcesByMedia };
    delete next[activeMedia];
    await persistEnabledSources(next);
    showNotice('Feed restaurado para seleção automática das primeiras fontes.');
  }

  async function clearSelectedSources() {
    await persistEnabledSources({ ...enabledSourcesByMedia, [activeMedia]: [] });
  }

  async function useInstalledSourcesNow() {
    const next: EnabledSourcesConfig = { ...enabledSourcesByMedia };
    delete next[activeMedia];
    await persistEnabledSources(next);
    configDirty = false;
    mediaCache.delete(activeMedia);
    await loadFeed(true);
  }

  async function addSavedSearch() {
    const src = compatibleSourcesByKey.get(ssFormSourceKey);
    if (!src) {
      modalError = 'Selecione uma fonte instalada compatível.';
      return;
    }
    const query = ssFormQuery.trim();
    const kind: FeedSectionKind = activeMedia === 'novel' && ssFormKind === 'latest' ? 'popular' : ssFormKind;
    if (kind === 'search' && !query) {
      modalError = 'Digite um termo de busca para criar uma pesquisa salva.';
      return;
    }
    const name = ssFormName.trim() || (kind === 'search' ? query : `${src.name} · ${sectionKindLabel(kind)}`);
    const entry: SavedSearchEntry = {
      id: `${activeMedia}:${src.sourceId}:${Date.now()}`,
      name,
      query: kind === 'search' ? query : '',
      sourceId: src.sourceId,
      sourceName: src.name,
      pkgName: src.pkgName,
      mediaType: activeMedia,
      kind,
      filters: null,
    };
    await persistSavedSearches([entry, ...savedSearches]);
    if (!modalError) {
      ssFormName = '';
      ssFormQuery = '';
      showNotice(`"${name}" adicionado ao Feed.`);
    }
  }

  function startEditSavedSearch(ss: SavedSearchEntry) {
    ssEditingId = ss.id;
    ssEditName = ss.name || ss.query || '';
    ssEditQuery = ss.query || '';
    modalError = '';
  }

  async function saveEditSavedSearch(ss: SavedSearchEntry) {
    const nextName = ssEditName.trim();
    const nextQuery = ssEditQuery.trim();
    const kind: FeedSectionKind = ss.kind || (ss.query?.trim() ? 'search' : 'latest');
    if (kind === 'search' && !nextQuery && !ss.filters?.length) {
      modalError = 'O termo de busca não pode ficar vazio.';
      return;
    }
    const next = savedSearches.map((item) =>
      item.id === ss.id
        ? { ...item, name: nextName || nextQuery || item.sourceName, query: nextQuery }
        : item
    );
    await persistSavedSearches(next);
    if (!modalError) {
      ssEditingId = '';
    }
  }

  async function deleteSavedSearch(id: string) {
    const next = savedSearches.filter((item) => item.id !== id);
    await persistSavedSearches(next);
  }

  async function moveSavedSearch(id: string, delta: -1 | 1) {
    const mediaIds = mediaSavedSearches.map((s) => s.id);
    const idx = mediaIds.indexOf(id);
    const targetIdx = idx + delta;
    if (idx < 0 || targetIdx < 0 || targetIdx >= mediaIds.length) return;
    const reorderedMedia = [...mediaSavedSearches];
    const [moved] = reorderedMedia.splice(idx, 1);
    reorderedMedia.splice(targetIdx, 0, moved);
    const others = savedSearches.filter((s) => normalizeMedia(s.mediaType) !== activeMedia);
    await persistSavedSearches([...reorderedMedia, ...others]);
  }
</script>

<svelte:window onkeydown={handleWindowKeydown} />

<section class="feed-root" aria-label={`Feed de ${mediaDisplayLabel(activeMedia)}`}>
  <!-- Feed Header & Primary Actions -->
  <header class="feed-toolbar">
    <div class="feed-toolbar-top">
      <div class="feed-heading">
        <div class="feed-heading-icon" aria-hidden="true">
          <Icon name="rss" size={20} />
        </div>
        <div class="feed-heading-copy">
          <h2>Feed de {mediaDisplayLabel(activeMedia)}</h2>
          <p>
            {#if compatibleSources.length === 0}
              Nenhuma fonte instalada para {mediaDisplayLabel(activeMedia)}.
            {:else if activeSavedSearches.length > 0}
              {activeSavedSearches.length} pesquisa(s) salva(s) · {compatibleSources.length} fonte(s) disponível(is)
            {:else if hasExplicitEnabledConfig}
              {orderedEnabledSources.length} de {compatibleSources.length} fonte(s) selecionada(s)
            {:else}
              Exibição automática das primeiras fontes ({Math.min(loadedAutoCount || INITIAL_BATCH_SIZE, compatibleSources.length)} de {compatibleSources.length})
            {/if}
          </p>
        </div>
      </div>

      <div class="feed-actions">
        {#if onOpenBrowseSources}
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => onOpenBrowseSources?.()}>
            <Icon name="globe" size={15} />
            <span>Adicionar fonte</span>
          </button>
        {/if}
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => openManageModal('rows')}>
          <Icon name="layers" size={15} />
          <span>Organizar linhas ({mediaSections.length})</span>
        </button>
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => openManageModal('sources')}>
          <Icon name="settings" size={15} />
          <span>Gerenciar Feed</span>
        </button>
        <button
          type="button"
          class="btn btn-primary btn-sm"
          disabled={isRefreshing || isInitialLoading}
          onclick={handleManualRefresh}
        >
          <Icon name="refresh" size={15} />
          <span>{isRefreshing ? 'Atualizando...' : 'Atualizar Feed'}</span>
        </button>
      </div>
    </div>

    <div class="feed-toolbar-sub">
      {#if !isConfiguredForMedia || hasExplicitEnabledConfig}
        <div class="feed-segmented" role="group" aria-label="Ordenação das fontes">
          {#if activeMedia !== 'novel'}
            <button
              type="button"
              class="seg-pill"
              class:active={effectiveMode === 'latest'}
              onclick={() => switchFeedMode('latest')}
            >
              Recentes
            </button>
          {/if}
          <button
            type="button"
            class="seg-pill"
            class:active={effectiveMode === 'popular'}
            onclick={() => switchFeedMode('popular')}
          >
            Populares
          </button>
        </div>
      {/if}

      {#if rows.length > 0}
        <div class="feed-filter-input">
          <Icon name="search" size={15} />
          <input
            type="text"
            placeholder="Filtrar fontes ou obras carregadas..."
            aria-label="Filtrar fontes ou obras carregadas"
            bind:value={feedFilterText}
          />
          {#if feedFilterText}
            <button
              type="button"
              class="icon-mini"
              aria-label="Limpar filtro"
              onclick={() => (feedFilterText = '')}
            >
              <Icon name="close" size={13} />
            </button>
          {/if}
        </div>
      {/if}

      {#if noticeMsg}
        <div class="feed-inline-notice {noticeKind}" role="status">
          <Icon name={noticeKind === 'ok' ? 'check' : 'alert'} size={14} />
          <span>{noticeMsg}</span>
        </div>
      {/if}
    </div>
  </header>

  <!-- Failure Summary Banner (Android FeedFailureBanner parity) -->
  {#if failedRows.length > 0}
    <div class="feed-failure-banner" role="alert">
      <div class="failure-banner-left">
        <Icon name="alert" size={18} />
        <span>
          {failedRows.length === 1
            ? '1 fonte falhou ao carregar. As demais continuam disponíveis normalmente.'
            : `${failedRows.length} fontes falharam ao carregar. As demais continuam disponíveis normalmente.`}
        </span>
      </div>
      <button type="button" class="btn btn-tonal btn-sm" onclick={retryAllFailed}>
        <Icon name="refresh" size={14} />
        <span>Tentar falhas novamente</span>
      </button>
    </div>
  {/if}

  <!-- Main Feed Body -->
  {#if settingsLoading}
    <div class="feed-skeleton-list" aria-busy="true" aria-label="Carregando Feed">
      {#each [0, 1, 2] as skRow (skRow)}
        <div class="feed-row-card">
          <div class="sk-header"></div>
          <div class="sk-strip">
            {#each [0, 1, 2, 3, 4, 5] as skCard (skCard)}
              <div class="sk-card"></div>
            {/each}
          </div>
        </div>
      {/each}
    </div>
  {:else if compatibleSources.length === 0 && activeSavedSearches.length === 0}
    <div class="feed-empty-card">
      <div class="empty-icon-ring">
        <Icon name={mediaIconName(activeMedia)} size={32} />
      </div>
      <h3>Nenhuma extensão de {mediaDisplayLabel(activeMedia)} instalada</h3>
      <p>
        Instale fontes compatíveis com {mediaDisplayLabel(activeMedia)} para que o Feed carregue lançamentos e populares automaticamente.
      </p>
      <div class="feed-empty-actions">
        {#if onOpenBrowseSources}
          <button type="button" class="btn btn-primary" onclick={() => onOpenBrowseSources?.()}>
            <Icon name="globe" size={16} />
            <span>Adicionar fonte</span>
          </button>
        {/if}
        <button type="button" class="btn btn-tonal" onclick={() => openManageModal('sources')}>
          <Icon name="settings" size={16} />
          <span>Gerenciar Feed</span>
        </button>
      </div>
    </div>
  {:else if rows.length === 0 && !isInitialLoading}
    <div class="feed-empty-card">
      <div class="empty-icon-ring">
        <Icon name="rss" size={30} />
      </div>
      <h3>
        {#if hasExplicitEnabledConfig && orderedEnabledSources.length === 0 && activeSavedSearches.length === 0}
          Nenhuma fonte selecionada para {mediaDisplayLabel(activeMedia)}
        {:else if !showSavedSearches && mediaSavedSearches.length > 0}
          Pesquisas salvas ocultadas
        {:else}
          Nada exibido neste Feed agora
        {/if}
      </h3>
      <p>
        {#if hasExplicitEnabledConfig && orderedEnabledSources.length === 0 && activeSavedSearches.length === 0}
          Você pode restaurar o carregamento automático das fontes instaladas ou escolher exatamente quais extensões exibir.
        {:else}
          Escolha fontes, adicione pesquisas salvas ou atualize o Feed para buscar novidades reais.
        {/if}
      </p>
      <div class="feed-empty-actions">
        <button type="button" class="btn btn-primary" onclick={useInstalledSourcesNow}>
          <Icon name="layers" size={16} />
          <span>Usar fontes instaladas</span>
        </button>
        <button type="button" class="btn btn-tonal" onclick={() => openManageModal('saved')}>
          <Icon name="plus" size={16} />
          <span>Adicionar pesquisa salva</span>
        </button>
        <button type="button" class="btn btn-tonal" onclick={() => openManageModal('sources')}>
          <Icon name="settings" size={16} />
          <span>Selecionar extensões</span>
        </button>
      </div>
    </div>
  {:else if filteredRows.length === 0 && feedFilterText.trim()}
    <div class="feed-empty-card">
      <div class="empty-icon-ring">
        <Icon name="search" size={28} />
      </div>
      <h3>Nenhum item corresponde ao filtro</h3>
      <p>Nenhuma fonte ou obra carregada corresponde a "{feedFilterText.trim()}".</p>
      <button type="button" class="btn btn-tonal" onclick={() => (feedFilterText = '')}>
        Limpar filtro
      </button>
    </div>
  {:else}
    <div class="feed-rows">
      {#each filteredRows as row (row.rowKey)}
        <article class="feed-row-card" class:row-error={row.status === 'error'}>
          <div class="row-head">
            <div class="row-identity">
              <div class="row-source-icon">
                {#if row.pkgName && sourceIcons.get(row.pkgName)}
                  <img src={sourceIcons.get(row.pkgName)} alt={row.sourceName} />
                {:else}
                  <Icon name={mediaIconName(activeMedia)} size={18} />
                {/if}
              </div>
              <div class="row-title-block">
                <div class="row-title-line">
                  <h3>{row.title}</h3>
                  {#if row.isSavedSearch}
                    <span class="row-kind-badge saved">Pesquisa salva</span>
                  {:else if row.usedFallbackPopular}
                    <span class="row-kind-badge">Popular</span>
                  {/if}
                </div>
                <span class="row-subtitle">{row.subtitle}</span>
              </div>
            </div>

            <div class="row-controls">
              {#if row.status === 'loaded'}
                <span class="row-count">{row.entries.length} obra(s)</span>
                <div class="row-scroll-btns">
                  <button
                    type="button"
                    class="icon-mini"
                    title="Rolar para a esquerda"
                    aria-label="Rolar {row.title} para a esquerda"
                    onclick={() => scrollCarousel(row.rowKey, -1)}
                  >
                    <Icon name="back" size={14} />
                  </button>
                  <button
                    type="button"
                    class="icon-mini"
                    title="Rolar para a direita"
                    aria-label="Rolar {row.title} para a direita"
                    onclick={() => scrollCarousel(row.rowKey, 1)}
                  >
                    <Icon name="forward" size={14} />
                  </button>
                </div>
              {/if}
              {#if !row.missingSource}
                <button
                  type="button"
                  class="icon-mini"
                  disabled={row.status === 'loading'}
                  title="Atualizar esta seção"
                  aria-label="Atualizar {row.title}"
                  onclick={() => retryRow(row.rowKey)}
                >
                  <Icon name="refresh" size={14} />
                </button>
              {/if}
            </div>
          </div>

          {#if row.status === 'loading'}
            <div class="sk-strip" aria-busy="true">
              {#each [0, 1, 2, 3, 4, 5] as sk (sk)}
                <div class="sk-card"></div>
              {/each}
            </div>
          {:else if row.status === 'error' && row.error}
            <div class="row-error-body">
              <div class="row-error-icon" aria-hidden="true">
                <Icon name="alert" size={20} />
              </div>
              <div class="row-error-copy">
                <strong>{row.error.title}</strong>
                <p>{row.error.message}</p>
                {#if row.error.technical && expandedErrorRows.get(row.rowKey)}
                  <code class="row-error-tech">{row.error.technical}</code>
                {/if}
              </div>
              <div class="row-error-actions">
                {#if row.missingSource}
                  <button type="button" class="btn btn-tonal btn-sm" onclick={() => openManageModal('saved')}>
                    Editar
                  </button>
                  {#if onOpenBrowseSources}
                    <button type="button" class="btn btn-primary btn-sm" onclick={() => onOpenBrowseSources?.()}>
                      Adicionar fonte
                    </button>
                  {/if}
                {:else}
                  {#if row.error.technical}
                    <button type="button" class="btn btn-ghost btn-sm" onclick={() => toggleErrorDetails(row.rowKey)}>
                      {expandedErrorRows.get(row.rowKey) ? 'Ocultar detalhes' : 'Detalhes'}
                    </button>
                  {/if}
                  <button type="button" class="btn btn-tonal btn-sm" onclick={() => retryRow(row.rowKey)}>
                    <Icon name="refresh" size={14} />
                    <span>Tentar novamente</span>
                  </button>
                {/if}
              </div>
            </div>
          {:else if row.status === 'empty'}
            <div class="row-empty-body">
              <span>Nenhuma obra retornada por esta seção no momento.</span>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => retryRow(row.rowKey)}>
                <Icon name="refresh" size={14} />
                <span>Tentar novamente</span>
              </button>
            </div>
          {:else}
            <div class="feed-carousel" use:registerCarousel={row.rowKey}>
              {#each row.entries as entry (row.rowKey + '::' + entry.url)}
                {@const inLib = isWorkInLibrary(row.sourceId, entry.url)}
                {@const coverUrl = coverSrcFor(row.sourceId, entry.thumbnailUrl)}
                <button
                  type="button"
                  class="feed-card"
                  class:in-library={inLib}
                  aria-label="{entry.title}{inLib ? ' — Na biblioteca' : ''}"
                  onclick={() => openWorkCard(row, entry)}
                >
                  <div class="feed-cover-wrap">
                    {#if coverUrl}
                      <img
                        src={coverUrl}
                        alt={entry.title}
                        loading="lazy"
                        decoding="async"
                        onerror={() => handleCoverError(row, entry)}
                      />
                    {:else}
                      <div class="feed-cover-fallback">
                        <span>{(entry.title || '?').slice(0, 1).toUpperCase()}</span>
                      </div>
                    {/if}
                    {#if inLib}
                      <span class="lib-badge">
                        <Icon name="check" size={11} />
                        <span>Na biblioteca</span>
                      </span>
                    {/if}
                    <div class="feed-cover-scrim">
                      <span class="feed-card-title">{entry.title}</span>
                    </div>
                  </div>
                </button>
              {/each}
            </div>
          {/if}
        </article>
      {/each}

      {#if hasMoreAutoSources}
        <div class="feed-load-more">
          <button
            type="button"
            class="btn btn-tonal"
            disabled={isLoadingMore}
            onclick={loadMoreAutoSources}
          >
            <Icon name={isLoadingMore ? 'refresh' : 'plus'} size={15} />
            <span>
              {isLoadingMore
                ? 'Carregando mais fontes...'
                : `Carregar mais fontes (${loadedAutoCount}/${totalAutoCount})`}
            </span>
          </button>
        </div>
      {/if}
    </div>
  {/if}
</section>

<!-- Feed Management Modal -->
{#if showConfigModal}
  <div
    class="modal-backdrop"
    role="presentation"
    onclick={(e) => {
      if (e.target === e.currentTarget) closeManageModal();
    }}
  >
    <div
      class="modal-card feed-modal"
      role="dialog"
      aria-modal="true"
      aria-labelledby="feed-modal-title"
      tabindex="-1"
    >
      <div class="modal-head">
        <div>
          <h2 id="feed-modal-title">Gerenciar Feed · {mediaDisplayLabel(activeMedia)}</h2>
          <p class="modal-subtitle">
            As alterações são salvas localmente e isoladas para {mediaDisplayLabel(activeMedia)}.
          </p>
        </div>
        <button type="button" class="icon-btn" aria-label="Fechar gerenciamento do Feed" onclick={closeManageModal}>
          <Icon name="close" size={18} />
        </button>
      </div>

      <div class="modal-tabs" role="tablist">
        <button
          type="button"
          role="tab"
          aria-selected={configTab === 'rows'}
          class="modal-tab"
          class:active={configTab === 'rows'}
          onclick={() => {
            configTab = 'rows';
            modalError = '';
          }}
        >
          <Icon name="layers" size={15} />
          <span>Linhas do Feed e ordem ({mediaSections.length})</span>
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={configTab === 'sources'}
          class="modal-tab"
          class:active={configTab === 'sources'}
          onclick={() => {
            configTab = 'sources';
            modalError = '';
          }}
        >
          <Icon name="settings" size={15} />
          <span>Fontes rápidas e tempo limite</span>
        </button>
      </div>

      {#if modalError}
        <div class="modal-err" role="alert">
          <Icon name="alert" size={15} />
          <span>{modalError}</span>
        </div>
      {/if}

      {#if configTab === 'rows'}
        <div class="ss-form-box">
          <div class="ss-form-title">Adicionar linha (permite várias linhas da mesma extensão)</div>
          {#if compatibleSources.length === 0}
            <div class="modal-empty">
              <p>Instale uma extensão de {mediaDisplayLabel(activeMedia)} para adicionar linhas ao Feed.</p>
              {#if onOpenBrowseSources}
                <button
                  type="button"
                  class="btn btn-primary btn-sm"
                  onclick={() => {
                    closeManageModal();
                    onOpenBrowseSources?.();
                  }}
                >
                  <Icon name="globe" size={14} />
                  <span>Adicionar fonte</span>
                </button>
              {/if}
            </div>
          {:else}
            <div class="ss-form-grid">
              <NoxSelect
                value={ssFormSourceKey}
                ariaLabel="Extensão"
                minWidth="200px"
                options={compatibleSources.map((src) => ({
                  value: src.key,
                  label: `${formatSourceLabel(src)} (${langBadge(src.lang)})`,
                }))}
                onchange={(v) => (ssFormSourceKey = String(v))}
              />

              <div class="feed-segmented compact" role="group" aria-label="Tipo de linha">
                {#if activeMedia !== 'novel'}
                  <button type="button" class="seg-pill" class:active={ssFormKind === 'latest'} onclick={() => (ssFormKind = 'latest')}>
                    Recentes
                  </button>
                {/if}
                <button type="button" class="seg-pill" class:active={ssFormKind === 'popular'} onclick={() => (ssFormKind = 'popular')}>
                  Populares
                </button>
                <button type="button" class="seg-pill" class:active={ssFormKind === 'search'} onclick={() => (ssFormKind = 'search')}>
                  Busca
                </button>
                <button type="button" class="seg-pill" class:active={ssFormKind === 'saved_search'} onclick={() => (ssFormKind = 'saved_search')}>
                  Busca salva
                </button>
              </div>
            </div>

            <div class="ss-form-row">
              <input
                type="text"
                class="nox-input"
                placeholder="Nome opcional da linha (ex.: Fantasia)"
                bind:value={ssFormName}
              />
              {#if ssFormKind === 'search' || ssFormKind === 'saved_search'}
                <input
                  type="text"
                  class="nox-input"
                  placeholder="Termo de busca..."
                  bind:value={ssFormQuery}
                  onkeydown={(e) => {
                    if (e.key === 'Enter') void addFormSectionRow();
                  }}
                />
              {/if}
              <button type="button" class="btn btn-primary btn-sm" disabled={modalSaving} onclick={addFormSectionRow}>
                <Icon name="plus" size={14} />
                <span>Adicionar linha</span>
              </button>
            </div>
          {/if}
        </div>

        <div class="modal-list">
          {#if mediaSections.length === 0}
            <div class="modal-empty">
              <p>Nenhuma linha personalizada ainda para {mediaDisplayLabel(activeMedia)}.</p>
              <span class="modal-hint">Adicione linhas acima (Recentes, Populares, Busca ou Busca salva) — inclusive várias da mesma extensão — ou use o modo automático.</span>
            </div>
          {:else}
            {#each mediaSections as sec, idx (sec.id)}
              <div class="source-manage-row enabled">
                {#if ssEditingId === sec.id}
                  <div class="ss-edit-inline">
                    <NoxSelect
                      value={ssEditKind}
                      ariaLabel="Tipo"
                      minWidth="136px"
                      options={[
                        ...(activeMedia !== 'novel' ? [{ value: 'latest', label: 'Recentes' }] : []),
                        { value: 'popular', label: 'Populares' },
                        { value: 'search', label: 'Busca' },
                        { value: 'saved_search', label: 'Busca salva' },
                      ]}
                      onchange={(v) => (ssEditKind = String(v) as any)}
                    />
                    <input type="text" class="nox-input" placeholder="Nome exibido" bind:value={ssEditName} />
                    {#if ssEditKind === 'search' || ssEditKind === 'saved_search'}
                      <input type="text" class="nox-input" placeholder="Termo de busca" bind:value={ssEditQuery} />
                    {/if}
                    <button type="button" class="btn btn-primary btn-sm" disabled={modalSaving} onclick={() => saveEditSectionRow(sec)}>
                      Salvar
                    </button>
                    <button type="button" class="btn btn-ghost btn-sm" onclick={() => (ssEditingId = '')}>
                      Cancelar
                    </button>
                  </div>
                {:else}
                  <div class="source-manage-icon">
                    {#if sourceIcons.get(sec.pkgName)}
                      <img src={sourceIcons.get(sec.pkgName)} alt={sec.sourceName} />
                    {:else}
                      <Icon name={mediaIconName(activeMedia)} size={18} />
                    {/if}
                  </div>
                  <div class="source-manage-copy">
                    <strong>{sec.sourceName}</strong>
                    <span>{describeFeedSectionKind(sec)}</span>
                  </div>
                  <div class="source-manage-actions">
                    <button
                      type="button"
                      class="icon-mini"
                      disabled={idx === 0 || modalSaving}
                      title="Mover para cima"
                      aria-label="Mover {sec.sourceName} ({describeFeedSectionKind(sec)}) para cima"
                      onclick={() => moveSectionRow(sec.id, -1)}
                    >
                      <Icon name="arrowUp" size={15} />
                    </button>
                    <button
                      type="button"
                      class="icon-mini"
                      disabled={idx === mediaSections.length - 1 || modalSaving}
                      title="Mover para baixo"
                      aria-label="Mover {sec.sourceName} ({describeFeedSectionKind(sec)}) para baixo"
                      onclick={() => moveSectionRow(sec.id, 1)}
                    >
                      <Icon name="arrowDown" size={15} />
                    </button>
                    <button
                      type="button"
                      class="icon-mini"
                      title="Editar linha"
                      aria-label="Editar linha {describeFeedSectionKind(sec)}"
                      onclick={() => startEditSectionRow(sec)}
                    >
                      <Icon name="edit" size={14} />
                    </button>
                    <button
                      type="button"
                      class="icon-mini danger"
                      title="Remover linha"
                      aria-label="Remover linha {describeFeedSectionKind(sec)}"
                      disabled={modalSaving}
                      onclick={() => deleteSectionRow(sec.id)}
                    >
                      <Icon name="trash" size={14} />
                    </button>
                  </div>
                {/if}
              </div>
            {/each}
          {/if}
          {#if otherMediaSectionsCount > 0}
            <div class="modal-hint-foot">
              {otherMediaSectionsCount} linha(s) de outras mídias preservada(s) em isolamento.
            </div>
          {/if}
        </div>
      {:else}
        <div class="modal-section-controls">
          <div class="modal-timeout-row">
            <span class="modal-timeout-label">Tempo limite de carregamento do Feed ({effectiveTimeoutSeconds}s)</span>
            <div class="timeout-chip-row" role="group" aria-label="Tempo limite do Feed">
              {#each ALLOWED_FEED_TIMEOUT_SECONDS as sec (sec)}
                <button
                  type="button"
                  class="seg-pill"
                  class:active={effectiveTimeoutSeconds === sec}
                  onclick={() => persistFeedTimeout(sec)}
                >
                  {sec}s
                </button>
              {/each}
            </div>
          </div>

          <label class="modal-toggle-row">
            <span>Mostrar pesquisas e buscas salvas no Feed</span>
            <span class="nox-switch">
              <input
                type="checkbox"
                checked={showSavedSearches}
                onchange={(e) => persistShowSavedSearches((e.currentTarget as HTMLInputElement).checked)}
              />
              <span class="slider"></span>
            </span>
          </label>

          <div class="modal-quick-actions">
            <button type="button" class="btn btn-tonal btn-sm" disabled={modalSaving || compatibleSources.length === 0} onclick={enableAllSourcesAsSections}>
              Adicionar todas ({compatibleSources.length})
            </button>
            <button type="button" class="btn btn-tonal btn-sm" disabled={modalSaving} onclick={resetToAutoMode}>
              Automático (6 primeiras)
            </button>
            <button type="button" class="btn btn-ghost btn-sm" disabled={modalSaving || mediaSections.length === 0} onclick={clearMediaSections}>
              Limpar linhas desta mídia
            </button>
          </div>

          {#if compatibleSources.length > 5}
            <input
              type="text"
              class="nox-input"
              placeholder="Buscar extensão ou idioma..."
              bind:value={configSearch}
            />
          {/if}
        </div>

        <div class="modal-list">
          {#if compatibleSources.length === 0}
            <div class="modal-empty">
              <p>Nenhuma fonte de {mediaDisplayLabel(activeMedia)} instalada.</p>
            </div>
          {:else if modalOrderedSources.length === 0}
            <div class="modal-empty">
              <p>Nenhuma fonte encontrada para "{configSearch.trim()}".</p>
            </div>
          {:else}
            {#each modalOrderedSources as src (src.key)}
              {@const countForSrc = mediaSections.filter((s) => s.pkgName === src.pkgName && s.sourceId === src.sourceId).length}
              <div class="source-manage-row" class:enabled={countForSrc > 0}>
                <div class="source-manage-icon">
                  {#if sourceIcons.get(src.pkgName)}
                    <img src={sourceIcons.get(src.pkgName)} alt={src.name} />
                  {:else}
                    <Icon name={mediaIconName(activeMedia)} size={18} />
                  {/if}
                </div>
                <div class="source-manage-copy">
                  <strong>{formatSourceLabel(src)}</strong>
                  <span>{langDisplayName(src.lang)}{countForSrc > 0 ? ` · ${countForSrc} linha(s) no Feed` : ''}</span>
                </div>
                <div class="source-manage-actions">
                  {#if activeMedia !== 'novel'}
                    <button
                      type="button"
                      class="btn btn-tonal btn-sm"
                      disabled={modalSaving}
                      onclick={() => addUnifiedSectionRow(src, 'latest')}
                    >
                      + Recentes
                    </button>
                  {/if}
                  <button
                    type="button"
                    class="btn btn-tonal btn-sm"
                    disabled={modalSaving}
                    onclick={() => addUnifiedSectionRow(src, 'popular')}
                  >
                    + Populares
                  </button>
                </div>
              </div>
            {/each}
          {/if}
        </div>
      {/if}

      <div class="modal-foot">
        <span class="modal-hint">
          {configDirty ? 'Alterações salvas — o Feed será recarregado ao fechar.' : 'Configuração sincronizada com o banco local.'}
        </span>
        <button type="button" class="btn btn-primary btn-sm" onclick={closeManageModal}>
          Concluir
        </button>
      </div>
    </div>
  </div>
{/if}

<style>
  .feed-root {
    display: flex;
    flex-direction: column;
    gap: 16px;
    width: 100%;
    max-width: var(--page-max-w);
    margin: 0 auto;
    padding-bottom: 132px;
  }

  .feed-toolbar {
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 16px 18px;
    border-radius: var(--radius-lg);
    background: var(--surface-glass);
    border: 1px solid var(--glass-border, var(--outline-variant));
    backdrop-filter: blur(var(--glass-blur, 14px));
    -webkit-backdrop-filter: blur(var(--glass-blur, 14px));
    box-shadow: var(--shadow-card);
  }

  .feed-toolbar-top {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
  }

  .feed-heading {
    display: flex;
    align-items: center;
    gap: 12px;
    min-width: 0;
  }

  .feed-heading-icon {
    width: 42px;
    height: 42px;
    border-radius: 13px;
    flex-shrink: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    background: color-mix(in srgb, var(--primary) 24%, transparent);
    border: 1px solid color-mix(in srgb, var(--primary) 42%, transparent);
    color: var(--accent);
  }

  .feed-heading-copy h2 {
    margin: 0;
    font-size: 1.12rem;
    font-weight: 750;
    color: var(--text);
    line-height: 1.2;
  }

  .feed-heading-copy p {
    margin: 2px 0 0;
    font-size: 0.82rem;
    color: var(--text-dim);
  }

  .feed-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }

  .feed-toolbar-sub {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 10px;
  }

  .feed-segmented {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    padding: 3px;
    border-radius: var(--radius-pill);
    background: var(--surface-container);
    border: 1px solid var(--outline-variant);
  }

  .feed-segmented.compact .seg-pill {
    padding: 5px 11px;
    font-size: 0.78rem;
  }

  .seg-pill {
    border: 1px solid transparent;
    background: transparent;
    color: var(--text-muted);
    padding: 6px 14px;
    border-radius: var(--radius-pill);
    font-size: 0.82rem;
    font-weight: 650;
    cursor: pointer;
    transition: background var(--transition-fast), color var(--transition-fast), border-color var(--transition-fast);
  }

  .seg-pill:hover {
    color: var(--text);
    background: color-mix(in srgb, var(--primary) 16%, transparent);
  }

  .seg-pill.active {
    background: var(--primary);
    color: var(--on-primary);
    border-color: var(--primary-hover);
  }

  .feed-filter-input {
    display: flex;
    align-items: center;
    gap: 8px;
    flex: 1 1 220px;
    max-width: 380px;
    height: 36px;
    padding: 0 12px;
    border-radius: var(--radius-pill);
    background: var(--surface-container);
    border: 1px solid var(--outline-variant);
    color: var(--text-dim);
  }

  .feed-filter-input:focus-within {
    border-color: var(--primary);
    box-shadow: 0 0 0 2px color-mix(in srgb, var(--primary) 24%, transparent);
  }

  .feed-filter-input input {
    flex: 1;
    min-width: 0;
    border: none;
    background: transparent;
    outline: none;
    font-size: 0.84rem;
    color: var(--text);
  }

  .feed-inline-notice {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 5px 11px;
    border-radius: var(--radius-pill);
    font-size: 0.78rem;
    font-weight: 600;
    margin-inline-start: auto;
  }

  .feed-inline-notice.ok {
    background: var(--ok-container);
    color: var(--ok);
  }

  .feed-inline-notice.err {
    background: var(--error-container);
    color: var(--on-error-container);
  }

  .feed-failure-banner {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 11px 16px;
    border-radius: var(--radius-md);
    background: color-mix(in srgb, var(--accent-soft) 72%, var(--surface-high));
    border: 1px solid color-mix(in srgb, var(--accent) 42%, transparent);
    color: var(--text);
    font-size: 0.84rem;
  }

  .failure-banner-left {
    display: flex;
    align-items: center;
    gap: 9px;
    color: var(--accent);
    font-weight: 600;
  }

  .feed-rows,
  .feed-skeleton-list {
    display: flex;
    flex-direction: column;
    gap: 14px;
  }

  .feed-row-card {
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 14px 16px;
    border-radius: var(--radius-lg);
    background: var(--surface-glass);
    border: 1px solid var(--glass-border, var(--outline-variant));
    backdrop-filter: blur(var(--glass-blur, 12px));
    -webkit-backdrop-filter: blur(var(--glass-blur, 12px));
    box-shadow: var(--shadow-card);
  }

  .feed-row-card.row-error {
    border-color: color-mix(in srgb, var(--error) 42%, transparent);
  }

  .row-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
  }

  .row-identity {
    display: flex;
    align-items: center;
    gap: 11px;
    min-width: 0;
    flex: 1;
  }

  .row-source-icon {
    width: 34px;
    height: 34px;
    border-radius: 10px;
    overflow: hidden;
    flex-shrink: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    background: color-mix(in srgb, var(--primary) 26%, var(--surface-high));
    border: 1px solid var(--outline-variant);
    color: var(--secondary);
  }

  .row-source-icon img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }

  .row-title-block {
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .row-title-line {
    display: flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
  }

  .row-title-line h3 {
    margin: 0;
    font-size: 0.98rem;
    font-weight: 720;
    color: var(--text);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .row-kind-badge {
    padding: 2px 8px;
    border-radius: var(--radius-pill);
    font-size: 0.68rem;
    font-weight: 700;
    background: color-mix(in srgb, var(--primary) 24%, transparent);
    color: var(--secondary);
    flex-shrink: 0;
  }

  .row-kind-badge.saved {
    background: var(--accent-soft);
    color: var(--accent);
    border: 1px solid color-mix(in srgb, var(--accent) 34%, transparent);
  }

  .row-subtitle {
    font-size: 0.78rem;
    color: var(--text-dim);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .row-controls {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
  }

  .row-count {
    font-size: 0.76rem;
    font-weight: 600;
    color: var(--text-dim);
    white-space: nowrap;
  }

  .row-scroll-btns {
    display: inline-flex;
    align-items: center;
    gap: 4px;
  }

  .icon-mini {
    width: 28px;
    height: 28px;
    padding: 0;
    border-radius: var(--radius-pill);
    border: 1px solid var(--outline-variant);
    background: var(--surface-high);
    color: var(--text-muted);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    cursor: pointer;
    transition: background var(--transition-fast), border-color var(--transition-fast), color var(--transition-fast);
  }

  .icon-mini:hover:not(:disabled) {
    background: color-mix(in srgb, var(--primary) 24%, var(--surface-highest));
    border-color: var(--primary);
    color: var(--text);
  }

  .icon-mini.danger:hover:not(:disabled) {
    background: var(--error-container);
    border-color: var(--error);
    color: var(--error);
  }

  .icon-mini:disabled {
    opacity: 0.38;
    cursor: not-allowed;
  }

  .feed-carousel {
    display: flex;
    gap: 12px;
    overflow-x: auto;
    overflow-y: hidden;
    padding: 2px 2px 8px;
    scroll-snap-type: x proximity;
    scrollbar-width: thin;
  }

  .feed-card {
    flex: 0 0 144px;
    width: 144px;
    padding: 0;
    border-radius: var(--radius-md);
    border: 1px solid var(--outline-variant);
    background: var(--surface-container);
    overflow: hidden;
    cursor: pointer;
    text-align: start;
    scroll-snap-align: start;
    transition: transform var(--transition-fast), border-color var(--transition-fast), box-shadow var(--transition-fast);
  }

  .feed-card:hover {
    transform: translateY(-3px);
    border-color: var(--primary);
    box-shadow: 0 8px 22px color-mix(in srgb, var(--primary) 28%, transparent);
  }

  .feed-card:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }

  .feed-card.in-library {
    border-color: color-mix(in srgb, var(--accent) 52%, transparent);
  }

  .feed-cover-wrap {
    position: relative;
    width: 100%;
    aspect-ratio: 2 / 3;
    background: var(--surface-high);
    overflow: hidden;
  }

  .feed-cover-wrap img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
    transition: transform 220ms ease;
  }

  .feed-card:hover .feed-cover-wrap img {
    transform: scale(1.03);
  }

  .feed-cover-fallback {
    width: 100%;
    height: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 1.9rem;
    font-weight: 800;
    color: var(--secondary);
    background: linear-gradient(
      155deg,
      color-mix(in srgb, var(--primary) 38%, transparent),
      var(--surface-container)
    );
  }

  .lib-badge {
    position: absolute;
    top: 7px;
    inset-inline-start: 7px;
    display: inline-flex;
    align-items: center;
    gap: 4px;
    padding: 3px 7px;
    border-radius: var(--radius-xs);
    background: var(--accent);
    color: var(--on-accent);
    font-size: 0.66rem;
    font-weight: 750;
    box-shadow: 0 2px 10px rgba(0, 0, 0, 0.45);
  }

  .feed-cover-scrim {
    position: absolute;
    inset: auto 0 0 0;
    padding: 28px 9px 8px;
    background: linear-gradient(to top, rgba(6, 4, 11, 0.94), transparent);
  }

  .feed-card-title {
    font-size: 0.78rem;
    font-weight: 640;
    line-height: 1.24;
    color: #fff;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }

  .row-error-body {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-start;
    gap: 12px;
    padding: 12px 14px;
    border-radius: var(--radius-md);
    background: var(--error-container);
    border: 1px solid color-mix(in srgb, var(--error) 35%, transparent);
    color: var(--on-error-container);
  }

  .row-error-icon {
    color: var(--error);
    flex-shrink: 0;
    margin-top: 2px;
  }

  .row-error-copy {
    flex: 1 1 220px;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 4px;
    font-size: 0.82rem;
  }

  .row-error-copy p {
    margin: 0;
    opacity: 0.92;
    line-height: 1.4;
  }

  .row-error-tech {
    margin-top: 4px;
    padding: 8px 10px;
    border-radius: var(--radius-xs);
    background: rgba(0, 0, 0, 0.36);
    font-family: var(--font-mono);
    font-size: 0.72rem;
    white-space: pre-wrap;
    word-break: break-word;
  }

  .row-error-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
  }

  .row-empty-body {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 14px;
    border-radius: var(--radius-md);
    background: var(--surface-container);
    color: var(--text-dim);
    font-size: 0.84rem;
  }

  .feed-empty-card {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    text-align: center;
    gap: 8px;
    padding: clamp(14px, 2.2vh, 26px) 22px;
    border-radius: var(--radius-xl);
    background: var(--surface-glass);
    border: 1px solid var(--glass-border, var(--outline-variant));
    max-width: 660px;
    margin: 4px auto 16px;
  }

  .feed-empty-card h3 {
    margin: 0;
    font-size: 1.05rem;
    font-weight: 750;
    color: var(--text);
  }

  .feed-empty-card p {
    margin: 0;
    font-size: 0.86rem;
    line-height: 1.4;
    color: var(--text-dim);
    max-width: 48ch;
  }

  .feed-empty-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    justify-content: center;
    margin-top: 2px;
  }

  @media (max-height: 780px) {
    .feed-toolbar {
      padding: 10px 14px;
      gap: 8px;
    }
    .feed-heading-icon {
      width: 34px;
      height: 34px;
      border-radius: 10px;
    }
    .feed-heading-copy h2 {
      font-size: 1.02rem;
    }
    .feed-heading-copy p {
      font-size: 0.78rem;
    }
    .feed-empty-card {
      padding: 14px 20px;
      gap: 6px;
      margin: 2px auto 10px;
    }
    .feed-empty-card .empty-icon-ring {
      width: 44px;
      height: 44px;
    }
    .feed-empty-card h3 {
      font-size: 1rem;
    }
    .feed-empty-card p {
      font-size: 0.83rem;
      line-height: 1.35;
    }
  }

  .feed-load-more {
    display: flex;
    justify-content: center;
    padding: 8px 0 12px;
  }

  /* Skeleton shimmer */
  .sk-header {
    width: 210px;
    height: 18px;
    border-radius: var(--radius-xs);
    background: var(--surface-high);
  }

  .sk-strip {
    display: flex;
    gap: 12px;
    overflow: hidden;
  }

  .sk-card {
    flex: 0 0 144px;
    width: 144px;
    aspect-ratio: 2 / 3;
    border-radius: var(--radius-md);
    background: linear-gradient(
      90deg,
      var(--surface-high) 25%,
      var(--surface-highest) 50%,
      var(--surface-high) 75%
    );
    background-size: 200% 100%;
    animation: feed-shimmer 1.4s ease-in-out infinite;
  }

  @keyframes feed-shimmer {
    0% { background-position: 200% 0; }
    100% { background-position: -200% 0; }
  }

  /* Management Modal */
  .feed-modal {
    max-width: 680px;
    max-height: 86vh;
  }

  .modal-subtitle {
    margin: 3px 0 0;
    font-size: 0.8rem;
    color: var(--text-dim);
  }

  .modal-tabs {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    border-bottom: 1px solid var(--outline-variant);
    padding-bottom: 10px;
  }

  .modal-tab {
    display: inline-flex;
    align-items: center;
    gap: 7px;
    padding: 8px 14px;
    border-radius: var(--radius-pill);
    border: 1px solid var(--outline-variant);
    background: var(--surface-container);
    color: var(--text-muted);
    font-size: 0.84rem;
    font-weight: 650;
    cursor: pointer;
    transition: background var(--transition-fast), border-color var(--transition-fast), color var(--transition-fast);
  }

  .modal-tab.active {
    background: color-mix(in srgb, var(--primary) 26%, var(--surface-high));
    border-color: var(--accent);
    color: var(--accent);
  }

  .modal-err {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 10px 12px;
    border-radius: var(--radius-sm);
    background: var(--error-container);
    color: var(--on-error-container);
    font-size: 0.82rem;
  }

  .modal-section-controls {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  .modal-toggle-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 10px 12px;
    border-radius: var(--radius-md);
    background: var(--surface-container);
    border: 1px solid var(--outline-variant);
    font-size: 0.88rem;
    font-weight: 600;
    cursor: pointer;
  }

  .modal-quick-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }

  .modal-list {
    display: flex;
    flex-direction: column;
    gap: 7px;
    max-height: 340px;
    overflow-y: auto;
    padding-inline-end: 2px;
  }

  .source-manage-row {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 12px;
    border-radius: var(--radius-md);
    background: var(--surface-container);
    border: 1px solid var(--outline-variant);
  }

  .source-manage-row.enabled {
    border-color: color-mix(in srgb, var(--primary) 48%, transparent);
    background: color-mix(in srgb, var(--primary) 10%, var(--surface-container));
  }

  .source-manage-icon {
    width: 34px;
    height: 34px;
    border-radius: 10px;
    overflow: hidden;
    flex-shrink: 0;
    background: var(--surface-high);
    display: flex;
    align-items: center;
    justify-content: center;
    color: var(--secondary);
  }

  .source-manage-icon img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }

  .source-manage-copy {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .source-manage-copy strong {
    font-size: 0.9rem;
    color: var(--text);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .source-manage-copy span {
    font-size: 0.76rem;
    color: var(--text-dim);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .source-manage-actions {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-shrink: 0;
  }

  .modal-timeout-row {
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding: 10px 12px;
    border-radius: var(--radius-md);
    background: color-mix(in srgb, var(--primary) 10%, var(--surface-container));
    border: 1px solid var(--outline-variant);
  }

  .modal-timeout-label {
    font-size: 0.82rem;
    font-weight: 700;
    color: var(--accent);
  }

  .timeout-chip-row {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .ss-form-box {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 12px;
    border-radius: var(--radius-md);
    background: color-mix(in srgb, var(--primary) 10%, var(--surface-container));
    border: 1px solid var(--outline-variant);
  }

  .ss-form-title {
    font-size: 0.82rem;
    font-weight: 700;
    color: var(--accent);
  }

  .ss-form-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
  }

  .ss-select {
    flex: 1 1 200px;
    min-width: 160px;
    height: 36px;
    padding: 0 10px;
  }

  .ss-form-row {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
  }

  .ss-form-row .nox-input {
    flex: 1 1 140px;
    height: 36px;
    padding: 0 12px;
  }

  .ss-edit-inline {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    width: 100%;
    align-items: center;
  }

  .ss-edit-inline .nox-input {
    flex: 1 1 130px;
    height: 34px;
    padding: 0 10px;
  }

  .modal-empty {
    text-align: center;
    padding: 20px 12px;
    color: var(--text-dim);
    font-size: 0.86rem;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 8px;
  }

  .modal-empty p {
    margin: 0;
  }

  .modal-hint,
  .modal-hint-foot {
    font-size: 0.76rem;
    color: var(--text-dim);
  }

  .modal-hint-foot {
    text-align: center;
    padding-top: 6px;
  }

  .modal-foot {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding-top: 10px;
    border-top: 1px solid var(--outline-variant);
  }

  /* Solid fallback when Liquid Glass or reduced motion is active */
  :global(.app[data-glass-enabled="false"]) .feed-toolbar,
  :global(.app[data-glass-enabled="false"]) .feed-row-card,
  :global(.app[data-glass-enabled="false"]) .feed-empty-card {
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
    background: var(--surface-high);
  }

  :global(.app[data-reduce-motion="true"]) .sk-card {
    animation: none;
  }

  @media (max-width: 720px) {
    .feed-toolbar {
      padding: 12px 14px;
    }

    .feed-card {
      flex: 0 0 124px;
      width: 124px;
    }

    .sk-card {
      flex: 0 0 124px;
      width: 124px;
    }

    .row-scroll-btns {
      display: none;
    }
  }
</style>
