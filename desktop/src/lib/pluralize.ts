export function selectPluralCategory(count: number, locale = 'pt-BR'): Intl.LDMLPluralRule {
  const safeCount = Math.abs(Number.isFinite(count) ? Math.trunc(count) : 0);
  const lang = (locale || 'pt-BR').toLowerCase().split(/[-_]/)[0];
  // In CLDR Portuguese classifies 0 as `one` (e.g. "0 loja"), whereas UI labels read "0 lojas".
  if (safeCount === 0 && lang === 'pt') {
    return 'other';
  }
  try {
    return new Intl.PluralRules(locale || 'pt-BR').select(safeCount);
  } catch {
    return safeCount === 1 ? 'one' : 'other';
  }
}

export function formatCount(
  count: number,
  singular: string,
  plural: string,
  locale = 'pt-BR',
): string {
  const safeCount = Number.isFinite(count) ? Math.trunc(count) : 0;
  const cat = selectPluralCategory(safeCount, locale);
  return `${safeCount} ${cat === 'one' ? singular : plural}`;
}
