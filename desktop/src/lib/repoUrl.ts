/**
 * R22 — Repository URL validation, duplicate check, credential redaction, and batch import parser.
 * Strictly preserves existing percent-encoding (%20, Unicode paths, query params) per PR #116.
 */

export interface RepoUrlValidation {
  ok: boolean;
  normalized: string;
  duplicate: boolean;
  error?: string;
}

/**
 * Strips trailing slashes while preserving %xx percent-encoding verbatim (never decodes/re-encodes).
 */
export function repoUrlDedupeKey(raw: string): string {
  const trimmed = (raw || '').trim();
  if (!trimmed) return '';
  const hashIdx = trimmed.indexOf('#');
  const noHash = hashIdx >= 0 ? trimmed.slice(0, hashIdx) : trimmed;
  const qIdx = noHash.indexOf('?');
  const rawBase = qIdx >= 0 ? noHash.slice(0, qIdx) : noHash;
  const query = qIdx >= 0 ? noHash.slice(qIdx) : '';
  const schemeSep = rawBase.indexOf('://');
  if (schemeSep > 0) {
    const scheme = rawBase.slice(0, schemeSep).toLowerCase();
    const rest = rawBase.slice(schemeSep + 3);
    const pathSep = rest.indexOf('/');
    const base = pathSep >= 0
      ? `${scheme}://${rest.slice(0, pathSep).toLowerCase()}${rest.slice(pathSep).replace(/\/+$/, '')}`
      : `${scheme}://${rest.toLowerCase()}`;
    return `${base}${query}`;
  }
  return `${rawBase.replace(/\/+$/, '')}${query}`;
}

export function redactRepoUrl(raw: string): string {
  const trimmed = (raw || '').trim();
  if (!trimmed) return '';
  try {
    const parsed = new URL(trimmed);
    const port = parsed.port ? `:${parsed.port}` : '';
    return `${parsed.protocol}//${parsed.hostname}${port}${parsed.pathname}`;
  } catch {
    return trimmed
      .replace(/\/\/[^@/\s]+@/, '//[redacted]@')
      .replace(/\?.*$/, '')
      .replace(/#.*$/, '');
  }
}

export function validateRepoUrlClient(
  raw: string,
  existingUrls: string[] = [],
  ignoreUrl?: string,
): RepoUrlValidation {
  const trimmed = (raw || '').trim();
  if (!trimmed) {
    return { ok: false, normalized: '', duplicate: false, error: 'Informe uma URL de repositório.' };
  }
  if (/[\s\u0000-\u001F\u007F]/.test(trimmed)) {
    return {
      ok: false,
      normalized: '',
      duplicate: false,
      error: 'A URL contém espaços ou caracteres de controle não permitidos. Use %20 em vez de espaço.',
    };
  }
  const schemeSep = trimmed.indexOf('://');
  if (schemeSep > 0) {
    const afterScheme = trimmed.slice(schemeSep + 3);
    const authority = afterScheme.split(/[/?#]/, 1)[0];
    if (!authority) {
      return { ok: false, normalized: '', duplicate: false, error: 'Host ausente na URL.' };
    }
  }
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return { ok: false, normalized: '', duplicate: false, error: 'URL inválida. Verifique o endereço completo.' };
  }
  if (parsed.protocol !== 'https:') {
    return {
      ok: false,
      normalized: '',
      duplicate: false,
      error: 'Por segurança, somente URLs HTTPS são permitidas.',
    };
  }
  if (!parsed.hostname) {
    return { ok: false, normalized: '', duplicate: false, error: 'Host ausente na URL.' };
  }
  if (parsed.username || parsed.password) {
    return {
      ok: false,
      normalized: '',
      duplicate: false,
      error: 'Não inclua usuário ou senha na URL do repositório.',
    };
  }

  // Keep raw trimmed URL to guarantee %xx percent-encoding is never double-encoded.
  const dedupeKey = repoUrlDedupeKey(trimmed);
  const ignoreKey = ignoreUrl ? repoUrlDedupeKey(ignoreUrl) : '';
  const isDuplicate = existingUrls.some((u) => {
    const k = repoUrlDedupeKey(u);
    return k === dedupeKey && k !== ignoreKey;
  });
  if (isDuplicate) {
    return {
      ok: false,
      normalized: trimmed,
      duplicate: true,
      error: 'Este repositório já está cadastrado.',
    };
  }
  return { ok: true, normalized: trimmed, duplicate: false };
}

export function parseRepoImportInput(raw: string): string[] {
  const trimmed = (raw || '').trim();
  if (!trimmed) return [];
  if (trimmed.startsWith('[') || trimmed.startsWith('{')) {
    try {
      const parsed = JSON.parse(trimmed);
      const list = Array.isArray(parsed)
        ? parsed
        : Array.isArray(parsed?.repos)
          ? parsed.repos
          : Array.isArray(parsed?.repositories)
            ? parsed.repositories
            : Array.isArray(parsed?.urls)
              ? parsed.urls
              : [];
      return list
        .map((entry: any) => (typeof entry === 'string' ? entry : entry?.url || entry?.indexUrl || ''))
        .map((s: string) => s.trim())
        .filter(Boolean);
    } catch {
      // Fallback to line-by-line parsing below
    }
  }
  return trimmed
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0 && !line.startsWith('#'));
}
