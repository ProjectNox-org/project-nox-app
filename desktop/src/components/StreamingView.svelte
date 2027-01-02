<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { onMount } from 'svelte';
  import Icon from './Icon.svelte';
  import NoxSelect from './ui/NoxSelect.svelte';
  import ChapterDownloadButton from './ChapterDownloadButton.svelte';
  import { downloadStore } from '../lib/downloadStore.svelte';
  import { toFriendlyError } from '../lib/errors';
  import { ensureStreamingImg, getStreamingImg, inferReferer, markStreamingImgFailed } from '../lib/streamingImages.svelte';
  import {
    applyAmbientCssVars,
    DEFAULT_NOX_PALETTE,
    normalizeWorkDetailStyle,
    resolveAmbientPalette,
    type WorkDetailStyle,
  } from '../lib/noxAmbient';
  import type { ExternalRepo, LibraryItem } from '../lib/types';

  interface StremioCatalog {
    type: string;
    id: string;
    name: string;
    supports_search?: boolean;
    extra_supported?: string[];
    extra_required?: string[];
    genres?: string[];
  }

  interface MainPageSection {
    name: string;
    data: string;
    horizontalImages?: boolean;
  }

  interface InstalledPluginItem {
    id: string;
    repoId: string;
    format: string;
    internalName: string;
    name: string;
    version: string;
    pluginClass: string;
    providerNames: string[];
    language: string;
    iconUrl?: string;
    description: string;
    enabled: boolean;
    sourceId: number;
    hasMainPage?: boolean;
    supportsSearch?: boolean;
    isResolverOnly?: boolean;
    supportedTypes?: string[];
    mainPages?: MainPageSection[];
  }

  interface UnifiedProvider {
    id: string;
    name: string;
    format: 'Stremio' | 'CloudStream' | 'Nuvio JS';
    language: string;
    iconUrl?: string;
    url?: string;
    plugin?: InstalledPluginItem;
    repo?: ExternalRepo;
    isResolverOnly: boolean;
    supportsSearch: boolean;
    mainPages: MainPageSection[];
  }

  let {
    externalRepos,
    animeOnly = false,
    initialAddonId = '',
    detailStyle = 'nox',
    displayMode = 'compact_grid',
    onDisplayModeChange,
    filterLangs = ['*'],
    hiddenIds = [],
    sortMode = 'name_asc',
    filterFormats = ['Stremio', 'CloudStream', 'Nuvio JS'],
    pinnedIds = [],
    telegramConnected = false,
    t = {},
    onTogglePin,
    onOpenGlobalSearch,
    onOpenAddonsStore,
    onOpenLocal,
    onOpenTelegram,
    onOpenFilter,
    onResetFilter,
    onPlayStream,
    onAddToLibrary,
    onNotify,
    onOpenWork,
    onInitialAddonConsumed,
  }: {
    externalRepos: ExternalRepo[];
    animeOnly?: boolean;
    initialAddonId?: string;
    detailStyle?: WorkDetailStyle;
    displayMode?: string;
    onDisplayModeChange?: (mode: string) => void;
    filterLangs?: string[];
    hiddenIds?: string[];
    sortMode?: string;
    filterFormats?: string[];
    pinnedIds?: string[];
    telegramConnected?: boolean;
    t?: Record<string, string>;
    onTogglePin?: (id: string) => void;
    onOpenGlobalSearch?: () => void;
    onOpenAddonsStore: () => void;
    onOpenLocal?: () => void;
    onOpenTelegram?: () => void;
    onOpenFilter?: () => void;
    onResetFilter?: () => void;
    onPlayStream: (
      url: string,
      title: string,
      opts?: Array<{ url: string; quality?: string; headers?: Record<string, string> }>,
      subtitles?: string[],
      headers?: Record<string, string>,
      meta?: {
        infoHash?: string;
        coverUrl?: string;
        poster?: string;
        workUrl?: string;
        episodeUrl?: string;
        episodeName?: string;
        sourcePkg?: string;
        sourceId?: string;
        sourceName?: string;
      }
    ) => void;
    onAddToLibrary: (item: LibraryItem) => Promise<void>;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
    onOpenWork?: (payload: { prov: UnifiedProvider; item: any }) => void;
    onInitialAddonConsumed?: () => void;
  } = $props();

  let installedPlugins = $state<InstalledPluginItem[]>([]);
  let loadingPlugins = $state(true);
  let pluginsLoadError = $state('');
  let torrentPolicy = $state<{ p2pEnabled?: boolean; privacyAcknowledged?: boolean } | null>(null);
  let sourceSearch = $state('');
  let healthBusy = $state(false);
  let healthSummary = $state<{ ok: boolean; text: string; details: string } | null>(null);

  const normLang = (s: string) => {
    const c = (s || 'all').trim().toLowerCase().replace('_', '-');
    if (c === 'pt-br') return 'pt-BR';
    if (c === 'pt-pt' || c === 'pt') return 'pt';
    return c || 'all';
  };

  function langLabel(raw: string): string {
    const c = normLang(raw).toLowerCase();
    const map: Record<string, string> = {
      'pt-br': 'Português (Brasil)', pt: 'Português', en: 'English', es: 'Español',
      ja: '日本語', ko: 'Coreano', zh: 'Chinês', hi: 'Hindi', fr: 'Francês',
      de: 'Alemão', it: 'Italiano', ru: 'Russo', pl: 'Polonês', tr: 'Turco',
      id: 'Indonésio', ar: 'Árabe', vi: 'Vietnamita', th: 'Tailandês',
      ta: 'Tâmil', te: 'Telugu', all: 'Multilíngue', multi: 'Multilíngue',
    };
    return map[c] || raw || 'Multilíngue';
  }

  function friendlyError(err: unknown, fallback = 'Não foi possível iniciar esta fonte.'): { friendly: string; technical: string } {
    const raw = typeof err === 'string' ? err : (err instanceof Error ? err.message : String(err || ''));
    if (/CS3_PROVIDER_NOT_LOADED|No CloudStream provider loaded/i.test(raw)) {
      return { friendly: 'Não foi possível iniciar esta fonte. Tente novamente ou reinstale-a em Extensões.', technical: raw };
    }
    if (/Timeout|timed out/i.test(raw)) {
      return { friendly: 'A fonte demorou demais para responder.', technical: raw };
    }
    if (/SSLHandshake|CertPath|certificate/i.test(raw)) {
      return { friendly: 'Não foi possível validar a conexão segura com esta fonte.', technical: raw };
    }
    if (/NoSuchMethodError|ClassNotFoundException|Exception|SOURCE_EXTRACTOR_FAILED/i.test(raw)) {
      return { friendly: fallback, technical: raw };
    }
    return { friendly: raw || fallback, technical: raw };
  }

  const allInstalledBeforeFilter = $derived.by<UnifiedProvider[]>(() => {
    const out: UnifiedProvider[] = [];
    for (const r of externalRepos) {
      if (r.enabled && r.format === 'Stremio') {
        out.push({
          id: r.id,
          name: r.name,
          format: 'Stremio',
          language: 'all',
          url: r.url,
          repo: r,
          isResolverOnly: false,
          supportsSearch: true,
          mainPages: [],
        });
      }
    }
    for (const p of installedPlugins) {
      if (p.enabled && (p.format === 'CloudStream' || p.format === 'Nuvio JS')) {
        out.push({
          id: p.id,
          name: p.name,
          format: p.format as 'CloudStream' | 'Nuvio JS',
          language: p.language || 'all',
          iconUrl: p.iconUrl || '',
          plugin: p,
          isResolverOnly: Boolean(p.isResolverOnly),
          supportsSearch: p.supportsSearch !== false,
          mainPages: Array.isArray(p.mainPages) ? p.mainPages : [],
        });
      }
    }
    return out;
  });

  const navigableProviders = $derived(allInstalledBeforeFilter.filter((p) => !p.isResolverOnly));
  const resolverOnlyProviders = $derived(allInstalledBeforeFilter.filter((p) => p.isResolverOnly));

  const activeProviders = $derived.by<UnifiedProvider[]>(() => {
    const matchLang = (raw: string) => {
      if (!filterLangs || filterLangs.includes('*')) return true;
      const eff = filterLangs.filter((x) => x !== '__multi_off__');
      if (eff.length === 0) return false;
      const multiOff = filterLangs.includes('__multi_off__');
      const c = normLang(raw);
      if (eff.map(normLang).includes(c)) {
        if (c === 'all' && multiOff) return false;
        return true;
      }
      return false;
    };
    const q = sourceSearch.trim().toLowerCase();
    const out = navigableProviders.filter((p) => {
      if (hiddenIds.includes(p.id)) return false;
      if (filterFormats.length > 0 && !filterFormats.includes(p.format)) return false;
      if (!matchLang(p.language)) return false;
      if (q && !p.name.toLowerCase().includes(q) && !p.format.toLowerCase().includes(q) && !langLabel(p.language).toLowerCase().includes(q)) return false;
      return true;
    });
    const isPinned = (id: string) => pinnedIds.includes(id);
    if (sortMode === 'name_desc') out.sort((a, b) => Number(isPinned(b.id)) - Number(isPinned(a.id)) || b.name.localeCompare(a.name));
    else if (sortMode === 'lang_asc') out.sort((a, b) => Number(isPinned(b.id)) - Number(isPinned(a.id)) || normLang(a.language).localeCompare(normLang(b.language)) || a.name.localeCompare(b.name));
    else out.sort((a, b) => Number(isPinned(b.id)) - Number(isPinned(a.id)) || a.name.localeCompare(b.name));
    return out;
  });

  const builtinStreamingSources = $derived.by(() => {
    const q = sourceSearch.trim().toLowerCase();
    const list = [
      { id: '__builtin_local_streaming__', name: t.localSource || 'Fonte local', lang: 'other', kind: 'local' as const },
      { id: '__builtin_telegram_streaming__', name: 'Telegram', lang: 'other', kind: 'telegram' as const },
    ];
    const filtered = q
      ? list.filter((b) => b.name.toLowerCase().includes(q) || 'outras'.includes(q) || b.kind.includes(q))
      : list;
    const isPinned = (id: string) => pinnedIds.includes(id);
    return [...filtered].sort((a, b) => Number(isPinned(b.id)) - Number(isPinned(a.id)) || a.name.localeCompare(b.name));
  });

  const emptyStateKind = $derived.by<'loading' | 'load_error' | 'ready' | 'no_addons' | 'repos_only' | 'all_disabled' | 'resolvers_only' | 'filtered_out' | 'search_empty'>(() => {
    if (loadingPlugins) return 'loading';
    if (pluginsLoadError && navigableProviders.length === 0) return 'load_error';
    if (navigableProviders.length > 0 && activeProviders.length > 0) return 'ready';
    if (navigableProviders.length > 0 && activeProviders.length === 0) {
      return sourceSearch.trim() ? 'search_empty' : 'filtered_out';
    }
    if (resolverOnlyProviders.length > 0 && navigableProviders.length === 0) return 'resolvers_only';
    if (externalRepos.length === 0 && installedPlugins.length === 0) return 'no_addons';
    const hasDisabled = externalRepos.some((r) => r.format === 'Stremio' && !r.enabled) || installedPlugins.some((p) => !p.enabled);
    if (hasDisabled) return 'all_disabled';
    return 'repos_only';
  });

  let selectedProviderId = $state('');
  let allStremioCatalogs = $state<StremioCatalog[]>([]);
  let catalogs = $state<StremioCatalog[]>([]);
  let selectedCatKey = $state('');
  let selectedGenre = $state('');
  let cs3MainPages = $state<MainPageSection[]>([]);
  let selectedCs3SectionKey = $state('');
  let searchQuery = $state('');
  let items = $state<any[]>([]);
  let catalogSkip = $state(0);
  let cs3Page = $state(1);
  let nuvioPage = $state(1);
  let catalogHasMore = $state(false);
  let loading = $state(false);
  let loadingMore = $state(false);
  let loadError = $state<{ friendly: string; technical: string } | null>(null);
  let showErrorDetails = $state(false);
  let reqGen = 0;
  let initialConsumedId = '';

  const selectedCatalogSpec = $derived(catalogs.find((c) => `${c.type}::${c.id}` === selectedCatKey) || null);
  const availableGenres = $derived<string[]>(Array.isArray(selectedCatalogSpec?.genres) ? selectedCatalogSpec!.genres! : []);

  export function handleEscape(): boolean {
    if (configTarget) { configTarget = null; return true; }
    if (selectedMeta) { selectedMeta = null; selectedVideo = null; streams = []; return true; }
    if (selectedProviderId) { backToSources(); return true; }
    return false;
  }

  let selectedMeta = $state<any | null>(null);
  let selectedVideo = $state<any | null>(null);
  let selectedDubFilter = $state<string>('all');
  let selectedSeasonFilter = $state<string>('all');
  let streams = $state<any[]>([]);
  let loadingStreams = $state(false);
  let debridProviders = $state<any[]>([]);
  let localDetailStyle = $state<WorkDetailStyle | null>(null);
  let localDisplayMode = $state<string | null>(null);
  let sdHeroEl = $state<HTMLDivElement | null>(null);
  const activeDisplayMode = $derived.by<'compact_grid' | 'comfortable_grid' | 'cover_only_grid' | 'list'>(() => {
    const raw = String(localDisplayMode ?? displayMode ?? 'compact_grid').trim().toLowerCase();
    if (raw === 'comfortable_grid') return 'comfortable_grid';
    if (raw === 'cover_only_grid' || raw === 'cover_only') return 'cover_only_grid';
    if (raw === 'list') return 'list';
    return 'compact_grid';
  });
  function setStreamingDisplayMode(next: 'compact_grid' | 'comfortable_grid' | 'cover_only_grid' | 'list') {
    localDisplayMode = next;
    if (onDisplayModeChange) {
      onDisplayModeChange(next);
    } else {
      invoke('set_app_setting', { key: 'browse.sourceDisplayMode', valueJson: JSON.stringify(next) }).catch(() => {});
      window.dispatchEvent(new CustomEvent('nox-browse-pref-changed', { detail: { key: 'browse.sourceDisplayMode', value: next } }));
    }
  }
  const activeDetailStyle = $derived<WorkDetailStyle>(localDetailStyle ?? normalizeWorkDetailStyle(detailStyle));
  const detailStyleLabel = $derived(
    activeDetailStyle === 'nox' ? 'Nox Original' : activeDetailStyle === 'cinematic' ? 'Cinematográfico' : activeDetailStyle === 'centered' ? 'Centralizado' : 'Compacto'
  );
  function cycleDetailStyle() {
    const order: WorkDetailStyle[] = ['nox', 'cinematic', 'centered', 'compact'];
    const next = order[(order.indexOf(activeDetailStyle) + 1) % order.length];
    localDetailStyle = next;
    invoke('set_app_setting', { key: 'ui.workDetailStyle', valueJson: JSON.stringify(next) }).catch(() => {});
    window.dispatchEvent(new CustomEvent('nox-appearance-pref-changed', { detail: { key: 'ui.workDetailStyle', value: next } }));
  }

  function normalizeDubLabel(raw?: string | null): string {
    const s = String(raw || '').trim().toLowerCase();
    if (!s) return '';
    if (s.includes('dub')) return 'Dublado';
    if (s.includes('sub') || s.includes('leg')) return 'Legendado';
    if (s.includes('raw')) return 'Original';
    return String(raw).trim();
  }

  const activeProviderReferer = $derived.by(() => {
    const sampleItemUrl = items[0]?.url || selectedMeta?.id || '';
    return inferReferer(sampleItemUrl, activeProvider?.url || '');
  });

  const availableDubStatuses = $derived.by<string[]>(() => {
    const vids = selectedMeta?.videos;
    if (!Array.isArray(vids)) return [];
    const seen = new Set<string>();
    for (const v of vids) {
      if (v.dubLabel) seen.add(v.dubLabel);
    }
    return Array.from(seen);
  });

  const availableSeasons = $derived.by<number[]>(() => {
    const vids = selectedMeta?.videos;
    if (!Array.isArray(vids)) return [];
    const seen = new Set<number>();
    for (const v of vids) {
      if (v.season !== null && v.season !== undefined && Number.isFinite(Number(v.season))) {
        seen.add(Number(v.season));
      }
    }
    return Array.from(seen).sort((a, b) => (a === 0 ? 9998 : a) - (b === 0 ? 9998 : b));
  });

  const filteredVideos = $derived.by<any[]>(() => {
    const vids = Array.isArray(selectedMeta?.videos) ? selectedMeta.videos : [];
    return vids.filter((v: any) => {
      if (selectedDubFilter !== 'all' && v.dubLabel !== selectedDubFilter) return false;
      if (selectedSeasonFilter !== 'all' && String(v.season ?? 'none') !== selectedSeasonFilter) return false;
      return true;
    });
  });

  $effect(() => {
    for (const p of activeProviders) {
      if (p.iconUrl) ensureStreamingImg(p.iconUrl, '', true);
    }
    const ref = activeProviderReferer;
    for (const it of items) {
      const u = it.poster || it.posterUrl;
      if (u) ensureStreamingImg(u, ref, true);
    }
    if (selectedMeta?.poster) {
      ensureStreamingImg(selectedMeta.poster, ref, false);
    }
  });

  $effect(() => {
    const el = sdHeroEl;
    const rawPoster = selectedMeta?.poster || '';
    const src = rawPoster ? (getStreamingImg(rawPoster, activeProviderReferer, false) || rawPoster) : '';
    if (!el) return;
    let cancelled = false;
    const isLite = typeof document !== 'undefined' && document.documentElement.dataset.noxPerfLite === 'true';
    applyAmbientCssVars(el, DEFAULT_NOX_PALETTE, activeDetailStyle === 'cinematic', 0.24, isLite);
    if (activeDetailStyle === 'cinematic' && src) {
      resolveAmbientPalette(src).then((pal) => {
        if (cancelled) return;
        applyAmbientCssVars(el, pal, true, 0.24, isLite);
      });
    }
    return () => { cancelled = true; };
  });

  const activeProvider = $derived(navigableProviders.find((a) => a.id === selectedProviderId) || null);
  const catalogOptions = $derived(catalogs.map((c) => ({ value: `${c.type}::${c.id}`, label: `${c.name || c.id} (${c.type})` })));

  let configTarget = $state<UnifiedProvider | null>(null);

  async function refreshInstalledPlugins() {
    loadingPlugins = true;
    pluginsLoadError = '';
    try {
      const list = await invoke<InstalledPluginItem[]>('list_installed_external_plugins');
      installedPlugins = Array.isArray(list) ? list : [];
      if (initialAddonId && navigableProviders.some((p) => p.id === initialAddonId)) {
        await openProvider(initialAddonId);
      }
    } catch (e) {
      installedPlugins = [];
      pluginsLoadError = toFriendlyError(e).message;
    } finally {
      loadingPlugins = false;
    }
  }

  onMount(() => {
    void refreshInstalledPlugins();
    invoke<{ p2pEnabled?: boolean; privacyAcknowledged?: boolean }>('torrent_get_policy')
      .then((p) => (torrentPolicy = p))
      .catch(() => {});
  });

  $effect(() => {
    if (
      initialAddonId &&
      initialAddonId !== initialConsumedId &&
      navigableProviders.some((p) => p.id === initialAddonId) &&
      selectedProviderId !== initialAddonId
    ) {
      initialConsumedId = initialAddonId;
      onInitialAddonConsumed?.();
      void openProvider(initialAddonId);
    } else if (!initialAddonId) {
      initialConsumedId = '';
    }
  });

  async function openProvider(pid: string) {
    const prov = navigableProviders.find((a) => a.id === pid);
    if (!prov) return;
    const gen = ++reqGen;
    selectedProviderId = pid;
    items = [];
    selectedMeta = null;
    selectedVideo = null;
    streams = [];
    loadError = null;
    showErrorDetails = false;
    catalogSkip = 0;
    cs3Page = 1;
    nuvioPage = 1;
    selectedGenre = '';
    catalogHasMore = false;
    catalogs = [];
    cs3MainPages = prov.mainPages || [];
    selectedCs3SectionKey = cs3MainPages[0]?.data || '';
    searchQuery = '';

    if (prov.format === 'Stremio' && prov.url) {
      loading = true;
      try {
        const m = await invoke<any>('stremio_manifest', { manifestUrl: prov.url });
        if (gen !== reqGen) return;
        const rawCats: StremioCatalog[] = Array.isArray(m?.catalogs) ? m.catalogs : [];
        const scopedCats = animeOnly
          ? rawCats.filter((c) => /anime/i.test(c.type) || /anime/i.test(c.id) || /anime/i.test(c.name))
          : rawCats;
        allStremioCatalogs = scopedCats;
        const browsable = scopedCats.filter(
          (c) => !(Array.isArray(c.extra_required) && c.extra_required.some((x) => String(x).toLowerCase() === 'search'))
        );
        catalogs = browsable.length > 0 ? browsable : scopedCats;
        if (catalogs.length > 0) {
          const first = catalogs[0];
          selectedCatKey = `${first.type}::${first.id}`;
          await fetchStremioCatalog(prov.url, first.type, first.id, '', 0, false, '');
        } else {
          selectedCatKey = '';
        }
      } catch (e) {
        if (gen !== reqGen) return;
        loadError = friendlyError(e, 'Não foi possível carregar os catálogos desta fonte.');
      } finally {
        if (gen === reqGen) loading = false;
      }
    } else if (prov.format === 'CloudStream' && prov.plugin) {
      await loadCloudStreamHome(prov.plugin, 1, '', '', false);
    } else if (prov.format === 'Nuvio JS' && prov.plugin) {
      await loadNuvioCatalog(prov.plugin, 1, false);
    }
  }

  function backToSources() {
    ++reqGen;
    if (selectedMeta) {
      selectedMeta = null;
      selectedVideo = null;
      streams = [];
      return;
    }
    selectedProviderId = '';
    items = [];
    loadError = null;
    showErrorDetails = false;
    onInitialAddonConsumed?.();
  }

  async function fetchStremioCatalog(url: string, type: string, catalogId: string, q: string, skip: number, append: boolean, genre = selectedGenre) {
    const gen = ++reqGen;
    if (append) loadingMore = true; else loading = true;
    loadError = null;
    showErrorDetails = false;
    if (!append) {
      selectedMeta = null;
      selectedVideo = null;
      streams = [];
    }
    try {
      const res = await invoke<any[]>('stremio_catalog', {
        manifestUrl: url,
        contentType: type,
        catalogId,
        searchQuery: q.trim() || null,
        skip: skip > 0 ? skip : null,
        genre: genre && genre !== 'all' ? genre : null,
      });
      if (gen !== reqGen) return;
      const list = Array.isArray(res) ? res : [];
      items = append ? [...items, ...list.filter((n) => !items.some((e) => e.id === n.id))] : list;
      catalogSkip = skip;
      const cat = catalogs.find((c) => `${c.type}::${c.id}` === `${type}::${catalogId}`);
      const supportsSkip = Array.isArray(cat?.extra_supported) && cat!.extra_supported!.some((x) => x.toLowerCase() === 'skip');
      catalogHasMore = supportsSkip && list.length >= 20;
    } catch (e) {
      if (gen !== reqGen) return;
      if (!append) items = [];
      loadError = friendlyError(e, 'Não foi possível carregar o catálogo desta fonte.');
    } finally {
      if (gen === reqGen) {
        loading = false;
        loadingMore = false;
      }
    }
  }

  async function loadCloudStreamHome(plugin: InstalledPluginItem, page: number, secName: string, secData: string, append: boolean) {
    const gen = ++reqGen;
    if (append) loadingMore = true; else loading = true;
    loadError = null;
    showErrorDetails = false;
    try {
      const origin = `cs3:${plugin.pluginClass}`;
      const providerName = plugin.providerNames?.[0] || plugin.name;
      const res = await invoke<any>('cs3_home', {
        origin,
        provider: providerName,
        page,
        name: secName || null,
        data: secData || null,
      });
      if (gen !== reqGen) return;
      if (Array.isArray(res?.mainPages) && res.mainPages.length > 0) {
        cs3MainPages = res.mainPages;
        if (!selectedCs3SectionKey) selectedCs3SectionKey = res.mainPages[0].data;
      }
      const list = Array.isArray(res?.items) ? res.items : [];
      items = append ? [...items, ...list.filter((n: any) => !items.some((e) => e.url === n.url))] : list;
      cs3Page = page;
      catalogHasMore = Boolean(res?.hasNextPage);
    } catch (e) {
      if (gen !== reqGen) return;
      if (!append) items = [];
      loadError = friendlyError(e, 'Não foi possível iniciar esta fonte.');
    } finally {
      if (gen === reqGen) {
        loading = false;
        loadingMore = false;
      }
    }
  }

  async function loadNuvioCatalog(plugin: InstalledPluginItem, page: number, append: boolean) {
    const gen = ++reqGen;
    if (append) loadingMore = true; else loading = true;
    loadError = null;
    showErrorDetails = false;
    try {
      const res = await invoke<any>('nuvio_catalog', { pluginId: plugin.id, page });
      if (gen !== reqGen) return;
      const rawList = Array.isArray(res) ? res : (Array.isArray(res?.items) ? res.items : (Array.isArray(res?.metas) ? res.metas : []));
      const list = rawList.map((x: any) => ({
        id: String(x.id || x.url || ''),
        url: String(x.url || x.id || ''),
        type: String(x.type || 'movie'),
        name: String(x.name || x.title || ''),
        poster: String(x.poster || x.posterUrl || x.cover || ''),
        year: x.year || null,
      }));
      items = append ? [...items, ...list.filter((n: any) => !items.some((e) => e.id === n.id))] : list;
      nuvioPage = page;
      catalogHasMore = list.length >= 15;
    } catch (e) {
      if (gen !== reqGen) return;
      if (!append) items = [];
      loadError = friendlyError(e, 'Não foi possível carregar o catálogo Nuvio JS.');
    } finally {
      if (gen === reqGen) {
        loading = false;
        loadingMore = false;
      }
    }
  }

  async function runSearch() {
    const prov = activeProvider;
    if (!prov) return;
    if (prov.format === 'Stremio' && prov.url) {
      const q = searchQuery.trim();
      if (q) {
        const searchCats = allStremioCatalogs.filter(
          (c) =>
            (Array.isArray(c.extra_required) && c.extra_required.some((x) => String(x).toLowerCase() === 'search')) ||
            Boolean(c.supports_search) ||
            (Array.isArray(c.extra_supported) && c.extra_supported.some((x) => String(x).toLowerCase() === 'search'))
        );
        if (searchCats.length > 0) {
          const gen = ++reqGen;
          loading = true;
          loadError = null;
          showErrorDetails = false;
          selectedMeta = null;
          selectedVideo = null;
          streams = [];
          try {
            const merged = new Map<string, any>();
            for (const sc of searchCats) {
              try {
                const res = await invoke<any[]>('stremio_catalog', {
                  manifestUrl: prov.url,
                  contentType: sc.type,
                  catalogId: sc.id,
                  searchQuery: q,
                  skip: null,
                  genre: null,
                });
                if (gen !== reqGen) return;
                for (const entry of Array.isArray(res) ? res : []) {
                  const key = `${entry.type || sc.type}:${entry.id}`;
                  if (!merged.has(key)) merged.set(key, entry);
                }
              } catch {
                // Keep searching other search-capable catalogs.
              }
            }
            if (gen !== reqGen) return;
            items = Array.from(merged.values());
            catalogHasMore = false;
          } catch (e) {
            if (gen !== reqGen) return;
            items = [];
            loadError = friendlyError(e, 'Não foi possível pesquisar nesta fonte.');
          } finally {
            if (gen === reqGen) loading = false;
          }
          return;
        }
      }
      const [tp, cid] = selectedCatKey.split('::');
      if (tp && cid) await fetchStremioCatalog(prov.url, tp, cid, searchQuery, 0, false, selectedGenre);
    } else if (prov.format === 'CloudStream' && prov.plugin) {
      const gen = ++reqGen;
      loading = true;
      loadError = null;
      showErrorDetails = false;
      selectedMeta = null;
      streams = [];
      try {
        const origin = `cs3:${prov.plugin.pluginClass}`;
        const providerName = prov.plugin.providerNames?.[0] || prov.plugin.name;
        const q = searchQuery.trim();
        if (q) {
          const res = await invoke<any>('cs3_search', { origin, provider: providerName, query: q });
          if (gen !== reqGen) return;
          items = Array.isArray(res?.items) ? res.items : [];
          catalogHasMore = false;
        } else {
          const sec = cs3MainPages.find((m) => m.data === selectedCs3SectionKey) || cs3MainPages[0];
          await loadCloudStreamHome(prov.plugin, 1, sec?.name || '', sec?.data || '', false);
          return;
        }
      } catch (e) {
        if (gen !== reqGen) return;
        items = [];
        loadError = friendlyError(e, 'Não foi possível pesquisar nesta fonte.');
      } finally {
        if (gen === reqGen) loading = false;
      }
    } else if (prov.format === 'Nuvio JS' && prov.plugin) {
      const q = searchQuery.trim();
      if (!q) {
        await loadNuvioCatalog(prov.plugin, 1, false);
        return;
      }
      const gen = ++reqGen;
      loading = true;
      loadError = null;
      showErrorDetails = false;
      selectedMeta = null;
      streams = [];
      try {
        const res = await invoke<any>('nuvio_search', { pluginId: prov.plugin.id, query: q, page: 1 });
        if (gen !== reqGen) return;
        const rawList = Array.isArray(res) ? res : (Array.isArray(res?.items) ? res.items : (Array.isArray(res?.results) ? res.results : []));
        items = rawList.map((x: any) => ({
          id: String(x.id || x.url || ''),
          url: String(x.url || x.id || ''),
          type: String(x.type || 'movie'),
          name: String(x.name || x.title || ''),
          poster: String(x.poster || x.posterUrl || x.cover || ''),
          year: x.year || null,
        }));
        catalogHasMore = false;
      } catch (e) {
        if (gen !== reqGen) return;
        items = [];
        loadError = friendlyError(e, 'Não foi possível pesquisar nesta fonte Nuvio JS.');
      } finally {
        if (gen === reqGen) loading = false;
      }
    }
  }

  async function openItem(it: any) {
    const prov = activeProvider;
    if (!prov) return;
    if (onOpenWork) {
      onOpenWork({ prov, item: it });
      return;
    }
    const gen = ++reqGen;
    loading = true;
    loadError = null;
    showErrorDetails = false;
    selectedVideo = null;
    streams = [];
    try {
      if (prov.format === 'Stremio' && prov.url) {
        const meta = await invoke<any>('stremio_meta', {
          manifestUrl: prov.url,
          contentType: it.type || selectedCatKey.split('::')[0] || 'movie',
          itemId: it.id,
        });
        if (gen !== reqGen) return;
        selectedMeta = meta;
        if (debridProviders.length === 0) {
          invoke<any[]>('debrid_list_providers')
            .then((list) => (debridProviders = list.filter((x) => x.configured)))
            .catch(() => {});
        }
        if (!meta?.videos?.length) {
          await loadStreamsForVideo({ id: meta?.id || it.id, title: meta?.name || it.name || '' });
        }
      } else if (prov.format === 'CloudStream' && prov.plugin) {
        const origin = `cs3:${prov.plugin.pluginClass}`;
        const providerName = prov.plugin.providerNames?.[0] || prov.plugin.name;
        const det = await invoke<any>('cs3_load_details', { origin, provider: providerName, url: it.url });
        if (gen !== reqGen) return;
        selectedMeta = {
          id: det.url,
          type: det.type || it.type || 'Streaming',
          name: det.name || it.name,
          poster: det.posterUrl || it.posterUrl || '',
          description: det.plot || '',
          year: det.year || null,
          duration: det.duration || null,
          score: det.score || null,
          tags: Array.isArray(det.tags) ? det.tags : [],
          showStatus: det.showStatus || '',
          isMovie: Boolean(det.isMovie),
          isLive: Boolean(det.isLive),
          dataUrl: det.dataUrl || '',
          videos: (det.episodes || []).map((ep: any) => ({
            id: ep.data,
            title: ep.name || (ep.episode != null ? `Episódio ${ep.episode}` : 'Episódio'),
            season: ep.season ?? null,
            episode: ep.episode ?? null,
            dubStatus: ep.dubStatus || '',
            dubLabel: normalizeDubLabel(ep.dubStatus),
          })),
        };
        selectedDubFilter = 'all';
        selectedSeasonFilter = 'all';
      }
    } catch (e) {
      if (gen !== reqGen) return;
      loadError = friendlyError(e, 'Não foi possível carregar os detalhes desta obra.');
    } finally {
      if (gen === reqGen) loading = false;
    }
  }

  async function loadStreamsForVideo(vid: any) {
    const prov = activeProvider;
    if (!prov || !selectedMeta) return;
    selectedVideo = vid;
    loadingStreams = true;
    streams = [];
    try {
      if (prov.format === 'Stremio' && prov.url) {
        const [res, aggSubs] = await Promise.all([
          invoke<any[]>('stremio_streams', {
            manifestUrl: prov.url,
            contentType: selectedMeta.type || 'movie',
            videoId: vid.id,
          }),
          invoke<any[]>('stremio_aggregate_subtitles', {
            contentType: selectedMeta.type || 'movie',
            videoId: vid.id,
          }).catch(() => []),
        ]);
        const list = Array.isArray(res) ? res : [];
        streams = list.map((s) => ({
          ...s,
          subtitles: [...(Array.isArray(s.subtitles) ? s.subtitles : []), ...(Array.isArray(aggSubs) ? aggSubs : [])],
        }));
      } else if (prov.format === 'CloudStream' && prov.plugin) {
        const origin = `cs3:${prov.plugin.pluginClass}`;
        const providerName = prov.plugin.providerNames?.[0] || prov.plugin.name;
        const res = await invoke<any>('cs3_extract_links', { origin, provider: providerName, data: vid.id });
        const subs = Array.isArray(res?.subtitles) ? res.subtitles : [];
        streams = (res?.links || []).map((l: any) => ({
          name: l.source || providerName,
          title: l.name || (l.quality ? `${l.quality}p` : 'Stream'),
          url: l.url,
          headers: l.headers && Object.keys(l.headers).length ? l.headers : (l.referer ? { Referer: l.referer } : {}),
          subtitles: subs,
        }));
      }
    } catch (e) {
      const f = friendlyError(e, 'Não foi possível buscar fontes de reprodução.');
      onNotify(f.friendly, 'err');
    } finally {
      loadingStreams = false;
    }
  }

  function isStreamDownloadable(s: any): boolean {
    return Boolean(s?.url && /^https?:\/\//i.test(s.url) && !s.is_torrent_info_hash && !s.yt_id && !s.external_url);
  }

  async function enqueueStreamDownload(s: any) {
    if (!isStreamDownloadable(s)) return;
    const prov = activeProvider;
    const workTitle = selectedMeta?.name || 'Streaming';
    const itemName = selectedVideo?.title || s.name || s.title || 'Vídeo';
    const subUrls = Array.isArray(s.subtitles) ? s.subtitles.map((t: any) => t?.url).filter(Boolean) : [];
    try {
      await downloadStore.enqueue({
        mediaType: 'streaming',
        pkgName: '',
        sourceId: prov?.id || 'streaming',
        sourceName: prov?.name || 'Streaming',
        workTitle,
        itemName,
        itemUrl: s.url,
        directUrl: s.url,
        headers: s.headers || {},
        subtitleUrls: subUrls,
      });
      onNotify(`Download iniciado: ${itemName}`);
    } catch (e) {
      onNotify(friendlyError(e, 'Erro ao iniciar download.').friendly, 'err');
    }
  }

  async function playStreamEntry(s: any) {
    const metaName = String(selectedMeta?.name || '').trim();
    const videoTitle = String(selectedVideo?.title || '').trim();
    const title =
      videoTitle && videoTitle.toLowerCase() !== metaName.toLowerCase()
        ? (metaName ? `${metaName} — ${videoTitle}` : videoTitle)
        : (metaName || videoTitle || 'Streaming');
    const subs = Array.isArray(s.subtitles)
      ? s.subtitles.map((x: any) => String(x?.url || '').trim()).filter(Boolean)
      : [];
    const reqHeaders: Record<string, string> = s.headers || {};
    const provId = String(activeProvider?.id || 'streaming');
    const metaId = String(selectedMeta?.id || metaName || 'item');
    const epId = String(selectedVideo?.id || selectedVideo?.episode || 'main');
    const streamMeta = {
      coverUrl: String(selectedMeta?.poster || selectedMeta?.background || ''),
      poster: String(selectedMeta?.poster || selectedMeta?.background || ''),
      workUrl: `streaming://${provId}/${metaId}`,
      episodeUrl: `streaming://${provId}/${metaId}/${epId}`,
      episodeName: videoTitle || (selectedVideo?.episode ? `Episódio ${selectedVideo.episode}` : ''),
      sourcePkg: `streaming.${provId}`,
      sourceId: provId,
      sourceName: String(activeProvider?.name || 'Streaming'),
    };

    if (s.url && !s.is_torrent_info_hash && !s.info_hash) {
      const httpOpts = streams
        .filter((x) => x.url && !x.is_torrent_info_hash && !x.info_hash)
        .map((x) => ({ url: x.url, quality: x.title || x.name || undefined, headers: x.headers || {} }));
      onPlayStream(s.url, title, httpOpts, subs, reqHeaders, streamMeta);
      return;
    }
    if (s.info_hash || s.is_torrent_info_hash) {
      const configured = debridProviders.find((d) => d.configured);
      if (configured && s.info_hash) {
        try {
          const resolved = await invoke<{ url?: string }>('debrid_resolve_magnet', {
            providerId: configured.id,
            magnet: `magnet:?xt=urn:btih:${s.info_hash}`,
            season: selectedVideo?.season ?? null,
            episode: selectedVideo?.episode ?? null,
          });
          if (resolved?.url) {
            onPlayStream(resolved.url, title, [], subs, reqHeaders, streamMeta);
            return;
          }
        } catch (e) {
          onNotify(friendlyError(e, 'Falha ao resolver mídia via Debrid.').friendly, 'err');
          return;
        }
      }
      if (torrentPolicy?.p2pEnabled && torrentPolicy?.privacyAcknowledged && s.info_hash) {
        try {
          const st = await invoke<{ localHttpUrl: string; infoHash: string }>('torrent_start_stream', {
            request: {
              infoHash: s.info_hash,
              fileIdx: s.file_idx ?? null,
              displayName: title,
              trackers: [],
            },
          });
          if (st?.localHttpUrl) {
            onPlayStream(st.localHttpUrl, title, [], subs, {}, { ...streamMeta, infoHash: st.infoHash });
            return;
          }
        } catch (e) {
          onNotify(friendlyError(e, 'Falha iniciando reprodução P2P.').friendly, 'err');
          return;
        }
      }
      onNotify('Esta fonte requer um serviço Debrid configurado ou P2P ativado nas configurações.', 'err');
    }
  }

  async function saveToLibrary() {
    if (!selectedMeta) return;
    // AD1-07: obras adicionadas através do Streaming permanecem EXCLUSIVAMENTE em Streaming.
    const targetType: 'anime' | 'streaming' = animeOnly ? 'anime' : 'streaming';
    const prov = activeProvider;
    const idKey = `${targetType}:${prov?.id || 'source'}:${selectedMeta.id}`;
    const scheme = prov?.format === 'Stremio' ? 'stremio' : 'streaming';
    await onAddToLibrary({
      stableId: idKey,
      contentType: targetType,
      sourceId: 0,
      url: `${scheme}://${prov?.id || 'source'}/${selectedMeta.type || 'series'}/${encodeURIComponent(String(selectedMeta.id))}`,
      title: selectedMeta.name || selectedMeta.id,
      author: prov?.name || null,
      coverUrl: selectedMeta.poster || null,
      category: 'Default',
      favorite: true,
      chaptersRead: 0,
      chaptersTotal: Array.isArray(selectedMeta.videos) ? selectedMeta.videos.length : 1,
      updatedAt: new Date().toISOString(),
    });
  }

  async function checkSourcesHealth() {
    if (healthBusy || activeProviders.length === 0) return;
    healthBusy = true;
    healthSummary = null;
    let ok = 0;
    const bad: string[] = [];
    for (const p of activeProviders) {
      try {
        if (p.format === 'CloudStream' && p.plugin) {
          await invoke('cs3_provider_info', {
            origin: `cs3:${p.plugin.pluginClass}`,
            provider: p.plugin.providerNames?.[0] || p.plugin.name,
          });
          ok++;
        } else if (p.format === 'Stremio' && p.url) {
          await invoke('stremio_manifest', { manifestUrl: p.url });
          ok++;
        }
      } catch {
        bad.push(p.name);
      }
    }
    healthBusy = false;
    healthSummary = {
      ok: bad.length === 0,
      text: `${ok}/${activeProviders.length} fonte(s) disponível(is)`,
      details: bad.length > 0 ? `Indisponíveis: ${bad.join(', ')}` : '',
    };
  }
</script>

<div class="streaming-view" data-testid={animeOnly ? 'anime-addons-strip' : 'streaming-view'}>
  {#if !activeProvider}
    <!-- ABA FONTES: Grade de cartões idêntica à aba Mangá -> Fontes (AD1-05) -->
    {#if !animeOnly}
      <div class="nox-browse-search-wrap sd-search-row">
        <div class="search-box nox-browse-search-box">
          <Icon name="search" size={18} />
          <input type="text" placeholder="Pesquisar fontes" bind:value={sourceSearch} />
        </div>
      </div>
    {/if}

    {#snippet builtinStreamingSection()}
      {#if builtinStreamingSources.length > 0}
        <div class="section-heading" style="margin:4px 0 0" data-testid="streaming-section-other">
          <span>{t.otherLang || 'Outras'} ({builtinStreamingSources.length})</span>
        </div>
        <div class="ext-grid" data-testid="streaming-builtin-grid">
          {#each builtinStreamingSources as b (b.id)}
            {@const pinned = pinnedIds.includes(b.id)}
            <div class="surface-card" style="display:flex;align-items:center;gap:10px;padding:12px 14px" data-testid={`streaming-source-card-${b.kind}`}>
              <button
                type="button"
                style="display:flex;align-items:center;gap:12px;flex:1;min-width:0;border:none;background:transparent;padding:0;text-align:start;color:inherit;cursor:pointer"
                onclick={() => (b.kind === 'local' ? onOpenLocal?.() : onOpenTelegram?.())}
              >
                <div class="ext-icon-box" style="width:48px;height:48px;border-radius:13px;overflow:hidden;flex-shrink:0;background:linear-gradient(145deg, rgba(var(--primary-rgb, 147, 51, 234),0.35), rgba(46,16,101,0.7));display:flex;align-items:center;justify-content:center">
                  <Icon name={b.kind === 'local' ? 'folder' : 'cloud'} size={24} />
                </div>
                <div style="flex:1;min-width:0">
                  <div style="font-weight:650;font-size:1rem;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">{b.name}</div>
                  <div style="font-size:0.82rem;color:var(--text-dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis">{t.otherLang || 'Outras'}</div>
                </div>
              </button>
              {#if onTogglePin}
                <button
                  type="button"
                  class="icon-btn"
                  title={pinned ? 'Desafixar fonte' : 'Fixar fonte'}
                  style={pinned ? 'color:var(--accent)' : ''}
                  onclick={() => onTogglePin(b.id)}
                >
                  <Icon name="bookmark" size={18} />
                </button>
              {/if}
              <button
                type="button"
                class="icon-btn"
                title={b.kind === 'local' ? (t.localFolder || 'Pasta local') : 'Telegram Cloud'}
                onclick={() => (b.kind === 'local' ? onOpenLocal?.() : onOpenTelegram?.())}
              >
                <Icon name="settings" size={20} />
              </button>
            </div>
          {/each}
        </div>
      {/if}
    {/snippet}

    {#if emptyStateKind !== 'ready'}
      {#if !animeOnly}{@render builtinStreamingSection()}{/if}
      {#if !animeOnly}
        <div class="empty-state" style="min-height:160px;padding:14px 20px;margin-bottom:96px" data-state={emptyStateKind} data-testid="streaming-empty-state">
          <div class="empty-icon-ring">
            <Icon name={emptyStateKind === 'load_error' ? 'alert' : emptyStateKind === 'filtered_out' ? 'filter' : emptyStateKind === 'search_empty' ? 'search' : 'streaming'} size={32} />
          </div>
          {#if emptyStateKind === 'loading'}
            <h3>{t.r22StreamLoadingTitle || 'Carregando provedores de Streaming...'}</h3>
            <p style="max-width:460px">{t.r22StreamLoadingDesc || 'Aguarde enquanto verificamos as extensões e repositórios disponíveis.'}</p>
          {:else if emptyStateKind === 'load_error'}
            <h3>{t.r22StreamErrorTitle || 'Não foi possível carregar os provedores'}</h3>
            <p style="max-width:460px" role="alert">{pluginsLoadError}</p>
            <div style="display:flex;gap:8px;flex-wrap:wrap;justify-content:center">
              <button type="button" class="btn btn-primary" onclick={() => void refreshInstalledPlugins()}>
                <Icon name="refresh" size={16} />
                <span>{t.r25Retry || 'Tentar novamente'}</span>
              </button>
              <button type="button" class="btn btn-tonal" onclick={onOpenAddonsStore}>
                <Icon name="ext" size={16} />
                <span>{t.extensions || 'Extensões'}</span>
              </button>
            </div>
          {:else if emptyStateKind === 'search_empty'}
            <h3>{t.r22StreamSearchEmptyTitle || 'Nenhum provedor corresponde à pesquisa'}</h3>
            <p style="max-width:460px">{t.r22StreamSearchEmptyDesc || 'Limpe ou ajuste o termo de busca para visualizar suas fontes de Streaming.'}</p>
            <button type="button" class="btn btn-tonal" onclick={() => (sourceSearch = '')}>{t.r22ClearSearch || 'Limpar pesquisa'}</button>
          {:else if emptyStateKind === 'filtered_out'}
            <h3>{t.r22StreamFilteredTitle || 'Nenhuma fonte corresponde aos filtros ativos'}</h3>
            <p style="max-width:460px">{t.r22StreamFilteredDesc || 'Suas fontes continuam instaladas. Ajuste os idiomas ou formatos no painel de filtros.'}</p>
            <div style="display:flex;gap:8px;flex-wrap:wrap;justify-content:center">
              {#if onOpenFilter}<button type="button" class="btn btn-primary" onclick={onOpenFilter}>{t.r22OpenFilters || 'Abrir filtros'}</button>{/if}
              {#if onResetFilter}<button type="button" class="btn btn-tonal" onclick={onResetFilter}>{t.r22ResetDefaults || 'Restaurar padrões'}</button>{/if}
            </div>
          {:else if emptyStateKind === 'resolvers_only'}
            <h3>{t.r22StreamResolversTitle || 'Apenas resolvedores de reprodução instalados'}</h3>
            <p style="max-width:460px">{t.r22StreamResolversDesc || 'As extensões instaladas atuam automaticamente ao reproduzir vídeos. Instale uma fonte com catálogo em Extensões para navegar aqui.'}</p>
            <button type="button" class="btn btn-primary" onclick={onOpenAddonsStore}>
              <Icon name="ext" size={16} />
              <span>{t.extensions || 'Extensões'}</span>
            </button>
          {:else if emptyStateKind === 'repos_only'}
            <h3>{t.r22StreamReposOnlyTitle || 'Nenhuma fonte instalada ainda'}</h3>
            <p style="max-width:460px">{t.r22StreamReposOnlyDesc || 'Você já adicionou um repositório. Abra a aba Extensões para instalar as fontes desejadas.'}</p>
            <button type="button" class="btn btn-primary" onclick={onOpenAddonsStore}>
              <Icon name="ext" size={16} />
              <span>{t.extensions || 'Extensões'}</span>
            </button>
          {:else if emptyStateKind === 'all_disabled'}
            <h3>{t.r22StreamDisabledTitle || 'Fontes instaladas estão desativadas'}</h3>
            <p style="max-width:460px">{t.r22StreamDisabledDesc || 'Reative suas fontes na aba Extensões para exibi-las aqui.'}</p>
            <button type="button" class="btn btn-primary" onclick={onOpenAddonsStore}>
              <Icon name="ext" size={16} />
              <span>{t.extensions || 'Extensões'}</span>
            </button>
          {:else}
            <h3>{t.noOnlineExtTitle || 'Nenhuma extensão online instalada'}</h3>
            <p style="max-width:460px" dir="auto">{'Acesse Fonte local ou Telegram na lista de fontes, ou instale extensões na aba Extensões.'}</p>
            <button type="button" class="btn btn-primary" onclick={onOpenAddonsStore}>
              <Icon name="ext" size={16} />
              <span>{t.extensions || 'Extensões'}</span>
            </button>
          {/if}
        </div>
      {/if}
    {:else}
      <div class="ext-grid" data-testid="streaming-sources-grid">
        {#each activeProviders as prov (prov.id)}
          {@const pinned = pinnedIds.includes(prov.id)}
          <div class="surface-card" style="display:flex;align-items:center;gap:10px;padding:12px 14px" data-testid={`streaming-source-card-${prov.name}`}>
            <button
              type="button"
              style="display:flex;align-items:center;gap:12px;flex:1;min-width:0;border:none;background:transparent;padding:0;text-align:start;color:inherit;cursor:pointer"
              onclick={() => void openProvider(prov.id)}
            >
              <div class="ext-icon-box" style="width:48px;height:48px;border-radius:13px;overflow:hidden;flex-shrink:0;background:linear-gradient(145deg, rgba(var(--primary-rgb, 147, 51, 234),0.35), rgba(46,16,101,0.7));display:flex;align-items:center;justify-content:center">
                {#if getStreamingImg(prov.iconUrl, '', true)}
                  <img src={getStreamingImg(prov.iconUrl, '', true)} alt={prov.name} style="width:100%;height:100%;object-fit:cover" loading="lazy" onerror={() => markStreamingImgFailed(prov.iconUrl, '', true)} />
                {:else}
                  <Icon name="streaming" size={24} />
                {/if}
              </div>
              <div style="flex:1;min-width:0">
                <div style="font-weight:650;font-size:1.02rem;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">{prov.name}</div>
                <div style="font-size:0.84rem;color:var(--text-dim);display:flex;align-items:center;gap:6px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">
                  <span>{langLabel(prov.language)}</span>
                  <span style="opacity:0.5">·</span>
                  <span style="font-size:0.76rem;opacity:0.78">{prov.format}</span>
                </div>
              </div>
            </button>
            {#if onTogglePin}
              <button
                type="button"
                class="icon-btn"
                title={pinned ? 'Desafixar fonte' : 'Fixar fonte'}
                style={pinned ? 'color:var(--accent)' : ''}
                onclick={() => onTogglePin(prov.id)}
              >
                <Icon name="bookmark" size={18} />
              </button>
            {/if}
            <button
              type="button"
              class="icon-btn"
              title="Informações da fonte"
              onclick={() => (configTarget = prov)}
            >
              <Icon name="settings" size={20} />
            </button>
          </div>
        {/each}
      </div>
      {#if !animeOnly}{@render builtinStreamingSection()}{/if}
    {/if}

  {:else}
    <!-- TELA DEDICADA DA FONTE (AD1-06 / R15 §14.3) -->
    {#if !selectedMeta}
      <div class="toolbar-row">
        <button type="button" class="btn btn-ghost btn-sm" onclick={backToSources} data-testid="streaming-source-back">
          <Icon name="back" size={18} />
          <span>Fontes</span>
        </button>
        <div class="search-box">
          <Icon name="search" size={18} />
          <input
            type="text"
            placeholder={`Pesquisar em ${activeProvider.name}...`}
            bind:value={searchQuery}
            onkeydown={(e) => e.key === 'Enter' && runSearch()}
          />
        </div>
        <button type="button" class="btn btn-primary" disabled={loading} onclick={runSearch}>
          <Icon name="search" size={16} /> <span>Buscar</span>
        </button>
      </div>
    {:else}
      <div style="display:flex;align-items:center;justify-content:flex-start;width:100%;margin-bottom:4px">
        <button type="button" class="icon-btn" onclick={backToSources} data-testid="streaming-source-back" aria-label="Voltar" title="Voltar (Esc)">
          <Icon name="back" size={20} />
        </button>
      </div>
    {/if}

    {#if !selectedMeta}
      <div class="sd-toolbar-extra" style="display:flex;gap:8px;flex-wrap:wrap;align-items:center;justify-content:space-between;margin-bottom:4px">
        <div style="display:flex;gap:8px;flex-wrap:wrap;align-items:center">
          {#if activeProvider.format === 'Stremio' && catalogs.length > 0}
            <NoxSelect
              value={selectedCatKey}
              options={catalogOptions}
              ariaLabel="Categoria"
              minWidth="200px"
              onchange={(v) => {
                selectedCatKey = v;
                selectedGenre = '';
                const [tp, cid] = String(v).split('::');
                if (activeProvider?.url && tp && cid) void fetchStremioCatalog(activeProvider.url, tp, cid, searchQuery, 0, false, '');
              }}
            />
            {#if availableGenres.length > 0}
              <NoxSelect
                value={selectedGenre || 'all'}
                options={[{ value: 'all', label: 'Todos os gêneros' }, ...availableGenres.map((g) => ({ value: g, label: g }))]}
                ariaLabel="Gênero"
                minWidth="168px"
                onchange={(v) => {
                  selectedGenre = v === 'all' ? '' : String(v);
                  const [tp, cid] = selectedCatKey.split('::');
                  if (activeProvider?.url && tp && cid) void fetchStremioCatalog(activeProvider.url, tp, cid, searchQuery, 0, false, selectedGenre);
                }}
              />
            {/if}
          {:else if activeProvider.format === 'CloudStream' && cs3MainPages.length > 1 && activeProvider.plugin}
            {#each cs3MainPages as mp (mp.data + mp.name)}
              <button
                type="button"
                class="chip"
                class:active={selectedCs3SectionKey === mp.data}
                onclick={() => {
                  selectedCs3SectionKey = mp.data;
                  searchQuery = '';
                  void loadCloudStreamHome(activeProvider!.plugin!, 1, mp.name, mp.data, false);
                }}
              >
                {mp.name}
              </button>
            {/each}
          {/if}
        </div>
        <NoxSelect
          ariaLabel="Exibição das capas"
          minWidth="168px"
          value={activeDisplayMode}
          options={[
            { value: 'compact_grid', label: 'Grade compacta' },
            { value: 'comfortable_grid', label: 'Grade confortável' },
            { value: 'cover_only_grid', label: 'Somente capas' },
            { value: 'list', label: 'Lista' },
          ]}
          onchange={(v) => setStreamingDisplayMode(v as 'compact_grid' | 'comfortable_grid' | 'cover_only_grid' | 'list')}
        />
      </div>
    {/if}

    {#if loadError}
      <div class="surface-card" style="padding:14px 16px;border-color:rgba(239,68,68,0.45);display:flex;flex-direction:column;gap:8px" data-testid="streaming-friendly-error">
        <div style="display:flex;justify-content:space-between;align-items:center;gap:12px;flex-wrap:wrap">
          <div style="font-size:0.9rem;color:#fca5a5;font-weight:500">{loadError.friendly}</div>
          <div style="display:flex;gap:6px">
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => (showErrorDetails = !showErrorDetails)}>
              {showErrorDetails ? 'Ocultar detalhes' : 'Abrir detalhes'}
            </button>
            <button type="button" class="btn btn-tonal btn-sm" onclick={() => (selectedMeta ? void runSearch() : void openProvider(activeProvider.id))}>
              Tentar novamente
            </button>
          </div>
        </div>
        {#if showErrorDetails && loadError.technical}
          <pre style="margin:0;padding:8px 10px;border-radius:8px;background:rgba(0,0,0,0.35);font-size:0.74rem;color:var(--text-dim);white-space:pre-wrap;word-break:break-word;max-height:140px;overflow:auto">{loadError.technical}</pre>
        {/if}
      </div>
    {/if}

    {#if loading}
      <div style="padding:36px;text-align:center;color:var(--text-dim);font-size:0.9rem">Carregando...</div>
    {:else if selectedMeta}
      <!-- DETALHES DA OBRA (R16 §09: Nox Original default + Cinematográfico/Centralizado/Compacto) -->
      <div class="surface-card" class:sd-card-borderless={activeDetailStyle === 'nox'} style="padding:0;overflow:hidden;display:flex;flex-direction:column;gap:0;margin-bottom:128px" data-testid="streaming-detail-card">
        <div
          bind:this={sdHeroEl}
          class="sd-hero"
          class:style-nox={activeDetailStyle === 'nox'}
          class:style-cinematic={activeDetailStyle === 'cinematic'}
          class:style-centered={activeDetailStyle === 'centered'}
          class:style-compact={activeDetailStyle === 'compact'}
          data-detail-style={activeDetailStyle}
        >
          {#if activeDetailStyle === 'cinematic'}
            <div class="sd-ambient-canopy" aria-hidden="true"></div>
          {/if}
          <div class="sd-hero-inner">
            {#if selectedMeta.poster}
              {@const detailPoster = getStreamingImg(selectedMeta.poster, activeProviderReferer, false)}
              {#if detailPoster}
                <img class="sd-cover" src={detailPoster} alt={selectedMeta.name} onerror={() => markStreamingImgFailed(selectedMeta.poster, activeProviderReferer, false)} />
              {:else}
                <div class="sd-cover sd-cover-fallback">
                  <Icon name="streaming" size={32} />
                </div>
              {/if}
            {/if}
            <div class="sd-info">
              <div class="sd-head">
                <div>
                  <h2 class="sd-title">{selectedMeta.name}</h2>
                  <div class="sd-byline">
                    {[
                      activeProvider.name,
                      selectedMeta.year ? String(selectedMeta.year) : null,
                      selectedMeta.duration ? `${selectedMeta.duration} min` : null,
                      selectedMeta.score ? `★ ${Number(selectedMeta.score).toFixed(1)}` : null,
                      selectedMeta.showStatus === 'Ongoing' ? 'Em andamento' : selectedMeta.showStatus === 'Completed' ? 'Concluído' : (selectedMeta.showStatus || null),
                    ].filter(Boolean).join(' · ')}
                  </div>
                </div>
              </div>
              {#if selectedMeta.tags?.length}
                <div class="sd-tags">
                  {#each selectedMeta.tags.slice(0, 8) as tag}
                    <span class="chip" style="pointer-events:none;font-size:0.74rem;padding:2px 9px">{tag}</span>
                  {/each}
                </div>
              {/if}
              {#if selectedMeta.description}
                <p class="sd-desc">{selectedMeta.description}</p>
              {/if}
              <div class="sd-actions">
                <button type="button" class="btn btn-primary btn-sm" onclick={saveToLibrary}>
                  <Icon name="bookmark" size={15} />
                  <span>Adicionar à Biblioteca</span>
                </button>
              </div>
            </div>
          </div>
        </div>
        <div style="padding:14px 18px 18px;display:flex;flex-direction:column;gap:12px">

        {#if selectedMeta.videos?.length}
          <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
            <div style="font-weight:650;font-size:0.9rem">Episódios ({filteredVideos.length}{#if filteredVideos.length !== selectedMeta.videos.length} de {selectedMeta.videos.length}{/if})</div>
            {#if availableDubStatuses.length > 1 || availableSeasons.length > 1}
              <div style="display:flex;gap:6px;flex-wrap:wrap;align-items:center">
                {#if availableDubStatuses.length > 1}
                  <button type="button" class="chip" class:active={selectedDubFilter === 'all'} style="font-size:0.75rem" onclick={() => (selectedDubFilter = 'all')}>Todos</button>
                  {#each availableDubStatuses as ds (ds)}
                    <button type="button" class="chip" class:active={selectedDubFilter === ds} style="font-size:0.75rem" onclick={() => (selectedDubFilter = ds)}>{ds}</button>
                  {/each}
                {/if}
                {#if availableSeasons.length > 1}
                  <button type="button" class="chip" class:active={selectedSeasonFilter === 'all'} style="font-size:0.75rem" onclick={() => (selectedSeasonFilter = 'all')}>Todas temp.</button>
                  {#each availableSeasons as sn (sn)}
                    <button type="button" class="chip" class:active={selectedSeasonFilter === String(sn)} style="font-size:0.75rem" onclick={() => (selectedSeasonFilter = String(sn))}>T{sn}</button>
                  {/each}
                {/if}
              </div>
            {/if}
          </div>
          <div style="display:flex;flex-direction:column;gap:6px;max-height:360px;overflow-y:auto;padding-inline-end:2px">
            {#each filteredVideos as v (v.id + ':' + (v.dubLabel || ''))}
              <button
                type="button"
                class="chapter-row history-clickable"
                class:active={selectedVideo?.id === v.id}
                style="display:flex;align-items:center;justify-content:space-between;text-align:start;gap:10px;width:100%;padding:10px 12px;border-radius:10px;border:1px solid {selectedVideo?.id === v.id ? 'var(--accent)' : 'var(--border)'};background:{selectedVideo?.id === v.id ? 'color-mix(in srgb, var(--accent) 16%, var(--surface))' : 'var(--surface)'}"
                onclick={() => loadStreamsForVideo(v)}
              >
                <span style="min-width:0;flex:1;display:flex;flex-direction:column;gap:2px">
                  <span style="font-weight:600;font-size:0.88rem;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">
                    {v.season ? `T${v.season} ` : ''}{v.episode ? `Episódio ${v.episode}` : (v.title || v.id)}{v.episode && v.title && !String(v.title).toLowerCase().includes('episódio') && !String(v.title).toLowerCase().includes('episode') ? ` — ${v.title}` : ''}
                  </span>
                </span>
                {#if v.dubLabel}
                  <span style="font-size:0.68rem;opacity:0.9;padding:2px 8px;border-radius:999px;background:rgba(var(--primary-rgb, 147, 51, 234),0.22);flex-shrink:0">{v.dubLabel}</span>
                {/if}
                <Icon name="play" size={16} />
              </button>
            {/each}
          </div>
        {/if}

        <div style="font-weight:650;font-size:0.9rem">Opções de reprodução</div>
        {#if loadingStreams}
          <div style="font-size:0.85rem;color:var(--text-dim)">Buscando opções de reprodução...</div>
        {:else if streams.length === 0}
          <div style="font-size:0.85rem;color:var(--text-dim)">Selecione um episódio acima ou tente outro título.</div>
        {:else}
          <div style="display:flex;flex-direction:column;gap:6px">
            {#each streams as s, i (i)}
              {@const downloadable = isStreamDownloadable(s)}
              {@const dlItem = downloadable ? downloadStore.getForItem('streaming', activeProvider.id, selectedMeta?.name || 'Streaming', selectedVideo?.title || s.name || s.title || 'Vídeo', s.url) : null}
              <div class="surface-card" style="padding:10px 12px;display:flex;justify-content:space-between;align-items:center;gap:10px">
                <button
                  type="button"
                  style="all:unset;min-width:0;flex:1;cursor:pointer;display:flex;flex-direction:column;gap:2px"
                  onclick={() => playStreamEntry(s)}
                >
                  <div style="font-weight:650;font-size:0.88rem">{s.name || 'Fonte'}</div>
                  {#if s.title}
                    <div style="font-size:0.8rem;color:var(--text-secondary, #cbd5e1);white-space:pre-wrap;word-break:break-word">{s.title}</div>
                  {/if}
                  {#if s.filename || s.video_size || s.subtitles?.length}
                    <div style="font-size:0.75rem;color:var(--text-muted, #cbd5e1);margin-top:2px">
                      {[
                        s.filename || null,
                        s.video_size ? `${(s.video_size / (1024 * 1024 * 1024)).toFixed(2)} GB` : null,
                        s.subtitles?.length ? `${s.subtitles.length} legenda${s.subtitles.length === 1 ? '' : 's'}` : null,
                      ].filter(Boolean).join(' · ')}
                    </div>
                  {/if}
                </button>
                {#if downloadable}
                  <ChapterDownloadButton
                    state={dlItem}
                    label="Baixar vídeo"
                    onStart={() => void enqueueStreamDownload(s)}
                    onPause={() => dlItem && void downloadStore.pause(dlItem.id)}
                    onResume={() => dlItem && void downloadStore.resume(dlItem.id)}
                    onCancel={() => dlItem && void downloadStore.cancel(dlItem.id)}
                    onRetry={() => dlItem && void downloadStore.retry(dlItem.id)}
                  />
                {/if}
                <button type="button" class="icon-btn" aria-label="Assistir" onclick={() => playStreamEntry(s)}>
                  <Icon name="play" size={18} />
                </button>
              </div>
            {/each}
          </div>
        {/if}
        </div>
      </div>
    {:else if items.length > 0}
      {#if activeDisplayMode === 'list'}
        <div class="sd-list-grid" data-testid="streaming-catalog-grid" data-display-mode="list">
          {#each items as it, idx (`${it.type || ''}:${it.id || it.url || ''}:${idx}`)}
            {@const posterSrc = getStreamingImg(it.poster || it.posterUrl || '', activeProviderReferer, true)}
            <button type="button" class="sd-list-row" onclick={() => openItem(it)} aria-label={it.name}>
              <div class="sd-list-thumb">
                {#if posterSrc}
                  <img src={posterSrc} alt={it.name} loading="lazy" onerror={() => markStreamingImgFailed(it.poster || it.posterUrl || '', activeProviderReferer, true)} />
                {:else}
                  <div class="sd-cover-placeholder"><Icon name="streaming" size={20} /></div>
                {/if}
              </div>
              <div class="sd-list-meta">
                <strong dir="auto">{it.name}</strong>
                <span>{[it.type || activeProvider.format, it.year ? String(it.year) : ''].filter(Boolean).join(' · ')}</span>
              </div>
            </button>
          {/each}
        </div>
      {:else}
        <div class="grid sd-cover-grid" data-testid="streaming-catalog-grid" data-display-mode={activeDisplayMode}>
          {#each items as it, idx (`${it.type || ''}:${it.id || it.url || ''}:${idx}`)}
            {@const posterSrc = getStreamingImg(it.poster || it.posterUrl || '', activeProviderReferer, true)}
            <button
              type="button"
              class="card sd-cover-card"
              onclick={() => openItem(it)}
              aria-label={it.name}
              title={it.name}
            >
              <div class="cover sd-cover-box">
                {#if posterSrc}
                  <img src={posterSrc} alt={it.name} loading="lazy" onerror={() => markStreamingImgFailed(it.poster || it.posterUrl || '', activeProviderReferer, true)} />
                {:else}
                  <div class="sd-cover-placeholder">
                    <Icon name="streaming" size={28} />
                  </div>
                {/if}
                {#if activeDisplayMode === 'compact_grid' || !posterSrc}
                  <div class="card-title sd-cover-title" dir="auto">{it.name}</div>
                {/if}
              </div>
              {#if activeDisplayMode === 'comfortable_grid'}
                <div class="sd-title-below" dir="auto">{it.name}</div>
              {/if}
            </button>
          {/each}
        </div>
      {/if}
      {#if catalogHasMore}
        <div style="text-align:center;margin-top:8px">
          <button
            type="button"
            class="btn btn-tonal btn-sm"
            disabled={loadingMore}
            onclick={() => {
              if (activeProvider.format === 'Stremio' && activeProvider.url) {
                const [tp, cid] = selectedCatKey.split('::');
                if (tp && cid) void fetchStremioCatalog(activeProvider.url, tp, cid, searchQuery, catalogSkip + 20, true, selectedGenre);
              } else if (activeProvider.format === 'CloudStream' && activeProvider.plugin) {
                const sec = cs3MainPages.find((m) => m.data === selectedCs3SectionKey) || cs3MainPages[0];
                void loadCloudStreamHome(activeProvider.plugin, cs3Page + 1, sec?.name || '', sec?.data || '', true);
              } else if (activeProvider.format === 'Nuvio JS' && activeProvider.plugin) {
                void loadNuvioCatalog(activeProvider.plugin, nuvioPage + 1, true);
              }
            }}
          >
            {loadingMore ? 'Carregando...' : 'Carregar mais'}
          </button>
        </div>
      {/if}
    {:else if !loadError}
      <div class="empty-state" style="padding:28px 16px">
        <h3>Nenhum resultado</h3>
        <p>Tente outro termo de pesquisa ou selecione outra categoria.</p>
      </div>
    {/if}
  {/if}

  {#if configTarget}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) configTarget = null; }}>
      <div class="modal-card" style="max-width:440px;gap:12px">
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.05rem">{configTarget.name}</h2>
          <button type="button" class="icon-btn" onclick={() => (configTarget = null)}><Icon name="close" size={18} /></button>
        </div>
        <div style="font-size:0.85rem;color:var(--text-muted);display:flex;flex-direction:column;gap:6px">
          <div><strong>Idioma:</strong> {langLabel(configTarget.language)}</div>
          <div><strong>Tecnologia:</strong> {configTarget.format}</div>
          {#if configTarget.plugin?.version}
            <div><strong>Versão:</strong> v{configTarget.plugin.version}</div>
          {/if}
        </div>
        <div style="display:flex;justify-content:flex-end;gap:8px">
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => { configTarget = null; onOpenAddonsStore(); }}>Gerenciar em Extensões</button>
          <button type="button" class="btn btn-primary btn-sm" onclick={() => (configTarget = null)}>Fechar</button>
        </div>
      </div>
    </div>
  {/if}
</div>

<style>
  .streaming-view {
    display: flex;
    flex-direction: column;
    gap: 8px;
    max-width: 1120px;
    margin: 0 auto;
    width: 100%;
    padding-bottom: 108px;
  }
  .sd-search-row {
    display: grid;
    grid-template-columns: 1fr minmax(180px, 680px) 1fr;
    align-items: center;
    gap: 10px;
  }
  .sd-search-row :global(.nox-browse-search-box) {
    grid-column: 2;
    width: 100%;
    max-width: 680px;
    margin-inline: 0;
  }
  .sd-search-row > button {
    grid-column: 3;
    justify-self: end;
    white-space: nowrap;
  }
  @media (max-width: 720px) {
    .sd-search-row {
      display: flex;
      flex-wrap: wrap;
      justify-content: center;
    }
  }
  .sd-hero {
    position: relative;
    overflow: hidden;
    background: rgba(18, 11, 29, 0.72);
    border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  }
  .sd-card-borderless { border: none; background: transparent; box-shadow: none; }
  .sd-hero.style-nox {
    border: none;
    border-radius: 24px;
    background:
      radial-gradient(ellipse 80% 90% at 14% 12%, rgba(var(--nox-ambient-rgb, 147, 51, 234), calc(var(--nox-ambient-alpha, 0.24) * 1.15)), transparent 66%),
      radial-gradient(ellipse 65% 75% at 88% 22%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), calc(var(--nox-ambient-alpha, 0.24) * 0.42)), transparent 62%),
      linear-gradient(180deg, rgba(16, 10, 28, 0.55) 0%, transparent 100%);
  }
  .sd-hero.style-nox .sd-hero-inner { padding: 24px 22px 20px; gap: 22px; }
  .sd-hero.style-cinematic {
    background: linear-gradient(165deg, rgba(var(--nox-ambient-rgb, 147, 51, 234), calc(var(--nox-ambient-alpha, 0.24) * 0.7)) 0%, rgba(13, 8, 22, 0.96) 58%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), calc(var(--nox-ambient-alpha, 0.24) * 0.28)) 100%);
  }
  .sd-ambient-canopy {
    position: absolute;
    inset: 0 0 auto 0;
    height: 190px;
    pointer-events: none;
    background:
      radial-gradient(ellipse 75% 90% at 18% 12%, rgba(var(--nox-ambient-rgb, 147, 51, 234), calc(var(--nox-ambient-alpha, 0.24) * 1.55)), transparent 68%),
      radial-gradient(ellipse 65% 85% at 88% 8%, rgba(var(--nox-ambient-sec-rgb, 251, 191, 36), calc(var(--nox-ambient-alpha, 0.24) * 0.72)), transparent 62%);
  }
  .sd-hero-inner {
    position: relative;
    z-index: 1;
    display: flex;
    gap: 18px;
    padding: 18px 20px;
    align-items: flex-start;
    flex-wrap: wrap;
  }
  .sd-hero.style-cinematic .sd-hero-inner {
    padding-top: 52px;
  }
  .sd-hero.style-centered .sd-hero-inner {
    flex-direction: column;
    align-items: center;
    text-align: center;
    padding: 12px 20px 14px;
    gap: 8px;
  }
  .sd-hero.style-compact .sd-hero-inner {
    padding: 12px 16px;
    gap: 12px;
  }
  .sd-cover {
    width: 136px;
    aspect-ratio: 2/3;
    border-radius: 14px;
    object-fit: cover;
    flex-shrink: 0;
    border: 1px solid rgba(255, 255, 255, 0.14);
    box-shadow: 0 14px 28px -8px rgba(0, 0, 0, 0.65);
  }
  .sd-hero.style-centered .sd-cover { width: 108px; }
  .sd-hero.style-compact .sd-cover { width: 96px; border-radius: 10px; }
  .sd-cover-fallback {
    background: rgba(139, 92, 246, 0.14);
    display: flex;
    align-items: center;
    justify-content: center;
  }
  .sd-info {
    flex: 1;
    min-width: 220px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .sd-hero.style-centered .sd-info { align-items: center; gap: 6px; }
  .sd-title { margin: 0; font-size: 1.45rem; font-weight: 800; line-height: 1.22; }
  .sd-hero.style-centered .sd-title { font-size: 1.38rem; }
  .sd-hero.style-compact .sd-title { font-size: 1.18rem; }
  .sd-byline { font-size: 0.82rem; color: var(--text-dim); margin-top: 3px; }
  .sd-tags { display: flex; gap: 6px; flex-wrap: wrap; }
  .sd-hero.style-centered .sd-tags { justify-content: center; }
  .sd-desc { margin: 0; font-size: 0.87rem; color: var(--text-muted); line-height: 1.5; }
  .sd-hero.style-centered .sd-desc {
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    max-width: 760px;
  }
  .sd-hero.style-compact .sd-desc {
    display: -webkit-box;
    -webkit-line-clamp: 3;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .sd-actions { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; margin-top: 4px; }
  .sd-hero.style-centered .sd-actions { justify-content: center; margin-top: 2px; }
  .sd-cover-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(156px, 1fr));
    gap: 14px;
  }
  .sd-cover-card {
    all: unset;
    cursor: pointer;
    display: block;
    border-radius: 12px;
    overflow: hidden;
  }
  .sd-cover-box {
    position: relative;
    width: 100%;
    aspect-ratio: 2/3;
    border-radius: 12px;
    overflow: hidden;
    background: var(--surface-high, rgba(139, 92, 246, 0.12));
    border: 1px solid rgba(255, 255, 255, 0.08);
  }
  .sd-cover-box img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .sd-cover-placeholder {
    width: 100%;
    height: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
    color: var(--text-dim);
  }
  .sd-cover-title {
    position: absolute;
    inset: auto 0 0 0;
    padding: 26px 8px 8px;
    font-size: 0.8rem;
    font-weight: 650;
    line-height: 1.25;
    color: #fff;
    text-shadow: 0 1px 4px rgba(0, 0, 0, 0.92);
    background: linear-gradient(to top, rgba(8, 5, 16, 0.94) 0%, rgba(8, 5, 16, 0.68) 54%, transparent 100%);
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .sd-title-below {
    padding: 6px 2px 2px;
    font-size: 0.82rem;
    font-weight: 600;
    line-height: 1.25;
    color: var(--text);
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .sd-list-grid {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .sd-list-row {
    all: unset;
    cursor: pointer;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 8px 10px;
    border-radius: 12px;
    background: var(--surface-container);
    border: 1px solid var(--outline-variant);
  }
  .sd-list-row:hover {
    border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.45);
  }
  .sd-list-thumb {
    width: 48px;
    aspect-ratio: 2/3;
    border-radius: 8px;
    overflow: hidden;
    flex-shrink: 0;
    background: var(--surface-high);
  }
  .sd-list-thumb img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .sd-list-meta {
    display: flex;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
    flex: 1;
  }
  .sd-list-meta strong {
    font-size: 0.92rem;
    color: var(--text);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .sd-list-meta span {
    font-size: 0.78rem;
    color: var(--text-dim);
  }
  @media (max-width: 640px) {
    .sd-cover-grid {
      grid-template-columns: repeat(2, minmax(0, 1fr));
      gap: 10px;
    }
  }
  .sd-cover-card:focus-visible,
  .sd-list-row:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }
  .sd-hero {
    color: var(--text);
  }
</style>
