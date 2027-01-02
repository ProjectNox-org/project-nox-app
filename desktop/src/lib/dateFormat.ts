/**
 * Formats timestamps respecting ui.dateFormat, ui.timeFormat, and ui.relativeTime.
 * Preserves PR #113 localized month formatting for `dd MMM yyyy`.
 */
export interface DateFormatPrefs {
  dateFormat: string;
  timeFormat: 'FOLLOW_LANGUAGE' | 'FOLLOW_SYSTEM' | 'HOURS_24' | 'HOURS_12' | string;
  relativeTime: boolean;
  locale?: string;
}

function pad2(n: number): string {
  return n < 10 ? `0${n}` : String(n);
}

export function calendarDayKey(input: string | number | Date): string {
  const d = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(d.getTime())) return 'unknown';
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;
}

export function formatRelativeDay(diffDays: number, locale = 'pt-BR'): string {
  try {
    const rtf = new Intl.RelativeTimeFormat(locale || undefined, { numeric: 'auto' });
    const raw = rtf.format(-diffDays, 'day');
    if (raw) return raw.charAt(0).toUpperCase() + raw.slice(1);
  } catch {
    // Fallback below
  }
  const low = (locale || 'pt-BR').toLowerCase();
  if (diffDays === 0) return low.startsWith('pt') ? 'Hoje' : low.startsWith('es') ? 'Hoy' : 'Today';
  if (diffDays === 1) return low.startsWith('pt') ? 'Ontem' : low.startsWith('es') ? 'Ayer' : 'Yesterday';
  return low.startsWith('pt') ? `Há ${diffDays} dias` : low.startsWith('es') ? `Hace ${diffDays} días` : `${diffDays} days ago`;
}

export function formatCalendarDayHeading(input: string | number | Date, prefs: DateFormatPrefs): string {
  const d = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(d.getTime())) return '';
  const now = new Date();
  const startToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  const startDate = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
  const diffDays = Math.round((startToday - startDate) / 86_400_000);
  if (diffDays === 0 || diffDays === 1) {
    return formatRelativeDay(diffDays, prefs.locale || 'pt-BR');
  }
  return formatNoxDate(d, { ...prefs, relativeTime: false });
}

export function formatNoxDate(input: string | number | Date, prefs: DateFormatPrefs): string {
  const d = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(d.getTime())) return '';

  if (prefs.relativeTime) {
    const now = new Date();
    const startToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
    const startDate = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
    const diffDays = Math.round((startToday - startDate) / 86_400_000);
    if (diffDays >= 0 && diffDays < 7) {
      return formatRelativeDay(diffDays, prefs.locale || 'pt-BR');
    }
  }

  const day = pad2(d.getDate());
  const mon = pad2(d.getMonth() + 1);
  const yy = pad2(d.getFullYear() % 100);
  const yyyy = String(d.getFullYear());
  switch (prefs.dateFormat) {
    case 'dd/MM/yy': return `${day}/${mon}/${yy}`;
    case 'MM/dd/yy': return `${mon}/${day}/${yy}`;
    case 'yyyy-MM-dd': return `${yyyy}-${mon}-${day}`;
    case 'dd MMM yyyy': {
      const month = new Intl.DateTimeFormat(prefs.locale || undefined, { month: 'short' })
        .format(d)
        .replace(/\.$/, '');
      return `${day} ${month} ${yyyy}`;
    }
    default:
      try {
        return d.toLocaleDateString(prefs.locale || undefined);
      } catch {
        return `${day}/${mon}/${yyyy}`;
      }
  }
}

export function formatNoxTime(input: string | number | Date, prefs: DateFormatPrefs): string {
  const d = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(d.getTime())) return '';

  if (prefs.timeFormat === 'HOURS_24') {
    return `${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
  }
  if (prefs.timeFormat === 'HOURS_12') {
    const h = d.getHours();
    const ampm = h >= 12 ? 'PM' : 'AM';
    const h12 = h % 12 || 12;
    return `${h12}:${pad2(d.getMinutes())} ${ampm}`;
  }
  try {
    return d.toLocaleTimeString(prefs.locale || undefined, { hour: '2-digit', minute: '2-digit' });
  } catch {
    return `${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
  }
}

export function formatLocalizedNumber(value: number, locale = 'pt-BR'): string {
  const safe = Number.isFinite(value) ? value : 0;
  try {
    return new Intl.NumberFormat(locale || undefined).format(safe);
  } catch {
    return String(Math.round(safe));
  }
}

export function formatLocalizedDuration(totalSeconds: number, locale = 'pt-BR'): string {
  const safe = Number.isFinite(totalSeconds) ? Math.max(0, Math.floor(totalSeconds)) : 0;
  const lc = (locale || 'pt-BR').toLowerCase();
  const units = lc.startsWith('ar')
    ? { d: 'ي', h: 'س', m: 'د' }
    : lc.startsWith('ja')
      ? { d: '日', h: '時間', m: '分' }
      : lc.startsWith('ko')
        ? { d: '일', h: '시간', m: '분' }
        : lc.startsWith('zh-tw') || lc.startsWith('zh-hk')
          ? { d: '天', h: '小時', m: '分鐘' }
          : lc.startsWith('zh')
            ? { d: '天', h: '小时', m: '分钟' }
            : lc.startsWith('ru') || lc.startsWith('uk')
              ? { d: 'д', h: 'ч', m: 'мин' }
              : lc.startsWith('th')
                ? { d: 'วัน', h: 'ชม.', m: 'น.' }
                : lc.startsWith('hi')
                  ? { d: 'दि', h: 'घं', m: 'मि' }
                  : { d: 'd', h: 'h', m: 'm' };
  const fmt = (n: number) => formatLocalizedNumber(n, locale);
  if (safe === 0) return `${fmt(0)}${units.m}`;
  const days = Math.floor(safe / 86_400);
  const hours = Math.floor((safe % 86_400) / 3600);
  const minutes = Math.floor((safe % 3600) / 60);
  const parts: string[] = [];
  if (days > 0) parts.push(`${fmt(days)}${units.d}`);
  if (hours > 0) parts.push(`${fmt(hours)}${units.h}`);
  if (minutes > 0 || parts.length === 0) parts.push(`${fmt(minutes)}${units.m}`);
  return parts.join(' ');
}
