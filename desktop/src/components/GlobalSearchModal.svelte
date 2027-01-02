<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import Icon from './Icon.svelte';
  import { ensureStreamingImg, getStreamingImg, inferReferer } from '../lib/streamingImages.svelte';
  import { langDisplayName } from '../lib/lang';
  import { toFriendlyError } from '../lib/errors';
  import { dedupeByKey, recordSearchHistoryEntry, type SearchHistoryMap } from '../lib/sourceSearch';
  import type { ExternalRepo, InstalledExt } from '../lib/types';

  interface SourceRow {
    pkgName: string;
    sourceId: string;
    name: string;
    lang: string;
    baseUrl: string;
  }

  interface ProviderEntry {
    id: string;
    name: string;
    lang: string;
    format: 'manga' | 'anime' | 'novel' | 'Stremio' | 'CloudStream' | 'Nuvio JS';
    pkgName?: string;
    sourceId?: string;
    baseUrl?: string;
    manifestUrl?: string;
    pluginClass?: string;
    providerName?: string;
    capabilities?: string[];
  }

  interface ProviderResult {
    status: 'loading' | 'ok' | 'error';
    items: any[];
    error?: string;
  }

  let {
    mediaTab,
    initialQuery = '',
    allSourcesForMedia,
    visibleSourcesForMedia,
    pinnedIds = [],
    externalRepos = [],
    concurrency = 3,
    defaultPinnedOnly = false,
    defaultOnlyHasResults = false,
    installedExts = [],
    searchHistory = {},
    onUpdateSearchHistory,
    coverDisplaySrc,
    onRequestCover,
    onClose,
    onOpenExtensions,
    onOpenFilters,
    onOpenWork,
    onOpenStreamingItem,
  }: {
    mediaTab: 'manga' | 'anime' | 'novel' | 'streaming';
    initialQuery?: string;
    allSourcesForMedia: SourceRow[];
    visibleSourcesForMedia: SourceRow[];
    pinnedIds?: string[];
    externalRepos?: ExternalRepo[];
    concurrency?: number;
    defaultPinnedOnly?: boolean;
    defaultOnlyHasResults?: boolean;
    installedExts?: InstalledExt[];
    searchHistory?: SearchHistoryMap;
    onUpdateSearchHistory?: (next: SearchHistoryMap) => void;
    coverDisplaySrc: (url: string, eager?: boolean) => string;
    onRequestCover?: (url: string, pkgName?: string, sourceId?: string) => void;
    onClose: () => void;
    onOpenExtensions: () => void;
    onOpenFilters: () => void;
    onOpenWork: (pkgName: string, sourceId: string, sourceName: string, item: any, mediaType: string) => void;
    onOpenStreamingItem: (addonId: string, item: any) => void;
  } = $props();

  function loadStickySourceFilter(): 'all' | 'pinned' {
    if (defaultPinnedOnly && pinnedIds.length > 0) return 'pinned';
    try {
      const saved = localStorage.getItem('nox.globalSearch.sourceFilter');
      if (saved === 'all') return 'all';
      if (saved === 'pinned' && pinnedIds.length > 0) return 'pinned';
    } catch {}
    return pinnedIds.length > 0 ? 'pinned' : 'all';
  }
  function setStickySourceFilter(next: 'all' | 'pinned') {
    sourceFilter = next;
    try { localStorage.setItem('nox.globalSearch.sourceFilter', next); } catch {}
    void invoke('set_app_setting', { key: 'browse.searchPinnedOnly', valueJson: JSON.stringify(next === 'pinned') }).catch(() => {});
  }

  let query = $state(initialQuery);
  let sourceFilter = $state<'all' | 'pinned'>(loadStickySourceFilter());
  let onlyHasResults = $state(Boolean(defaultOnlyHasResults));
  let hasSearched = $state(false);
  let isOffline = $state(typeof navigator !== 'undefined' ? !navigator.onLine : false);
  let searchGen = 0;
  let globalHistory = $derived(searchHistory?.[`global:${mediaTab}`] || []);

  function cancelPendingGlobalSearch() {
    ++searchGen;
    if (mediaTab === 'streaming') {
      void invoke('cancel_bridge_request', { method: 'cs3_search', tag: 'global_search' }).catch(() => {});
      return;
    }
    const method = mediaTab === 'anime' ? 'anime_search' : mediaTab === 'novel' ? 'novel_search' : 'search_manga';
    void invoke('cancel_bridge_request', { method, tag: 'global_search' }).catch(() => {});
  }

  function handleClose() {
    cancelPendingGlobalSearch();
    onClose();
  }

  let providers = $state<ProviderEntry[]>([]);
  let nonSearchableProviders = $state<ProviderEntry[]>([]);
  let results = $state<Record<string, ProviderResult>>({});

  let streamingPlugins = $state<any[]>([]);
  let totalInstalledCount = $derived(
    mediaTab === 'streaming'
      ? externalRepos.filter((r) => r.enabled && r.format === 'Stremio').length +
        streamingPlugins.filter((p) => p.enabled).length
      : allSourcesForMedia.length
  );
  let totalEnabledCount = $derived(
    mediaTab === 'streaming'
      ? externalRepos.filter((r) => r.enabled && r.format === 'Stremio').length +
        streamingPlugins.filter((p) => p.enabled).length
      : visibleSourcesForMedia.length
  );
  let pinnedInCatCount = $derived(
    mediaTab === 'streaming'
      ? 0
      : visibleSourcesForMedia.filter((s) => pinnedIds.includes(s.sourceId)).length
  );

  let total = $derived(providers.length);
  let progress = $derived(
    providers.filter((p) => results[p.id] && results[p.id].status !== 'loading').length
  );
  let isSearching = $derived(total > 0 && progress < total);
  let failedList = $derived(providers.filter((p) => results[p.id]?.status === 'error'));
  let successWithResultsCount = $derived(
    providers.filter((p) => results[p.id]?.status === 'ok' && results[p.id].items.length > 0).length
  );
  let visibleProviders = $derived(
    onlyHasResults
      ? providers.filter((p) => results[p.id]?.status === 'ok' && results[p.id].items.length > 0)
      : providers
  );

  const catLabel = $derived(
    mediaTab === 'anime' ? 'Animes' : mediaTab === 'novel' ? 'Light Novels' : mediaTab === 'streaming' ? 'Streaming' : 'Mangás'
  );

  function langLabel(raw: string): string {
    return langDisplayName(raw || 'all');
  }

  function itemRawCover(item: any): string {
    return (item?.thumbnailUrl || item?.poster || item?.posterUrl || item?.cover || '').trim();
  }

  function resolvedItemCover(p: ProviderEntry, item: any): string {
    const raw = itemRawCover(item);
    if (!raw) return '';
    if (p.format === 'Stremio' || p.format === 'CloudStream') {
      return getStreamingImg(raw, inferReferer(raw, p.manifestUrl || p.baseUrl), true);
    }
    return coverDisplaySrc(raw, true) || coverDisplaySrc(raw, false);
  }

  $effect(() => {
    for (const p of providers) {
      const r = results[p.id];
      if (!r || r.status !== 'ok' || !r.items.length) continue;
      for (const item of r.items.slice(0, 24)) {
        const raw = itemRawCover(item);
        if (!raw) continue;
        if (p.format === 'Stremio' || p.format === 'CloudStream') {
          ensureStreamingImg(raw, inferReferer(raw, p.manifestUrl || p.baseUrl), true);
        } else {
          onRequestCover?.(raw, p.pkgName, p.sourceId);
        }
      }
    }
  });

  function normalizeQuery(q: string): string {
    return q.trim().replace(/\s+/g, ' ');
  }

  async function buildProviderList(): Promise<{ searchable: ProviderEntry[]; aux: ProviderEntry[] }> {
    if (mediaTab === 'streaming') {
      const pl = await invoke<any[]>('list_installed_external_plugins').catch(() => []);
      streamingPlugins = Array.isArray(pl) ? pl : [];
      const searchable: ProviderEntry[] = [];
      const aux: ProviderEntry[] = [];
      const stremio = externalRepos.filter((r) => r.enabled && r.format === 'Stremio');
      for (const r of stremio) {
        try {
          const m = await invoke<any>('stremio_manifest', { manifestUrl: r.url });
          const cats = Array.isArray(m?.catalogs) ? m.catalogs : [];
          if (cats.length > 0) {
            searchable.push({
              id: r.id,
              name: m?.name || r.name,
              lang: 'all',
              format: 'Stremio',
              manifestUrl: r.url,
              capabilities: ['CATALOG_SEARCHABLE'],
            });
          } else {
            aux.push({
              id: r.id,
              name: m?.name || r.name,
              lang: 'all',
              format: 'Stremio',
              manifestUrl: r.url,
              capabilities: ['STREAM_RESOLVER_ONLY'],
            });
          }
        } catch {
          searchable.push({
            id: r.id,
            name: r.name,
            lang: 'all',
            format: 'Stremio',
            manifestUrl: r.url,
          });
        }
      }
      for (const p of streamingPlugins.filter((x) => x.enabled)) {
        if (p.format === 'CloudStream') {
          searchable.push({
            id: p.id,
            name: p.name,
            lang: p.language || 'all',
            format: 'CloudStream',
            pluginClass: p.pluginClass,
            providerName: p.providerNames?.[0] || p.name,
            capabilities: ['CATALOG_SEARCHABLE', 'STREAM_RESOLVER_ONLY'],
          });
        } else {
          // Nuvio JS plugins on Desktop take TMDB ID and act as stream resolvers during playback.
          aux.push({
            id: p.id,
            name: p.name,
            lang: p.language || 'all',
            format: 'Nuvio JS',
            capabilities: ['STREAM_RESOLVER_ONLY'],
          });
        }
      }
      return { searchable, aux };
    }

    const rawPool =
      sourceFilter === 'pinned'
        ? visibleSourcesForMedia.filter((s) => pinnedIds.includes(s.sourceId))
        : visibleSourcesForMedia;
    const pool = rawPool.filter((s) => {
      if (!s.pkgName || s.pkgName.startsWith('__builtin_')) return false;
      const ext = installedExts.find((e) => e.pkgName === s.pkgName);
      if (!ext) return false;
      if (mediaTab === 'novel') return ext.extClass === 'novel-js';
      if (mediaTab === 'anime') return (ext.mediaType || 'manga') === 'anime';
      if (mediaTab === 'manga') return (ext.mediaType || 'manga') === 'manga' && ext.extClass !== 'novel-js';
      return true;
    });
    return {
      searchable: pool.map((s) => ({
        id: `${s.pkgName}:${s.sourceId}`,
        name: s.name,
        lang: s.lang || 'all',
        format: mediaTab,
        pkgName: s.pkgName,
        sourceId: s.sourceId,
        baseUrl: s.baseUrl,
      })),
      aux: [],
    };
  }

  async function runSingleProvider(p: ProviderEntry, q: string, gen: number) {
    try {
      let items: any[] = [];
      if (p.format === 'novel') {
        const ext = installedExts.find((e) => e.pkgName === p.pkgName);
        const pluginUrl = ext?.repoUrl || '';
        const jsPath = ext?.jarPath || '';
        const res: any = await invoke('novel_search', { pluginUrl, jsPath, pkgName: p.pkgName, site: p.baseUrl || '', query: q, page: 1, timeoutMs: 18000, tag: 'global_search' });
        items = Array.isArray(res?.novels) ? res.novels : Array.isArray(res?.mangas) ? res.mangas : [];
      } else if (p.format === 'anime') {
        const res: any = await invoke('anime_search', { pkgName: p.pkgName, sourceId: p.sourceId, query: q, page: 1 });
        items = Array.isArray(res?.animes) ? res.animes : Array.isArray(res?.mangas) ? res.mangas : [];
      } else if (p.format === 'manga') {
        const res: any = await invoke('search_manga', { pkgName: p.pkgName, sourceId: p.sourceId, query: q, page: 1 });
        items = Array.isArray(res?.mangas) ? res.mangas : [];
      } else if (p.format === 'Stremio' && p.manifestUrl) {
        const m = await invoke<any>('stremio_manifest', { manifestUrl: p.manifestUrl });
        const cats = Array.isArray(m?.catalogs) ? m.catalogs : [];
        const cat = cats.find((c: any) => c.supports_search) || cats[0];
        if (cat) {
          const res = await invoke<any[]>('stremio_catalog', {
            manifestUrl: p.manifestUrl,
            contentType: cat.type,
            catalogId: cat.id,
            searchQuery: q,
            skip: null,
          });
          items = Array.isArray(res) ? res : [];
        }
      } else if (p.format === 'CloudStream') {
        const res: any = await invoke('cs3_search', {
          origin: `cs3:${p.pluginClass}`,
          provider: p.providerName || p.name,
          query: q,
        });
        items = Array.isArray(res?.items) ? res.items : [];
      }
      if (gen !== searchGen) return;
      const deduped = dedupeByKey(items, (it: any) => String(it?.url || it?.id || it?.title || ''));
      results = { ...results, [p.id]: { status: 'ok', items: deduped } };
    } catch (e) {
      if (gen !== searchGen) return;
      results = { ...results, [p.id]: { status: 'error', items: [], error: toFriendlyError(e).message } };
    }
  }

  async function executeSearch(targets?: ProviderEntry[]) {
    const q = normalizeQuery(query);
    if (!q) return;
    isOffline = typeof navigator !== 'undefined' ? !navigator.onLine : false;
    if (!targets) {
      cancelPendingGlobalSearch();
      onUpdateSearchHistory?.(recordSearchHistoryEntry(searchHistory, `global:${mediaTab}`, q));
    }
    const gen = ++searchGen;

    let runList: ProviderEntry[];
    if (targets) {
      runList = targets;
      const next = { ...results };
      for (const p of targets) next[p.id] = { status: 'loading', items: [] };
      results = next;
    } else {
      hasSearched = true;
      const built = await buildProviderList();
      if (gen !== searchGen) return;
      providers = built.searchable;
      nonSearchableProviders = built.aux;
      const init: Record<string, ProviderResult> = {};
      for (const p of built.searchable) init[p.id] = { status: 'loading', items: [] };
      results = init;
      runList = built.searchable;
    }

    if (runList.length === 0) return;
    const limit = Math.max(1, Math.min(6, concurrency || 3));
    let idx = 0;
    const workers = Array.from({ length: Math.min(limit, runList.length) }, async () => {
      while (idx < runList.length && gen === searchGen) {
        const p = runList[idx++];
        await runSingleProvider(p, q, gen);
      }
    });
    await Promise.all(workers);
  }
