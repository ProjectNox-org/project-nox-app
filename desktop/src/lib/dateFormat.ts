/**
 * Formats timestamps respecting ui.dateFormat, ui.timeFormat, and ui.relativeTime.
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

export function formatNoxDate(input: string | number | Date, prefs: DateFormatPrefs): string {
  const d = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(d.getTime())) return '';

  if (prefs.relativeTime) {
    const now = new Date();
    const startToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
    const startDate = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
    const diffDays = Math.round((startToday - startDate) / 86_400_000);
    const isPt = (prefs.locale || 'pt-BR').toLowerCase().startsWith('pt');
    const isEs = (prefs.locale || 'pt-BR').toLowerCase().startsWith('es');
    if (diffDays === 0) return isPt ? 'Hoje' : isEs ? 'Hoy' : 'Today';
    if (diffDays === 1) return isPt ? 'Ontem' : isEs ? 'Ayer' : 'Yesterday';
    if (diffDays > 1 && diffDays < 7) {
      return isPt ? `Há ${diffDays} dias` : isEs ? `Hace ${diffDays} días` : `${diffDays} days ago`;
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
