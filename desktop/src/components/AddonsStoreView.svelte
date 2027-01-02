<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { onMount } from 'svelte';
  import Icon from './Icon.svelte';
  import NoxSelect from './ui/NoxSelect.svelte';
  import { ensureStreamingImg, getStreamingImg, markStreamingImgFailed } from '../lib/streamingImages.svelte';
  import { langDisplayName } from '../lib/lang';
  import { matchesSourceSearch } from '../lib/sourceSearch';
  import { toFriendlyError } from '../lib/errors';
  import type { ExternalRepo } from '../lib/types';

  interface RepoPluginItem {
    id: string;
    repoId: string;
    format: string;
    internalName: string;
    name: string;
    version: string;
    url: string;
    iconUrl: string;
    description: string;
    language: string;
    tvTypes: string[];
    authors: string[];
    fileHash: string;
    fileSize: number;
    status: number;
    isNsfw: boolean;
    sourceId: number;
    sourceIdStr?: string;
  }

  interface InstalledPluginItem {
    id: string;
    repoId: string;
    format: string;
    internalName: string;
    name: string;
    version: string;
    sourceUrl: string;
    localPath: string;
    pluginClass: string;
    providerNames: string[];
    sha256: string;
    language: string;
    iconUrl: string;
    description: string;
    enabled: boolean;
    sourceId: number;
    sourceIdStr?: string;
    installedAt: string;
    hasMainPage?: boolean;
    supportsSearch?: boolean;
    isResolverOnly?: boolean;
  }

  let {
    externalRepos,
    onRefreshRepos,
    onExploreAddon,
    onNotify,
    onStateChange,
  }: {
    externalRepos: ExternalRepo[];
    onRefreshRepos: () => Promise<void>;
    onExploreAddon: (repo: ExternalRepo) => void;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
    onStateChange?: (info: { installedCount: number; availableCount: number; batchBusy: boolean }) => void;
  } = $props();

  let showAddRepoModal = $state(false);
  let showReposModal = $state(false);
  let showFilterModal = $state(false);
  let showUninstallConfirm = $state(false);
  let uninstallConfirmMode = $state<'all' | 'selected'>('all');
  let uninstallSummary = $state<{ ok: number; failed: Array<{ name: string; error: string }> } | null>(null);
  let detailPlugin = $state<RepoPluginItem | InstalledPluginItem | null>(null);

  function readStreamingPref<T>(key: string, fallback: T): T {
    try {
      if (typeof localStorage === 'undefined') return fallback;
      const raw = localStorage.getItem(key);
      if (raw === null) return fallback;
      return JSON.parse(raw) as T;
    } catch {
      return fallback;
    }
  }

  function writeStreamingPref(key: string, val: unknown) {
    try {
      if (typeof localStorage !== 'undefined') {
        localStorage.setItem(key, JSON.stringify(val));
      }
    } catch {}
    void invoke('set_app_setting', { key, valueJson: JSON.stringify(val) }).catch(() => {});
  }

  let urlInput = $state('');
  let filterFormat = $state<'all' | 'Stremio' | 'Nuvio JS' | 'CloudStream'>(readStreamingPref('ext.streaming.filterFormat', 'all'));
  let filterLang = $state<string>(readStreamingPref('ext.streaming.filterLang', 'all'));
  let groupByRepo = $state<boolean>(readStreamingPref('ext.streaming.groupByRepo', false));
  let sortMode = $state<'name_asc' | 'name_desc' | 'lang' | 'format'>(readStreamingPref('ext.streaming.sort', 'name_asc'));
  let collapsedRepos = $state<Record<string, boolean>>(readStreamingPref('ext.streaming.collapsedRepos', {}));
  let searchQuery = $state('');

  let busy = $state(false);
  let installingId = $state('');
  let openRepo = $state<ExternalRepo | null>(null);
  let repoPlugins = $state<RepoPluginItem[]>([]);
  let allCachedPlugins = $state<RepoPluginItem[]>([]);
  let installedPlugins = $state<InstalledPluginItem[]>([]);
  let updatesList = $state<Array<{ id: string; repoId: string; name: string; format: string; installedVersion: string; availableVersion: string }>>([]);
  let loadingPlugins = $state(false);
  let checkingUpdates = $state(false);

  // Batch operations (AD1-04)
  let selectMode = $state(false);
  let selectedIds = $state<Record<string, boolean>>({});
  let batchRunning = $state(false);
  let cancelBatch = false;
  let batchProgress = $state<{ phase: string; done: number; total: number; ok: number; failed: number } | null>(null);

  $effect(() => {
    for (const p of filteredAvailablePlugins) {
      if (p.iconUrl) ensureStreamingImg(p.iconUrl, '', true);
    }
    for (const p of filteredInstalledPlugins) {
      if (p.iconUrl) ensureStreamingImg(p.iconUrl, '', true);
    }
    if (detailPlugin?.iconUrl) ensureStreamingImg(detailPlugin.iconUrl, '', true);
  });
  let lastFailedPlugins = $state<RepoPluginItem[]>([]);

  const pluralize = (n: number, singular: string, plural: string) => `${n} ${n === 1 ? singular : plural}`;

  const normLang = (raw: string) => {
    const c = (raw || 'all').trim().toLowerCase().replace('_', '-');
    if (c === 'pt-br') return 'pt-BR';
    if (c === 'pt' || c === 'pt-pt') return 'pt';
    return c || 'all';
  };

  function langLabel(raw: string): string {
    return langDisplayName(raw || 'all');
  }

  function friendlyErr(e: unknown, fallback = 'Operação não pôde ser concluída.'): string {
    const raw = typeof e === 'string' ? e : (e instanceof Error ? e.message : '');
    if (/No CloudStream provider|CS3_PROVIDER_NOT_LOADED/i.test(raw)) return 'Não foi possível iniciar esta extensão.';
    const fe = toFriendlyError(raw || fallback);
    return fe.message || fallback;
  }

  function matchesFilters(name: string, format: string, language = 'all', desc = ''): boolean {
    if (filterFormat !== 'all' && format !== filterFormat) return false;
    if (filterLang !== 'all' && normLang(language) !== filterLang) return false;
    const q = searchQuery.trim();
    if (!q) return true;
    return matchesSourceSearch(q, name, desc, format, langLabel(language));
  }

  const availableLangs = $derived.by(() => {
    const s = new Set<string>();
    for (const p of [...allCachedPlugins, ...installedPlugins]) {
      s.add(normLang(p.language));
    }
    return Array.from(s).sort();
  });

  const repoMap = $derived(new Map(externalRepos.map((r) => [r.id, r])));

  const repoFilterOptions = $derived.by(() => {
    const counts = new Map<string, { id: string; name: string; count: number }>();
    for (const p of allCachedPlugins) {
      const repo = repoMap.get(p.repoId);
      const name = repo?.name || p.repoId || 'Repositório';
      const cur = counts.get(p.repoId);
      if (cur) cur.count += 1;
      else counts.set(p.repoId, { id: p.repoId, name, count: 1 });
    }
    return Array.from(counts.values()).sort((a, b) => a.name.localeCompare(b.name));
  });

  function sortPlugins<T extends { name: string; language: string; format: string }>(list: T[]): T[] {
    const copy = [...list];
    return copy.sort((a, b) => {
      if (sortMode === 'name_desc') return b.name.localeCompare(a.name);
      if (sortMode === 'lang') return normLang(a.language).localeCompare(normLang(b.language)) || a.name.localeCompare(b.name);
      if (sortMode === 'format') return a.format.localeCompare(b.format) || a.name.localeCompare(b.name);
      return a.name.localeCompare(b.name);
    });
  }

  function buildInstalledGroups(items: InstalledPluginItem[]): Array<{ key: string; label: string; items: InstalledPluginItem[]; collapsed: boolean }> {
    const map = new Map<string, { label: string; items: InstalledPluginItem[] }>();
    for (const p of items) {
      const repoKey = p.repoId || 'unknown';
      const key = `inst:${repoKey}`;
      const label = repoMap.get(p.repoId)?.name || p.repoId || 'Repositório';
      const cur = map.get(key);
      if (cur) cur.items.push(p);
      else map.set(key, { label, items: [p] });
    }
    return Array.from(map.entries())
      .map(([key, val]) => ({
        key,
        label: val.label,
        items: sortPlugins(val.items),
        collapsed: Boolean(collapsedRepos[key]),
      }))
      .sort((a, b) => a.label.localeCompare(b.label));
  }

  function buildAvailableGroups(items: RepoPluginItem[]): Array<{ key: string; label: string; items: RepoPluginItem[]; collapsed: boolean }> {
    const map = new Map<string, { label: string; items: RepoPluginItem[] }>();
    for (const p of items) {
      const key = p.repoId || 'unknown';
      const label = repoMap.get(p.repoId)?.name || p.repoId || 'Repositório';
      const cur = map.get(key);
      if (cur) cur.items.push(p);
      else map.set(key, { label, items: [p] });
    }
    return Array.from(map.entries())
      .map(([key, val]) => ({
        key,
        label: val.label,
        items: sortPlugins(val.items),
        collapsed: Boolean(collapsedRepos[key]),
      }))
      .sort((a, b) => a.label.localeCompare(b.label));
  }

  function toggleRepoGroupCollapsed(key: string) {
    collapsedRepos = { ...collapsedRepos, [key]: !collapsedRepos[key] };
    writeStreamingPref('ext.streaming.collapsedRepos', collapsedRepos);
  }

  function setAllRepoGroupsCollapsed(keys: string[], collapse: boolean) {
    const next = { ...collapsedRepos };
    for (const k of keys) next[k] = collapse;
    collapsedRepos = next;
    writeStreamingPref('ext.streaming.collapsedRepos', collapsedRepos);
  }

  function setFilterFormat(val: 'all' | 'Stremio' | 'Nuvio JS' | 'CloudStream') {
    filterFormat = val;
    writeStreamingPref('ext.streaming.filterFormat', val);
  }

  function setFilterLang(val: string) {
    filterLang = val;
    writeStreamingPref('ext.streaming.filterLang', val);
  }

  function toggleGroupByRepo() {
    groupByRepo = !groupByRepo;
    writeStreamingPref('ext.streaming.groupByRepo', groupByRepo);
  }

  function setSortMode(val: 'name_asc' | 'name_desc' | 'lang' | 'format') {
    sortMode = val;
    writeStreamingPref('ext.streaming.sort', val);
  }

  const stremioInstalled = $derived(
    externalRepos
      .filter((r) => r.format === 'Stremio' && matchesFilters(r.name, r.format, 'all', ''))
      .sort((a, b) => (sortMode === 'name_desc' ? b.name.localeCompare(a.name) : a.name.localeCompare(b.name)))
  );
  const filteredInstalledPlugins = $derived(sortPlugins(installedPlugins.filter((p) => matchesFilters(p.name, p.format, p.language, p.description))));
  const activeAvailableBase = $derived(openRepo ? repoPlugins : allCachedPlugins);
  const filteredAvailablePlugins = $derived(sortPlugins(activeAvailableBase.filter((p) => matchesFilters(p.name, p.format, p.language, p.description))));
  const filteredUpdates = $derived(updatesList.filter((u) => {
    if (filterFormat !== 'all' && u.format !== filterFormat) return false;
    const q = searchQuery.trim().toLowerCase();
    return !q || u.name.toLowerCase().includes(q);
  }));

  const selectedCount = $derived(Object.values(selectedIds).filter(Boolean).length);
  const stremioAllRepos = $derived(externalRepos.filter((r) => r.format === 'Stremio'));
  const totalRemovableStreaming = $derived(installedPlugins.length + stremioAllRepos.length);
  const totalUninstalledAvailable = $derived(filteredAvailablePlugins.filter((p) => !isPluginInstalled(p.id)).length);

  $effect(() => {
    onStateChange?.({
      installedCount: totalRemovableStreaming,
      availableCount: totalUninstalledAvailable,
      batchBusy: batchRunning,
    });
  });

  export function openStore() {
    showReposModal = true;
  }

  export function openFilter() {
    showFilterModal = true;
  }

  export function triggerInstallAll() {
    const queue = filteredAvailablePlugins.filter((p) => !isPluginInstalled(p.id));
    if (queue.length === 0) {
      if (externalRepos.filter((r) => r.format !== 'Stremio').length === 0) {
        showAddRepoModal = true;
      } else {
        onNotify('Todas as extensões disponíveis já estão instaladas.');
      }
      return;
    }
    void runBatchPlugins(queue, 'Instalando');
  }

  export function triggerUninstallAll() {
    if (totalRemovableStreaming === 0 || batchRunning) return;
    uninstallConfirmMode = 'all';
    showUninstallConfirm = true;
  }

  export function toggleSelectMode() {
    selectMode = !selectMode;
    selectedIds = {};
  }

  export function triggerCheckUpdates() {
    void checkUpdatesOnly();
  }

  function isPluginInstalled(id: string): boolean {
    return installedPlugins.some((p) => p.id === id);
  }

  function hasUpdateFor(id: string): boolean {
    return updatesList.some((u) => u.id === id);
  }

  let refreshGen = 0;
  let drilldownGen = 0;

  async function refreshAll() {
    const gen = ++refreshGen;
    await onRefreshRepos().catch(() => {});
    const [inst, cached, upds] = await Promise.all([
      invoke<InstalledPluginItem[]>('list_installed_external_plugins').catch(() => []),
      invoke<RepoPluginItem[]>('list_external_repo_plugins', { repoId: null, refresh: false }).catch(() => []),
      invoke<any[]>('check_external_plugin_updates').catch(() => []),
    ]);
    if (gen !== refreshGen) return;
    installedPlugins = Array.isArray(inst) ? inst : [];
    allCachedPlugins = Array.isArray(cached) ? cached : [];
    updatesList = Array.isArray(upds) ? upds : [];
    if (openRepo) {
      repoPlugins = allCachedPlugins.filter((p) => p.repoId === openRepo!.id);
    }
  }

  async function hydrateStreamingPrefsFromDb() {
    try {
      const all = await invoke<Record<string, string>>('get_all_app_settings');
      if (!all || typeof all !== 'object') return;
      const parseVal = (k: string): unknown => {
        const raw = all[k];
        if (typeof raw !== 'string') return undefined;
        try { return JSON.parse(raw); } catch { return undefined; }
      };
      const fmt = parseVal('ext.streaming.filterFormat');
      if (fmt === 'all' || fmt === 'Stremio' || fmt === 'Nuvio JS' || fmt === 'CloudStream') {
        filterFormat = fmt;
      }
      const lng = parseVal('ext.streaming.filterLang');
      if (typeof lng === 'string' && lng) {
        filterLang = lng;
      }
      const grp = parseVal('ext.streaming.groupByRepo');
      if (typeof grp === 'boolean') {
        groupByRepo = grp;
      }
      const srt = parseVal('ext.streaming.sort');
      if (srt === 'name_asc' || srt === 'name_desc' || srt === 'lang' || srt === 'format') {
        sortMode = srt;
      }
      const col = parseVal('ext.streaming.collapsedRepos');
      if (col && typeof col === 'object' && !Array.isArray(col)) {
        collapsedRepos = col as Record<string, boolean>;
      }
    } catch {
      // Keep localStorage fallback when running without backend settings store.
    }
  }

  onMount(() => {
    void hydrateStreamingPrefsFromDb();
    void refreshAll();
  });

  async function addRepository() {
    const trimmed = urlInput.trim();
    if (!trimmed) return;
    busy = true;
    try {
      const added = await invoke<ExternalRepo>('add_external_repo', {
        url: trimmed,
        forcedFormat: null,
      });
      urlInput = '';
      showAddRepoModal = false;
      await refreshAll();
      if (added.format === 'CloudStream' || added.format === 'Nuvio JS') {
        openRepo = added;
        await loadRepoDrilldown(added, false);
        onNotify(`${added.name}: ${pluralize(added.itemCount, 'extensão disponível', 'extensões disponíveis')}.`);
      } else {
        onNotify(`Extensão adicionada: ${added.name}.`);
      }
    } catch (e) {
      onNotify(friendlyErr(e, 'Endereço inválido ou incompatível.'), 'err');
    } finally {
      busy = false;
    }
  }

  async function loadRepoDrilldown(repo: ExternalRepo, forceRefresh: boolean) {
    const gen = ++drilldownGen;
    openRepo = repo;
    loadingPlugins = true;
    try {
      const list = await invoke<RepoPluginItem[]>('list_external_repo_plugins', {
        repoId: repo.id,
        refresh: forceRefresh,
      });
      if (gen !== drilldownGen) return;
      repoPlugins = Array.isArray(list) ? list : [];
      if (forceRefresh) await refreshAll();
    } catch (e) {
      if (gen === drilldownGen) {
        onNotify(friendlyErr(e, 'Falha ao carregar extensões do repositório.'), 'err');
      }
    } finally {
      if (gen === drilldownGen) loadingPlugins = false;
    }
  }

  async function checkUpdatesOnly() {
    if (checkingUpdates || batchRunning) return;
    checkingUpdates = true;
    try {
      const enabledRepos = externalRepos.filter((r) => r.enabled);
      for (const r of enabledRepos) {
        try {
          if (r.format === 'Stremio') {
            await invoke('add_external_repo', { url: r.url, forcedFormat: 'stremio' });
          } else {
            await invoke('list_external_repo_plugins', { repoId: r.id, refresh: true });
          }
        } catch {
          // Keep checking remaining repos.
        }
      }
      await refreshAll();
      onNotify(updatesList.length > 0
        ? pluralize(updatesList.length, 'atualização encontrada', 'atualizações encontradas') + '.'
        : 'Tudo atualizado.');
    } finally {
      checkingUpdates = false;
    }
  }

  async function runBatchPlugins(list: RepoPluginItem[], actionLabel: string) {
    if (batchRunning || list.length === 0) return;
    batchRunning = true;
    cancelBatch = false;
    lastFailedPlugins = [];
    let ok = 0;
    const failed: RepoPluginItem[] = [];
    try {
      for (let i = 0; i < list.length; i++) {
        if (cancelBatch) break;
        const p = list[i];
        batchProgress = { phase: `${actionLabel}: ${p.name}`, done: i, total: list.length, ok, failed: failed.length };
        try {
          await invoke('install_external_plugin', { repoId: p.repoId, pluginId: p.id });
          ok++;
        } catch {
          failed.push(p);
        }
      }
      lastFailedPlugins = failed;
      await refreshAll();
      selectedIds = {};
      selectMode = false;
      if (cancelBatch) {
        onNotify(`Operação cancelada (${ok}/${list.length} concluídas).`);
      } else {
        onNotify(
          `${actionLabel}: ${ok}/${list.length} concluída${ok === 1 ? '' : 's'}${failed.length > 0 ? `, ${failed.length} com falha` : ''}.`,
          failed.length > 0 ? 'err' : 'ok',
        );
      }
    } finally {
      batchRunning = false;
      batchProgress = null;
      cancelBatch = false;
    }
  }

  async function updateAllStreaming() {
    if (batchRunning) return;
    await checkUpdatesOnly();
    const targets = updatesList
      .map((u) => allCachedPlugins.find((x) => x.id === u.id))
      .filter((x): x is RepoPluginItem => Boolean(x));
    if (targets.length > 0) {
      await runBatchPlugins(targets, 'Atualizando');
    }
  }

  async function installPlugin(p: RepoPluginItem) {
    installingId = p.id;
    try {
      const res = await invoke<InstalledPluginItem>('install_external_plugin', {
        repoId: p.repoId,
        pluginId: p.id,
      });
      await refreshAll();
      onNotify(`Extensão instalada: ${res.name}.`);
    } catch (e) {
      onNotify(friendlyErr(e, `Não foi possível instalar ${p.name}.`), 'err');
    } finally {
      installingId = '';
    }
  }

  async function togglePlugin(p: InstalledPluginItem) {
    try {
      await invoke('toggle_external_plugin', { id: p.id, enabled: !p.enabled });
      await refreshAll();
    } catch (e) {
      onNotify(friendlyErr(e, 'Falha ao alternar extensão.'), 'err');
    }
  }

  async function uninstallPlugin(id: string, label: string) {
    try {
      await invoke('uninstall_external_plugin', { id });
      await refreshAll();
      onNotify(`Removida: ${label}.`);
    } catch (e) {
      onNotify(friendlyErr(e, 'Falha ao remover extensão.'), 'err');
    }
  }

  async function toggleAddon(repo: ExternalRepo) {
    try {
      await invoke('toggle_external_repo', { id: repo.id, enabled: !repo.enabled });
      await refreshAll();
    } catch (e) {
      onNotify(friendlyErr(e, 'Falha ao alternar extensão.'), 'err');
    }
  }

  async function removeAddon(repo: ExternalRepo) {
    try {
      await invoke('remove_external_repo', { id: repo.id });
      if (openRepo?.id === repo.id) { openRepo = null; repoPlugins = []; }
      await refreshAll();
      onNotify(`Removido: ${repo.name}.`);
    } catch (e) {
      onNotify(friendlyErr(e, 'Falha ao remover.'), 'err');
    }
  }

  function toggleSelect(id: string) {
    selectedIds = { ...selectedIds, [id]: !selectedIds[id] };
  }

  async function runBatchUninstallStreaming(targetPluginIds: string[] | null, targetStremioIds: string[] | null) {
    if (batchRunning) return;
    const plugQueue = installedPlugins.filter((p) => targetPluginIds === null || targetPluginIds.includes(p.id));
    const stremioQueue = stremioAllRepos.filter((r) => targetStremioIds === null || targetStremioIds.includes(r.id));
    const total = plugQueue.length + stremioQueue.length;
    if (total === 0) return;
    batchRunning = true;
    cancelBatch = false;
    uninstallSummary = null;
    let ok = 0;
    const failed: Array<{ name: string; error: string }> = [];
    try {
      let idx = 0;
      for (const p of plugQueue) {
        if (cancelBatch) break;
        batchProgress = { phase: `Desinstalando: ${p.name}`, done: idx, total, ok, failed: failed.length };
        try {
          await invoke('uninstall_external_plugin', { id: p.id });
          ok++;
        } catch (e) {
          failed.push({ name: p.name, error: friendlyErr(e) });
        }
        idx++;
      }
      for (const r of stremioQueue) {
        if (cancelBatch) break;
        batchProgress = { phase: `Desinstalando: ${r.name}`, done: idx, total, ok, failed: failed.length };
        try {
          await invoke('remove_external_repo', { id: r.id });
          if (openRepo?.id === r.id) { openRepo = null; repoPlugins = []; }
          ok++;
        } catch (e) {
          failed.push({ name: r.name, error: friendlyErr(e) });
        }
        idx++;
      }
      await refreshAll();
      selectedIds = {};
      selectMode = false;
      if (cancelBatch) {
        onNotify(`Desinstalação cancelada (${ok}/${total} removidas).`);
      } else if (failed.length > 0) {
        uninstallSummary = { ok, failed };
        onNotify(`Desinstalação concluída: ${ok}/${total} removidas, ${failed.length} falha(s).`, 'err');
      } else {
        onNotify(`Desinstalação concluída (${ok}/${total}).`);
      }
    } finally {
      batchRunning = false;
      batchProgress = null;
      cancelBatch = false;
    }
  }

  function selectAllFiltered() {
    const next: Record<string, boolean> = {};
    for (const p of filteredAvailablePlugins) next[p.id] = true;
    for (const r of stremioInstalled) next[r.id] = true;
    for (const p of filteredInstalledPlugins) next[p.id] = true;
    for (const u of filteredUpdates) next[u.id] = true;
    selectedIds = next;
  }
