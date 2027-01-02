<script lang="ts">
  import StatusState from './StatusState.svelte';
  import Icon from './Icon.svelte';
  import type { EmptyStateKind } from '../lib/libraryViewModel';

  interface Props {
    kind: EmptyStateKind;
    searchQuery?: string;
    emptyTitle: string;
    emptyDesc: string;
    browseLabel: string;
    localLabel: string;
    onBrowse: () => void;
    onOpenLocal: () => void;
    onClearSearch: () => void;
    onGlobalSearch: () => void;
    onClearFilters: () => void;
    onShowAllCategories: () => void;
  }

  let {
    kind,
    searchQuery = '',
    emptyTitle,
    emptyDesc,
    browseLabel,
    localLabel,
    onBrowse,
    onOpenLocal,
    onClearSearch,
    onGlobalSearch,
    onClearFilters,
    onShowAllCategories,
  }: Props = $props();
</script>

<div class="lib-empty-wrap" data-testid={`library-empty-${kind}`}>
  {#if kind === 'no_search_results'}
    <div class="lib-empty-stack">
      <StatusState
        mode="empty"
        title="Nenhum resultado encontrado"
        message={`Nenhuma obra corresponde a "${searchQuery}".`}
      />
      <div class="lib-empty-actions">
        <button type="button" class="btn btn-primary" onclick={onGlobalSearch}>
          <Icon name="search" size={16} /> <span>Pesquisar globalmente</span>
        </button>
        <button type="button" class="btn btn-tonal" onclick={onClearSearch}>
          <span>Limpar pesquisa</span>
        </button>
      </div>
    </div>
  {:else if kind === 'no_filter_match'}
    <div class="lib-empty-stack">
      <StatusState
        mode="empty"
        title="Nenhuma obra corresponde aos filtros"
        message="Ajuste ou limpe os filtros ativos para exibir obras da sua biblioteca."
        retryLabel="Limpar filtros"
        onRetry={onClearFilters}
      />
    </div>
  {:else if kind === 'empty_category'}
    <div class="lib-empty-stack">
      <StatusState
        mode="empty"
        title="Nenhuma obra nesta categoria"
        message="Mova obras para esta categoria ou volte para visualizar todas as categorias."
        retryLabel="Todas categorias"
        onRetry={onShowAllCategories}
      />
    </div>
  {:else}
    <div class="empty-state">
      <div class="empty-icon-ring"><Icon name="library" size={34} /></div>
      <h3>{emptyTitle}</h3>
      <p>{emptyDesc}</p>
      <div class="lib-empty-actions">
        <button type="button" class="btn btn-primary" onclick={onBrowse}>
          <Icon name="browse" size={16} /> <span>{browseLabel}</span>
        </button>
        <button type="button" class="btn btn-tonal" onclick={onOpenLocal}>
          <Icon name="folder" size={16} /> <span>{localLabel}</span>
        </button>
      </div>
    </div>
  {/if}
</div>

<style>
  .lib-empty-wrap {
    width: 100%;
    min-height: 260px;
    display: flex;
    align-items: center;
    justify-content: center;
  }
  .lib-empty-stack {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 10px;
    max-width: 520px;
  }
  .lib-empty-actions {
    display: flex;
    gap: 10px;
    margin-top: 4px;
    flex-wrap: wrap;
    justify-content: center;
  }
</style>
