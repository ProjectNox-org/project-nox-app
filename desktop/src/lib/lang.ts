export function canonicalizeLang(raw: string): string {
  const clean = (raw || '').trim().replace(/_/g, '-');
  if (!clean) return 'all';
  const lo = clean.toLowerCase();
  if (lo === 'pt-br' || lo === 'pt-brasil' || lo === 'ptbr') return 'pt-BR';
  if (lo === 'pt-pt') return 'pt-PT';
  if (lo === 'pt') return 'pt';
  if (lo === 'zh-cn' || lo === 'zh-hans' || lo === 'zh-sg') return 'zh-CN';
  if (lo === 'zh-tw' || lo === 'zh-hant' || lo === 'zh-hk') return 'zh-TW';
  if (lo === 'en-us' || lo === 'en-gb' || lo === 'en') return 'en';
  if (lo === 'es-419' || lo === 'es-la') return 'es-419';
  if (lo === 'es-es') return 'es';
  if (lo === 'in') return 'id';
  if (lo === 'multi' || lo === 'all' || lo === 'other') return 'all';
  return lo;
}

const LANG_NAMES: Record<string, string> = {
  all: 'Multi',
  'pt-BR': 'Português (Brasil)',
  'pt-PT': 'Português (Portugal)',
  pt: 'Português',
  en: 'English',
  es: 'Español',
  'es-419': 'Español (Latinoamérica)',
  fr: 'Français',
  de: 'Deutsch',
  it: 'Italiano',
  ja: '日本語',
  ko: '한국어',
  'zh-CN': '中文 (简体)',
  'zh-TW': '中文 (繁體)',
  ru: 'Русский',
  uk: 'Українська',
  ar: 'العربية',
  fa: 'فارسی',
  tr: 'Türkçe',
  pl: 'Polski',
  id: 'Bahasa Indonesia',
  vi: 'Tiếng Việt',
  th: 'ไทย',
  hi: 'हिन्दी',
  bg: 'Български',
  nl: 'Nederlands',
  cs: 'Čeština',
  hu: 'Magyar',
  ro: 'Română',
  sv: 'Svenska',
};

const LANG_CODES_BADGE: Record<string, string> = {
  all: 'MULTI',
  'pt-BR': 'PT-BR',
  'pt-PT': 'PT-PT',
  pt: 'PT',
  en: 'EN',
  es: 'ES',
  'es-419': 'ES-419',
  fr: 'FR',
  de: 'DE',
  it: 'IT',
  ja: 'JA',
  ko: 'KO',
  'zh-CN': 'ZH-CN',
  'zh-TW': 'ZH-TW',
  ru: 'RU',
  uk: 'UK',
  ar: 'AR',
  fa: 'FA',
  tr: 'TR',
  pl: 'PL',
  id: 'ID',
  vi: 'VI',
  th: 'TH',
  hi: 'HI',
  bg: 'BG',
  nl: 'NL',
  cs: 'CS',
  hu: 'HU',
  ro: 'RO',
  sv: 'SV',
};

export function langDisplayName(code: string): string {
  const c = canonicalizeLang(code);
  return LANG_NAMES[c] ?? c.toUpperCase();
}

export function langBadge(code: string): string {
  const c = canonicalizeLang(code);
  return LANG_CODES_BADGE[c] ?? c.toUpperCase();
}

/**
 * Formats selected extension language chips using standard ISO/BCP-47 language codes
 * (never country codes like BR/JP/KR/UA). Deduplicates redundant 'pt' when 'pt-BR' is already selected.
 */
export function formatSelectedLangsBadge(enabledLangs: string[]): string {
  if (Array.isArray(enabledLangs) && enabledLangs.includes('*')) return 'TODOS';
  const normalized = Array.from(new Set(enabledLangs.map(canonicalizeLang).filter(Boolean)));
  if (normalized.length === 0) return 'MULTI';
  const hasPtBr = normalized.includes('pt-BR');
  const hasPtPt = normalized.includes('pt-PT');
  const deduped = normalized.filter((c) => {
    if (c === 'pt' && hasPtBr && !hasPtPt) return false;
    return true;
  });
  const badges = deduped.map(langBadge);
  if (badges.length <= 3) return badges.join(' · ');
  return `${badges.slice(0, 2).join(' · ')} +${badges.length - 2}`;
}

/**
 * Returns default enabled extension languages for a clean install based on user app locale.
 * NEVER picks an arbitrary language alphabetically (e.g., never "bg"!).
 */
export function defaultEnabledExtLangs(appLocale: string): string[] {
  const c = canonicalizeLang(appLocale);
  if (c === 'pt-BR') return ['pt-BR'];
  if (c === 'pt-PT') return ['pt-PT'];
  if (c === 'pt') return ['pt'];
  if (c === 'es') return ['es'];
  if (c === 'zh-CN') return ['zh-CN'];
  if (c === 'zh-TW') return ['zh-TW'];
  return [c];
}

/**
 * Checks whether an extension language matches any enabled language filter (with PT-BR aliases).
 */
export function extMatchesEnabledLangs(extLang: string, enabledLangs: string[]): boolean {
  if (!Array.isArray(enabledLangs) || enabledLangs.length === 0) return true;
  if (enabledLangs.includes('*')) return true;
  const norm = canonicalizeLang(extLang);
  const canonEnabled = enabledLangs.map(canonicalizeLang);
  if (canonEnabled.includes(norm)) return true;
  // Alias handling: pt-BR matches generic pt when user enabled Brazilian Portuguese
  if ((norm === 'pt' || norm === 'pt-BR') && (canonEnabled.includes('pt-BR') || canonEnabled.includes('pt'))) {
    return true;
  }
  return false;
}
