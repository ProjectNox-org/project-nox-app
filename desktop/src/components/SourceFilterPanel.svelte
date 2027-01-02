<script lang="ts">
  import Icon from './Icon.svelte';
  import NoxSelect from './ui/NoxSelect.svelte';
  import {
    cloneFilters,
    nextTriState,
    resetFiltersToDefault,
    type SourceFilterItem,
  } from '../lib/sourceFilters';

  interface Props {
    open: boolean;
    filters: SourceFilterItem[];
    defaultFilters: SourceFilterItem[];
    onApply: (next: SourceFilterItem[]) => void;
    onCancel: () => void;
    onSaveFilter?: (next: SourceFilterItem[]) => void;
  }

  let { open, filters, defaultFilters, onApply, onCancel, onSaveFilter }: Props = $props();

  let draft = $state<SourceFilterItem[]>([]);
  let expandedGroups = $state<Record<string, boolean>>({});

  $effect(() => {
    if (open) {
      draft = cloneFilters(filters);
    }
  });

  function toggleGroup(key: string) {
    expandedGroups = { ...expandedGroups, [key]: !expandedGroups[key] };
  }

  function updateItem(list: SourceFilterItem[], idx: number, patch: Partial<SourceFilterItem>): SourceFilterItem[] {
    return list.map((item, i) => (i === idx ? { ...item, ...patch } : item));
  }

  function updateGroupChild(
    list: SourceFilterItem[],
    groupIdx: number,
    childIdx: number,
    patch: Partial<SourceFilterItem>,
  ): SourceFilterItem[] {
    return list.map((item, i) => {
      if (i !== groupIdx || !Array.isArray(item.children)) return item;
      return { ...item, children: updateItem(item.children, childIdx, patch) };
    });
  }

  function toggleSort(list: SourceFilterItem[], idx: number, optIdx: number) {
    const cur = list[idx]?.state;
    const asc = cur && Number(cur.index) === optIdx ? !cur.ascending : true;
    draft = updateItem(list, idx, { state: { index: optIdx, ascending: asc } });
  }

  function triLabel(state: number): string {
    if (state === 1) return 'Incluir';
    if (state === 2) return 'Excluir';
    return 'Ignorar';
  }

  function handleReset() {
    draft = resetFiltersToDefault(defaultFilters.length > 0 ? defaultFilters : filters);
  }
</script>

