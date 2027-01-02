<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { onMount } from 'svelte';
  import NoxSelect from './ui/NoxSelect.svelte';
  import { enqueuePendingTrackerPush } from '../lib/trackerQueue';
  import type { MediaTab, TrackerAccountDto, WorkTrackerDto } from '../lib/types';
  import Icon from './Icon.svelte';

  function portalToApp(node: HTMLElement) {
    const target = document.querySelector('.app') || document.body;
    target.appendChild(node);
    return {
      destroy() {
        node.remove();
      },
    };
  }

  interface CatalogItem {
    id: string;
    name: string;
    desc: string;
    mediaTypes: string[];
    authKind: string;
    oauthHint: string;
  }

  interface SearchResultItem {
    id: string;
    title: string;
    cover: string;
    author: string;
    mediaType: string;
    startDate: string;
    publishingStatus: string;
    score: number | null;
    synopsis: string;
    totalUnits: number;
    trackingUrl: string;
  }

  interface Props {
    workKey: string;
    workTitle: string;
    mediaTab: MediaTab;
    totalUnits: number;
    intervalLabel: string;
    onClose: () => void;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
    onCountChange?: (count: number) => void;
  }

  let { workKey, workTitle, mediaTab, totalUnits, intervalLabel, onClose, onNotify, onCountChange }: Props = $props();

  const FALLBACK_CATALOG: CatalogItem[] = [
    { id: 'mal', name: 'MyAnimeList', desc: '', mediaTypes: ['manga', 'anime', 'novel'], authKind: 'oauth_pkce', oauthHint: '' },
    { id: 'anilist', name: 'AniList', desc: '', mediaTypes: ['manga', 'anime', 'novel'], authKind: 'oauth_implicit', oauthHint: '' },
    { id: 'kitsu', name: 'Kitsu', desc: '', mediaTypes: ['manga', 'anime', 'novel'], authKind: 'credentials', oauthHint: '' },
    { id: 'mangaupdates', name: 'MangaUpdates', desc: '', mediaTypes: ['manga'], authKind: 'credentials', oauthHint: '' },
    { id: 'shikimori', name: 'Shikimori', desc: '', mediaTypes: ['manga', 'anime', 'novel'], authKind: 'oauth_pkce', oauthHint: '' },
    { id: 'bangumi', name: 'Bangumi', desc: '', mediaTypes: ['manga', 'anime', 'novel'], authKind: 'oauth_pkce', oauthHint: '' },
    { id: 'comick', name: 'ComicK', desc: '', mediaTypes: ['manga'], authKind: 'oauth_pkce', oauthHint: '' },
    { id: 'mangabaka', name: 'MangaBaka', desc: '', mediaTypes: ['manga'], authKind: 'oauth_pkce', oauthHint: '' },
    { id: 'hikka', name: 'Hikka', desc: '', mediaTypes: ['manga', 'anime'], authKind: 'oauth_pkce', oauthHint: '' },
    { id: 'ranobedb', name: 'RanobeDB', desc: '', mediaTypes: ['novel'], authKind: 'webview', oauthHint: '' },
    { id: 'novellist', name: 'NovelList', desc: '', mediaTypes: ['novel'], authKind: 'webview', oauthHint: '' },
    { id: 'novelupdates', name: 'NovelUpdates', desc: '', mediaTypes: ['novel'], authKind: 'webview', oauthHint: '' },
    { id: 'komga', name: 'Komga', desc: '', mediaTypes: ['manga'], authKind: 'enhanced', oauthHint: '' },
    { id: 'kavita', name: 'Kavita', desc: '', mediaTypes: ['manga', 'novel'], authKind: 'enhanced', oauthHint: '' },
    { id: 'suwayomi', name: 'Suwayomi', desc: '', mediaTypes: ['manga'], authKind: 'enhanced', oauthHint: '' },
    { id: 'trakt', name: 'Trakt', desc: 'Filmes, Séries e Desenhos', mediaTypes: ['anime', 'streaming'], authKind: 'oauth_device', oauthHint: '' },
    { id: 'simkl', name: 'Simkl', desc: 'Filmes, Séries, Desenhos e Animes', mediaTypes: ['anime', 'streaming'], authKind: 'oauth_device', oauthHint: '' },
  ];

  const STATUS_OPTIONS = [
    { value: 'reading', label: 'Lendo / Assistindo' },
    { value: 'plan_to_read', label: 'Planejado' },
    { value: 'completed', label: 'Concluído' },
    { value: 'on_hold', label: 'Em espera' },
    { value: 'dropped', label: 'Abandonado' },
    { value: 'repeating', label: 'Relendo / Reassistindo' },
  ];

  let catalog = $state<CatalogItem[]>(FALLBACK_CATALOG);
  let accounts = $state<TrackerAccountDto[]>([]);
  let items = $state<WorkTrackerDto[]>([]);
  let selectedService = $state('anilist');
  let searchQuery = $state('');
  let searchResults = $state<SearchResultItem[]>([]);
  let selectedResultId = $state<string | null>(null);
  let searching = $state(false);
  let searchError = $state('');
  let linking = $state(false);
  let brokenCovers = $state<Record<string, boolean>>({});

  // Expandable per-entry editor state (hidden by default for clean Android 1:1 UX).
  let expandedEntryId = $state<string | null>(null);
  let editDraft = $state<{
    status: string;
    progress: number;
    score: number;
    startedAt: string;
    finishedAt: string;
    remoteId: string;
    remoteTitle: string;
    totalUnits: number;
  } | null>(null);

  const services = $derived(
    catalog.filter((svc) => svc.mediaTypes.length === 0 || svc.mediaTypes.includes(mediaTab))
  );

  const mediaLabel = $derived(
    mediaTab === 'anime' ? 'Anime' : mediaTab === 'streaming' ? 'Streaming' : mediaTab === 'novel' ? 'Novel' : 'Mangá'
  );

  function serviceName(id: string): string {
    return catalog.find((s) => s.id === id)?.name || id.toUpperCase();
  }

  function isConnected(id: string): boolean {
    return accounts.some((a) => a.serviceId === id && a.connected);
  }

  function statusLabel(st: string): string {
    return STATUS_OPTIONS.find((o) => o.value === st)?.label || st;
  }

  function normalizeResult(raw: any): SearchResultItem {
    const rawTitle = raw?.title;
    const title =
      typeof rawTitle === 'string'
        ? rawTitle
        : rawTitle?.userPreferred || rawTitle?.romaji || rawTitle?.english || '';
    const rawScore = typeof raw?.score === 'number' && Number.isFinite(raw.score) && raw.score > 0
      ? raw.score
      : null;
    return {
      id: String(raw?.id ?? ''),
      title,
      cover: String(raw?.cover ?? raw?.coverImage?.large ?? ''),
      author: String(raw?.author ?? ''),
      mediaType: String(raw?.mediaType ?? ''),
      startDate: String(raw?.startDate ?? ''),
      publishingStatus: String(raw?.publishingStatus ?? raw?.status ?? ''),
      score: rawScore,
      synopsis: String(raw?.synopsis ?? ''),
      totalUnits: Number(raw?.totalUnits ?? raw?.total ?? 0) || 0,
      trackingUrl: String(raw?.trackingUrl ?? ''),
    };
  }

  $effect(() => {
    const list = services;
    if (list.length > 0 && !list.some((s) => s.id === selectedService)) {
      selectedService = list[0].id;
      searchResults = [];
      selectedResultId = null;
      searchError = '';
    }
  });

  $effect(() => {
    searchQuery = workTitle;
    loadItems();
  });

  onMount(() => {
    invoke<CatalogItem[]>('tracker_list_catalog')
      .then((c) => {
        if (Array.isArray(c) && c.length > 0) catalog = c;
      })
      .catch(() => {});
    invoke<TrackerAccountDto[]>('list_tracker_accounts')
      .then((list) => {
        if (Array.isArray(list)) accounts = list;
      })
      .catch(() => {});
  });

  async function loadItems() {
    try {
      const next = await invoke<WorkTrackerDto[]>('list_work_trackers', { workKey });
      items = Array.isArray(next) ? next : [];
      onCountChange?.(items.length);
    } catch {}
  }

  function selectService(id: string) {
    if (selectedService === id) return;
    selectedService = id;
    searchResults = [];
    selectedResultId = null;
    searchError = '';
    brokenCovers = {};
  }

  async function searchRemote() {
    const q = searchQuery.trim();
    if (!q) return;
    searching = true;
    searchError = '';
    selectedResultId = null;
    brokenCovers = {};
    try {
      const res = await invoke<any>('tracker_search_media', {
        serviceId: selectedService,
        query: q,
        mediaType: mediaTab,
      });
      const list = Array.isArray(res) ? res.map(normalizeResult) : [];
      searchResults = list;
      if (list.length === 0) {
        searchError = `Nenhum título encontrado em ${serviceName(selectedService)}.`;
      }
    } catch (e) {
      searchResults = [];
      const msg = typeof e === 'string' ? e : 'Erro pesquisando no rastreador.';
      searchError = msg.replace(/^REQUER_AUTENTICACAO:\s*/i, '');
    } finally {
      searching = false;
    }
  }

  function queuePendingPush(dto: WorkTrackerDto) {
    enqueuePendingTrackerPush({
      workKey: dto.workKey,
      serviceId: dto.serviceId,
      remoteId: dto.remoteId,
      mediaType: mediaTab,
      status: dto.status,
      progress: dto.progress,
      score: dto.score > 0 ? dto.score : null,
    });
  }

  async function pullFromRemote(entry: WorkTrackerDto) {
    if (!entry.remoteId || !isConnected(entry.serviceId)) {
      onNotify(`Conecte sua conta em ${serviceName(entry.serviceId)} para sincronizar.`, 'err');
      return;
    }
    try {
      const remote = await invoke<any>('tracker_pull_entry', {
        serviceId: entry.serviceId,
        remoteId: entry.remoteId,
        mediaType: mediaTab,
      });
      const updated: WorkTrackerDto = {
        ...entry,
        status: String(remote.status || entry.status),
        progress: Number(remote.progress ?? entry.progress),
        score: Number(remote.score ?? entry.score),
        totalUnits: Number(remote.totalUnits || entry.totalUnits || 0),
      };
      await invoke('upsert_work_tracker', { item: updated });
      await loadItems();
      onNotify(`Sincronizado de ${serviceName(entry.serviceId)}: ${updated.progress}/${updated.totalUnits || '?'}.`, 'ok');
    } catch (e) {
      onNotify(typeof e === 'string' ? e.replace(/^REQUER_AUTENTICACAO:\s*/i, '') : 'Falha ao sincronizar do serviço.', 'err');
    }
  }

  async function monitorResult(item: SearchResultItem) {
    if (!item.id) return;
    linking = true;
    const dto: WorkTrackerDto = {
      id: `${workKey}::${selectedService}`,
      workKey,
      serviceId: selectedService,
      remoteTitle: item.title || workTitle,
      remoteId: item.id,
      status: 'reading',
      progress: 0,
      totalUnits: item.totalUnits > 0 ? item.totalUnits : Number(totalUnits) || 0,
      score: 0,
      startedAt: '',
      // NEVER auto-populate finishedAt for newly linked / ongoing works.
      finishedAt: '',
      updatedAt: '',
    };
    try {
      await invoke('upsert_work_tracker', { item: dto });
      let syncNote = '';
      if (isConnected(selectedService)) {
        try {
          await invoke('tracker_push_progress', {
            serviceId: dto.serviceId,
            remoteId: dto.remoteId,
            mediaType: mediaTab,
            status: dto.status,
            progress: dto.progress,
            score: null,
          });
        } catch (err) {
          queuePendingPush(dto);
          syncNote = ` (salvo localmente; pendente envio remoto: ${String(err).replace(/^REQUER_AUTENTICACAO:\s*/i, '')})`;
        }
      }
      await loadItems();
      searchResults = [];
      selectedResultId = null;
      onNotify(`Monitorando "${dto.remoteTitle}" em ${serviceName(dto.serviceId)}${syncNote}!`, syncNote ? 'err' : 'ok');
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro vinculando rastreamento.', 'err');
    } finally {
      linking = false;
    }
  }

  function toggleDetails(entry: WorkTrackerDto) {
    if (expandedEntryId === entry.id) {
      expandedEntryId = null;
      editDraft = null;
      return;
    }
    expandedEntryId = entry.id;
    editDraft = {
      status: entry.status || 'reading',
      progress: Number(entry.progress) || 0,
      score: Number(entry.score) || 0,
      startedAt: entry.startedAt || '',
      // Guard: clear stale finishedAt if entry is not completed.
      finishedAt: entry.status === 'completed' ? entry.finishedAt || '' : '',
      remoteId: entry.remoteId || '',
      remoteTitle: entry.remoteTitle || workTitle,
      totalUnits: Number(entry.totalUnits) || Number(totalUnits) || 0,
    };
  }

  function updateDraftStatus(nextStatus: string) {
    if (!editDraft) return;
    editDraft = {
      ...editDraft,
      status: nextStatus,
      // Auto-clear finishedAt whenever status moves away from 'completed'.
      finishedAt: nextStatus === 'completed' ? editDraft.finishedAt : '',
    };
  }

  async function saveEntryDetails(entry: WorkTrackerDto) {
    if (!editDraft) return;
    const sanitizedFinished = editDraft.status === 'completed' ? editDraft.finishedAt : '';
    const dto: WorkTrackerDto = {
      ...entry,
      remoteTitle: editDraft.remoteTitle.trim() || entry.remoteTitle,
      remoteId: editDraft.remoteId.trim(),
      status: editDraft.status,
      progress: Math.max(0, Number(editDraft.progress) || 0),
      totalUnits: editDraft.totalUnits || Number(totalUnits) || 0,
      score: Math.min(10, Math.max(0, Number(editDraft.score) || 0)),
      startedAt: editDraft.startedAt,
      finishedAt: sanitizedFinished,
    };
    try {
      await invoke('upsert_work_tracker', { item: dto });
      let syncErr = '';
      if (dto.remoteId && isConnected(dto.serviceId)) {
        try {
          await invoke('tracker_push_progress', {
            serviceId: dto.serviceId,
            remoteId: dto.remoteId,
            mediaType: mediaTab,
            status: dto.status,
            progress: dto.progress,
            score: dto.score > 0 ? dto.score : null,
          });
        } catch (err) {
          queuePendingPush(dto);
          syncErr = String(err).replace(/^REQUER_AUTENTICACAO:\s*/i, '');
        }
      }
      await loadItems();
      expandedEntryId = null;
      editDraft = null;
      onNotify(
        syncErr
          ? `Salvo localmente, mas envio para ${serviceName(dto.serviceId)} falhou: ${syncErr}`
          : `Rastreamento atualizado em ${serviceName(dto.serviceId)}!`,
        syncErr ? 'err' : 'ok'
      );
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro salvando detalhes.', 'err');
    }
  }

  async function bumpProgress(entry: WorkTrackerDto) {
    const nextProgress = Math.max(0, (Number(entry.progress) || 0) + 1);
    const dto: WorkTrackerDto = {
      ...entry,
      progress: nextProgress,
      // Never auto-set finishedAt during incremental progress updates.
      finishedAt: entry.status === 'completed' ? entry.finishedAt : '',
    };
    try {
      await invoke('upsert_work_tracker', { item: dto });
      if (dto.remoteId && isConnected(dto.serviceId)) {
        try {
          await invoke('tracker_push_progress', {
            serviceId: dto.serviceId,
            remoteId: dto.remoteId,
            mediaType: mediaTab,
            status: dto.status,
            progress: dto.progress,
            score: dto.score > 0 ? dto.score : null,
          });
        } catch (err) {
          queuePendingPush(dto);
          onNotify(`Progresso salvo localmente (+1); envio remoto pendente: ${String(err).replace(/^REQUER_AUTENTICACAO:\s*/i, '')}`, 'err');
        }
      }
      await loadItems();
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro atualizando progresso.', 'err');
    }
  }

  async function unlinkEntry(serviceId: string) {
    try {
      await invoke('remove_work_tracker', { workKey, serviceId });
      if (expandedEntryId === `${workKey}::${serviceId}`) {
        expandedEntryId = null;
        editDraft = null;
      }
      await loadItems();
      onNotify(`Vínculo com ${serviceName(serviceId)} removido.`, 'ok');
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro removendo vínculo.', 'err');
    }
  }
