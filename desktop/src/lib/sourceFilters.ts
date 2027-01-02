/**
 * R22 — Recursive source filter schema, diffing, counting, and reset utilities.
 * Supports header, separator, checkbox, switch, radio, select, multi_select,
 * text, number, tristate (0=ignore, 1=include, 2=exclude), sort, and nested group.
 */

export interface SortFilterState {
  index: number;
  ascending: boolean;
}

export interface SourceFilterItem {
  index?: number;
  key?: string;
  name: string;
  type:
    | 'header'
    | 'separator'
    | 'checkbox'
    | 'switch'
    | 'radio'
    | 'select'
    | 'multi_select'
    | 'text'
    | 'number'
    | 'tristate'
    | 'sort'
    | 'group'
    | string;
  state?: any;
  values?: string[];
  children?: SourceFilterItem[];
  min?: number;
  max?: number;
  step?: number;
  placeholder?: string;
}

export function cloneFilters(list: SourceFilterItem[] | null | undefined): SourceFilterItem[] {
  if (!Array.isArray(list) || list.length === 0) return [];
  return JSON.parse(JSON.stringify(list));
}

export function isInteractiveFilter(f: SourceFilterItem): boolean {
  return f.type !== 'header' && f.type !== 'separator' && f.type !== 'unknown';
}

function stableStateEquals(type: string, a: any, b: any): boolean {
  if (type === 'sort') {
    if (a == null && b == null) return true;
    if (a == null || b == null) return false;
    return Number(a.index) === Number(b.index) && Boolean(a.ascending) === Boolean(b.ascending);
  }
  if (type === 'multi_select') {
    const la = Array.isArray(a) ? [...a].map(String).sort() : [];
    const lb = Array.isArray(b) ? [...b].map(String).sort() : [];
    return la.length === lb.length && la.every((v, i) => v === lb[i]);
  }
  if (type === 'checkbox' || type === 'switch') {
    return Boolean(a) === Boolean(b);
  }
  if (type === 'tristate' || type === 'select' || type === 'radio') {
    return Number(a ?? 0) === Number(b ?? 0);
  }
  if (type === 'text' || type === 'number') {
    return String(a ?? '') === String(b ?? '');
  }
  return JSON.stringify(a) === JSON.stringify(b);
}

export function countActiveFilters(
  current: SourceFilterItem[] | null | undefined,
  defaults: SourceFilterItem[] | null | undefined,
): number {
  if (!Array.isArray(current) || current.length === 0) return 0;
  const defs = Array.isArray(defaults) ? defaults : [];
  let count = 0;
  for (let i = 0; i < current.length; i++) {
    const cur = current[i];
    const def = defs[i];
    if (!cur || !isInteractiveFilter(cur)) continue;
    if (cur.type === 'group') {
      count += countActiveFilters(cur.children, def?.children);
    } else if (!def || !stableStateEquals(cur.type, cur.state, def.state)) {
      // Only count as active when differing from default, or when default absent and truthy/non-empty
      if (def) {
        count += 1;
      } else if (cur.type === 'checkbox' || cur.type === 'switch') {
        if (cur.state) count += 1;
      } else if (cur.type === 'tristate' || cur.type === 'select' || cur.type === 'radio') {
        if (Number(cur.state ?? 0) !== 0) count += 1;
      } else if (cur.type === 'multi_select') {
        if (Array.isArray(cur.state) && cur.state.length > 0) count += 1;
      } else if (cur.type === 'sort') {
        if (cur.state != null) count += 1;
      } else if (String(cur.state ?? '').trim().length > 0) {
        count += 1;
      }
    }
  }
  return count;
}

export function hasActiveFilterChanges(
  current: SourceFilterItem[] | null | undefined,
  defaults: SourceFilterItem[] | null | undefined,
): boolean {
  return countActiveFilters(current, defaults) > 0;
}

export function countAvailableInteractiveFilters(list: SourceFilterItem[] | null | undefined): number {
  if (!Array.isArray(list)) return 0;
  let total = 0;
  for (const f of list) {
    if (!f || !isInteractiveFilter(f)) continue;
    if (f.type === 'group') {
      total += countAvailableInteractiveFilters(f.children);
    } else {
      total += 1;
    }
  }
  return total;
}

export function resetFiltersToDefault(defaults: SourceFilterItem[] | null | undefined): SourceFilterItem[] {
  return cloneFilters(defaults);
}

export function nextTriState(current: number | undefined): 0 | 1 | 2 {
  const n = Number(current ?? 0);
  if (n === 0) return 1;
  if (n === 1) return 2;
  return 0;
}
