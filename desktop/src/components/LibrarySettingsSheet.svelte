<script lang="ts" module>
  export type TriState = 'DISABLED' | 'INCLUDE' | 'EXCLUDE';

  export type LibraryFilterKey =
    | 'downloaded'
    | 'unread'
    | 'started'
    | 'bookmarked'
    | 'completed'
    | 'tracked';

  export type LibrarySortKey =
    | 'alpha'
    | 'total'
    | 'last_read'
    | 'last_update'
    | 'unread'
    | 'latest_chapter'
    | 'chapter_fetch_date'
    | 'date_added'
    | 'tracker_score'
    | 'random';

  export type LibraryDisplayMode =
    | 'compact_grid'
    | 'comfortable_grid'
    | 'cover_only_grid'
    | 'list'
    | 'yokai_grid';

  export interface LibraryFilterState {
    downloaded: TriState;
    unread: TriState;
    started: TriState;
    bookmarked: TriState;
    completed: TriState;
    tracked: TriState;
    translated?: TriState;
    translationState?: 'ANY' | 'FULL' | 'PARTIAL' | 'PENDING' | 'FAILED' | 'NONE';
    translationLang?: string;
    trackedServices?: Record<string, TriState>;
  }

  export interface LibraryOverlayState {
    downloadBadge: boolean;
    unreadBadge: boolean;
    localBadge: boolean;
    languageBadge: boolean;
    sourceIconBadge?: boolean;
    continueButton: boolean;
  }

  export interface LibraryTabsState {
    categoryTabs: boolean;
    categoryNumberOfItems: boolean;
  }

  export interface LibrarySheetTrackerService {
    id: string;
    name: string;
  }

  export type LibrarySheetTab = 'filter' | 'sort' | 'display';
</script>

