<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import Icon from './Icon.svelte';
  import { validateCategoryName } from '../lib/r25InternalHelpers';
  import type { LibraryItem } from '../lib/types';

  interface Props {
    t: Record<string, string>;
    categories: string[];
    libraryItems: LibraryItem[];
    onUpdateCategories: (next: string[]) => void;
    onRefreshLibrary?: () => Promise<void> | void;
    onNotify?: (msg: string, kind?: 'ok' | 'err' | 'info') => void;
  }

  let {
    t,
    categories = [],
    libraryItems = [],
    onUpdateCategories,
    onRefreshLibrary,
    onNotify,
  }: Props = $props();

  let newName = $state('');
  let createError = $state('');
  let editingOld = $state('');
  let editingNew = $state('');
  let editError = $state('');
  let pendingDelete = $state<string | null>(null);
  let busy = $state(false);

  function errorMessage(code: ReturnType<typeof validateCategoryName>): string {
    if (code === 'empty') return t.r25CatErrEmpty || 'Category name is required.';
    if (code === 'reserved') return t.r25CatErrReserved || 'This name is reserved.';
    if (code === 'duplicate') return t.r25CatErrDuplicate || 'A category with this name already exists.';
    return '';
  }

  function addCategory() {
    const err = validateCategoryName(newName, categories);
    if (err) {
      createError = errorMessage(err);
      return;
    }
    const clean = newName.trim();
    const next = [...categories, clean];
    onUpdateCategories(next);
    newName = '';
    createError = '';
    onNotify?.(`${clean}`, 'ok');
  }

  async function saveRename() {
    const err = validateCategoryName(editingNew, categories, editingOld);
    if (err) {
      editError = errorMessage(err);
      return;
    }
    const clean = editingNew.trim();
    if (clean === editingOld) {
      editingOld = '';
      editError = '';
      return;
    }
    busy = true;
    try {
      await invoke('rename_library_category', { oldName: editingOld, newName: clean });
      const next = categories.map((c) => (c === editingOld ? clean : c));
      onUpdateCategories(next);
      await onRefreshLibrary?.();
      editingOld = '';
      editError = '';
      onNotify?.(clean, 'ok');
    } catch (e) {
      editError = typeof e === 'string' ? e : 'Error';
    } finally {
      busy = false;
    }
  }

  async function confirmDelete() {
    if (!pendingDelete || busy) return;
    const target = pendingDelete;
    busy = true;
    try {
      await invoke('delete_library_category', { name: target });
      onUpdateCategories(categories.filter((c) => c !== target));
      await onRefreshLibrary?.();
      pendingDelete = null;
      onNotify?.(target, 'info');
    } catch (e) {
      onNotify?.(String(e), 'err');
    } finally {
      busy = false;
    }
  }

  function move(idx: number, delta: -1 | 1) {
    const tgt = idx + delta;
    if (tgt < 0 || tgt >= categories.length) return;
    const next = [...categories];
    [next[idx], next[tgt]] = [next[tgt], next[idx]];
    onUpdateCategories(next);
  }
</script>

<svelte:window onkeydown={(e) => { if (e.key === 'Escape') { pendingDelete = null; editingOld = ''; editError = ''; } }} />

