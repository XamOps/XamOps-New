/**
 * Whole IST days for the Insights, Activity and Overview ranges (decision D8: the page and the backend both bucket by
 * the Asia/Kolkata day, so a day on screen is the same day in the figures).
 */
export const RANGE_OPTIONS = [
  { days: 7, label: '7 days' },
  { days: 30, label: '30 days' },
  { days: 92, label: '92 days' },
] as const;
const IST_OFFSET_MS = 330 * 60_000;
const DAY_MS = 86_400_000;
const iso = (ms: number): string => new Date(ms).toISOString().slice(0, 10);
/** Midnight (as a UTC-shifted timestamp) of the IST calendar day that contains `now`. */
const istToday = (now: Date): number => {
  const t = now.getTime() + IST_OFFSET_MS;
  return t - (((t % DAY_MS) + DAY_MS) % DAY_MS);
};
/** `from` and `to` (`YYYY-MM-DD`) of the last `days` IST days, ending today. */
export function lastDays(days: number, now: Date = new Date()): { from: string; to: string } {
  const to = istToday(now);
  return { from: iso(to - (days - 1) * DAY_MS), to: iso(to) };
}
/** The IST month so far: the first of the month to today, with the month name and the day of the month. */
export function monthSoFar(now: Date = new Date()): { from: string; to: string; monthName: string; day: number } {
  const to = istToday(now);
  const d = new Date(to);
  const from = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), 1);
  const monthName = d.toLocaleString('en-US', { month: 'long', timeZone: 'UTC' });
  return { from: iso(from), to: iso(to), monthName, day: d.getUTCDate() };
}