<script lang="ts">
  import Icon from './Icon.svelte';
  import type { SavedLibraryFilter, SmartShelfId } from '../lib/smartLibrary';

  interface Props {
    open: boolean;
    initialTab?: LibrarySheetTab;
    filters: LibraryFilterState;
    smartShelf?: SmartShelfId;
    savedFilters?: SavedLibraryFilter[];
    sortBy: LibrarySortKey;
    sortAsc: boolean;
    displayMode: LibraryDisplayMode;
    gridColumns: number;
    overlays: LibraryOverlayState;
    tabs: LibraryTabsState;
    trackerServices?: LibrarySheetTrackerService[];
    onClose: () => void;
    onFilterChange: (next: LibraryFilterState) => void;
    onSmartShelfChange?: (shelf: SmartShelfId) => void;
    onSaveCurrentFilter?: (name: string) => void;
    onApplySavedFilter?: (sf: SavedLibraryFilter) => void;
    onRemoveSavedFilter?: (id: string) => void;
    onOpenDuplicates?: () => void;
    onSortChange: (sortBy: LibrarySortKey, sortAsc: boolean) => void;
    onRandomRefresh?: () => void;
    onDisplayModeChange: (mode: LibraryDisplayMode) => void;
    onGridColumnsChange: (cols: number) => void;
    onOverlaysChange: (next: LibraryOverlayState) => void;
    onTabsChange: (next: LibraryTabsState) => void;
    onResetFilters?: () => void;
    onResetDisplay?: () => void;
  }

  let {
    open,
    initialTab = 'filter',
    filters,
    smartShelf = 'all',
    savedFilters = [],
    sortBy,
    sortAsc,
    displayMode,
    gridColumns,
    overlays,
    tabs,
    trackerServices = [],
    onClose,
    onFilterChange,
    onSmartShelfChange,
    onSaveCurrentFilter,
    onApplySavedFilter,
    onRemoveSavedFilter,
    onOpenDuplicates,
    onSortChange,
    onRandomRefresh,
    onDisplayModeChange,
    onGridColumnsChange,
    onOverlaysChange,
    onTabsChange,
    onResetFilters,
    onResetDisplay,
  }: Props = $props();

  let newFilterName = $state('');

  const SMART_SHELVES: Array<{ id: SmartShelfId; label: string }> = [
    { id: 'all', label: 'Todas' },
    { id: 'in_progress', label: 'Em progresso' },
    { id: 'unread', label: 'Não lidas' },
    { id: 'completed', label: 'Concluídas' },
    { id: 'abandoned_30d', label: 'Paradas +30d' },
    { id: 'duplicates', label: 'Duplicadas' },
  ];

  let activeTab = $state<LibrarySheetTab>('filter');
  let wasOpen = false;

  $effect(() => {
    if (open && !wasOpen) {
      activeTab = initialTab;
    }
    wasOpen = open;
  });

  const FILTER_ITEMS: Array<{ key: LibraryFilterKey; label: string }> = [
    { key: 'downloaded', label: 'Disponíveis offline' },
    { key: 'unread', label: 'Não lidos' },
    { key: 'started', label: 'Iniciados' },
    { key: 'bookmarked', label: 'Marcados / Favoritos' },
    { key: 'completed', label: 'Concluídos' },
    { key: 'tracked', label: 'Monitorados' },
  ];

  const SORT_ITEMS: Array<{ key: LibrarySortKey; label: string }> = [
    { key: 'alpha', label: 'Alfabeticamente' },
    { key: 'total', label: 'Total de capítulos' },
    { key: 'last_read', label: 'Último lido' },
    { key: 'last_update', label: 'Última atualização' },
    { key: 'unread', label: 'Contagem de não lidos' },
    { key: 'latest_chapter', label: 'Último capítulo' },
    { key: 'chapter_fetch_date', label: 'Data de busca do capítulo' },
    { key: 'date_added', label: 'Data de inclusão' },
    { key: 'tracker_score', label: 'Avaliação no monitoramento' },
    { key: 'random', label: 'Aleatório' },
  ];

  const DISPLAY_MODES: Array<{ key: LibraryDisplayMode; label: string }> = [
    { key: 'compact_grid', label: 'Grade compacta' },
    { key: 'comfortable_grid', label: 'Grade confortável' },
    { key: 'cover_only_grid', label: 'Grade somente com capas' },
    { key: 'list', label: 'Lista' },
    { key: 'yokai_grid', label: 'Grade Yōkai' },
  ];

  const OVERLAY_ITEMS: Array<{ key: keyof LibraryOverlayState; label: string }> = [
    { key: 'downloadBadge', label: 'Capítulos disponíveis offline' },
    { key: 'unreadBadge', label: 'Capítulos não lidos' },
    { key: 'localBadge', label: 'Fonte local' },
    { key: 'languageBadge', label: 'Idioma' },
    { key: 'sourceIconBadge', label: 'Ícone da fonte' },
    { key: 'continueButton', label: 'Botão de continuar a leitura' },
  ];

  const hasActiveFilters = $derived.by(() => {
    const baseActive = FILTER_ITEMS.some((it) => filters[it.key] !== 'DISABLED');
    const svcActive = Object.values(filters.trackedServices ?? {}).some((st) => st !== 'DISABLED');
    const trActive = (filters.translated ?? 'DISABLED') !== 'DISABLED' || (filters.translationState && filters.translationState !== 'ANY') || Boolean(filters.translationLang);
    return baseActive || svcActive || smartShelf !== 'all' || Boolean(trActive);
  });

  function nextTriState(cur: TriState): TriState {
    if (cur === 'DISABLED') return 'INCLUDE';
    if (cur === 'INCLUDE') return 'EXCLUDE';
    return 'DISABLED';
  }

  function stateLabel(st: TriState): string {
    if (st === 'INCLUDE') return 'Incluir';
    if (st === 'EXCLUDE') return 'Excluir';
    return '';
  }

  function ariaChecked(st: TriState): 'true' | 'false' | 'mixed' {
    if (st === 'INCLUDE') return 'true';
    if (st === 'EXCLUDE') return 'mixed';
    return 'false';
  }

  function cycleFilter(key: LibraryFilterKey) {
    onFilterChange({
      ...filters,
      [key]: nextTriState(filters[key] ?? 'DISABLED'),
    });
  }

  function cycleTrackerService(serviceId: string) {
    const prev = filters.trackedServices ?? {};
    const cur = prev[serviceId] ?? 'DISABLED';
    onFilterChange({
      ...filters,
      trackedServices: {
        ...prev,
        [serviceId]: nextTriState(cur),
      },
    });
  }

  function resetAllFilters() {
    if (onResetFilters) {
      onResetFilters();
      return;
    }
    const clearedServices: Record<string, TriState> = {};
    for (const key of Object.keys(filters.trackedServices ?? {})) {
      clearedServices[key] = 'DISABLED';
    }
    onFilterChange({
      downloaded: 'DISABLED',
      unread: 'DISABLED',
      started: 'DISABLED',
      bookmarked: 'DISABLED',
      completed: 'DISABLED',
      tracked: 'DISABLED',
      translated: 'DISABLED',
      translationState: 'ANY',
      translationLang: '',
      trackedServices: clearedServices,
    });
  }

  function selectSort(key: LibrarySortKey) {
    if (key === 'random') {
      if (sortBy === 'random') {
        onRandomRefresh?.();
      } else {
        onSortChange('random', true);
      }
      return;
    }
    if (sortBy === key) {
      onSortChange(key, !sortAsc);
    } else {
      onSortChange(key, key === 'alpha');
    }
  }

  function toggleOverlay(key: keyof LibraryOverlayState) {
    onOverlaysChange({
      ...overlays,
      [key]: !overlays[key],
    });
  }

  function toggleTabOption(key: keyof LibraryTabsState) {
    onTabsChange({
      ...tabs,
      [key]: !tabs[key],
    });
  }

  function onWindowKeydown(e: KeyboardEvent) {
    if (!open) return;
    if (e.key === 'Escape') {
      e.preventDefault();
      onClose();
    }
  }
