import { invoke } from '@tauri-apps/api/core';

export const TRACKER_QUEUE_KEY = 'nox_tracker_pending_queue_v1';

export interface PendingTrackerPush {
  workKey: string;
  serviceId: string;
  remoteId: string;
  mediaType: 'manga' | 'anime' | 'novel' | 'streaming';
  status: string;
  progress: number;
  score: number | null;
  season?: number | null;
  episode?: number | null;
  queuedAt: string;
}

export function loadPendingTrackerQueue(): PendingTrackerPush[] {
  try {
    const raw = localStorage.getItem(TRACKER_QUEUE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export function enqueuePendingTrackerPush(entry: Omit<PendingTrackerPush, 'queuedAt'>): void {
  try {
    const prev = loadPendingTrackerQueue();
    const filtered = prev.filter(
      (x) => !(x.workKey === entry.workKey && x.serviceId === entry.serviceId),
    );
    filtered.push({ ...entry, queuedAt: new Date().toISOString() });
    localStorage.setItem(TRACKER_QUEUE_KEY, JSON.stringify(filtered.slice(-100)));
  } catch {}
}

let flushInFlight = false;

export async function flushPendingTrackerQueue(
  onProgress?: (synced: number, remaining: number) => void,
): Promise<{ synced: number; remaining: number }> {
  if (flushInFlight) {
    const len = loadPendingTrackerQueue().length;
    return { synced: 0, remaining: len };
  }
  const queue = loadPendingTrackerQueue();
  if (queue.length === 0) return { synced: 0, remaining: 0 };
  flushInFlight = true;
  const remaining: PendingTrackerPush[] = [];
  let synced = 0;
  try {
    for (const item of queue) {
      if (!item?.serviceId || !item?.remoteId) continue;
      try {
        await invoke('tracker_push_progress', {
          serviceId: item.serviceId,
          remoteId: String(item.remoteId),
          mediaType: item.mediaType,
          status: item.status || 'reading',
          progress: Number(item.progress) || 0,
          score: typeof item.score === 'number' && item.score > 0 ? item.score : null,
        });
        synced++;
      } catch {
        remaining.push(item);
      }
    }
    try {
      localStorage.setItem(TRACKER_QUEUE_KEY, JSON.stringify(remaining));
    } catch {}
    onProgress?.(synced, remaining.length);
    return { synced, remaining: remaining.length };
  } finally {
    flushInFlight = false;
  }
}

export function parseProgressAndSeason(label: string): { season: number | null; number: number } {
  const cleaned = String(label || '')
    .replace(/\([^)]*(?:\d{4}|%)[^)]*\)/g, ' ')
    .replace(/\b\d{1,3}%/g, ' ');
  const seasonMatch = cleaned.match(/(?:t(?:emp(?:orada)?)?|s(?:eason)?)\s*\.?\s*(\d{1,2})\b/i);
  const season = seasonMatch ? Number(seasonMatch[1]) : null;
  const explicit = cleaned.match(
    /(?:cap(?:[íi]tulo)?|ch(?:apter)?|ep(?:is[óo]dio|isode)?|vol(?:ume)?\.?\s*\d+\s*[-–]\s*cap\.?)\s*\.?\s*(\d+(?:\.\d+)?)/i,
  );
  if (explicit) return { season, number: Number(explicit[1]) };
  const all = [...cleaned.matchAll(/(\d+(?:\.\d+)?)/g)]
    .map((m) => Number(m[1]))
    .filter((n) => Number.isFinite(n) && !(n >= 1900 && n <= 2100 && Number.isInteger(n)));
  if (all.length === 0) return { season, number: 0 };
  return { season, number: all[all.length - 1] };
}