</script>

<div class="addons-store" data-testid="addons-plugins-store">
  <!-- AD04-03 + AD04-04: Standardized centered search bar + unified continuous list (NO Disponíveis/Instaladas/Atualizações tabs!) -->
  <div class="nox-browse-search-wrap">
    <div class="search-box nox-browse-search-box">
      <Icon name="search" size={18} />
      <input type="text" placeholder="Pesquisar extensões..." bind:value={searchQuery} />
      {#if searchQuery}
        <button type="button" class="icon-btn" style="width:28px;height:28px" onclick={() => (searchQuery = '')}>
          <Icon name="close" size={14} />
        </button>
      {/if}
    </div>
  </div>

  <!-- Controles padronizados centralizados (paridade Mangá/Anime/Light Novel) -->
  <div style="display:flex;justify-content:center;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:6px" data-testid="streaming-ext-centered-filters">
    <button
      type="button"
      class="btn btn-tonal btn-sm"
      data-testid="streaming-ext-lang-btn"
      onclick={() => (showFilterModal = true)}
      aria-label="Idiomas"
    >
      <Icon name="globe" size={14} />
      <span>{filterLang === 'all' ? 'Todos os idiomas' : langLabel(filterLang)}</span>
    </button>
    <button
      type="button"
      class="btn btn-sm {groupByRepo ? 'btn-primary' : 'btn-tonal'}"
      data-testid="streaming-ext-group-repo-toggle"
      aria-pressed={groupByRepo}
      onclick={toggleGroupByRepo}
    >
      <Icon name="layers" size={14} /> <span>Agrupar por repositório</span>
    </button>
    <div data-testid="streaming-ext-sort-select">
      <NoxSelect
        value={sortMode}
        ariaLabel="Ordenar extensões"
        minWidth="148px"
        options={[
          { value: 'name_asc', label: 'Nome (A → Z)' },
          { value: 'name_desc', label: 'Nome (Z → A)' },
          { value: 'lang', label: 'Idioma' },
          { value: 'format', label: 'Formato' },
        ]}
        onchange={(v) => setSortMode(String(v) as any)}
      />
    </div>
    <button
      type="button"
      class="btn btn-tonal btn-sm"
      data-testid="streaming-ext-filter-btn"
      onclick={() => (showFilterModal = true)}
    >
      <Icon name="filter" size={14} /> <span>Filtros</span>
    </button>
    <button
      type="button"
      class="btn btn-tonal btn-sm"
      data-testid="streaming-ext-manage-repos-btn"
      onclick={() => (showReposModal = true)}
    >
      <Icon name="folder" size={14} /> <span>Repositórios</span>
    </button>
    {#if filterFormat !== 'all'}
      <button type="button" class="chip active" onclick={() => setFilterFormat('all')}>{filterFormat} ×</button>
    {/if}
    {#if filterLang !== 'all'}
      <button type="button" class="chip active" onclick={() => setFilterLang('all')}>{langLabel(filterLang)} ×</button>
    {/if}
  </div>
  {#if repoFilterOptions.length > 1}
    <div style="display:flex;justify-content:center;gap:6px;flex-wrap:wrap;margin-bottom:8px" data-testid="streaming-ext-repo-filter-bar">
      <button
        type="button"
        class="chip"
        class:active={!openRepo}
        onclick={() => { openRepo = null; repoPlugins = []; }}
      >
        Todos ({allCachedPlugins.length})
      </button>
      {#each repoFilterOptions as r (r.id)}
        <button
          type="button"
          class="chip"
          class:active={openRepo?.id === r.id}
          onclick={() => {
            const targetRepo = repoMap.get(r.id);
            if (!targetRepo) return;
            if (openRepo?.id === r.id) {
              openRepo = null;
              repoPlugins = [];
            } else {
              void loadRepoDrilldown(targetRepo, false);
            }
          }}
        >
          {r.name} ({r.count})
        </button>
      {/each}
    </div>
  {:else if openRepo}
    <div style="display:flex;justify-content:center;gap:6px;flex-wrap:wrap;margin-bottom:8px">
      <button type="button" class="chip active" onclick={() => { openRepo = null; repoPlugins = []; }}>
        {openRepo.name} ×
      </button>
    </div>
  {/if}

  <!-- Barra contextual de lote / progresso -->
  {#if batchProgress}
    <div class="surface-card" data-testid="streaming-batch-progress" style="padding:10px 14px;display:flex;align-items:center;gap:12px">
      <div style="flex:1;min-width:0">
        <div style="font-size:0.84rem;font-weight:600">{batchProgress.phase}</div>
        <progress value={batchProgress.done} max={Math.max(1, batchProgress.total)} style="width:100%;height:4px;accent-color:var(--accent)"></progress>
      </div>
      <span style="font-size:0.78rem;color:var(--text-dim)">{batchProgress.done}/{batchProgress.total}</span>
      <button type="button" class="btn btn-ghost btn-sm" onclick={() => (cancelBatch = true)} data-testid="streaming-cancel-update-all-btn">Cancelar</button>
    </div>
  {:else if selectMode}
      <div class="surface-card" data-testid="streaming-multiselect-bar" style="padding:10px 14px;display:flex;align-items:center;gap:8px;flex-wrap:wrap">
        <strong style="font-size:0.86rem;flex:1">{pluralize(selectedCount, 'selecionada', 'selecionadas')}</strong>
        <button type="button" class="btn btn-ghost btn-sm" onclick={selectAllFiltered}>Selecionar todas as filtradas</button>
        {#if true}
          {@const selInstall = filteredAvailablePlugins.filter((p) => selectedIds[p.id] && !isPluginInstalled(p.id))}
          {@const selRem = filteredInstalledPlugins.filter((p) => selectedIds[p.id]).length + stremioInstalled.filter((r) => selectedIds[r.id]).length}
          {@const selUpd = filteredUpdates.filter((u) => selectedIds[u.id]).map((u) => allCachedPlugins.find((x) => x.id === u.id)).filter((x): x is RepoPluginItem => Boolean(x))}
          {#if selInstall.length > 0}
            <button type="button" class="btn btn-primary btn-sm" onclick={() => void runBatchPlugins(selInstall, 'Instalando')}>
              Instalar selecionadas ({selInstall.length})
            </button>
          {/if}
          {#if selUpd.length > 0}
            <button type="button" class="btn btn-accent btn-sm" onclick={() => void runBatchPlugins(selUpd, 'Atualizando')}>
              Atualizar selecionadas ({selUpd.length})
            </button>
          {/if}
          {#if selRem > 0}
            <button type="button" class="btn btn-danger btn-sm" onclick={() => { uninstallConfirmMode = 'selected'; showUninstallConfirm = true; }}>
              Desinstalar selecionadas ({selRem})
            </button>
          {/if}
        {/if}
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => { selectedIds = {}; selectMode = false; }}>Limpar</button>
      </div>
  {/if}

  {#if lastFailedPlugins.length > 0 && !batchRunning}
    <div class="surface-card" style="padding:10px 14px;border-color:rgba(239,68,68,0.45);display:flex;justify-content:space-between;align-items:center;gap:10px;flex-wrap:wrap">
      <span style="font-size:0.84rem;color:#fca5a5">{pluralize(lastFailedPlugins.length, 'extensão falhou', 'extensões falharam')}.</span>
      <div style="display:flex;gap:6px">
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => void runBatchPlugins([...lastFailedPlugins], 'Repetindo')}>Repetir com falha</button>
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => (lastFailedPlugins = [])}>Fechar</button>
      </div>
    </div>
  {/if}

  <!-- AD04-03 LISTAGEM CONTÍNUA UNIFICADA: 1) Atualizações (se >0) 2) Instaladas 3) Disponíveis -->
  {#if true}
  {@const updateIdsSet = new Set(filteredUpdates.map((u) => u.id))}
  {@const installedUpToDatePlugins = filteredInstalledPlugins.filter((p) => !updateIdsSet.has(p.id))}
  {@const availableNotInstalled = filteredAvailablePlugins.filter((p) => !isPluginInstalled(p.id) && !updateIdsSet.has(p.id))}

  {#if filteredUpdates.length > 0}
    <div class="section-heading" style="display:flex;justify-content:space-between;align-items:center;gap:10px;margin-top:6px" data-testid="streaming-ext-section-updates">
      <span>Atualizações disponíveis ({filteredUpdates.length})</span>
      <button type="button" class="btn btn-primary btn-sm" disabled={batchRunning || checkingUpdates} onclick={updateAllStreaming} data-testid="streaming-update-all-btn">
        <Icon name="refresh" size={14} />
        <span>Atualizar todas ({filteredUpdates.length})</span>
      </button>
    </div>
    <div class="ext-grid" style="grid-template-columns:repeat(auto-fill,minmax(440px,1fr))">
      {#each filteredUpdates as u (u.id)}
        <div class="surface-card ext-compact-card">
          {#if selectMode}
            <input type="checkbox" aria-label={`Selecionar ${u.name}`} checked={!!selectedIds[u.id]} onchange={() => toggleSelect(u.id)} />
          {/if}
          <div class="ext-card-text">
            <div class="ext-card-title">{u.name}</div>
            <div class="ext-card-sub">{u.format} · v{u.installedVersion} → v{u.availableVersion}</div>
          </div>
          <button type="button" class="btn btn-accent btn-sm" disabled={batchRunning || installingId === u.id} onclick={() => {
            const found = allCachedPlugins.find((x) => x.id === u.id);
            if (found) void installPlugin(found);
          }}>Atualizar</button>
        </div>
      {/each}
    </div>
  {/if}

  {#if stremioInstalled.length > 0 || installedUpToDatePlugins.length > 0}
    <div class="section-heading" style="margin-top:10px" data-testid="streaming-ext-section-installed">
      <span>Instaladas ({stremioInstalled.length + installedUpToDatePlugins.length})</span>
    </div>
    {#if stremioInstalled.length > 0 || !groupByRepo}
    <div class="ext-grid" style="grid-template-columns:repeat(auto-fill,minmax(440px,1fr))">
      {#each stremioInstalled as repo (repo.id)}
        <div class="surface-card ext-compact-card">
          {#if selectMode}
            <input type="checkbox" aria-label={`Selecionar ${repo.name}`} checked={!!selectedIds[repo.id]} onchange={() => toggleSelect(repo.id)} />
          {/if}
          <div class="ext-icon-box"><Icon name="streaming" size={22} /></div>
          <div class="ext-card-text">
            <div class="ext-card-title">{repo.name}</div>
            <div class="ext-card-sub">Multilíngue · {repo.format}</div>
          </div>
          <div style="display:flex;align-items:center;gap:6px">
            <button role="switch" aria-checked={repo.enabled} type="button" class="nox-switch" class:on={repo.enabled} aria-label={`Ativar ou desativar ${repo.name}`} onclick={() => toggleAddon(repo)}></button>
            {#if repo.enabled}
              <button type="button" class="btn btn-tonal btn-sm" onclick={() => onExploreAddon(repo)}>Abrir</button>
            {/if}
            <button type="button" class="icon-btn" title="Remover" aria-label={`Remover ${repo.name}`} onclick={() => removeAddon(repo)}>
              <Icon name="trash" size={16} />
            </button>
          </div>
        </div>
      {/each}
      {#if !groupByRepo}
      {#each installedUpToDatePlugins as p (p.id)}
        <div class="surface-card ext-compact-card">
          {#if selectMode}
            <input type="checkbox" aria-label={`Selecionar ${p.name}`} checked={!!selectedIds[p.id]} onchange={() => toggleSelect(p.id)} />
          {/if}
          <button type="button" class="ext-card-main" onclick={() => (detailPlugin = p)}>
            <div class="ext-icon-box">
              {#if getStreamingImg(p.iconUrl, '', true)}
                <img src={getStreamingImg(p.iconUrl, '', true)} alt="" loading="lazy" onerror={() => markStreamingImgFailed(p.iconUrl, '', true)} />
              {:else}
                <span>{(p.name || '?').slice(0, 1).toUpperCase()}</span>
              {/if}
            </div>
            <div class="ext-card-text">
              <div class="ext-card-title">{p.name}</div>
              <div class="ext-card-sub">{langLabel(p.language)} · {p.format} · v{p.version}{repoMap.get(p.repoId)?.name ? ` · ${repoMap.get(p.repoId)!.name}` : ''}</div>
            </div>
          </button>
          <div style="display:flex;align-items:center;gap:6px">
            <button role="switch" aria-checked={p.enabled} type="button" class="nox-switch" class:on={p.enabled} aria-label={`Ativar ou desativar ${p.name}`} onclick={() => togglePlugin(p)}></button>
            <button type="button" class="icon-btn" title="Desinstalar" aria-label={`Desinstalar ${p.name}`} onclick={() => uninstallPlugin(p.id, p.name)}>
              <Icon name="trash" size={16} />
            </button>
          </div>
        </div>
      {/each}
      {/if}
    </div>
    {/if}
    {#if groupByRepo && installedUpToDatePlugins.length > 0}
      {@const installedGroups = buildInstalledGroups(installedUpToDatePlugins)}
      {#each installedGroups as group (group.key)}
        <button
          type="button"
          class="section-heading"
          data-testid="streaming-ext-installed-group-toggle"
          aria-expanded={!group.collapsed}
          style="width:100%;display:flex;align-items:center;justify-content:space-between;background:transparent;border:none;cursor:pointer;text-align:start;padding:6px 4px;color:inherit"
          onclick={() => toggleRepoGroupCollapsed(group.key)}
        >
          <span style="display:inline-flex;align-items:center;gap:6px">
            <Icon name={group.collapsed ? 'forward' : 'arrowDown'} size={15} />
            <span>{group.label} ({group.items.length})</span>
          </span>
        </button>
        {#if !group.collapsed}
          <div class="ext-grid" style="grid-template-columns:repeat(auto-fill,minmax(440px,1fr))">
            {#each group.items as p (p.id)}
              <div class="surface-card ext-compact-card">
                {#if selectMode}
                  <input type="checkbox" aria-label={`Selecionar ${p.name}`} checked={!!selectedIds[p.id]} onchange={() => toggleSelect(p.id)} />
                {/if}
                <button type="button" class="ext-card-main" onclick={() => (detailPlugin = p)}>
                  <div class="ext-icon-box">
                    {#if getStreamingImg(p.iconUrl, '', true)}
                      <img src={getStreamingImg(p.iconUrl, '', true)} alt="" loading="lazy" onerror={() => markStreamingImgFailed(p.iconUrl, '', true)} />
                    {:else}
                      <span>{(p.name || '?').slice(0, 1).toUpperCase()}</span>
                    {/if}
                  </div>
                  <div class="ext-card-text">
                    <div class="ext-card-title">{p.name}</div>
                    <div class="ext-card-sub">{langLabel(p.language)} · {p.format} · v{p.version}{repoMap.get(p.repoId)?.name ? ` · ${repoMap.get(p.repoId)!.name}` : ''}</div>
                  </div>
                </button>
                <div style="display:flex;align-items:center;gap:6px">
                  <button role="switch" aria-checked={p.enabled} type="button" class="nox-switch" class:on={p.enabled} aria-label={`Ativar ou desativar ${p.name}`} onclick={() => togglePlugin(p)}></button>
                  <button type="button" class="icon-btn" title="Desinstalar" aria-label={`Desinstalar ${p.name}`} onclick={() => uninstallPlugin(p.id, p.name)}>
                    <Icon name="trash" size={16} />
                  </button>
                </div>
              </div>
            {/each}
          </div>
        {/if}
      {/each}
    {/if}
  {/if}

  {#if loadingPlugins}
    <div style="padding:24px;text-align:center;color:var(--text-dim);font-size:0.9rem">Carregando extensões disponíveis...</div>
  {:else if availableNotInstalled.length > 0}
    {@const availableGroups = buildAvailableGroups(availableNotInstalled)}
    <div class="section-heading" style="margin-top:10px;display:flex;justify-content:space-between;align-items:center;gap:10px;flex-wrap:wrap" data-testid="streaming-ext-section-available">
      <span>Disponíveis para instalação ({availableNotInstalled.length})</span>
      {#if groupByRepo && availableGroups.length > 1}
        {@const allCollapsed = availableGroups.every((g) => g.collapsed)}
        <button
          type="button"
          class="btn btn-ghost btn-sm"
          data-testid="streaming-ext-expand-collapse-all"
          onclick={() => setAllRepoGroupsCollapsed(availableGroups.map((g) => g.key), !allCollapsed)}
        >
          <Icon name={allCollapsed ? 'arrowDown' : 'arrowUp'} size={14} />
          <span>{allCollapsed ? 'Expandir todos' : 'Recolher todos'}</span>
        </button>
      {/if}
    </div>
    {#if groupByRepo}
      {#each availableGroups as group (group.key)}
        <button
          type="button"
          class="section-heading"
          data-testid="streaming-ext-group-toggle"
          aria-expanded={!group.collapsed}
          style="width:100%;display:flex;align-items:center;justify-content:space-between;background:transparent;border:none;cursor:pointer;text-align:start;padding:6px 4px;color:inherit"
          onclick={() => toggleRepoGroupCollapsed(group.key)}
        >
          <span style="display:inline-flex;align-items:center;gap:6px">
            <Icon name={group.collapsed ? 'forward' : 'arrowDown'} size={15} />
            <span>{group.label} ({group.items.length})</span>
          </span>
        </button>
        {#if !group.collapsed}
          <div class="ext-grid" data-testid="streaming-extensions-available-grid" style="grid-template-columns:repeat(auto-fill,minmax(440px,1fr))">
            {#each group.items as p (p.id)}
              <div class="surface-card ext-compact-card">
                {#if selectMode}
                  <input type="checkbox" aria-label={`Selecionar ${p.name}`} checked={!!selectedIds[p.id]} onchange={() => toggleSelect(p.id)} />
                {/if}
                <button type="button" class="ext-card-main" onclick={() => (detailPlugin = p)}>
                  <div class="ext-icon-box">
                    {#if getStreamingImg(p.iconUrl, '', true)}
                      <img src={getStreamingImg(p.iconUrl, '', true)} alt="" loading="lazy" onerror={() => markStreamingImgFailed(p.iconUrl, '', true)} />
                    {:else}
                      <span>{(p.name || '?').slice(0, 1).toUpperCase()}</span>
                    {/if}
                  </div>
                  <div class="ext-card-text">
                    <div class="ext-card-title">{p.name}</div>
                    <div class="ext-card-sub">{langLabel(p.language)} · {p.format} · v{p.version}{repoMap.get(p.repoId)?.name ? ` · ${repoMap.get(p.repoId)!.name}` : ''}</div>
                  </div>
                </button>
                <div class="ext-card-action">
                  <button type="button" class="btn btn-primary btn-sm" disabled={installingId === p.id || batchRunning} onclick={() => installPlugin(p)}>
                    {installingId === p.id ? 'Instalando...' : 'Instalar'}
                  </button>
                </div>
              </div>
            {/each}
          </div>
        {/if}
      {/each}
    {:else}
      <div class="ext-grid" data-testid="streaming-extensions-available-grid" style="grid-template-columns:repeat(auto-fill,minmax(440px,1fr))">
        {#each availableNotInstalled as p (p.id)}
          <div class="surface-card ext-compact-card">
            {#if selectMode}
              <input type="checkbox" aria-label={`Selecionar ${p.name}`} checked={!!selectedIds[p.id]} onchange={() => toggleSelect(p.id)} />
            {/if}
            <button type="button" class="ext-card-main" onclick={() => (detailPlugin = p)}>
              <div class="ext-icon-box">
                {#if getStreamingImg(p.iconUrl, '', true)}
                  <img src={getStreamingImg(p.iconUrl, '', true)} alt="" loading="lazy" onerror={() => markStreamingImgFailed(p.iconUrl, '', true)} />
                {:else}
                  <span>{(p.name || '?').slice(0, 1).toUpperCase()}</span>
                {/if}
              </div>
              <div class="ext-card-text">
                <div class="ext-card-title">{p.name}</div>
                <div class="ext-card-sub">{langLabel(p.language)} · {p.format} · v{p.version}{repoMap.get(p.repoId)?.name ? ` · ${repoMap.get(p.repoId)!.name}` : ''}</div>
              </div>
            </button>
            <div class="ext-card-action">
              <button type="button" class="btn btn-primary btn-sm" disabled={installingId === p.id || batchRunning} onclick={() => installPlugin(p)}>
                {installingId === p.id ? 'Instalando...' : 'Instalar'}
              </button>
            </div>
          </div>
        {/each}
      </div>
    {/if}
  {:else if filteredUpdates.length === 0 && stremioInstalled.length === 0 && installedUpToDatePlugins.length === 0}
    <div class="empty-state" style="min-height:175px;padding:18px 20px">
      <div class="empty-icon-ring"><Icon name="ext" size={32} /></div>
      <h3>Nenhuma extensão disponível</h3>
      <p style="max-width:460px">Abra o menu <strong>⋮</strong> no canto superior direito e selecione <strong>Loja de extensões</strong> para adicionar repositórios e instalar extensões de Streaming.</p>
    </div>
  {/if}
  {/if}

  <!-- Modal: + Adicionar repositório -->
  {#if showAddRepoModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showAddRepoModal = false; }}>
      <div class="modal-card" style="max-width:480px;gap:12px">
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.08rem">Adicionar repositório</h2>
          <button type="button" class="icon-btn" onclick={() => (showAddRepoModal = false)}><Icon name="close" size={18} /></button>
        </div>
        <p style="margin:0;font-size:0.84rem;color:var(--text-dim);line-height:1.45">
          Cole o endereço do repositório ou extensão. O formato é detectado automaticamente.
        </p>
        <input
          type="text"
          class="nox-input"
          placeholder="https://... ou stremio://..."
          bind:value={urlInput}
          onkeydown={(e) => e.key === 'Enter' && addRepository()}
        />
        <div style="display:flex;justify-content:flex-end;gap:8px">
          <button type="button" class="btn btn-ghost" onclick={() => (showAddRepoModal = false)}>Cancelar</button>
          <button type="button" class="btn btn-primary" disabled={busy || !urlInput.trim()} onclick={addRepository}>
            {busy ? 'Adicionando...' : 'Adicionar'}
          </button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Gerenciar repositórios -->
  {#if showReposModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showReposModal = false; }}>
      <div class="modal-card" style="max-width:540px;max-height:80vh;overflow-y:auto;gap:10px">
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.08rem">Repositórios de Streaming ({externalRepos.length})</h2>
          <button type="button" class="icon-btn" onclick={() => (showReposModal = false)}><Icon name="close" size={18} /></button>
        </div>
        {#if externalRepos.length === 0}
          <p style="font-size:0.86rem;color:var(--text-dim)">Nenhum repositório adicionado.</p>
        {:else}
          {#each externalRepos as repo (repo.id)}
            <div class="surface-card" style="padding:12px 14px;display:flex;justify-content:space-between;align-items:center;gap:10px">
              <div style="min-width:0;flex:1">
                <div style="font-weight:650;font-size:0.94rem">{repo.name}</div>
                <div style="font-size:0.78rem;color:var(--text-dim)">{repo.format} · {pluralize(repo.itemCount, 'item', 'itens')}</div>
              </div>
              <div style="display:flex;gap:6px;align-items:center">
                {#if repo.format !== 'Stremio'}
                  <button type="button" class="btn btn-tonal btn-sm" onclick={() => { showReposModal = false; void loadRepoDrilldown(repo, false); }}>Ver extensões</button>
                {/if}
                <button type="button" class="icon-btn" title="Remover repositório" onclick={() => removeAddon(repo)}>
                  <Icon name="trash" size={16} />
                </button>
              </div>
            </div>
          {/each}
        {/if}
        <div style="display:flex;justify-content:flex-end;gap:8px;margin-top:4px">
          <button type="button" class="btn btn-primary btn-sm" onclick={() => { showReposModal = false; showAddRepoModal = true; }}>
            <Icon name="plus" size={14} /> <span>Adicionar repositório</span>
          </button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Filtrar Streaming -->
  {#if showFilterModal}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showFilterModal = false; }}>
      <div class="modal-card" style="max-width:440px;gap:14px">
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.08rem">Filtrar extensões</h2>
          <button type="button" class="icon-btn" onclick={() => (showFilterModal = false)}><Icon name="close" size={18} /></button>
        </div>
        <div style="display:flex;flex-direction:column;gap:8px">
          <span style="font-size:0.84rem;color:var(--text-dim)">Formato</span>
          <div style="display:flex;gap:6px;flex-wrap:wrap">
            {#each [['all', 'Todos'], ['CloudStream', 'CloudStream'], ['Nuvio JS', 'Nuvio JS'], ['Stremio', 'Stremio']] as [val, label]}
              <button type="button" class="chip" class:active={filterFormat === val} onclick={() => setFilterFormat(val as any)}>{label}</button>
            {/each}
          </div>
        </div>
        {#if availableLangs.length > 0}
          <div style="display:flex;flex-direction:column;gap:8px">
            <span style="font-size:0.84rem;color:var(--text-dim)">Idioma</span>
            <NoxSelect
              value={filterLang}
              ariaLabel="Filtrar idioma"
              minWidth="100%"
              options={[
                { value: 'all', label: 'Todos os idiomas' },
                ...availableLangs.map((lc) => ({ value: lc, label: langLabel(lc) })),
              ]}
              onchange={(v) => setFilterLang(String(v))}
            />
          </div>
        {/if}
        <div style="display:flex;justify-content:flex-end">
          <button type="button" class="btn btn-primary btn-sm" onclick={() => (showFilterModal = false)}>Concluir</button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Confirmação Desinstalar todas / selecionadas (Adendo 02) -->
  {#if showUninstallConfirm}
    {@const selPIds = installedPlugins.filter((p) => selectedIds[p.id]).map((p) => p.id)}
    {@const selSIds = stremioAllRepos.filter((r) => selectedIds[r.id]).map((r) => r.id)}
    {@const count = uninstallConfirmMode === 'all' ? totalRemovableStreaming : selPIds.length + selSIds.length}
    <div class="modal-backdrop" role="dialog" aria-modal="true" data-testid="batch-uninstall-modal">
      <div class="modal-card" style="max-width:580px;gap:14px">
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.08rem">
            {uninstallConfirmMode === 'all' ? 'Desinstalar todas as extensões de Streaming?' : 'Desinstalar extensões selecionadas?'}
          </h2>
          <button type="button" class="icon-btn" onclick={() => (showUninstallConfirm = false)}><Icon name="close" size={18} /></button>
        </div>
        <p style="margin:0;font-size:0.9rem;color:var(--text-muted);line-height:1.5">
          Você está prestes a desinstalar {count} {count === 1 ? 'extensão' : 'extensões'}. Sua biblioteca, histórico, downloads e repositórios serão preservados.
        </p>
        <div style="display:flex;justify-content:flex-end;gap:8px">
          <button type="button" class="btn btn-ghost" data-testid="batch-uninstall-cancel" onclick={() => (showUninstallConfirm = false)}>Cancelar</button>
          <button
            type="button"
            class="btn btn-danger"
            data-testid="batch-uninstall-confirm"
            disabled={count === 0}
            onclick={() => {
              const pCopy = selPIds.slice();
              const sCopy = selSIds.slice();
              showUninstallConfirm = false;
              if (uninstallConfirmMode === 'all') {
                void runBatchUninstallStreaming(null, null);
              } else {
                void runBatchUninstallStreaming(pCopy, sCopy);
              }
            }}
          >
            {uninstallConfirmMode === 'all' ? 'Desinstalar todas' : 'Desinstalar selecionadas'}
          </button>
        </div>
      </div>
    </div>
  {/if}

  {#if uninstallSummary}
    <div class="modal-backdrop" role="dialog" aria-modal="true">
      <div class="modal-card" style="max-width:460px;gap:12px">
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.05rem">Desinstalação em lote concluída</h2>
          <button type="button" class="icon-btn" onclick={() => (uninstallSummary = null)}><Icon name="close" size={18} /></button>
        </div>
        <p style="margin:0;font-size:0.88rem">{uninstallSummary.ok} removida(s), {uninstallSummary.failed.length} falha(s).</p>
        {#if uninstallSummary.failed.length > 0}
          <div style="max-height:180px;overflow-y:auto;font-size:0.82rem;color:var(--danger,#f87171)">
            {#each uninstallSummary.failed as f}
              <div>• {f.name}: {f.error}</div>
            {/each}
          </div>
        {/if}
        <div style="display:flex;justify-content:flex-end">
          <button type="button" class="btn btn-primary btn-sm" onclick={() => (uninstallSummary = null)}>OK</button>
        </div>
      </div>
    </div>
  {/if}

  <!-- Modal: Detalhes da extensão -->
  {#if detailPlugin}
    <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) detailPlugin = null; }}>
      <div class="modal-card" style="max-width:480px;gap:12px">
        <div class="modal-head">
          <h2 style="margin:0;font-size:1.08rem">{detailPlugin.name}</h2>
          <button type="button" class="icon-btn" onclick={() => (detailPlugin = null)}><Icon name="close" size={18} /></button>
        </div>
        <div style="font-size:0.84rem;color:var(--text-dim)">
          {langLabel(detailPlugin.language)} · {detailPlugin.format} · v{detailPlugin.version}
        </div>
        {#if detailPlugin.description}
          <p style="margin:0;font-size:0.88rem;color:var(--text-muted);line-height:1.5">{detailPlugin.description}</p>
        {:else}
          <p style="margin:0;font-size:0.84rem;color:var(--text-dim)">Sem descrição adicional.</p>
        {/if}
        <div style="display:flex;justify-content:flex-end;gap:8px">
          {#if isPluginInstalled(detailPlugin.id)}
            <button type="button" class="btn btn-danger btn-sm" onclick={() => { const d = detailPlugin!; detailPlugin = null; void uninstallPlugin(d.id, d.name); }}>Desinstalar</button>
          {:else if 'repoId' in detailPlugin && 'fileHash' in detailPlugin}
            <button type="button" class="btn btn-primary btn-sm" onclick={() => { const d = detailPlugin as RepoPluginItem; detailPlugin = null; void installPlugin(d); }}>Instalar</button>
          {/if}
          <button type="button" class="btn btn-ghost btn-sm" onclick={() => (detailPlugin = null)}>Fechar</button>
        </div>
      </div>
    </div>
  {/if}
</div>

<style>
  .addons-store {
    display: flex;
    flex-direction: column;
    gap: 12px;
    max-width: 1120px;
    margin: 0 auto;
    width: 100%;
    padding-bottom: 120px;
  }
  .addons-store :global(.ext-grid) {
    grid-template-columns: repeat(auto-fill, minmax(440px, 1fr));
  }
  .ext-compact-card {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 14px;
    min-height: 68px;
  }
  .ext-card-main {
    display: flex;
    align-items: center;
    gap: 12px;
    flex: 1;
    min-width: 0;
    border: none;
    background: transparent;
    padding: 0;
    text-align: start;
    color: inherit;
    cursor: pointer;
  }
  .ext-icon-box {
    width: 44px;
    height: 44px;
    border-radius: 11px;
    overflow: hidden;
    flex-shrink: 0;
    background: linear-gradient(145deg, rgba(var(--primary-rgb, 147, 51, 234), 0.35), rgba(46, 16, 101, 0.7));
    display: flex;
    align-items: center;
    justify-content: center;
    font-weight: 700;
  }
  .ext-icon-box img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .ext-card-text {
    flex: 1;
    min-width: 0;
  }
  .ext-card-title {
    font-weight: 650;
    font-size: 0.96rem;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .ext-card-sub {
    font-size: 0.78rem;
    color: var(--text-dim);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    margin-top: 1px;
  }
  .ext-card-action {
    flex-shrink: 0;
  }
</style>
