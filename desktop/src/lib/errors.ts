export type FriendlyErrorKind =
  | 'compat'
  | 'conversion'
  | 'auth'
  | 'challenge'
  | 'http'
  | 'rate_limit'
  | 'not_found'
  | 'timeout'
  | 'network'
  | 'offline'
  | 'dns'
  | 'invalid_response'
  | 'unsupported_latest'
  | 'disabled'
  | 'cancelled'
  | 'repo_unavailable'
  | 'extension'
  | 'unknown';

export interface FriendlyError {
  kind: FriendlyErrorKind;
  title: string;
  message: string;
  technical: string;
}

export function sanitizeTechnical(raw: string): string {
  return String(raw || '')
    .replace(/https?:\/\/[^@\s/]+@/gi, 'https://[redacted]@')
    .replace(/^(authorization|set-cookie|cookie)\s*:\s*[^\r\n]+/gim, '$1: [redacted]')
    .replace(/\bbearer\s+[^\s,;"'&]+/gi, 'Bearer [redacted]')
    .replace(
      /([?&;])(secret|sig|auth|token|api[_-]?key|api[_-]?hash|password|senha|cookie|authorization|bearer)=([^&#\s"']*)/gi,
      '$1$2=[redacted]',
    )
    .replace(
      /("?\b(?:secret|sig|auth|token|api[_-]?key|api[_-]?hash|password|senha|cookie|set-cookie|authorization|bearer)\b"?)\s*([:=])\s*(?:"[^"]*"|'[^']*'|[^\s,;&"'\r\n}]*)/gi,
      (_m, key: string, sep: string) => (key.startsWith('"') ? `${key}${sep}"[redacted]"` : `${key}${sep}[redacted]`),
    )
    .replace(/^\s*at\s+[\w.$<>]+\([^\r\n]*\)\s*$/gm, '')
    .replace(/[\r\n]{3,}/g, '\n\n')
    .trim()
    .slice(0, 1200);
}

export function toFriendlyError(err: unknown): FriendlyError {
  const raw = sanitizeTechnical(err instanceof Error ? err.message : String(err ?? ''));
  const low = raw.toLowerCase();

  // 0. User cancellation
  if (
    low.includes('cancelada pelo usuário') ||
    low.includes('request cancelled') ||
    low.includes('canceled by user') ||
    low.includes('aborterror')
  ) {
    return {
      kind: 'cancelled',
      title: 'Operação cancelada',
      message: 'A solicitação foi cancelada antes de concluir.',
      technical: raw,
    };
  }

  // 0b. Source does not support Latest / Recentes
  if (
    low.includes('latest_not_supported') ||
    low.includes('does not support latest') ||
    low.includes('não suporta lista de recentes')
  ) {
    return {
      kind: 'unsupported_latest',
      title: 'Recentes indisponível nesta fonte',
      message: 'Esta fonte não oferece listagem de obras recentes. Use Populares ou Pesquisa.',
      technical: raw,
    };
  }

  // 0c. Disabled extension / source
  if (
    low.includes('extension disabled') ||
    low.includes('extensão desabilitada') ||
    low.includes('desativada')
  ) {
    return {
      kind: 'disabled',
      title: 'Extensão desabilitada',
      message: 'Ative esta extensão novamente para carregar o catálogo.',
      technical: raw,
    };
  }

  // 1. Check JVM compatibility / missing class / bytecode errors FIRST (NEVER misclassify as network!).
  // E.g. `NoClassDefFoundError: eu/kanade/tachiyomi/network/RequestsKt` contains the word "network".
  if (
    low.includes('noclassdeffounderror') ||
    low.includes('classnotfoundexception') ||
    low.includes('verifyerror') ||
    low.includes('incompatibleclasschangeerror') ||
    low.includes('nosuchmethoderror') ||
    low.includes('abstractmethoderror') ||
    low.includes('nosuchfielderror') ||
    low.includes('classcastexception') ||
    low.includes('unsupported_api') ||
    low.includes('keiyoushi runtime')
  ) {
    const isMissingClass = low.includes('noclassdeffounderror') || low.includes('classnotfoundexception');
    return {
      kind: 'compat',
      title: isMissingClass
        ? 'Classe de compatibilidade ausente'
        : 'Incompatibilidade interna do motor desktop',
      message: isMissingClass
        ? 'A extensão solicitou uma API Android ainda ausente na ponte JVM do desktop.'
        : 'Esta extensão usa um padrão de bytecode ou recurso ainda incompatível com o motor desktop.',
      technical: raw,
    };
  }

  // 2. Check DEX conversion / sandbox errors
  if (
    low.includes('conversão appcontainer falhou') ||
    low.includes('readonlyfilesystemexception') ||
    low.includes('fail-closed') ||
    low.includes('bubblewrap') ||
    low.includes('appcontainer')
  ) {
    return {
      kind: 'conversion',
      title: 'Falha na conversão ou isolamento da extensão',
      message: 'Não foi possível converter ou isolar o pacote da extensão com segurança neste dispositivo.',
      technical: raw,
    };
  }

  // 3. Authentication required
  if (
    low.includes('login') ||
    low.includes('senha') ||
    low.includes('password') ||
    low.includes('http 401') ||
    low.includes('http error 401') ||
    low.includes('unauthorized') ||
    low.includes('auth_or_challenge_required')
  ) {
    return {
      kind: 'auth',
      title: 'Autenticação necessária',
      message: 'Esta fonte exige login ou validação nas configurações/WebView antes de carregar este conteúdo.',
      technical: raw,
    };
  }

  // 4. Interactive verification (Cloudflare / Turnstile / challenge) vs plain HTTP 403
  if (
    low.includes('cloudflare') ||
    low.includes('turnstile') ||
    low.includes('verificação interativa') ||
    low.includes('challenge') ||
    low.includes('captcha') ||
    low.includes("app isn't in the foreground") ||
    low.includes('verification required') ||
    low.includes('http 503') ||
    low.includes('http error 503')
  ) {
    return {
      kind: 'challenge',
      title: 'Verificação interativa necessária',
      message: 'Este site pediu uma verificação de segurança. Clique em "Abrir WebView", conclua a verificação manualmente e recarregue.',
      technical: raw,
    };
  }

  // 5. Explicit HTTP status errors (403, 404, 429, 4xx, 5xx)
  const httpMatch = raw.match(/HTTP(?:\s+error)?\s+(\d{3})/i);
  if (httpMatch) {
    const code = Number(httpMatch[1]);
    if (code === 404) {
      return {
        kind: 'not_found',
        title: 'Conteúdo não encontrado (HTTP 404)',
        message: 'O endereço ou catálogo solicitado não existe mais ou foi movido na fonte.',
        technical: raw,
      };
    }
    if (code === 403) {
      return {
        kind: 'http',
        title: 'Acesso negado (HTTP 403)',
        message: 'A fonte bloqueou ou restringiu o acesso. Tente autenticar ou abrir a WebView.',
        technical: raw,
      };
    }
    if (code === 429) {
      return {
        kind: 'rate_limit',
        title: 'Muitas requisições (HTTP 429)',
        message: 'A fonte limitou temporariamente as consultas. Aguarde alguns instantes antes de tentar novamente.',
        technical: raw,
      };
    }
    if (code >= 500) {
      return {
        kind: 'http',
        title: `Servidor indisponível (HTTP ${code})`,
        message: 'O servidor externo da fonte retornou erro interno. Tente novamente mais tarde.',
        technical: raw,
      };
    }
    return {
      kind: 'http',
      title: `Erro HTTP ${code}`,
      message: 'A fonte recusou ou não conseguiu atender à solicitação.',
      technical: raw,
    };
  }

  // 6. Invalid / malformed response (HTML instead of JSON, parse error, etc.)
  if (
    low.includes('html/xml') ||
    low.includes('json inválido') ||
    low.includes('invalid json') ||
    low.includes('unexpected token') ||
    low.includes('resposta inválida') ||
    low.includes('formato inválido') ||
    low.includes('manifesto inválido')
  ) {
    return {
      kind: 'invalid_response',
      title: 'Resposta inválida da fonte',
      message: 'O servidor respondeu em um formato inesperado. Verifique a URL ou tente atualizar mais tarde.',
      technical: raw,
    };
  }

  // 7. Timeouts
  if (low.includes('timeout') || low.includes('timed out') || low.includes('deadline')) {
    return {
      kind: 'timeout',
      title: 'Tempo limite esgotado',
      message: 'A fonte demorou demais para responder. Verifique sua conexão ou tente novamente.',
      technical: raw,
    };
  }

  // 8. Offline / DNS / Network
  if (low.includes('offline') || (typeof navigator !== 'undefined' && navigator.onLine === false)) {
    return {
      kind: 'offline',
      title: 'Sem conexão com a internet',
      message: 'Você parece estar offline. Verifique sua rede e tente novamente.',
      technical: raw,
    };
  }

  if (
    low.includes('unknownhost') ||
    low.includes('name or service not known') ||
    low.includes('err_name_not_resolved') ||
    low.includes('dns')
  ) {
    return {
      kind: 'dns',
      title: 'Endereço não encontrado (DNS)',
      message: 'Não foi possível localizar o servidor da fonte. Verifique o endereço e a sua conexão.',
      technical: raw,
    };
  }

  if (low.includes('repositório') && (low.includes('indisponível') || low.includes('falha'))) {
    return {
      kind: 'repo_unavailable',
      title: 'Repositório indisponível',
      message: 'Não foi possível acessar o catálogo deste repositório agora. Tente novamente mais tarde.',
      technical: raw,
    };
  }

  if (
    low.includes('failed to connect') ||
    low.includes('connection refused') ||
    low.includes('connection reset') ||
    low.includes('no route to host') ||
    low.includes('sslexception') ||
    low.includes('sslhandshake') ||
    low.includes('eofexception') ||
    low.includes('error sending request')
  ) {
    return {
      kind: 'network',
      title: 'Fonte indisponível ou sem conexão',
      message: 'Não foi possível comunicar com o servidor da fonte agora. Verifique sua internet ou tente novamente.',
      technical: raw,
    };
  }

  // 9. Generic extension runtime error (never leak raw stack traces!)
  const firstLine = raw.split('\n')[0] || raw;
  if (low.includes('[bridge_error]') || low.includes('exception') || low.includes('\n\tat ')) {
    const cleaned = firstLine
      .replace(/^\[[A-Z_]+\]\s*/g, '')
      .replace(/^(java\.\S+Exception|IOException|IllegalStateException):\s*/i, '')
      .trim()
      .slice(0, 200);
    return {
      kind: 'extension',
      title: 'Falha reportada pela extensão',
      message: cleaned || 'A extensão encontrou um erro ao processar esta solicitação.',
      technical: raw,
    };
  }

  return {
    kind: 'unknown',
    title: 'Não foi possível concluir a ação',
    message: firstLine.replace(/^\[[A-Z_]+\]\s*/g, '').slice(0, 200) || 'Ocorreu um erro inesperado ao carregar os dados.',
    technical: raw,
  };
}
