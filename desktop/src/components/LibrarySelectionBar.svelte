<script lang="ts">
  import Icon from './Icon.svelte';

  interface Props {
    count: number;
    onCancel: () => void;
    onSelectAll: () => void;
    onInvert: () => void;
    onMoveCategory: () => void;
    onMarkRead: () => void;
    onMarkUnread: () => void;
    onRemove: () => void;
  }

  let {
    count,
    onCancel,
    onSelectAll,
    onInvert,
    onMoveCategory,
    onMarkRead,
    onMarkUnread,
    onRemove,
  }: Props = $props();
</script>

<div class="lib-sel-bar" role="toolbar" aria-label="Ações da seleção" data-testid="library-selection-bar">
  <div class="lib-sel-left">
    <button type="button" class="icon-btn" title="Cancelar seleção (Esc)" aria-label="Cancelar seleção" onclick={onCancel}>
      <Icon name="close" size={18} />
    </button>
    <strong class="lib-sel-count">{count} selecionado{count === 1 ? '' : 's'}</strong>
  </div>
  <div class="lib-sel-actions">
    <button type="button" class="btn btn-ghost btn-sm" onclick={onSelectAll}>Selecionar tudo</button>
    <button type="button" class="btn btn-ghost btn-sm" onclick={onInvert}>Inverter</button>
    <button type="button" class="btn btn-tonal btn-sm" onclick={onMoveCategory}>Mover categoria</button>
    <button type="button" class="btn btn-tonal btn-sm" onclick={onMarkRead}>Marcar lido</button>
    <button type="button" class="btn btn-tonal btn-sm" onclick={onMarkUnread}>Marcar não lido</button>
    <button type="button" class="btn btn-danger btn-sm" onclick={onRemove}>Remover</button>
  </div>
</div>

<style>
  .lib-sel-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
    padding: 8px 12px;
    margin-bottom: 10px;
    border-radius: var(--radius-md, 12px);
    background: color-mix(in srgb, var(--primary-container, #4c1d95) 45%, var(--surface-container));
    border: 1px solid color-mix(in srgb, var(--accent, #fbbf24) 45%, var(--outline-variant));
  }
  .lib-sel-left {
    display: inline-flex;
    align-items: center;
    gap: 8px;
  }
  .lib-sel-count {
    font-size: 0.92rem;
    font-variant-numeric: tabular-nums;
  }
  .lib-sel-actions {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }
</style>