</script>

<div class="modal-backdrop" use:portalToApp role="dialog" aria-modal="true" aria-label="Rastreamento">
  <div class="modal-card tracker-modal-card">
    <div class="modal-head">
      <div class="tracker-head-copy">
        <h2>Rastreamento — {workTitle}</h2>
        <div class="tracker-meta-line">
          <span class="meta-badge">{mediaLabel}</span>
          <span>{totalUnits} {mediaTab === 'anime' || mediaTab === 'streaming' ? 'episódios' : 'capítulos'}</span>
          <span>• {intervalLabel}</span>
        </div>
      </div>
      <button type="button" class="icon-btn" aria-label="Fechar" onclick={onClose}>
        <Icon name="close" />
      </button>
    </div>

    {#if items.length > 0}
      <section class="tracker-section">
        <div class="section-label">Vinculados ({items.length})</div>
        <div class="linked-list">
          {#each items as it (it.id)}
            <div class="linked-card">
              <div class="linked-main">
                <div class="linked-copy">
                  <div class="linked-title-row">
                    <span class="service-tag">{serviceName(it.serviceId)}</span>
                    <strong class="linked-title">{it.remoteTitle}</strong>
                  </div>
                  <div class="linked-sub">
                    <span>{statusLabel(it.status)}</span>
                    <span>• {it.progress}/{it.totalUnits || '?'}</span>
                    {#if it.score > 0}
                      <span>• ★ {it.score}</span>
                    {/if}
                    {#if it.status === 'completed' && it.finishedAt}
                      <span>• Concluído em {it.finishedAt}</span>
                    {/if}
                  </div>
                </div>
                <div class="linked-actions">
                  <button
                    type="button"
                    class="btn btn-tonal btn-sm"
                    title="Sincronizar do serviço"
                    onclick={() => pullFromRemote(it)}
                  >↻</button>
                  <button
                    type="button"
                    class="btn btn-tonal btn-sm"
                    title="Avançar progresso"
                    onclick={() => bumpProgress(it)}
                  >+1</button>
                  <button
                    type="button"
                    class="btn btn-ghost btn-sm"
                    onclick={() => toggleDetails(it)}
                  >{expandedEntryId === it.id ? 'Ocultar' : 'Editar detalhes'}</button>
                </div>
              </div>

              {#if expandedEntryId === it.id && editDraft}
                <div class="details-drawer">
                  <div class="details-grid">
                    <label class="field-label">Status
                      <NoxSelect
                        ariaLabel="Status"
                        value={editDraft.status}
                        options={STATUS_OPTIONS}
                        onchange={(v) => updateDraftStatus(String(v))}
                      />
                    </label>
                    <label class="field-label">Progresso
                      <input class="nox-input" type="number" min="0" bind:value={editDraft.progress} />
                    </label>
                    <label class="field-label">Nota (0–10)
                      <input class="nox-input" type="number" min="0" max="10" step="0.5" bind:value={editDraft.score} />
                    </label>
                    <label class="field-label">Início
                      <input class="nox-input" type="date" bind:value={editDraft.startedAt} />
                    </label>
                    <label class="field-label">Conclusão
                      <input
                        class="nox-input"
                        type="date"
                        disabled={editDraft.status !== 'completed'}
                        bind:value={editDraft.finishedAt}
                      />
                    </label>
                    <label class="field-label">ID externo (opcional)
                      <input class="nox-input" bind:value={editDraft.remoteId} />
                    </label>
                  </div>
                  <div class="details-foot">
                    <button
                      type="button"
                      class="btn btn-danger btn-sm"
                      onclick={() => unlinkEntry(it.serviceId)}
                    >Desvincular</button>
                    <button
                      type="button"
                      class="btn btn-accent btn-sm"
                      onclick={() => saveEntryDetails(it)}
                    >Salvar alterações</button>
                  </div>
                </div>
              {/if}
            </div>
          {/each}
        </div>
      </section>
    {/if}

    <section class="tracker-section search-section">
      <div class="section-label">Adicionar serviço</div>
      <div class="service-pills" role="tablist" aria-label="Serviços de rastreamento">
        {#each services as svc (svc.id)}
          <button
            type="button"
            role="tab"
            aria-selected={selectedService === svc.id}
            class="chip service-pill"
            class:active={selectedService === svc.id}
            onclick={() => selectService(svc.id)}
          >
            <span class="conn-dot" class:on={isConnected(svc.id)} aria-hidden="true"></span>
            {svc.name}
          </button>
        {/each}
      </div>

      <div class="search-bar">
        <input
          class="nox-input search-input"
          placeholder={selectedService === 'trakt' || selectedService === 'simkl'
            ? `Buscar título ou ID (imdb:tt..., tmdb:..., tvdb:...) em ${serviceName(selectedService)}...`
            : `Buscar "${workTitle}" em ${serviceName(selectedService)}...`}
          bind:value={searchQuery}
          onkeydown={(e) => e.key === 'Enter' && searchRemote()}
        />
        <button
          type="button"
          class="btn btn-primary btn-sm"
          disabled={searching || !searchQuery.trim()}
          onclick={searchRemote}
        >{searching ? 'Buscando...' : 'Buscar'}</button>
      </div>

      {#if !isConnected(selectedService)}
        <div class="search-notice">
          Conta não conectada em {serviceName(selectedService)}. Conecte em <strong>Configurações → Rastreamento</strong> para sincronizar progresso automaticamente.
        </div>
      {/if}

      {#if searchError}
        <div class="search-notice">{searchError}</div>
      {/if}

      {#if searchResults.length > 0}
        <div class="results-list">
          {#each searchResults as sr (sr.id || sr.title)}
            {@const isSelected = selectedResultId === sr.id}
            <div
              class="result-card"
              class:selected={isSelected}
              role="button"
              tabindex="0"
              onclick={() => (selectedResultId = sr.id)}
              onkeydown={(e) => (e.key === 'Enter' || e.key === ' ') && (selectedResultId = sr.id)}
            >
              <div class="result-cover">
                {#if sr.cover && !brokenCovers[sr.id]}
                  <img
                    src={sr.cover}
                    alt={sr.title}
                    loading="lazy"
                    onerror={() => (brokenCovers = { ...brokenCovers, [sr.id]: true })}
                  />
                {:else}
                  <div class="cover-fallback">{(sr.title || '?').slice(0, 1).toUpperCase()}</div>
                {/if}
              </div>

              <div class="result-body">
                <div class="result-title">{sr.title}</div>
                {#if sr.author}
                  <div class="result-author">{sr.author}</div>
                {/if}
                <div class="result-badges">
                  {#if sr.mediaType}
                    <span class="meta-badge">{sr.mediaType}</span>
                  {/if}
                  {#if sr.totalUnits > 0}
                    <span class="meta-badge subtle">{sr.totalUnits} {sr.mediaType === 'MOVIE' ? 'filme' : 'ep.'}</span>
                  {/if}
                  {#if sr.startDate}
                    <span class="meta-badge subtle">{sr.startDate}</span>
                  {/if}
                  {#if sr.publishingStatus}
                    <span class="meta-badge subtle">{sr.publishingStatus}</span>
                  {/if}
                  {#if sr.score !== null}
                    <span class="meta-badge score">★ {sr.score.toFixed(1)}</span>
                  {/if}
                </div>
                {#if sr.synopsis}
                  <p class="result-synopsis">{sr.synopsis}</p>
                {/if}
              </div>

              <div class="result-action">
                <button
                  type="button"
                  class="btn btn-accent btn-sm"
                  disabled={linking}
                  onclick={(e) => {
                    e.stopPropagation();
                    monitorResult(sr);
                  }}
                >Monitorar</button>
              </div>
            </div>
          {/each}
        </div>
      {/if}
    </section>
  </div>
</div>

<style>
  .tracker-modal-card {
    max-width: 680px;
    max-height: 88vh;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 16px;
  }
  .tracker-head-copy {
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .tracker-head-copy h2 {
    margin: 0;
    font-size: 1.1rem;
    line-height: 1.25;
  }
  .tracker-meta-line {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
    font-size: 0.8rem;
    color: var(--text-dim, #9c8bc4);
  }
  .tracker-section {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .section-label {
    font-size: 0.78rem;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.05em;
    color: var(--text-dim, #9c8bc4);
  }
  .linked-list {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .linked-card {
    border-radius: var(--radius-md, 16px);
    background: var(--surface-container, #120a1f);
    border: 1px solid var(--outline-variant, rgba(var(--outline-rgb, 139, 116, 184), 0.24));
    padding: 12px 14px;
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .linked-main {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
  }
  .linked-copy {
    min-width: 0;
    flex: 1;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .linked-title-row {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }
  .service-tag {
    font-size: 0.7rem;
    font-weight: 700;
    padding: 2px 7px;
    border-radius: var(--radius-pill, 999px);
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.26);
    color: var(--secondary, #c4b5fd);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.42);
  }
  .linked-title {
    font-size: 0.94rem;
    color: var(--text, #f5f2ff);
  }
  .linked-sub {
    display: flex;
    gap: 6px;
    flex-wrap: wrap;
    font-size: 0.8rem;
    color: var(--text-dim, #9c8bc4);
  }
  .linked-actions {
    display: flex;
    gap: 6px;
  }
  .details-drawer {
    padding-top: 10px;
    border-top: 1px solid var(--outline-variant, rgba(var(--outline-rgb, 139, 116, 184), 0.24));
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .details-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
    gap: 8px;
  }
  .field-label {
    display: flex;
    flex-direction: column;
    gap: 4px;
    font-size: 0.78rem;
    color: var(--text-dim, #9c8bc4);
  }
  .details-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }
  .service-pills {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }
  .service-pill {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    font-size: 0.8rem;
    padding: 6px 12px;
    cursor: pointer;
  }
  .conn-dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: rgba(var(--outline-rgb, 139, 116, 184), 0.45);
  }
  .conn-dot.on {
    background: var(--ok, #34d399);
  }
  .search-bar {
    display: flex;
    gap: 8px;
    align-items: center;
  }
  .search-input {
    flex: 1;
    min-width: 0;
  }
  .search-notice {
    padding: 10px 12px;
    border-radius: var(--radius-sm, 10px);
    background: var(--surface-high, #1b122c);
    border: 1px solid var(--outline-variant, rgba(var(--outline-rgb, 139, 116, 184), 0.24));
    font-size: 0.84rem;
    color: var(--text-muted, #d4c6f7);
  }
  .results-list {
    display: flex;
    flex-direction: column;
    gap: 10px;
    max-height: 390px;
    overflow-y: auto;
    padding-right: 2px;
  }
  .result-card {
    display: grid;
    grid-template-columns: 70px minmax(0, 1fr) auto;
    gap: 12px;
    align-items: start;
    padding: 10px;
    border-radius: var(--radius-md, 16px);
    background: var(--surface-container, #120a1f);
    border: 1px solid var(--outline-variant, rgba(var(--outline-rgb, 139, 116, 184), 0.24));
    cursor: pointer;
    transition: border-color var(--transition-fast, 140ms), background var(--transition-fast, 140ms);
  }
  .result-card:hover {
    background: var(--surface-high, #1b122c);
    border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.5);
  }
  .result-card.selected {
    background: var(--surface-high, #1b122c);
    border-color: var(--accent);
    box-shadow: 0 0 0 1px rgba(var(--accent-rgb, 251, 191, 36), 0.35);
  }
  .result-cover {
    width: 70px;
    aspect-ratio: 2 / 3;
    border-radius: var(--radius-xs, 6px);
    overflow: hidden;
    background: var(--surface-highest, #25183c);
    flex-shrink: 0;
  }
  .result-cover img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .cover-fallback {
    width: 100%;
    height: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 1.4rem;
    font-weight: 800;
    color: var(--text-dim, #9c8bc4);
  }
  .result-body {
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .result-title {
    font-weight: 700;
    font-size: 0.94rem;
    color: var(--text, #f5f2ff);
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .result-author {
    font-size: 0.78rem;
    color: var(--text-muted, #d4c6f7);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .result-badges {
    display: flex;
    flex-wrap: wrap;
    gap: 5px;
    align-items: center;
  }
  .meta-badge {
    font-size: 0.7rem;
    font-weight: 600;
    padding: 2px 7px;
    border-radius: var(--radius-pill, 999px);
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.22);
    color: var(--secondary, #c4b5fd);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.35);
  }
  .meta-badge.subtle {
    background: rgba(var(--outline-rgb, 139, 116, 184), 0.14);
    color: var(--text-dim, #9c8bc4);
    border-color: var(--outline-variant, rgba(var(--outline-rgb, 139, 116, 184), 0.22));
  }
  .meta-badge.score {
    background: var(--accent-soft);
    color: var(--accent);
    border-color: rgba(var(--accent-rgb, 251, 191, 36), 0.35);
  }
  .result-synopsis {
    margin: 2px 0 0;
    font-size: 0.78rem;
    line-height: 1.38;
    color: var(--text-dim, #9c8bc4);
    display: -webkit-box;
    -webkit-line-clamp: 3;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .result-action {
    display: flex;
    align-items: center;
    align-self: center;
  }
  @media (max-width: 560px) {
    .result-card {
      grid-template-columns: 58px minmax(0, 1fr);
    }
    .result-cover {
      width: 58px;
    }
    .result-action {
      grid-column: 1 / -1;
      justify-content: flex-end;
    }
  }
</style>
