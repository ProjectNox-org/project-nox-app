// R21: Cover resolution selection & finite fallback state machine (zero infinite retries).
// Handles both Linux (noxcover://localhost/<k>) and Windows WebView2 (http://noxcover.localhost/<k>) URIs.

export const FULL_RES_PIXEL_THRESHOLD = 360;

export function stripCoverQuery(url: string): string {
  const s = String(url || '').trim();
  if (!s) return '';
  const q = s.indexOf('?');
  const h = s.indexOf('#');
  let cut = s.length;
  if (q >= 0 && q < cut) cut = q;
  if (h >= 0 && h < cut) cut = h;
  return s.slice(0, cut);
}

/**
 * Picks the canonical cover source for WorkDetail & Lightbox:
 * - User custom cover ALWAYS wins when `hasCustomCover` is true.
 * - Otherwise prefer the latest `thumbnailUrl` (possibly upgraded from detail fetch),
 *   then `coverUrl`, and fall back to `originalCoverUrl` only when newer fields are absent.
 */
export function selectWorkDetailCoverSource(work: any): string {
  if (!work) return '';
  if (work.hasCustomCover && work.coverUrl) return String(work.coverUrl);
  return String(work.thumbnailUrl || work.coverUrl || work.originalCoverUrl || '');
}

export function rewriteThumbToCoverUrl(url: string): string {
  return String(url || '')
    .replace('noxthumb://localhost/', 'noxcover://localhost/')
    .replace('noxthumb.localhost/', 'noxcover.localhost/')
    .replace(/^noxthumb:\/\//i, 'noxcover://');
}

export function isPlatformCoverUri(url: string): boolean {
  const s = String(url || '');
  return s.startsWith('noxcover://localhost/') || s.startsWith('noxcover://') || s.includes('noxcover.localhost/');
}

export function isPlatformThumbUri(url: string): boolean {
  const s = String(url || '');
  return s.startsWith('noxthumb://localhost/') || s.startsWith('noxthumb://') || s.includes('noxthumb.localhost/');
}

/**
 * Promotes grid/card covers to full-res `noxcover://` whenever the rendered physical
 * pixel width exceeds `FULL_RES_PIXEL_THRESHOLD` (e.g., 1-3 manual cols on 1440p/4K or 150-200% scale).
 */
export function shouldUseFullResCover(cardCssWidth: number, dpr = 1, uiScale = 1): boolean {
  const w = Number.isFinite(cardCssWidth) && cardCssWidth > 0 ? cardCssWidth : 0;
  const d = Number.isFinite(dpr) && dpr > 0 ? dpr : 1;
  const s = Number.isFinite(uiScale) && uiScale > 0 ? uiScale : 1;
  return w * d * s > FULL_RES_PIXEL_THRESHOLD;
}

export type CoverFallbackStep = 'none' | 'try_full' | 'try_original' | 'give_up';

export interface CoverFallbackState {
  triedThumb: boolean;
  triedFull: boolean;
  triedOriginal: boolean;
}

/**
 * Finite state machine for cover errors:
 *   thumb -> full -> originalCoverUrl (if HTTP and different) -> give_up
 * Guarantees at most 1 transition per level and zero infinite retry loops.
 */
export function resolveNextCoverFallback(
  state: CoverFallbackState,
  rawUrl: string,
  originalCoverUrl: string | null | undefined,
  currentlyThumb: boolean,
): { step: CoverFallbackStep; nextState: CoverFallbackState; targetUrl: string } {
  const raw = String(rawUrl || '').trim();
  const orig = String(originalCoverUrl || '').trim();
  const nextState: CoverFallbackState = { ...state };

  if (currentlyThumb) {
    nextState.triedThumb = true;
    if (!nextState.triedFull && raw) {
      nextState.triedFull = true;
      return {
        step: 'try_full',
        nextState,
        targetUrl: isPlatformThumbUri(raw) ? rewriteThumbToCoverUrl(raw) : raw,
      };
    }
  } else {
    nextState.triedFull = true;
  }

  if (
    !nextState.triedOriginal &&
    orig &&
    /^https?:\/\//i.test(orig) &&
    orig !== raw
  ) {
    nextState.triedOriginal = true;
    return { step: 'try_original', nextState, targetUrl: orig };
  }

  return { step: 'give_up', nextState, targetUrl: '' };
}