<section class="surface-card r25-cat-root" data-testid="categories-view" aria-label={t.categories || 'Categories'}>
  <div class="r25-cat-head">
    <h3 style="margin:0">{t.categories || 'Categories'} ({categories.length})</h3>
    <div class="r25-cat-add">
      <input
        class="nox-input"
        dir="auto"
        style="height:36px;min-width:190px"
        placeholder={t.r25CatNewPlaceholder || 'New category...'}
        bind:value={newName}
        oninput={() => (createError = '')}
        onkeydown={(e) => e.key === 'Enter' && addCategory()}
      />
      <button type="button" class="btn btn-primary btn-sm" onclick={addCategory}>
        <Icon name="plus" size={15} /> <span>{t.r25Add || 'Add'}</span>
      </button>
    </div>
  </div>
  {#if createError}
    <div class="r25-cat-err" role="alert">{createError}</div>
  {/if}

  <div class="chapter-list">
    {#each categories as cat, idx (cat)}
      {@const count = libraryItems.filter((it) => (it.category || 'Default') === cat).length}
      {@const isDefault = cat.trim().toLowerCase() === 'default'}
      <div class="chapter-row r25-cat-row">
        {#if editingOld === cat}
          <div style="flex:1;display:flex;flex-direction:column;gap:4px">
            <div style="display:flex;gap:8px;align-items:center">
              <input
                class="nox-input"
                dir="auto"
                style="flex:1;height:34px"
                bind:value={editingNew}
                oninput={() => (editError = '')}
                onkeydown={(e) => e.key === 'Enter' && void saveRename()}
              />
              <button type="button" class="btn btn-primary btn-sm" disabled={busy} onclick={() => void saveRename()}>{t.save || 'Save'}</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => { editingOld = ''; editError = ''; }}>{t.cancel || 'Cancel'}</button>
            </div>
            {#if editError}<span class="r25-cat-err" role="alert">{editError}</span>{/if}
          </div>
        {:else}
          <span class="r25-cat-name" dir="auto">{isDefault ? (t.apDefaultBadge || 'Default') : cat}</span>
          <span class="count-pill">{count}</span>
          <button type="button" class="icon-btn" aria-label="Move up" disabled={idx === 0} onclick={() => move(idx, -1)}>
            <Icon name="arrowUp" size={16} />
          </button>
          <button type="button" class="icon-btn" aria-label="Move down" disabled={idx === categories.length - 1} onclick={() => move(idx, 1)}>
            <Icon name="arrowDown" size={16} />
          </button>
          {#if !isDefault}
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => { editingOld = cat; editingNew = cat; editError = ''; }}>
              {t.r25Rename || 'Rename'}
            </button>
            <button type="button" class="icon-btn" aria-label={t.remove || 'Remove'} onclick={() => (pendingDelete = cat)}>
              <Icon name="trash" size={16} />
            </button>
          {:else}
            <span class="r25-cat-default-tag">{t.apDefaultBadge || 'Default'}</span>
          {/if}
        {/if}
      </div>
    {/each}
  </div>
</section>

{#if pendingDelete}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget && !busy) pendingDelete = null; }}>
    <div class="modal-card" style="max-width:420px">
      <div class="modal-head">
        <h3>{t.remove || 'Remove'}</h3>
        <button type="button" class="icon-btn" aria-label={t.close || 'Close'} onclick={() => (pendingDelete = null)}>
          <Icon name="close" size={16} />
        </button>
      </div>
      <p dir="auto" style="margin:0;color:var(--text-dim);font-size:0.9rem">
        {t.r25CatDeleteConfirm || 'Delete this category? Entries will be moved back to Default.'} ({pendingDelete})
      </p>
      <div style="display:flex;justify-content:flex-end;gap:8px">
        <button type="button" class="btn btn-ghost btn-sm" disabled={busy} onclick={() => (pendingDelete = null)}>{t.cancel || 'Cancel'}</button>
        <button type="button" class="btn btn-danger btn-sm" disabled={busy} onclick={() => void confirmDelete()}>{t.remove || 'Remove'}</button>
      </div>
    </div>
  </div>
{/if}

<style>
  .r25-cat-root { display: flex; flex-direction: column; gap: 12px; padding: 18px; margin-bottom: var(--nox-nav-clearance, 96px); }
  .r25-cat-head { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
  .r25-cat-add { display: flex; gap: 8px; flex-wrap: wrap; }
  .r25-cat-row { gap: 10px; align-items: center; }
  .r25-cat-name { flex: 1; font-weight: 600; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .r25-cat-err { color: var(--danger, #f87171); font-size: 0.8rem; }
  .r25-cat-default-tag { min-width: 96px; text-align: center; font-size: 0.72rem; color: var(--text-dim); font-weight: 600; }
</style>