</script>

<svelte:window onkeydown={onWindowKeydown} />

{#if open}
  <div
    class="lib-sheet-backdrop"
    role="presentation"
    onclick={onClose}
  >
    <div
      class="lib-sheet"
      role="dialog"
      aria-modal="true"
      aria-label="Configurações da biblioteca"
      tabindex="-1"
      onclick={(e) => e.stopPropagation()}
      onkeydown={(e) => e.stopPropagation()}
    >
      <div class="lib-sheet-head">
        <div class="lib-sheet-title-wrap">
          <Icon name="filterList" size={20} />
          <h2>Configurações da biblioteca</h2>
        </div>
        <div class="lib-sheet-head-actions">
          {#if activeTab === 'filter' && hasActiveFilters}
            <button type="button" class="btn btn-ghost btn-sm" onclick={resetAllFilters}>
              Limpar
            </button>
          {/if}
          <button type="button" class="icon-btn lib-close-btn" onclick={onClose} aria-label="Fechar">
            <Icon name="close" size={18} />
          </button>
        </div>
      </div>

      <div class="lib-sheet-tabs" role="tablist" aria-label="Abas de exibição da biblioteca">
        <button
          type="button"
          role="tab"
          class="lib-tab-btn"
          class:active={activeTab === 'filter'}
          aria-selected={activeTab === 'filter'}
          onclick={() => (activeTab = 'filter')}
        >
          Filtrar
          {#if hasActiveFilters}
            <span class="lib-tab-dot" aria-hidden="true"></span>
          {/if}
        </button>
        <button
          type="button"
          role="tab"
          class="lib-tab-btn"
          class:active={activeTab === 'sort'}
          aria-selected={activeTab === 'sort'}
          onclick={() => (activeTab = 'sort')}
        >
          Ordenar
        </button>
        <button
          type="button"
          role="tab"
          class="lib-tab-btn"
          class:active={activeTab === 'display'}
          aria-selected={activeTab === 'display'}
          onclick={() => (activeTab = 'display')}
        >
          Visualizar
        </button>
      </div>

      <div class="lib-sheet-body">
        {#if activeTab === 'filter'}
          <div class="lib-section-list">
            {#each FILTER_ITEMS as item (item.key)}
              {@const st = filters[item.key] ?? 'DISABLED'}
              <button
                type="button"
                role="checkbox"
                aria-checked={ariaChecked(st)}
                class="lib-row-btn"
                class:is-include={st === 'INCLUDE'}
                class:is-exclude={st === 'EXCLUDE'}
                onclick={() => cycleFilter(item.key)}
              >
                <span class="tri-box" class:include={st === 'INCLUDE'} class:exclude={st === 'EXCLUDE'}>
                  {#if st === 'INCLUDE'}
                    <Icon name="check" size={14} />
                  {:else if st === 'EXCLUDE'}
                    <Icon name="minus" size={14} />
                  {/if}
                </span>
                <span class="lib-row-label">{item.label}</span>
                {#if st !== 'DISABLED'}
                  <span class="tri-pill" class:include={st === 'INCLUDE'} class:exclude={st === 'EXCLUDE'}>
                    {stateLabel(st)}
                  </span>
                {/if}
              </button>
            {/each}

            {#if trackerServices.length > 0}
              <div class="lib-subsection-title">Serviços de monitoramento</div>
              {#each trackerServices as svc (svc.id)}
                {@const st = filters.trackedServices?.[svc.id] ?? 'DISABLED'}
                <button
                  type="button"
                  role="checkbox"
                  aria-checked={ariaChecked(st)}
                  class="lib-row-btn"
                  class:is-include={st === 'INCLUDE'}
                  class:is-exclude={st === 'EXCLUDE'}
                  onclick={() => cycleTrackerService(svc.id)}
                >
                  <span class="tri-box" class:include={st === 'INCLUDE'} class:exclude={st === 'EXCLUDE'}>
                    {#if st === 'INCLUDE'}
                      <Icon name="check" size={14} />
                    {:else if st === 'EXCLUDE'}
                      <Icon name="minus" size={14} />
                    {/if}
                  </span>
                  <span class="lib-row-label">{svc.name}</span>
                  {#if st !== 'DISABLED'}
                    <span class="tri-pill" class:include={st === 'INCLUDE'} class:exclude={st === 'EXCLUDE'}>
                      {stateLabel(st)}
                    </span>
                  {/if}
                </button>
              {/each}
            {/if}

            {#if onSmartShelfChange}
              <div class="lib-subsection-title">Tradução offline</div>
              {@const trSt = filters.translated ?? 'DISABLED'}
              <button
                type="button"
                role="checkbox"
                data-testid="sheet-filter-translated"
                aria-checked={ariaChecked(trSt)}
                class="lib-row-btn"
                class:is-include={trSt === 'INCLUDE'}
                class:is-exclude={trSt === 'EXCLUDE'}
                onclick={() => onFilterChange({ ...filters, translated: nextTriState(trSt) })}
              >
                <span class="tri-box" class:include={trSt === 'INCLUDE'} class:exclude={trSt === 'EXCLUDE'}>
                  {#if trSt === 'INCLUDE'}
                    <Icon name="check" size={14} />
                  {:else if trSt === 'EXCLUDE'}
                    <Icon name="minus" size={14} />
                  {/if}
                </span>
                <span class="lib-row-label">Somente traduzidos (qualquer idioma)</span>
                {#if trSt !== 'DISABLED'}
                  <span class="tri-pill" class:include={trSt === 'INCLUDE'} class:exclude={trSt === 'EXCLUDE'}>
                    {stateLabel(trSt)}
                  </span>
                {/if}
              </button>
              {#if trSt === 'INCLUDE' || (filters.translationState && filters.translationState !== 'ANY') || filters.translationLang}
                <div class="lib-mode-grid" role="group" aria-label="Estado de tradução">
                  {#each [
                    { id: 'ANY', label: 'Todos' },
                    { id: 'FULL', label: 'Completos' },
                    { id: 'PARTIAL', label: 'Parciais' },
                    { id: 'PENDING', label: 'Pendentes' },
                    { id: 'FAILED', label: 'Falhou' },
                    { id: 'NONE', label: 'Não traduzidos' },
                  ] as st (st.id)}
                    <button
                      type="button"
                      class="lib-mode-chip"
                      class:active={(filters.translationState || 'ANY') === st.id}
                      onclick={() => onFilterChange({ ...filters, translationState: st.id as any })}
                    >{st.label}</button>
                  {/each}
                </div>
                <div class="lib-mode-grid" role="group" aria-label="Idioma da tradução">
                  {#each [
                    { id: '', label: 'Todos idiomas' },
                    { id: 'pt-br', label: 'PT-BR' },
                    { id: 'en', label: 'EN' },
                    { id: 'es', label: 'ES' },
                    { id: 'ja', label: 'JA' },
                  ] as lg (lg.id)}
                    <button
                      type="button"
                      class="lib-mode-chip"
                      class:active={(filters.translationLang || '').toLowerCase() === lg.id}
                      onclick={() => onFilterChange({ ...filters, translationLang: lg.id })}
                    >{lg.label}</button>
                  {/each}
                </div>
              {/if}

              <div class="lib-subsection-title">Prateleiras inteligentes</div>
              <div class="lib-mode-grid" role="group" aria-label="Prateleiras inteligentes">
                {#each SMART_SHELVES as sh (sh.id)}
                  <button
                    type="button"
                    class="lib-mode-chip"
                    data-testid={`sheet-smart-shelf-${sh.id}`}
                    class:active={smartShelf === sh.id}
                    aria-pressed={smartShelf === sh.id}
                    onclick={() => onSmartShelfChange(sh.id)}
                  >
                    {sh.label}
                  </button>
                {/each}
              </div>
            {/if}

            {#if onOpenDuplicates}
              <button
                type="button"
                class="lib-row-btn"
                onclick={() => { onClose(); onOpenDuplicates(); }}
              >
                <Icon name="search" size={16} />
                <span class="lib-row-label">Buscar obras duplicadas na biblioteca</span>
              </button>
            {/if}

            {#if onSaveCurrentFilter || savedFilters.length > 0}
              <div class="lib-subsection-title">Filtros salvos</div>
              {#if savedFilters.length > 0}
                <div class="lib-mode-grid">
                  {#each savedFilters as sf (sf.id)}
                    <span class="lib-mode-chip active" style="display:inline-flex;align-items:center;gap:6px">
                      <button type="button" style="all:unset;cursor:pointer" onclick={() => onApplySavedFilter?.(sf)}>{sf.name}</button>
                      {#if onRemoveSavedFilter}
                        <button type="button" style="all:unset;cursor:pointer;opacity:0.8" aria-label={`Remover filtro ${sf.name}`} onclick={() => onRemoveSavedFilter(sf.id)}>×</button>
                      {/if}
                    </span>
                  {/each}
                </div>
              {/if}
              {#if onSaveCurrentFilter}
                <div style="display:flex;gap:8px;align-items:center;padding:4px 6px 0">
                  <input
                    type="text"
                    class="nox-input"
                    style="flex:1;min-width:0;padding:7px 10px;font-size:0.85rem"
                    placeholder="Nome do filtro salvo (opcional)"
                    bind:value={newFilterName}
                  />
                  <button
                    type="button"
                    class="btn btn-tonal btn-sm"
                    data-testid="sheet-save-filter-btn"
                    onclick={() => { onSaveCurrentFilter(newFilterName); newFilterName = ''; }}
                  >
                    Salvar filtro
                  </button>
                </div>
              {/if}
            {/if}
          </div>
        {:else if activeTab === 'sort'}
          <div class="lib-section-list">
            {#each SORT_ITEMS as item (item.key)}
              {@const isActive = sortBy === item.key}
              <button
                type="button"
                class="lib-row-btn"
                class:is-active-sort={isActive}
                aria-pressed={isActive}
                onclick={() => selectSort(item.key)}
              >
                <span class="sort-indicator" aria-hidden="true">
                  {#if item.key === 'random'}
                    <Icon name="refresh" size={17} />
                  {:else if isActive}
                    <Icon name={sortAsc ? 'arrowUp' : 'arrowDown'} size={20} />
                  {/if}
                </span>
                <span class="lib-row-label">{item.label}</span>
                {#if isActive && item.key === 'random'}
                  <span class="sort-meta">Embaralhar</span>
                {:else if isActive}
                  <span class="sort-meta">{sortAsc ? 'Crescente' : 'Decrescente'}</span>
                {/if}
              </button>
            {/each}
          </div>
        {:else}
          <div class="lib-display-sections">
            <div class="lib-subsection-title">Modo de exibição</div>
            <div class="lib-mode-grid">
              {#each DISPLAY_MODES as mode (mode.key)}
                <button
                  type="button"
                  class="lib-mode-chip"
                  class:active={displayMode === mode.key}
                  aria-pressed={displayMode === mode.key}
                  onclick={() => onDisplayModeChange(mode.key)}
                >
                  {mode.label}
                </button>
              {/each}
            </div>

            {#if displayMode !== 'list' && displayMode !== 'yokai_grid'}
              <div class="lib-subsection-title">Itens por linha</div>
              <div class="lib-slider-row">
                <input
                  type="range"
                  min="0"
                  max="10"
                  step="1"
                  value={gridColumns}
                  aria-label="Itens por linha"
                  oninput={(e) => onGridColumnsChange(Number((e.currentTarget as HTMLInputElement).value))}
                />
                <span class="lib-slider-val">
                  {gridColumns === 0 ? 'Automático' : gridColumns}
                </span>
              </div>
            {/if}

            <div class="lib-subsection-title">Sobreposição</div>
            <div class="lib-section-list">
              {#each OVERLAY_ITEMS as ov (ov.key)}
                <label class="lib-check-row">
                  <input
                    type="checkbox"
                    checked={overlays[ov.key]}
                    onchange={() => toggleOverlay(ov.key)}
                  />
                  <span class="check-box" class:checked={overlays[ov.key]} aria-hidden="true">
                    {#if overlays[ov.key]}
                      <Icon name="check" size={14} />
                    {/if}
                  </span>
                  <span class="lib-row-label">{ov.label}</span>
                </label>
              {/each}
            </div>

            <div class="lib-subsection-title">Abas</div>
            <div class="lib-section-list">
              <label class="lib-check-row">
                <input
                  type="checkbox"
                  checked={tabs.categoryTabs}
                  onchange={() => toggleTabOption('categoryTabs')}
                />
                <span class="check-box" class:checked={tabs.categoryTabs} aria-hidden="true">
                  {#if tabs.categoryTabs}
                    <Icon name="check" size={14} />
                  {/if}
                </span>
                <span class="lib-row-label">Mostrar as abas de categoria</span>
              </label>
              <label class="lib-check-row">
                <input
                  type="checkbox"
                  checked={tabs.categoryNumberOfItems}
                  onchange={() => toggleTabOption('categoryNumberOfItems')}
                />
                <span class="check-box" class:checked={tabs.categoryNumberOfItems} aria-hidden="true">
                  {#if tabs.categoryNumberOfItems}
                    <Icon name="check" size={14} />
                  {/if}
                </span>
                <span class="lib-row-label">Mostrar o número de itens</span>
              </label>
            </div>
            {#if onResetDisplay}
              <div style="padding-top:8px;display:flex;justify-content:flex-end">
                <button type="button" class="btn btn-ghost btn-sm" data-testid="sheet-reset-display-btn" onclick={onResetDisplay}>
                  Restaurar padrões de visualização
                </button>
              </div>
            {/if}
          </div>
        {/if}
      </div>
    </div>
  </div>
{/if}

<style>
  .lib-sheet-backdrop {
    position: fixed;
    inset: 0;
    z-index: 120;
    background: rgba(4, 2, 10, 0.72);
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 20px;
  }
  .lib-sheet {
    width: min(520px, 100%);
    max-height: min(calc(100% - 16px), 780px);
    display: flex;
    flex-direction: column;
    border-radius: var(--radius-xl, 24px);
    background: var(--surface-high);
    border: 1px solid var(--outline-variant);
    box-shadow: var(--shadow-pop);
    overflow: hidden;
    color: var(--text);
  }
  .lib-sheet-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 16px 18px 12px;
  }
  .lib-sheet-title-wrap {
    display: flex;
    align-items: center;
    gap: 10px;
    min-width: 0;
    color: var(--text);
  }
  .lib-sheet-title-wrap h2 {
    margin: 0;
    font-size: 1.05rem;
    font-weight: 700;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .lib-sheet-head-actions {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-shrink: 0;
  }
  .lib-close-btn {
    width: 34px;
    height: 34px;
  }
  .lib-sheet-tabs {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    border-bottom: 1px solid var(--outline-variant);
    padding: 0 12px;
    gap: 4px;
  }
  .lib-tab-btn {
    position: relative;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
    padding: 11px 10px;
    border: none;
    border-bottom: 2px solid transparent;
    background: transparent;
    color: var(--text-dim);
    font-size: 0.9rem;
    font-weight: 650;
    transition: color var(--transition-fast), border-color var(--transition-fast);
  }
  .lib-tab-btn:hover {
    color: var(--text);
  }
  .lib-tab-btn.active {
    color: var(--accent);
    border-bottom-color: var(--accent);
  }
  .lib-tab-dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: var(--accent);
  }
  .lib-sheet-body {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    overscroll-behavior-y: contain;
    padding: 10px 14px max(28px, env(safe-area-inset-bottom));
  }
  .lib-section-list {
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .lib-display-sections {
    display: flex;
    flex-direction: column;
    gap: 5px;
  }
  .lib-subsection-title {
    margin: 7px 6px 2px;
    font-size: 0.78rem;
    font-weight: 750;
    text-transform: uppercase;
    letter-spacing: 0.04em;
    color: var(--text-dim);
  }
  .lib-row-btn,
  .lib-check-row {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    padding: 7px 12px;
    border-radius: var(--radius-sm, 10px);
    border: 1px solid transparent;
    background: transparent;
    color: var(--text);
    font-size: 0.92rem;
    font-weight: 500;
    text-align: start;
    cursor: pointer;
    transition: background-color var(--transition-fast), border-color var(--transition-fast);
  }
  .lib-row-btn:hover,
  .lib-check-row:hover {
    background: var(--surface-highest);
  }
  .lib-row-btn.is-include {
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.14);
    border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.3);
  }
  .lib-row-btn.is-exclude {
    background: var(--error-container);
    border-color: rgba(251, 113, 133, 0.3);
  }
  .lib-row-btn.is-active-sort {
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.16);
    color: var(--accent);
    font-weight: 650;
  }
  .lib-row-label {
    flex: 1;
    min-width: 0;
  }
  .lib-check-row input {
    position: absolute;
    opacity: 0;
    width: 0;
    height: 0;
    pointer-events: none;
  }
  .tri-box,
  .check-box {
    width: 20px;
    height: 20px;
    border-radius: 6px;
    border: 1.5px solid var(--outline);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
    color: var(--on-primary);
    background: transparent;
    transition: background-color var(--transition-fast), border-color var(--transition-fast);
  }
  .tri-box.include,
  .check-box.checked {
    background: var(--primary);
    border-color: var(--primary);
    color: var(--on-primary);
  }
  .tri-box.exclude {
    background: var(--error);
    border-color: var(--error);
    color: var(--on-error-container);
  }
  .tri-pill {
    padding: 2px 8px;
    border-radius: var(--radius-pill, 999px);
    font-size: 0.72rem;
    font-weight: 700;
    flex-shrink: 0;
  }
  .tri-pill.include {
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.25);
    color: var(--secondary);
  }
  .tri-pill.exclude {
    background: rgba(251, 113, 133, 0.22);
    color: var(--error);
  }
  .sort-indicator {
    width: 22px;
    height: 22px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    color: var(--accent);
    flex-shrink: 0;
  }
  .sort-meta {
    font-size: 0.78rem;
    color: var(--text-dim);
    flex-shrink: 0;
  }
  .lib-mode-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    padding: 2px 6px 4px;
  }
  .lib-mode-chip {
    padding: 8px 13px;
    border-radius: var(--radius-pill, 999px);
    border: 1px solid var(--outline-variant);
    background: var(--surface-container);
    color: var(--text-muted);
    font-size: 0.85rem;
    font-weight: 600;
    transition: background-color var(--transition-fast), border-color var(--transition-fast), color var(--transition-fast);
  }
  .lib-mode-chip:hover {
    background: var(--surface-highest);
    color: var(--text);
  }
  .lib-mode-chip.active {
    background: var(--primary);
    border-color: var(--primary);
    color: var(--on-primary);
  }
  .lib-slider-row {
    display: flex;
    align-items: center;
    gap: 14px;
    padding: 6px 10px 4px;
  }
  .lib-slider-row input[type='range'] {
    flex: 1;
    min-width: 0;
    accent-color: var(--primary);
  }
  .lib-slider-val {
    min-width: 44px;
    text-align: end;
    font-size: 0.9rem;
    font-weight: 700;
    color: var(--accent);
    font-variant-numeric: tabular-nums;
  }

  @media (max-width: 700px) {
    .lib-sheet-backdrop {
      align-items: flex-end;
      padding: 0;
    }
    .lib-sheet {
      width: 100%;
      max-height: calc(100% - 12px);
      border-radius: 22px 22px 0 0;
    }
  }
</style>