</script>

<div class="modal-backdrop" role="dialog" aria-modal="true" data-testid="global-search-modal">
  <div class="modal-card" style="max-width:960px;width:96vw;max-height:90vh;display:flex;flex-direction:column;gap:12px">
    <div class="modal-head">
      <h2>Busca global — {catLabel}</h2>
      <button type="button" class="icon-btn" aria-label="Fechar" onclick={handleClose}><Icon name="close" /></button>
    </div>

    <div style="display:flex;gap:8px;align-items:center">
      <div style="position:relative;flex:1;display:flex;align-items:center">
        <input
          class="nox-input"
          style="flex:1;padding-inline-end:36px"
          data-testid="global-search-input"
          bind:value={query}
          placeholder="Pesquisar em todas as fontes de {catLabel}..."
          onkeydown={(e) => { if (e.key === 'Enter') void executeSearch(); else if (e.key === 'Escape') handleClose(); }}
        />
        {#if query}
          <button
            type="button"
            class="icon-btn"
            aria-label="Limpar busca"
            style="position:absolute;inset-inline-end:4px;width:28px;height:28px"
            onclick={() => { query = ''; cancelPendingGlobalSearch(); }}
          >
            <Icon name="close" size={14} />
          </button>
        {/if}
      </div>
      <button type="button" class="btn btn-primary" data-testid="global-search-submit" onclick={() => void executeSearch()}>
        Buscar
      </button>
    </div>
    {#if !hasSearched && globalHistory.length > 0}
      <div style="display:flex;gap:6px;flex-wrap:wrap;align-items:center" data-testid="global-search-history">
        <span style="font-size:0.75rem;color:var(--text-dim)">Recentes:</span>
        {#each globalHistory.slice(0, 6) as hq (hq)}
          <button type="button" class="chip" onclick={() => { query = hq; void executeSearch(); }}>{hq}</button>
        {/each}
      </div>
    {/if}

    <div style="display:flex;gap:8px;flex-wrap:wrap;align-items:center">
      {#if mediaTab !== 'streaming'}
        <button
          type="button"
          class="btn btn-sm {sourceFilter === 'pinned' ? 'btn-accent' : 'btn-tonal'}"
          onclick={() => { setStickySourceFilter('pinned'); if (query.trim()) void executeSearch(); }}
        >
          Fixado
        </button>
        <button
          type="button"
          class="btn btn-sm {sourceFilter === 'all' ? 'btn-accent' : 'btn-tonal'}"
          onclick={() => { setStickySourceFilter('all'); if (query.trim()) void executeSearch(); }}
        >
          Todas
        </button>
      {/if}
      {#if totalInstalledCount > 0}
        <button
          type="button"
          class="btn btn-sm {onlyHasResults ? 'btn-accent' : 'btn-tonal'}"
          onclick={() => {
            onlyHasResults = !onlyHasResults;
            void invoke('set_app_setting', { key: 'browse.globalSearchFilterState', valueJson: JSON.stringify(onlyHasResults) }).catch(() => {});
          }}
        >
          Há resultados
        </button>
      {/if}
      {#if isSearching}
        <span style="font-size:0.82rem;color:var(--text-dim);margin-left:auto" data-testid="global-search-progress">
          Pesquisando fontes ({progress}/{total})...
        </span>
      {/if}
    </div>

    {#if isSearching}
      <progress value={progress} max={Math.max(1, total)} style="width:100%;height:4px;accent-color:var(--accent)"></progress>
    {/if}

    <div style="flex:1;overflow-y:auto;display:flex;flex-direction:column;gap:14px;padding-right:4px">
      {#if isOffline && total === 0}
        <div class="empty-state" data-testid="gs-state-offline">
          <div class="empty-icon-ring"><Icon name="globe" size={30} /></div>
          <h3>Sem conexão com a internet.</h3>
          <p>Verifique sua conexão e tente novamente.</p>
          <button type="button" class="btn btn-primary" onclick={() => void executeSearch()}>Tentar novamente</button>
        </div>
      {:else if totalInstalledCount === 0}
        <div class="empty-state" data-testid="gs-state-no-installed">
          <div class="empty-icon-ring"><Icon name="ext" size={30} /></div>
          <h3>Nenhuma fonte instalada nesta categoria.</h3>
          <p>{mediaTab === 'streaming' ? 'Instale addons ou plugins em Streaming para realizar buscas globais.' : `Instale extensões ou addons em ${catLabel} para realizar buscas globais.`}</p>
          <button type="button" class="btn btn-primary" onclick={() => { onClose(); onOpenExtensions(); }}>Abrir Extensões</button>
        </div>
      {:else if totalEnabledCount === 0}
        <div class="empty-state" data-testid="gs-state-no-enabled">
          <div class="empty-icon-ring"><Icon name="filter" size={30} /></div>
          <h3>Nenhuma fonte habilitada com os filtros atuais.</h3>
          <p>Ajuste idiomas ou visibilidade nos filtros da categoria.</p>
          <button type="button" class="btn btn-primary" onclick={() => { onClose(); onOpenFilters(); }}>Abrir filtros</button>
        </div>
      {:else if sourceFilter === 'pinned' && pinnedInCatCount === 0 && mediaTab !== 'streaming' && !isSearching}
        <div class="empty-state" data-testid="gs-state-no-pinned">
          <div class="empty-icon-ring"><Icon name="filter" size={30} /></div>
          <h3>Nenhuma fonte fixada nesta categoria.</h3>
          <p>Fixe fontes ou altere para Todas para pesquisar em todas as fontes habilitadas.</p>
          <button type="button" class="btn btn-primary" onclick={() => { setStickySourceFilter('all'); if (query.trim()) void executeSearch(); }}>Pesquisar em Todas</button>
        </div>
      {:else if hasSearched && !isSearching && total > 0 && failedList.length === total}
        <div class="surface-card" data-testid="gs-state-all-failed" style="display:flex;justify-content:space-between;align-items:center;gap:12px;padding:14px">
          <div>
            <strong>Não foi possível consultar as fontes.</strong>
            <div style="font-size:0.82rem;color:var(--text-dim)">Todas as {total} {total === 1 ? 'fonte falhou' : 'fontes falharam'} ao responder.</div>
          </div>
          <button type="button" class="btn btn-primary btn-sm" onclick={() => void executeSearch(failedList)}>Tentar novamente</button>
        </div>
      {:else if hasSearched && !isSearching && total > 0 && failedList.length === 0 && successWithResultsCount === 0}
        <div class="empty-state" data-testid="gs-state-no-results">
          <div class="empty-icon-ring"><Icon name="search" size={30} /></div>
          <h3>Nenhum resultado encontrado.</h3>
          <p>Pesquisado em {total} {total === 1 ? 'fonte' : 'fontes'} para "{normalizeQuery(query)}".</p>
          <button type="button" class="btn btn-tonal" onclick={() => void executeSearch()}>Tentar novamente</button>
        </div>
      {:else if hasSearched && !isSearching && failedList.length > 0 && successWithResultsCount > 0}
        <div class="surface-card" data-testid="gs-state-partial-failed" style="display:flex;justify-content:space-between;align-items:center;gap:12px;padding:10px 14px">
          <span style="font-size:0.85rem">{failedList.length} de {total} {total === 1 ? 'fonte falhou' : 'fontes falharam'} — exibindo resultados disponíveis.</span>
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => void executeSearch(failedList)}>Repetir falhas</button>
        </div>
      {/if}

      {#if nonSearchableProviders.length > 0}
        <div style="font-size:0.78rem;color:var(--text-dim);padding:0 4px">
          Provedores auxiliares (resolução de stream/legendas): {nonSearchableProviders.map((p) => `${p.name} (${p.format})`).join(', ')}
        </div>
      {/if}

      {#each visibleProviders as p (p.id)}
        {@const res = results[p.id]}
        <div class="surface-card" style="padding:12px;display:flex;flex-direction:column;gap:8px">
          <div style="display:flex;justify-content:space-between;align-items:center;gap:8px">
            <div>
              <strong>{p.name}</strong>
              <span style="font-size:0.78rem;color:var(--text-dim);margin-left:6px">{p.format} · {langLabel(p.lang)}</span>
            </div>
            {#if res?.status === 'ok'}
              <span class="count-pill">{res.items.length}</span>
            {/if}
          </div>
          {#if !res || res.status === 'loading'}
            <div style="font-size:0.82rem;color:var(--text-dim)">Carregando resultados...</div>
          {:else if res.status === 'error'}
            <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;color:var(--danger,#ef4444);font-size:0.82rem">
              <span>{res.error || 'Falha na consulta.'}</span>
              <button type="button" class="btn btn-tonal btn-sm" onclick={() => void executeSearch([p])}>Repetir</button>
            </div>
          {:else if res.items.length === 0}
            <div style="font-size:0.82rem;color:var(--text-dim)">Nenhum resultado nesta fonte.</div>
          {:else}
            <div style="display:flex;gap:10px;overflow-x:auto;padding-bottom:6px">
              {#each res.items as item (item.url || item.id || item.title)}
                {@const imgSrc = resolvedItemCover(p, item)}
                <button
                  type="button"
                  class="media-card"
                  style="width:128px;flex-shrink:0;text-align:start;border:none;background:transparent;padding:0;color:inherit;cursor:pointer"
                  onclick={() => {
                    if (mediaTab === 'streaming') {
                      onOpenStreamingItem(p.id, item);
                    } else {
                      onOpenWork(p.pkgName || '', p.sourceId || '', p.name, item, mediaTab);
                    }
                  }}
                >
                  <div style="width:128px;height:180px;border-radius:10px;overflow:hidden;background:var(--surface-high);display:flex;align-items:center;justify-content:center">
                    {#if imgSrc}
                      <img src={imgSrc} alt="" style="width:100%;height:100%;object-fit:cover" loading="lazy" onerror={(e) => { (e.currentTarget as HTMLImageElement).style.display = 'none'; }} />
                    {:else}
                      <span>{(item.title || item.name || '?').slice(0, 1).toUpperCase()}</span>
                    {/if}
                  </div>
                  <div style="font-size:0.8rem;margin-top:5px;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden">
                    {item.title || item.name}
                  </div>
                </button>
              {/each}
            </div>
          {/if}
        </div>
      {/each}
    </div>
  </div>
</div>