{#if open}
  <div
    class="surface-card sfp-panel"
    role="region"
    aria-label="Filtros da fonte"
    data-testid="source-filter-panel"
  >
    <div class="sfp-head">
      <strong>Filtros da fonte</strong>
      <div class="sfp-actions">
        <button type="button" class="btn btn-ghost btn-sm" data-testid="source-filter-reset" onclick={handleReset}>
          Redefinir
        </button>
        {#if onSaveFilter}
          <button
            type="button"
            class="btn btn-tonal btn-sm"
            data-testid="source-filter-save"
            onclick={() => onSaveFilter?.(cloneFilters(draft))}
          >
            <Icon name="label" size={14} /> <span>Salvar filtro</span>
          </button>
        {/if}
        <button type="button" class="btn btn-ghost btn-sm" data-testid="source-filter-cancel" onclick={onCancel}>
          Cancelar
        </button>
        <button
          type="button"
          class="btn btn-primary btn-sm"
          data-testid="source-filter-apply"
          onclick={() => onApply(cloneFilters(draft))}
        >
          Aplicar
        </button>
      </div>
    </div>

    <div class="sfp-body">
      {#each draft as flt, idx (`${flt.type}:${flt.key || flt.name}:${idx}`)}
        {#if flt.type === 'header'}
          <div class="sfp-header">{flt.name}</div>
        {:else if flt.type === 'separator'}
          <hr class="sfp-sep" />
        {:else if flt.type === 'checkbox'}
          <label class="sfp-check">
            <input
              type="checkbox"
              checked={Boolean(flt.state)}
              onchange={(e) => { draft = updateItem(draft, idx, { state: (e.currentTarget as HTMLInputElement).checked }); }}
            />
            <span>{flt.name}</span>
          </label>
        {:else if flt.type === 'switch'}
          <div class="sfp-row">
            <span>{flt.name}</span>
            <button
              type="button"
              role="switch"
              aria-checked={Boolean(flt.state)}
              aria-label={flt.name}
              class="nox-switch"
              class:on={Boolean(flt.state)}
              onclick={() => { draft = updateItem(draft, idx, { state: !flt.state }); }}
            ></button>
          </div>
        {:else if flt.type === 'tristate'}
          {@const st = Number(flt.state ?? 0)}
          <button
            type="button"
            class="sfp-tristate"
            class:inc={st === 1}
            class:exc={st === 2}
            onclick={() => { draft = updateItem(draft, idx, { state: nextTriState(st) }); }}
          >
            <span class="sfp-tri-box">{st === 1 ? '✓' : st === 2 ? '✕' : ''}</span>
            <span class="sfp-tri-name">{flt.name}</span>
            <span class="sfp-tri-tag">{triLabel(st)}</span>
          </button>
        {:else if flt.type === 'radio' && Array.isArray(flt.values)}
          <fieldset class="sfp-fieldset">
            <legend>{flt.name}</legend>
            <div class="sfp-chip-grid">
              {#each flt.values as opt, oi}
                <label class="sfp-radio">
                  <input
                    type="radio"
                    name={`sfp-radio-${idx}`}
                    checked={Number(flt.state ?? 0) === oi}
                    onchange={() => { draft = updateItem(draft, idx, { state: oi }); }}
                  />
                  <span>{opt}</span>
                </label>
              {/each}
            </div>
          </fieldset>
        {:else if flt.type === 'multi_select' && Array.isArray(flt.values)}
          {@const selected = Array.isArray(flt.state) ? flt.state.map(String) : []}
          <div class="sfp-fieldset">
            <div class="sfp-label">{flt.name}</div>
            <div class="sfp-chip-grid">
              {#each flt.values as opt}
                {@const isOn = selected.includes(opt)}
                <button
                  type="button"
                  class="chip"
                  class:active={isOn}
                  onclick={() => {
                    const next = isOn ? selected.filter((x) => x !== opt) : [...selected, opt];
                    draft = updateItem(draft, idx, { state: next });
                  }}
                >{opt}</button>
              {/each}
            </div>
          </div>
        {:else if flt.type === 'select' && Array.isArray(flt.values)}
          <div class="sfp-row">
            <span class="sfp-label">{flt.name}</span>
            <NoxSelect
              compact={true}
              minWidth="160px"
              ariaLabel={flt.name}
              value={Number(flt.state ?? 0)}
              options={flt.values.map((opt, oi) => ({ value: oi, label: opt }))}
              onchange={(v) => { draft = updateItem(draft, idx, { state: Number(v) }); }}
            />
          </div>
        {:else if flt.type === 'text'}
          <label class="sfp-row">
            <span class="sfp-label">{flt.name}</span>
            <input
              type="text"
              class="nox-input sfp-input"
              placeholder={flt.placeholder || flt.name}
              value={flt.state ?? ''}
              oninput={(e) => { draft = updateItem(draft, idx, { state: (e.currentTarget as HTMLInputElement).value }); }}
            />
          </label>
        {:else if flt.type === 'number'}
          <label class="sfp-row">
            <span class="sfp-label">{flt.name}</span>
            <input
              type="number"
              class="nox-input sfp-input"
              min={flt.min}
              max={flt.max}
              step={flt.step ?? 1}
              value={flt.state ?? ''}
              oninput={(e) => { draft = updateItem(draft, idx, { state: (e.currentTarget as HTMLInputElement).value }); }}
            />
          </label>
        {:else if flt.type === 'sort' && Array.isArray(flt.values)}
          {@const gKey = `sort:${idx}`}
          <div class="sfp-group">
            <button type="button" class="sfp-group-toggle" onclick={() => toggleGroup(gKey)}>
              <span>{flt.name}</span>
              <Icon name={expandedGroups[gKey] ? 'arrowUp' : 'arrowDown'} size={16} />
            </button>
            {#if expandedGroups[gKey] !== false}
              <div class="sfp-sort-list">
                {#each flt.values as opt, oi}
                  {@const active = flt.state != null && Number(flt.state.index) === oi}
                  <button
                    type="button"
                    class="sfp-sort-item"
                    class:active
                    onclick={() => toggleSort(draft, idx, oi)}
                  >
                    <span>{opt}</span>
                    {#if active}
                      <span class="sfp-sort-dir">{flt.state.ascending ? '↑' : '↓'}</span>
                    {/if}
                  </button>
                {/each}
              </div>
            {/if}
          </div>
        {:else if flt.type === 'group' && Array.isArray(flt.children)}
          {@const gKey = `grp:${idx}`}
          <div class="sfp-group">
            <button type="button" class="sfp-group-toggle" onclick={() => toggleGroup(gKey)}>
              <span>{flt.name} ({flt.children.length})</span>
              <Icon name={expandedGroups[gKey] ? 'arrowUp' : 'arrowDown'} size={16} />
            </button>
            {#if expandedGroups[gKey]}
              <div class="sfp-group-children">
                {#each flt.children as ch, cIdx (`${ch.type}:${ch.key || ch.name}:${cIdx}`)}
                  {#if ch.type === 'checkbox'}
                    <label class="sfp-check">
                      <input
                        type="checkbox"
                        checked={Boolean(ch.state)}
                        onchange={(e) => {
                          draft = updateGroupChild(draft, idx, cIdx, { state: (e.currentTarget as HTMLInputElement).checked });
                        }}
                      />
                      <span>{ch.name}</span>
                    </label>
                  {:else if ch.type === 'tristate'}
                    {@const st = Number(ch.state ?? 0)}
                    <button
                      type="button"
                      class="sfp-tristate"
                      class:inc={st === 1}
                      class:exc={st === 2}
                      onclick={() => {
                        draft = updateGroupChild(draft, idx, cIdx, { state: nextTriState(st) });
                      }}
                    >
                      <span class="sfp-tri-box">{st === 1 ? '✓' : st === 2 ? '✕' : ''}</span>
                      <span class="sfp-tri-name">{ch.name}</span>
                      <span class="sfp-tri-tag">{triLabel(st)}</span>
                    </button>
                  {:else if ch.type === 'switch'}
                    <div class="sfp-row">
                      <span>{ch.name}</span>
                      <button
                        type="button"
                        role="switch"
                        aria-checked={Boolean(ch.state)}
                        aria-label={ch.name}
                        class="nox-switch"
                        class:on={Boolean(ch.state)}
                        onclick={() => { draft = updateGroupChild(draft, idx, cIdx, { state: !ch.state }); }}
                      ></button>
                    </div>
                  {:else if ch.type === 'select' && Array.isArray(ch.values)}
                    <div class="sfp-row">
                      <span class="sfp-label">{ch.name}</span>
                      <NoxSelect
                        compact={true}
                        minWidth="140px"
                        ariaLabel={ch.name}
                        value={Number(ch.state ?? 0)}
                        options={ch.values.map((opt, oi) => ({ value: oi, label: opt }))}
                        onchange={(v) => { draft = updateGroupChild(draft, idx, cIdx, { state: Number(v) }); }}
                      />
                    </div>
                  {:else if ch.type === 'text' || ch.type === 'number'}
                    <label class="sfp-row">
                      <span class="sfp-label">{ch.name}</span>
                      <input
                        type={ch.type === 'number' ? 'number' : 'text'}
                        class="nox-input sfp-input"
                        value={ch.state ?? ''}
                        oninput={(e) => {
                          draft = updateGroupChild(draft, idx, cIdx, { state: (e.currentTarget as HTMLInputElement).value });
                        }}
                      />
                    </label>
                  {:else if ch.type === 'separator'}
                    <hr class="sfp-sep" />
                  {:else if ch.type === 'header'}
                    <div class="sfp-header">{ch.name}</div>
                  {/if}
                {/each}
              </div>
            {/if}
          </div>
        {/if}
      {/each}
    </div>
  </div>
{/if}

<style>
  .sfp-panel {
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 14px;
    margin-bottom: 14px;
  }
  .sfp-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
    padding-bottom: 8px;
    border-bottom: 1px solid var(--outline-variant);
  }
  .sfp-actions {
    display: flex;
    gap: 6px;
    flex-wrap: wrap;
    align-items: center;
  }
  .sfp-body {
    display: flex;
    flex-direction: column;
    gap: 10px;
    max-height: 360px;
    overflow-y: auto;
    padding-inline-end: 4px;
  }
  .sfp-header {
    font-size: 0.78rem;
    font-weight: 800;
    letter-spacing: 0.04em;
    text-transform: uppercase;
    color: var(--accent);
    margin-top: 4px;
  }
  .sfp-sep {
    border: none;
    border-top: 1px solid var(--outline-variant);
    margin: 2px 0;
  }
  .sfp-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
    font-size: 0.88rem;
  }
  .sfp-label {
    font-weight: 550;
  }
  .sfp-input {
    height: 32px;
    min-width: 160px;
    max-width: 280px;
  }
  .sfp-check, .sfp-radio {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    font-size: 0.86rem;
    cursor: pointer;
  }
  .sfp-fieldset {
    border: 1px solid var(--outline-variant);
    border-radius: 10px;
    padding: 8px 12px;
    margin: 0;
  }
  .sfp-fieldset legend {
    font-size: 0.8rem;
    color: var(--text-dim);
    padding: 0 4px;
  }
  .sfp-chip-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    margin-top: 4px;
  }
  .sfp-group {
    border: 1px solid var(--outline-variant);
    border-radius: 12px;
    overflow: hidden;
  }
  .sfp-group-toggle {
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    padding: 9px 12px;
    background: var(--surface-high);
    color: var(--text);
    border: none;
    font-size: 0.88rem;
    font-weight: 650;
    cursor: pointer;
    text-align: start;
  }
  .sfp-group-children {
    padding: 10px 12px;
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(170px, 1fr));
    gap: 8px;
  }
  .sfp-sort-list {
    padding: 6px;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .sfp-sort-item {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 7px 10px;
    border-radius: 8px;
    border: 1px solid transparent;
    background: transparent;
    color: var(--text);
    font-size: 0.86rem;
    cursor: pointer;
    text-align: start;
  }
  .sfp-sort-item:hover {
    background: var(--surface-high);
  }
  .sfp-sort-item.active {
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.22);
    border-color: rgba(var(--primary-rgb, 147, 51, 234), 0.45);
    color: var(--accent);
    font-weight: 650;
  }
  .sfp-sort-dir {
    font-weight: 800;
  }
  .sfp-tristate {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 6px 10px;
    border-radius: 8px;
    border: 1px solid var(--outline-variant);
    background: transparent;
    color: var(--text);
    font-size: 0.84rem;
    cursor: pointer;
    text-align: start;
  }
  .sfp-tristate.inc {
    border-color: rgba(74, 222, 128, 0.55);
    background: rgba(74, 222, 128, 0.12);
  }
  .sfp-tristate.exc {
    border-color: rgba(248, 113, 113, 0.55);
    background: rgba(248, 113, 113, 0.12);
  }
  .sfp-tri-box {
    width: 18px;
    height: 18px;
    border-radius: 4px;
    border: 1px solid var(--outline-variant);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-size: 0.72rem;
    font-weight: 800;
    flex-shrink: 0;
  }
  .sfp-tri-name {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .sfp-tri-tag {
    font-size: 0.7rem;
    color: var(--text-dim);
    flex-shrink: 0;
  }
</style>
