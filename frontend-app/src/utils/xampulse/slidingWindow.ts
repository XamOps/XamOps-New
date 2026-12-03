/**
 * The time window slides forward every minute (and on refresh), which gives every range-keyed query a new key. Without
 * help each panel would drop to its skeleton until the new answer arrives. isSlidWindow tells such a slide apart from a
 * real change of view, so the previous answer can stay on screen while the next one loads.
 *
 * A slide: the keys are equal once their timestamps are masked, they hold at least two timestamps (a from and a to),
 * and every timestamp moved by the same amount (so the window length is kept). Another host, account, filter, query or
 * range length is not a slide, nor is moving a single point in time (a process snapshot, a trace).
 */
const ISO_TIMESTAMP = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/;
const MASK = '\u0000ts';

function split(key: readonly unknown[]): { shape: string; times: number[] } {
  const times: number[] = [];
  const shape = JSON.stringify(key, (_k, v: unknown) => {
    if (typeof v === 'string' && ISO_TIMESTAMP.test(v)) {
      const ms = Date.parse(v);
      if (!Number.isNaN(ms)) { times.push(ms); return MASK; }
    }
    return v;
  });
  return { shape, times };
}

export function isSlidWindow(previousKey: readonly unknown[] | undefined, nextKey: readonly unknown[]): boolean {
  if (!previousKey) return false;
  const prev = split(previousKey);
  const next = split(nextKey);
  if (prev.shape !== next.shape || prev.times.length < 2 || prev.times.length !== next.times.length) return false;
  const shift = next.times[0] - prev.times[0];
  return prev.times.every((t, i) => next.times[i] - t === shift);
}

/** placeholderData for a query: keep the previous answer only while its window slides. */
export function keepWhileSliding<T>(nextKey: readonly unknown[]) {
  return (previous: T | undefined, previousQuery: { queryKey: readonly unknown[] } | undefined): T | undefined =>
    isSlidWindow(previousQuery?.queryKey, nextKey) ? previous : undefined;
}
